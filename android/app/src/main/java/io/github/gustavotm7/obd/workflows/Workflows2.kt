package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.diag.AbsDiagnostics
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Power
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.wheels.FL
import io.github.gustavotm7.obd.wheels.FR
import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.wheels.RR
import io.github.gustavotm7.obd.wheels.WheelMonitor
import java.util.Locale
import kotlinx.coroutines.delay

private fun f0(v: Double?) = v?.let { "%.0f".format(Locale.US, it) } ?: "–"
private fun f1(v: Double?) = v?.let { "%.1f".format(Locale.US, it) } ?: "–"
private fun f2(v: Double?) = v?.let { "%.2f".format(Locale.US, it) } ?: "–"

/** Key on, engine off: sensors checked against each other. */
class SensorSanityWorkflow(private val obd: ObdService) : Workflow("Sensor sanity (key on, engine off)", 2) {
    override suspend fun run(): List<Finding> {
        prompt(StepView(1, steps, "Key on, engine off", "Best after the car has stood for 6 h or more (cold soak). Ignition on, engine off, foot off the pedal.", primary = "Measure"))
        val pids = listOf(0x0C, 0x05, 0x0F, 0x46, 0x0B, 0x33, 0x11, 0x10)
        val samples = measure(2, "Measuring", "Reading the sensors for 5 s…", 5.0, { obd.readLive(pids).mapValues { it.value.value } }) { last, _ ->
            listOf(
                Readout("ECT", "${f0(last?.get(0x05))} °C"), Readout("IAT", "${f0(last?.get(0x0F))} °C"), Readout("Ambient", "${f0(last?.get(0x46))} °C"),
                Readout("MAP", "${f0(last?.get(0x0B))} kPa"), Readout("BARO", "${f0(last?.get(0x33))} kPa"), Readout("TPS", "${f1(last?.get(0x11))} %"),
            )
        }
        fun avg(pid: Int) = samples.mapNotNull { it[pid] }.takeIf { it.isNotEmpty() }?.average()
        return SensorSanity.evaluate(KoeoReadings(avg(0x0C), avg(0x05), avg(0x0F), avg(0x46), avg(0x0B), avg(0x33), avg(0x11), avg(0x10)))
    }
}

/** Coolant warm-up from cold (P0128 / thermostat). */
class WarmUpWorkflow(private val obd: ObdService) : Workflow("Thermostat / warm-up", 2) {
    override suspend fun run(): List<Finding> {
        prompt(StepView(1, steps, "Cold start", "Start with a cold engine. Start it, then tap Start and idle or drive normally. Recording stops at 88 °C or after 25 min.", primary = "Start"))
        val t0 = System.nanoTime()
        val s = measureUntil(
            2, "Warming up", "Recording coolant temperature…", 25 * 60.0, 2000, "Finish now",
            sample = { obd.readLive(listOf(0x05)).values.firstOrNull()?.value?.let { TempSample((System.nanoTime() - t0) / 1e9, it) } },
            readouts = { last, all ->
                val minAgo = all.lastOrNull { last != null && it.tS <= last.tS - 60 }
                listOf(
                    Readout("Coolant", "${f0(last?.ect)} °C"),
                    Readout("Elapsed", "${f0(last?.tS?.div(60))} min"),
                    Readout("Rate", if (last != null && minAgo != null) "${f1(last.ect - minAgo.ect)} °C/min" else "–"),
                )
            },
            stop = { it.last().ect >= 88 },
        )
        return WarmUpAnalysis.evaluate(s)
    }
}

/** One full-throttle pull on a turbo engine. */
class TurboPullWorkflow(private val obd: ObdService, private val profile: VehicleProfile) : Workflow("Turbo pull", 2) {
    override suspend fun run(): List<Finding> {
        prompt(
            StepView(
                1, steps, "Prepare",
                "Only where it is legal and safe, with a passenger on the phone. Engine warm. 3rd gear at ~2 000 rpm, tap Arm, " +
                    "then full throttle to near the limiter and lift. Recording stops when you lift (or after 40 s).",
                primary = "Arm",
            ),
        )
        val pids = listOf(0x0C, 0x0B, 0x33, 0x0F, 0x0E, 0x11, 0x24, 0x34, 0x10, 0x43)
        val t0 = System.nanoTime()
        var baro = 101.0
        val s = measureUntil(
            2, "Recording", "Full throttle now…", 40.0, 0, "Stop",
            sample = {
                val v = obd.readLive(pids).mapValues { it.value.value }
                v[0x33]?.let { baro = it }
                val map = v[0x0B] ?: return@measureUntil null
                PullSample(
                    (System.nanoTime() - t0) / 1e9, v[0x0C] ?: 0.0, map, baro, v[0x0F], v[0x0E], v[0x11], v[0x24] ?: v[0x34],
                    Power.estimate(v, profile.displacementL)?.cv,
                )
            },
            readouts = { last, _ ->
                listOf(
                    Readout("RPM", f0(last?.rpm)), Readout("Boost", "${f2(last?.let { (it.map - it.baro) / 100 })} bar"),
                    Readout("Timing", "${f1(last?.timing)} °"), Readout("λ", f2(last?.lambda)), Readout("IAT", "${f0(last?.iat)} °C"),
                )
            },
            // Stop once the throttle has been floored and then released.
            stop = { all -> all.any { (it.tps ?: 0.0) >= 70 } && (all.last().tps ?: 100.0) < 30 },
        )
        return PullAnalysis.evaluate(s)
    }
}

