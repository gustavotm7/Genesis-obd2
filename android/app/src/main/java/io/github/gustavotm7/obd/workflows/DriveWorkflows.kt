package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Power
import io.github.gustavotm7.obd.util.rangeShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.wheels.FL
import io.github.gustavotm7.obd.wheels.FR
import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.wheels.RR
import io.github.gustavotm7.obd.wheels.WheelMonitor
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** One full-throttle pull on a turbo engine. Armed from the start: the throttle begins and ends the recording. */
class TurboPullWorkflow(private val obd: ObdService, private val profile: VehicleProfile) : Workflow("Turbo pull") {
    override suspend fun run(): List<Finding> {
        val supported = obd.supportedPids()
        if (supported.isNotEmpty() && 0x0B !in supported) return listOf(Finding(Severity.WARN, "This engine does not report its manifold pressure", "Boost cannot be measured over OBD-II."))
        val t0 = System.nanoTime()
        var baro = 101.0
        var floored = false
        val s = ArrayDeque<PullSample>()
        await(
            sample = {
                val v = obd.readLive(PIDS).mapValues { it.value.value }
                v[0x33]?.let { baro = it }
                val map = v[0x0B] ?: return@await null
                val x = PullSample(
                    (System.nanoTime() - t0) / 1e9, v[0x0C] ?: 0.0, map, baro, v[0x0F], v[0x0E], v[0x11], v[0x24] ?: v[0x34],
                    Power.estimate(v, profile.displacementL)?.cv,
                )
                floored = floored || (x.tps ?: 0.0) >= FLOORED
                s += x
                // Until the pull starts, only the last moments matter.
                if (!floored) while (s.size > 20) s.removeFirst()
                x
            },
            maxS = 15 * 60.0, everyMs = 1, seen = { floored && (it?.tps ?: 100.0) < LIFTED },
        ) { x ->
            StepView(
                0, if (floored) "Recording: lift to finish" else "Armed: 3rd gear, 2,000 rpm, full throttle",
                if (floored) "" else "To near the limiter, then lift. Only where it is legal and safe, with a warm engine and a passenger on the phone.",
                big = shown(x?.let { (it.map - it.baro) / 100 }, "bar"),
                readouts = listOf(
                    Readout("Engine", "${f0(x?.rpm)} rpm"), Readout("Timing", "${f1(x?.timing)} °"), Readout("Lambda", f2(x?.lambda)), Readout("Intake air", shown(x?.iat, "°C")),
                ),
                secondary = if (floored) "Finish" else null, ask = Ask.PULL,
            )
        }
        return PullAnalysis.evaluate(s.toList())
    }

    private companion object {
        val PIDS = listOf(0x0C, 0x0B, 0x33, 0x0F, 0x0E, 0x11, 0x24, 0x34, 0x10, 0x43)
        const val FLOORED = 70.0
        const val LIFTED = 30.0
    }
}

/** Drive until the incomplete readiness monitors complete. */
class ReadinessDriveWorkflow(private val obd: ObdService) : Workflow("Readiness drive") {
    override suspend fun run(): List<Finding> {
        val first = obd.readiness() ?: return listOf(Finding(Severity.WARN, "The engine did not report its readiness"))
        if (first.incomplete.isEmpty()) return listOf(Finding(Severity.OK, "All readiness monitors are complete"))
        var last = first
        await(
            sample = { obd.readiness()?.also { last = it } }, everyMs = (10_000 * timeScale).toLong().coerceAtLeast(20), maxS = 3 * 60 * 60.0,
            seen = { last.incomplete.isEmpty() },
        ) {
            StepView(
                0, "Drive: ${last.incomplete.size} not complete", "Read every 10 seconds. A passenger watches the phone.",
                readouts = last.incomplete.map { Readout(it, DriveCycleHints.hint(it), Severity.WARN) },
                progress = ((first.incomplete.size - last.incomplete.size).toFloat() / first.incomplete.size).takeIf { it > 0 },
                secondary = "Finish", ask = Ask.DRIVE,
            )
        }
        val out = mutableListOf<Finding>()
        (first.incomplete - last.incomplete.toSet()).forEach { out += Finding(Severity.OK, "$it completed during the drive") }
        last.incomplete.forEach { out += Finding(Severity.WARN, "$it still incomplete", DriveCycleHints.hint(it)) }
        if (last.incomplete.isEmpty()) out += Finding(Severity.OK, "All readiness monitors complete")
        if (last.milOn) out += Finding(Severity.BAD, "The check-engine light is on")
        return out.sorted()
    }
}

