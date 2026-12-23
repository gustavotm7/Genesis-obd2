package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class Readout(val label: String, val value: String, val severity: Severity? = null)

/** What the screen shows for the current step. */
data class StepView(
    val index: Int,
    val count: Int,
    val title: String,
    val instruction: String,
    val readouts: List<Readout> = emptyList(),
    /** 0..1 while measuring, else null. */
    val progress: Float? = null,
    /** Button labels; null hides the button (e.g. while measuring). */
    val primary: String? = null,
    val secondary: String? = null,
    /** A text field, with its hint and starting value. */
    val inputHint: String? = null,
    val inputValue: String = "",
    /** Offer the camera VIN scanner for the text field. */
    val scanVin: Boolean = false,
    /** Number keyboard for the text field. */
    val numeric: Boolean = false,
)

data class WorkflowState(
    val step: StepView? = null,
    val findings: List<Finding>? = null,
    val error: String? = null,
) {
    val done get() = findings != null || error != null
}

sealed interface UserAction {
    data object Primary : UserAction
    data object Secondary : UserAction
}

/**
 * A guided procedure written as a linear script: [prompt] shows a step and waits for the user,
 * [measure] samples for a while with live readouts. Runs on [scope], so it survives screen changes.
 */
abstract class Workflow(val title: String, val steps: Int) {
    /** Measurement durations are multiplied by this (tests run them faster). */
    var timeScale: Double = 1.0

    private val _state = MutableStateFlow(WorkflowState())
    val state: StateFlow<WorkflowState> = _state.asStateFlow()
    private var waiting: CompletableDeferred<UserAction>? = null
    private var job: Job? = null

    /** Text typed in the current step's field. */
    @Volatile var input: String = ""