/** Drive until the incomplete readiness monitors complete. */
class ReadinessDriveWorkflow(private val obd: ObdService) : Workflow("Emissions readiness drive", 2) {
    override suspend fun run(): List<Finding> {
        val first = obd.readiness() ?: return listOf(Finding(Severity.WARN, "The ECU did not report readiness (01 01)"))
        if (first.incomplete.isEmpty()) return listOf(Finding(Severity.OK, "All readiness monitors are complete"))
        prompt(
            StepView(
                1, steps, "Incomplete monitors",
                "Drive as hinted below; the list updates every 10 s. A passenger should watch the phone.",
                first.incomplete.map { Readout(it, DriveCycleHints.hint(it)) }, primary = "Start driving",
            ),
        )
        val s = measureUntil(
            2, "Driving", "Incomplete monitors (updates every 10 s):", 90 * 60.0, 10_000, "Stop",
            sample = { obd.readiness() },
            readouts = { last, _ -> (last ?: first).incomplete.map { Readout(it, DriveCycleHints.hint(it), Severity.WARN) } },
            stop = { it.last().incomplete.isEmpty() },
        )
        val end = s.lastOrNull() ?: first
        val done = first.incomplete - end.incomplete.toSet()
        val out = mutableListOf<Finding>()
        done.forEach { out += Finding(Severity.OK, "$it completed during the drive") }
        end.incomplete.forEach { out += Finding(Severity.WARN, "$it still incomplete", DriveCycleHints.hint(it)) }
        if (end.incomplete.isEmpty()) out += Finding(Severity.OK, "All readiness monitors complete")
        if (end.milOn) out += Finding(Severity.BAD, "Check-engine light came on")
        return out.sorted()
    }
}

/** Before / after a repair: codes recorded, cleared on request, test drive, compared. */
class AfterRepairWorkflow(
    private val obd: ObdService,
    private val scanner: ModuleScanner,
    private val profile: VehicleProfile,
    private val onAbsCleared: () -> Unit,
) : Workflow("After-repair check", 3) {
    private suspend fun scanAll(index: Int, title: String): Pair<Map<String, Set<String>>, List<ModuleInfo>> {
        show(StepView(index, steps, title, "Scanning all systems…", progress = 0f))
        val modules = scanner.scan(profile.busIds, onProgress = { p -> show(StepView(index, steps, title, p.text(), progress = p.fraction)) })
        val e = obd.codes()
        val map = LinkedHashMap<String, Set<String>>()
        map["Engine"] = (e.stored + e.pending + e.permanent).map { it.code }.toSet()
        e.others.forEach { o -> map["${o.name} (OBD-II)"] = o.all.map { it.code }.toSet() }
        modules.forEach { m -> map["${m.name} (${m.req})"] = m.codes?.codes?.map { it.code }?.toSet().orEmpty() }
        return map to modules
    }

    override suspend fun run(): List<Finding> {
        prompt(StepView(1, steps, "Before the repair", "Records every code in the car before you start.", primary = "Scan now"))
        val (before, modules) = scanAll(1, "Before the repair")
        val list = before.filter { it.value.isNotEmpty() }.map { Readout(it.key, it.value.joinToString()) }
            .ifEmpty { listOf(Readout("Codes", "none")) }
        val clear = prompt(
            StepView(2, steps, "Repair", "Do the repair now. Then clear the codes, so anything that comes back is new.", list, primary = "Clear all codes", secondary = "Keep codes"),
        ) == UserAction.Primary
        if (clear) {
            show(StepView(2, steps, "Clearing", "Clearing codes…", progress = null))
            if (before["Engine"].orEmpty().isNotEmpty()) obd.clearCodes()
            modules.filter { (it.codes?.codes?.size ?: 0) > 0 }.forEach { m ->
                if (scanner.clearCodes(m).ok && m.req == profile.absRequestId) onAbsCleared()
            }
        }
        prompt(
            StepView(3, steps, "Test drive", "Drive under the conditions that set the fault (speed, temperature, load), then tap Rescan.", primary = "Rescan"),
        )
        val (after, _) = scanAll(3, "After the repair")
        return RepairDiff.evaluate(before, after, clear)
    }
}