/** What the wheel sensor test needs from the ABS module. The app saves codes before it clears them. */
interface AbsAccess {
    /** Its codes as short text, e.g. "C1207 Active", or null when it did not answer. */
    suspend fun read(): List<Pair<String, String>>?
    suspend fun clear(): Boolean
}

/** Genesis RL wheel speed sensor (C1207): inspection checklist, codes, highway reproduction drive. */
class WheelSensorWorkflow(private val wheels: WheelMonitor, private val abs: AbsAccess) : Workflow("Wheel speed sensor (C1207)", listOf("Inspect", "Drive")) {
    override suspend fun run(): List<Finding> {
        val choice = coroutineScope {
            val codes = async { abs.read() }
            await({ }, everyMs = 300) {
                @Suppress("OPT_IN_USAGE")
                val found = if (codes.isCompleted) codes.getCompleted() else emptyList()
                StepView(
                    0, "Look at the rear left sensor", "Tick only what is wrong.",
                    readouts = when {
                        !codes.isCompleted -> listOf(Readout("ABS codes", "reading…"))
                        found == null -> listOf(Readout("ABS codes", "could not be read", Severity.WARN))
                        found.isEmpty() -> listOf(Readout("ABS codes", "none"))
                        else -> found.map { (code, tags) -> Readout(code, tags, Severity.BAD) }
                    },
                    primary = "Clear codes, drive", secondary = "Drive", checks = CHECKS,
                )
            }.also { codes.cancel() }
        }
        val problems = ticked.sorted().map { CHECKS[it].title }
        result(0, if (problems.isEmpty()) "nothing found" else "${problems.size} found")
        if (choice == End.PRIMARY) {
            show(StepView(1, "Clearing the ABS codes"))
            if (abs.clear()) wheels.codesCleared()
        }

        val startedHere = !wheels.isRunning
        // A run started here begins with an empty report; a run already going keeps its faults.
        val onsetsAtStart = if (startedHere) 0 else wheels.state.value.report?.faults?.size ?: 0
        wheels.start()
        var km95 = 0.0
        val t0 = System.nanoTime()
        var last = t0
        try {
            await(
                sample = {
                    val st = wheels.state.value
                    val now = System.nanoTime()
                    val front = st.speeds?.let { (it[FL] + it[FR]) / 2 }
                    if (front != null && front >= 95) km95 += front / 3600 * ((now - last) / 1e9)
                    last = now
                    st
                },
                maxS = 2 * 60 * 60.0, everyMs = (500 * timeScale).toLong().coerceAtLeast(20), seen = { (it.report?.faults?.size ?: 0) > onsetsAtStart },
            ) { st ->
                val sp = st?.speeds
                StepView(
                    1, "Drive at ${rangeShown(100, 120, "km/h")} where legal", "Ends by itself at the first fault.", big = shown(sp?.get(RL), "km/h", 1),
                    readouts = listOf(
                        Readout("Rear right", shown(sp?.get(RR), "km/h", 1)),
                        Readout("Left / right", if (sp != null && sp[RR] > 1) "%.3f".format(Locale.US, sp[RL] / sp[RR]) else "–"),
                        Readout("Above ${shown(95.0, "km/h")}", shown(km95, "km", 1)),
                        Readout("Monitor", st?.status ?: "starting"),
                    ),
                    secondary = "Finish", ask = Ask.DRIVE,
                )
            }
        } finally {
            if (startedHere) wheels.stop()
        }
        if (startedHere) while (wheels.isRunning) delay(100)
        val faults = wheels.state.value.report?.faults.orEmpty().drop(onsetsAtStart)
        val out = WheelDriveAnalysis.evaluate(faults.mapNotNull { it.speedKmh }, km95, (System.nanoTime() - t0) / 6e10, problems).toMutableList()
        abs.read()?.forEach { (code, tags) -> out += Finding(Severity.WARN, "ABS code $code", tags) }
        return out.sorted()
    }

    private companion object {
        val CHECKS get() = listOf(
            Check("Wiring and connector", "Seated and clean, no corrosion; harness along the strut not chafed or pinched."),
            Check("Air gap and bolt", "Sensor flat, mounting face clean; $GAP_AND_BOLT."),
            Check("Tone ring and bearing", "Ring clean, no cracked or missing teeth; no play at 12 and 6 o'clock."),
        )
    }
}