    fun start(scope: CoroutineScope) {
        job = scope.launch {
            try {
                _state.value = WorkflowState(findings = run())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = WorkflowState(error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun act(a: UserAction) { waiting?.complete(a) }
    fun cancel() { job?.cancel() }

    protected abstract suspend fun run(): List<Finding>

    protected suspend fun prompt(v: StepView): UserAction {
        input = v.inputValue
        val d = CompletableDeferred<UserAction>()
        waiting = d
        _state.value = WorkflowState(step = v)
        return d.await().also { waiting = null }
    }

    protected fun show(v: StepView) { _state.value = WorkflowState(step = v) }

    /**
     * Samples [sample] repeatedly for [seconds], showing [readouts] of the latest sample.
     * Returns all non-null samples.
     */
    protected suspend fun <T> measure(
        index: Int, title: String, instruction: String, seconds: Double,
        sample: suspend () -> T?, readouts: (T?, List<T>) -> List<Readout>,
    ): List<T> {
        val out = mutableListOf<T>()
        val start = System.nanoTime()
        var last: T? = null
        while (true) {
            val t = (System.nanoTime() - start) / 1e9
            if (t >= seconds * timeScale) break
            show(StepView(index, steps, title, instruction, readouts(last, out), progress = (t / (seconds * timeScale)).toFloat()))
            last = sample()
            last?.let { out += it }
            delay(50)
        }
        return out
    }

    /**
     * Samples every [intervalMs] until [stop] says so, the user taps [finishLabel], or
     * [maxSeconds] pass. Returns all non-null samples.
     */
    protected suspend fun <T> measureUntil(
        index: Int, title: String, instruction: String, maxSeconds: Double, intervalMs: Long,
        finishLabel: String, sample: suspend () -> T?, readouts: (T?, List<T>) -> List<Readout>,
        stop: (List<T>) -> Boolean = { false },
    ): List<T> {
        val out = mutableListOf<T>()
        val start = System.nanoTime()
        var last: T? = null
        val finish = CompletableDeferred<UserAction>()
        waiting = finish
        try {
            while (!finish.isCompleted) {
                val t = (System.nanoTime() - start) / 1e9
                if (t >= maxSeconds * timeScale || (out.isNotEmpty() && stop(out))) break
                show(StepView(index, steps, title, instruction, readouts(last, out), progress = (t / (maxSeconds * timeScale)).toFloat(), secondary = finishLabel))
                last = sample()
                last?.let { out += it }
                delay((intervalMs * timeScale).toLong().coerceAtLeast(20))
            }
        } finally {
            waiting = null
        }
        return out
    }
}

private fun f1(v: Double?) = v?.let { "%.1f".format(Locale.US, it) } ?: "–"
private fun f2(v: Double?) = v?.let { "%.2f".format(Locale.US, it) } ?: "–"

/** Battery and charging: resting, cranking dip, charging at idle, charging with loads. */
class BatteryWorkflow(private val obd: ObdService) : Workflow("Battery and charging", 4) {
    override suspend fun run(): List<Finding> {
        prompt(StepView(1, steps, "Resting voltage", "Engine off, ignition on. Lights, blower and accessories off.", primary = "Measure"))
        val rest = measure(1, "Resting voltage", "Measuring…", 5.0, { obd.voltage() }) { v, _ -> listOf(Readout("Voltage", "${f2(v)} V")) }.average0()

        prompt(StepView(2, steps, "Cranking", "Tap Start, then crank the engine within 5 s and let it start.", listOf(Readout("Resting", "${f2(rest)} V")), primary = "Start"))
        val crank = measure(2, "Cranking", "Crank now…", 10.0, { obd.voltage() }) { v, all ->
            listOf(Readout("Voltage", "${f2(v)} V"), Readout("Minimum", "${f2(all.minOrNull())} V"))
        }
        val crankMin = crank.minOrNull()?.takeIf { rest == null || it < rest - 0.5 }

        prompt(StepView(3, steps, "Charging at idle", "Engine idling, loads off.", primary = "Measure"))
        val idle = measure(3, "Charging at idle", "Measuring…", 10.0, { obd.voltage() }) { v, _ -> listOf(Readout("Voltage", "${f2(v)} V")) }.average0()

        val loaded = when (prompt(StepView(4, steps, "Charging with loads", "Headlights on (high beam), blower on max, rear defrost on.", primary = "Measure", secondary = "Skip"))) {
            UserAction.Primary -> measure(4, "Charging with loads", "Measuring…", 10.0, { obd.voltage() }) { v, _ -> listOf(Readout("Voltage", "${f2(v)} V")) }.average0()
            else -> null
        }
        val f = BatteryAnalysis.evaluate(rest, crankMin, idle, loaded).toMutableList()
        if (crankMin == null && crank.isNotEmpty()) f += Finding(Severity.WARN, "No cranking dip seen", "Was the engine cranked during the 10 s window?")
        return f.sorted()
    }
}

/** Lean / rich: trims at idle and at 2 500 rpm, warm engine. */
class FuelTrimWorkflow(private val obd: ObdService) : Workflow("Fuel trims (lean / rich)", 3) {
    private data class S(val stft: Double?, val ltft: Double?, val rpm: Double?, val ect: Double?, val maf: Double?)

    private suspend fun sample(): S {
        val v = obd.readLive(listOf(0x06, 0x07, 0x0C, 0x05, 0x10)).mapValues { it.value.value }
        return S(v[0x06], v[0x07], v[0x0C], v[0x05], v[0x10])
    }

    private fun ro(s: S?) = listOf(
        Readout("STFT B1", "${f1(s?.stft)} %"), Readout("LTFT B1", "${f1(s?.ltft)} %"),
        Readout("RPM", f1(s?.rpm).substringBefore('.')), Readout("ECT", "${f1(s?.ect)} °C"), Readout("MAF", "${f1(s?.maf)} g/s"),
    )

    override suspend fun run(): List<Finding> {
        prompt(StepView(1, steps, "Warm engine", "Engine at operating temperature (coolant ≥ 80 °C), idling, no loads.", primary = "Start"))
        // Wait for warm-up, with a way past it.
        var s = sample()
        while ((s.ect ?: 0.0) < 80) {
            val waitStep = StepView(1, steps, "Warming up", "Waiting for coolant ≥ 80 °C.", ro(s), primary = null, secondary = "Measure anyway")
            show(waitStep)
            var skip = false
            val d = withTimeoutOrNull(1500) { prompt(waitStep) }
            if (d == UserAction.Secondary) skip = true
            if (skip) break
            s = sample()
        }
        val idleSamples = measure(2, "Idle", "Engine idling, no loads. Measuring 30 s…", 30.0, { sample() }) { last, _ -> ro(last) }
        val idle = trims(idleSamples)

        prompt(StepView(3, steps, "2 500 rpm", "In neutral, hold the engine steady at 2 500 rpm, then tap Start.", primary = "Start"))
        val cruiseSamples = measure(3, "2 500 rpm", "Hold 2 500 rpm (2 200–2 800 counts)…", 30.0, { sample() }) { last, all ->
            ro(last) + Readout("In window", "${all.count { (it.rpm ?: 0.0) in 2200.0..2800.0 }} samples")
        }.filter { (it.rpm ?: 0.0) in 2200.0..2800.0 }
        val cruise = trims(cruiseSamples)

        val f = TrimAnalysis.evaluate(idle, cruise).toMutableList()
        if (cruise == null) f += Finding(Severity.WARN, "No samples at 2 500 rpm", "Hold the revs between 2 200 and 2 800 and run again.")
        return f.sorted()
    }

    private fun trims(xs: List<S>): Trims? {
        val ok = xs.filter { it.stft != null && it.ltft != null }
        if (ok.size < 3) return null
        return Trims(ok.map { it.stft!! }.average(), ok.map { it.ltft!! }.average(), ok.size)
    }
}

/** Misfire: per-cylinder counts, then a guided coil swap to tell coil from plug/injector/compression. */
class MisfireWorkflow(private val obd: ObdService, private val cylinders: Int? = null) : Workflow("Misfire (coil swap)", 3) {
    private suspend fun read() = obd.misfireCounts().filter { cylinders == null || it.cylinder <= cylinders }

    private fun ro(c: List<MisfireCount>) = c.map { Readout("Cyl ${it.cylinder}", "${it.current ?: "–"} (avg ${it.average ?: "–"})", if ((it.current ?: 0) >= 5) Severity.BAD else null) }

    override suspend fun run(): List<Finding> {
        prompt(StepView(1, steps, "Baseline", "Engine warm and idling (or drive gently). Counts are read for 20 s.", primary = "Read counters"))
        val codes = obd.codes().let { it.stored + it.pending }.map { it.code }
        var counts = emptyList<MisfireCount>()
        measure(1, "Baseline", "Reading Mode 06 misfire counters…", 20.0, { read().also { counts = it } }) { _, _ -> ro(counts) }
        val baseline = MisfireAnalysis.evaluateBaseline(counts, codes)
        val worst = MisfireAnalysis.worst(counts) ?: return baseline

        val to = if (worst.cylinder == 1) 2 else worst.cylinder - 1
        val choice = prompt(
            StepView(
                2, steps, "Swap the coil",
                "Cylinder ${worst.cylinder} misfires. Engine off: swap its ignition coil with cylinder $to (or type another). " +
                    "Then tap Continue: the engine codes are cleared (mode 04) so the counters restart.",
                ro(counts), primary = "Clear codes (04) & continue", secondary = "Finish here",
                inputHint = "Coil moved to cylinder #", inputValue = to.toString(),
            ),
        )
        if (choice != UserAction.Primary) return baseline
        val target = input.trim().toIntOrNull()?.takeIf { it in 1..12 && it != worst.cylinder } ?: to
        obd.clearCodes()

        prompt(StepView(3, steps, "After the swap", "Start the engine and let it idle or drive until it misfires again, then tap Read.", primary = "Read counters"))
        var after = emptyList<MisfireCount>()
        measure(3, "After the swap", "Reading misfire counters…", 20.0, { read().also { after = it } }) { _, _ -> ro(after) }
        return (baseline.filter { it.severity == Severity.INFO } + MisfireAnalysis.evaluateSwap(worst.cylinder, target, after)).sorted()
    }
}

/** Used-car check: every system, VIN, readiness, and signs that codes were cleared before the sale. */
class PrePurchaseWorkflow(
    private val obd: ObdService,
    private val scanner: ModuleScanner,
    private val profile: VehicleProfile,
) : Workflow("Pre-purchase check", 3) {
    /** Everything read, for the PDF report; set when the check finishes. */
    @Volatile var data: PrePurchaseData? = null
        private set
    @Volatile var modulesRead: List<ModuleInfo> = emptyList()
        private set
    @Volatile var engineCodes: EngineCodes? = null
        private set
    @Volatile var readinessRead: Readiness? = null
        private set

    override suspend fun run(): List<Finding> {
        prompt(
            StepView(
                1, steps, "Vehicle", "Ignition on, engine off. Optionally type the VIN from the windshield or door pillar to check it against the ECU.",
                primary = "Next", inputHint = "VIN on the car (optional)", scanVin = true,
            ),
        )
        val expected = input.trim()
        input = ""
        prompt(
            StepView(
                2, steps, "Odometer", "Type the odometer reading from the dash, in km (optional). It is compared with what the car's " +
                    "modules report, to catch a wound-back odometer.",
                primary = "Start check", inputHint = "Dash odometer (km)", numeric = true,
            ),
        )
        val dashKm = input.filter { it.isDigit() }.toIntOrNull()
        fun busy(text: String, p: Float?) = show(StepView(3, steps, "Checking", text, progress = p))
        busy("Scanning all systems…", 0f)
        val modules = scanner.scan(profile.busIds, everyKnownModule = true, onProgress = { p -> busy(p.text(), p.fraction) })
        busy("Reading the engine…", null)
        val codes = obd.codes()
        val readiness = obd.readiness()
        val vin = obd.vin()
        val sup = obd.supportedPids()
        val pids = obd.readLive(listOf(0x21, 0x30, 0x31, 0x4D, 0x4E).filter { it in sup }).mapValues { it.value.value.toInt() }
        val volts = obd.voltage()
        val info = runCatching { obd.vehicleInfo() }.getOrNull()
        busy("Reading monitor tests…", null)
        val monitors = runCatching { obd.monitorReport() }.getOrNull()

        val bySystem = LinkedHashMap<String, List<String>>()
        val unread = mutableListOf<String>()
        if (!codes.storedRead) unread += "Engine"
        if (codes.storedRead || codes.stored.isNotEmpty() || codes.pending.isNotEmpty()) bySystem["Engine"] = (codes.stored + codes.pending + codes.permanent).map { it.code }.distinct()
        codes.others.forEach { o -> bySystem["${o.name} (OBD-II)"] = o.all.map { it.code } }
        for (m in modules) {
            val name = "${m.name} (${m.req})"
            // 7E0/7E1 also answer OBD-II, where their codes were already read.
            if (m.codes?.ok == true) bySystem[name] = m.codes.codes.map { it.code } else if (!m.obdEcu) unread += name
        }
        return PrePurchaseAnalysis.evaluate(
            PrePurchaseData(
                vinEcu = vin,
                vinExpected = expected,
                moduleVins = modules.mapNotNull { m -> m.ident.firstOrNull { it.label == "VIN" }?.let { m.name to it.text } },
                codesBySystem = bySystem,
                milOn = readiness?.milOn,
                incompleteMonitors = readiness?.incomplete ?: emptyList(),
                distanceSinceClearKm = pids[0x31],
                warmupsSinceClear = pids[0x30],
                minutesSinceClear = pids[0x4E],
                distanceWithMilKm = pids[0x21],
                batteryV = volts,
                monitors = monitors,
                dashKm = dashKm,
                ecuOdometerKm = info?.odometerKm,
                info = info,
                unread = unread,
                readinessRead = readiness != null,
            ).also { d ->
                data = d
                modulesRead = modules
                engineCodes = codes
                readinessRead = readiness
            },
        )
    }
}

private fun List<Double>.average0(): Double? = if (isEmpty()) null else average()