/** Genesis RL wheel speed sensor (C1207): inspection checklist, codes, highway reproduction drive. */
class WheelSensorWorkflow(
    private val wheels: WheelMonitor,
    private val abs: AbsDiagnostics,
) : Workflow("Wheel speed sensor (C1207)", 5) {
    override suspend fun run(): List<Finding> {
        val problems = mutableListOf<String>()
        val checks = listOf(
            "Wiring and connector" to "RL sensor connector seated and clean, no corrosion; harness along the strut not chafed or pinched.",
            "Air gap and bolt" to "Sensor seated flat, air gap 0.5–1.5 mm, bolt torque 6.9–10.8 N·m, mounting face clean.",
            "Tone ring and bearing" to "Tone ring clean, no cracked or missing teeth; no wheel-bearing play (shake the wheel at 12 and 6 o'clock).",
        )
        checks.forEachIndexed { i, (title, text) ->
            if (prompt(StepView(i + 1, steps, title, text, primary = "OK", secondary = "Found a problem")) == UserAction.Secondary) problems += title
        }

        show(StepView(4, steps, "ABS codes", "Reading the ABS/ESC module…"))
        val codes = abs.readCodes()
        val rows = if (codes.ok) codes.codes.map { Readout(it.code, it.statusHex) }.ifEmpty { listOf(Readout("Codes", "none")) }
        else listOf(Readout("Read failed", codes.message))
        if (prompt(StepView(4, steps, "ABS codes", "Clear them before the drive, so a new fault shows up?", rows, primary = "Clear and drive", secondary = "Drive without clearing")) == UserAction.Primary) {
            if (abs.clearCodes().ok) wheels.codesCleared()
        }

        val startedHere = !wheels.isRunning
        // A run started here begins with an empty report; a run already going keeps its faults.
        val onsetsAtStart = if (startedHere) 0 else wheels.state.value.report?.faults?.size ?: 0
        wheels.start()
        var km95 = 0.0
        var lastT = System.nanoTime()
        val t0 = lastT
        val samples = measureUntil(
            5, "Highway drive", "Drive at 100–120 km/h where legal. Stops at the first fault onset, or tap Finish.", 2 * 60 * 60.0, 500, "Finish",
            sample = {
                val st = wheels.state.value
                val now = System.nanoTime()
                val sp = st.speeds
                val front = sp?.let { (it[FL] + it[FR]) / 2 }
                if (front != null && front >= 95) km95 += front / 3600 * ((now - lastT) / 1e9)
                lastT = now
                st
            },
            readouts = { st, _ ->
                val sp = st?.speeds
                listOf(
                    Readout("RL", "${f1(sp?.get(RL))} km/h", if (st?.latched?.get(RL) == true) Severity.BAD else null),
                    Readout("RR", "${f1(sp?.get(RR))} km/h"),
                    Readout("RL/RR", if (sp != null && sp[RR] > 1) "%.3f".format(Locale.US, sp[RL] / sp[RR]) else "–"),
                    Readout("Above 95", "${f1(km95)} km"),
                    Readout("Status", st?.status ?: "starting…"),
                )
            },
            stop = { all -> (all.last().report?.faults?.size ?: 0) > onsetsAtStart },
        )
        if (startedHere) {
            wheels.stop()
            while (wheels.isRunning) delay(100)
        }
        val faults = (wheels.state.value.report?.faults ?: samples.lastOrNull()?.report?.faults ?: emptyList()).drop(onsetsAtStart)
        val after = abs.readCodes()
        val out = WheelDriveAnalysis.evaluate(faults.mapNotNull { it.speedKmh }, km95, (System.nanoTime() - t0) / 6e10, problems).toMutableList()
        if (after.ok) {
            after.codes.forEach { out += Finding(Severity.WARN, "ABS code ${it.code} (status ${it.statusHex})", it.description ?: "") }
        }
        return out.sorted()
    }
}
