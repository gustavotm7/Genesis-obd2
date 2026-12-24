package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.ObdService
import java.io.IOException

/** Above this the engine runs; the starter alone turns it at 150–300 rpm. */
private const val RUNNING_RPM = 400.0

/** Resting voltage, cranking dip, charging at idle and under load, from the adapter's voltage. */
class BatteryWorkflow(private val obd: ObdService) :
    Workflow("Battery and charging", listOf("Resting", "Cranking, lowest", "Charging at idle", "Charging with loads")) {
    private data class S(val volts: Double?, val rpm: Double?) {
        /** By engine speed, or by voltage when the ECU does not answer. */
        val running: Boolean get() = rpm?.let { it > RUNNING_RPM } ?: ((volts ?: 0.0) > 13.2)
    }

    private suspend fun sample() = S(obd.voltage(), obd.readLive(listOf(0x0C))[0x0C]?.value)
    private fun volts(v: Double?) = "${f2(v)} V"
    private fun List<S>.mean() = mapNotNull { it.volts }.averageOrNull()

    override suspend fun run(): List<Finding> {
        val out = mutableListOf<Finding>()
        var rest: Double? = null
        var crank: Double? = null
        val off = await(::sample, holdS = 1.5, seen = { !it.running && it.volts != null }) { s ->
            StepView(
                0, if (s?.running == true) "Switch the engine off, ignition on" else "Engine off, ignition on", "Lights, blower and accessories off.",
                big = volts(s?.volts), secondary = "Skip", ask = Ask.ENGINE_OFF,
            )
        }
        if (off == End.SEEN) {
            rest = collect(5.0, ::sample, { !it.running && it.volts != null }) { s, p ->
                StepView(0, "Engine off, ignition on", "Measuring the battery at rest.", big = volts(s?.volts), progress = p, secondary = "Skip", ask = Ask.ENGINE_OFF)
            }.mean()
            result(0, volts(rest))
            if (rest != null) {
                val (low, lost) = crank(rest)
                crank = low
                result(1, low?.let(::volts) ?: "not seen")
                if (lost) {
                    out += Finding(
                        Severity.WARN, "The adapter lost its connection while cranking",
                        "Its supply dropped too low, or the car switches the socket off while cranking. Connect again and run the test with the engine running for the charging part.",
                    )
                    return (out + BatteryAnalysis.evaluate(rest, crank, null, null)).sorted()
                }
                if (low == null) out += Finding(Severity.WARN, "No cranking dip seen", "The engine was not cranked, or the adapter reads the voltage too slowly.")
            }
        } else {
            out += Finding(Severity.INFO, "Resting and cranking not measured", "Start the test with the engine off to include them.")
        }

        var idle: Double? = null
        val on = await(::sample, holdS = 2.0, seen = { it.running }) { s ->
            StepView(2, if (s == null || s.running) "Leave the engine idling" else "Start the engine", big = volts(s?.volts), secondary = "Skip", ask = Ask.IDLE)
        }
        if (on == End.SEEN) {
            idle = collect(8.0, ::sample, { it.running && it.volts != null }) { s, p ->
                StepView(2, "Leave the engine idling", "Measuring the charging voltage.", big = volts(s?.volts), progress = p, ask = Ask.IDLE)
            }.mean()
            result(2, volts(idle))
        }

        var loaded: Double? = null
        val loads = await(::sample) { s ->
            StepView(3, "Switch on high beam, blower and rear defrost", big = volts(s?.volts), primary = "Loads are on", secondary = "Skip")
        }
        if (loads == End.PRIMARY) {
            loaded = collect(8.0, ::sample, { it.volts != null }) { s, p ->
                StepView(3, "Leave the loads on", "Measuring.", big = volts(s?.volts), progress = p, ask = Ask.LOADS_ON)
            }.mean()
            result(3, volts(loaded))
        }
        return (out + BatteryAnalysis.evaluate(rest, crank, idle, loaded)).sorted()
    }

    /**
     * The lowest voltage while the starter turns, and whether the link was lost. Only the voltage is
     * read meanwhile, as often as the adapter can: the dip lasts about a second.
     */
    private suspend fun crank(rest: Double): Pair<Double?, Boolean> {
        var low = rest
        var dippedAt: Long? = null
        var started = false
        try {
            await(
                sample = {
                    val v = obd.voltage()
                    // Below 5 V no adapter works: a number like that is a garbled reply.
                    if (v != null && v > 5.0 && v < low) low = v
                    if (low < rest - DIP) dippedAt = dippedAt ?: System.nanoTime()
                    // With a dead alternator the voltage never rises: ask the engine instead.
                    val waited = dippedAt?.let { (System.nanoTime() - it) / 1e9 > 3 * timeScale } ?: false
                    if (waited && !started) started = (obd.readLive(listOf(0x0C))[0x0C]?.value ?: 0.0) > RUNNING_RPM
                    v
                },
                holdS = 0.7, everyMs = 1, seen = { v -> started || (v != null && v > rest + CHARGING) },
            ) { v ->
                StepView(
                    1, "Start the engine", "The lowest voltage while the starter turns is kept.", big = volts(v),
                    readouts = listOf(Readout("Lowest", volts(low))), secondary = "Skip", ask = Ask.CRANK,
                )
            }
        } catch (_: IOException) {
            return low.takeIf { dippedAt != null } to true
        }
        // The dip can restart a cheap adapter, which then has forgotten its settings.
        obd.setUpAgain()
        return low.takeIf { dippedAt != null } to false
    }

    private companion object {
        /** A drop of this much is the starter; this much above rest is the alternator. */
        const val DIP = 0.5
        const val CHARGING = 0.5
    }
}

/** Lean / rich: trims at idle and at 2,500 rpm, warm engine. */
class FuelTrimWorkflow(private val obd: ObdService) : Workflow("Fuel trims", listOf("At idle", "At 2,500 rpm")) {
    private data class S(val stft: Double?, val ltft: Double?, val rpm: Double, val ect: Double?, val maf: Double?) {
        val total: Double? get() = if (stft != null && ltft != null) stft + ltft else null
    }

    private suspend fun sample(): S {
        val v = obd.readLive(listOf(0x06, 0x07, 0x0C, 0x05, 0x10)).mapValues { it.value.value }
        return S(v[0x06], v[0x07], v[0x0C] ?: 0.0, v[0x05], v[0x10])
    }

    private fun values(s: S?) = listOf(
        Readout("Short term", "${f1(s?.stft)} %"), Readout("Long term", "${f1(s?.ltft)} %"), Readout("Coolant", "${f0(s?.ect)} °C"), Readout("Air flow", "${f1(s?.maf)} g/s"),
    )

    override suspend fun run(): List<Finding> {
        // An engine that does not report its temperature is taken as warm.
        await(::sample, seen = { it.rpm > RUNNING_RPM && (it.ect ?: 99.0) >= 80 }) { s ->
            if (s != null && s.rpm <= RUNNING_RPM) StepView(0, "Start the engine", big = "${f0(s.ect)} °C", secondary = "Measure now", ask = Ask.IDLE)
            else StepView(0, "Warming up", "Goes on by itself at 80 °C.", big = "${f0(s?.ect)} °C", secondary = "Measure now", ask = Ask.IDLE)
        }
        val idle = trims(
            collect(30.0, ::sample, { it.rpm in RUNNING_RPM..IDLE_MAX }) { s, p ->
                val high = s != null && s.rpm > IDLE_MAX
                StepView(0, if (high) "Let it idle" else "Leave it idling, no loads", big = "${f1(s?.total)} %", readouts = values(s), progress = p, secondary = "Skip", ask = Ask.IDLE)
            },
        )
        result(0, "${f1(idle?.total)} %")
        val cruise = trims(
            collect(30.0, ::sample, { it.rpm in 2200.0..2800.0 }) { s, p ->
                StepView(1, "Hold 2,500 rpm in neutral", "Counts between 2,200 and 2,800.", big = "${f0(s?.rpm)} rpm", readouts = values(s), progress = p, secondary = "Skip", ask = Ask.HOLD_2500)
            },
        )
        result(1, "${f1(cruise?.total)} %")
        val f = TrimAnalysis.evaluate(idle, cruise).toMutableList()
        if (cruise == null) f += Finding(Severity.WARN, "Not measured at 2,500 rpm", "Only both values together tell a vacuum leak from a fuel supply fault.")
        return f.sorted()
    }

    private fun trims(xs: List<S>): Trims? {
        val ok = xs.filter { it.total != null }
        if (ok.size < 3) return null
        return Trims(ok.map { it.stft!! }.average(), ok.map { it.ltft!! }.average(), ok.size)
    }

    private companion object {
        const val IDLE_MAX = 1300.0
    }
}

/** Misfire: per-cylinder counts, then a guided coil swap to tell coil from plug/injector/compression. */
class MisfireWorkflow(
    private val obd: ObdService,
    private val cylinders: Int? = null,
    /** Clears the engine's codes (which the app saves first) and says whether it worked. */
    private val clearEngine: suspend () -> Boolean,
) : Workflow("Misfire", listOf("Misfires now", "Swap the coil", "Misfires after")) {
    private class S(val rpm: Double, val counts: List<MisfireCount>)

    private suspend fun rpm() = obd.readLive(listOf(0x0C))[0x0C]?.value ?: 0.0
    private suspend fun sample(): S = S(rpm(), obd.misfireCounts().filter { cylinders == null || it.cylinder <= cylinders })

    private fun values(c: List<MisfireCount>?) =
        c.orEmpty().map { Readout("Cylinder ${it.cylinder}, average ${it.average ?: "–"}", "${it.current ?: "–"}", if ((it.current ?: 0) >= 5) Severity.BAD else null) }

    private fun text(c: List<MisfireCount>) = c.filter { (it.current ?: 0) > 0 }.joinToString { "#${it.cylinder} ${it.current}" }.ifEmpty { "none" }

    private suspend fun engineOn(index: Int) = await(::rpm, everyMs = 300, holdS = 1.0, seen = { it > RUNNING_RPM }) {
        StepView(index, "Start the engine", secondary = "Go on", ask = Ask.IDLE)
    }

    override suspend fun run(): List<Finding> {
        engineOn(0)
        val codes = obd.codes().let { it.stored + it.pending }.map { it.code }
        val before = collect(20.0, ::sample, { true }) { s, p ->
            StepView(0, "Let it idle, or drive gently", "Reading the misfire counters.", readouts = values(s?.counts), progress = p, ask = Ask.IDLE)
        }.lastOrNull()?.counts.orEmpty()
        result(0, text(before))
        val baseline = MisfireAnalysis.evaluateBaseline(before, codes)
        val worst = MisfireAnalysis.worst(before) ?: return baseline

        val to = if (worst.cylinder == 1) 2 else worst.cylinder - 1
        val choice = await({ }, everyMs = 1000) {
            StepView(
                1, "Cylinder ${worst.cylinder} misfires: move its coil",
                "Engine off. Swap the ignition coil of cylinder ${worst.cylinder} with cylinder $to, or type another. Then clear the engine codes, so that the counters start again.",
                readouts = values(before), primary = "Clear codes, go on", secondary = "Finish here",
                inputHint = "Coil moved to cylinder", inputValue = to.toString(), ask = Ask.SWAP_COIL,
            )
        }
        if (choice != End.PRIMARY) return baseline
        val target = input.trim().toIntOrNull()?.takeIf { it in 1..12 && it != worst.cylinder } ?: to
        show(StepView(1, "Clearing the engine codes"))
        val cleared = clearEngine()
        result(1, "#${worst.cylinder} ↔ #$target")

        engineOn(2)
        var after = emptyList<MisfireCount>()
        // At least as long as before; then until one of the two cylinders clearly has them.
        val t0 = System.nanoTime()
        await(
            sample = { sample().also { after = it.counts } },
            seen = { (System.nanoTime() - t0) / 1e9 >= 20 * timeScale && MisfireAnalysis.decided(worst.cylinder, target, it.counts) },
        ) { s ->
            StepView(2, "Idle or drive until it misfires again", "Ends by itself when the counters are clear.", readouts = values(s?.counts), secondary = "Finish", ask = Ask.IDLE)
        }
        result(2, text(after))
        val notes = if (cleared) emptyList() else listOf(Finding(Severity.WARN, "The engine did not confirm the clear", "Its counters may still hold the misfires from before the swap."))
        return (baseline.filter { it.severity == Severity.INFO } + notes + MisfireAnalysis.evaluateSwap(worst.cylinder, target, after)).sorted()
    }
}

/** Key on, engine off: sensors checked against each other. */
class SensorSanityWorkflow(private val obd: ObdService) : Workflow("Sensors at rest") {
    private suspend fun sample() = obd.readLive(PIDS).mapValues { it.value.value }

    private fun values(v: Map<Int, Double>?) = listOf(
        Readout("Coolant", "${f0(v?.get(0x05))} °C"), Readout("Intake air", "${f0(v?.get(0x0F))} °C"), Readout("Ambient", "${f0(v?.get(0x46))} °C"),
        Readout("Manifold", "${f0(v?.get(0x0B))} kPa"), Readout("Barometric", "${f0(v?.get(0x33))} kPa"), Readout("Throttle", "${f1(v?.get(0x11))} %"),
    )

    override suspend fun run(): List<Finding> {
        await(::sample, holdS = 1.0, seen = { it.isNotEmpty() && (it[0x0C] ?: 0.0) <= 100 }) { v ->
            val running = (v?.get(0x0C) ?: 0.0) > 100
            StepView(
                0, if (running) "Switch the engine off, ignition on" else "Ignition on, engine off", "Foot off the pedal. Best after the car has stood for 6 hours.",
                readouts = values(v), ask = Ask.ENGINE_OFF,
            )
        }
        val samples = collect(5.0, ::sample, { it.isNotEmpty() }) { v, p -> StepView(0, "Reading the sensors", readouts = values(v), progress = p, ask = Ask.ENGINE_OFF) }
        fun avg(pid: Int) = samples.mapNotNull { it[pid] }.averageOrNull()
        return SensorSanity.evaluate(KoeoReadings(avg(0x0C), avg(0x05), avg(0x0F), avg(0x46), avg(0x0B), avg(0x33), avg(0x11), avg(0x10)))
    }

    private companion object {
        val PIDS = listOf(0x0C, 0x05, 0x0F, 0x46, 0x0B, 0x33, 0x11, 0x10)
    }
}

/** Coolant warm-up from cold (P0128 / thermostat). */
class WarmUpWorkflow(private val obd: ObdService) : Workflow("Warm-up") {
    private suspend fun sample() = obd.readLive(listOf(0x05, 0x0C)).mapValues { it.value.value }

    override suspend fun run(): List<Finding> {
        var first: Double? = null
        await(::sample, seen = { v -> v[0x05]?.let { first = first ?: it }; v[0x05] != null && ((v[0x0C] ?: 0.0) > RUNNING_RPM || v.getValue(0x05) > WARM) }) { v ->
            StepView(0, "Start the cold engine", "Then idle or drive normally.", big = "${f0(v?.get(0x05))} °C", ask = Ask.COLD_START)
        }
        first?.takeIf { it > WARM }?.let {
            return listOf(Finding(Severity.WARN, "The engine is already warm: ${f0(it)} °C", "The test needs a cold start, best after a night."))
        }
        val t0 = System.nanoTime()
        val s = mutableListOf<TempSample>()
        await(
            sample = { sample()[0x05]?.let { s += TempSample((System.nanoTime() - t0) / 1e9, it) } },
            maxS = 25 * 60.0, everyMs = (2000 * timeScale).toLong().coerceAtLeast(20), seen = { (s.lastOrNull()?.ect ?: 0.0) >= 88 },
        ) {
            val last = s.lastOrNull()
            val minuteAgo = s.lastOrNull { last != null && it.tS <= last.tS - 60 }
            StepView(
                0, "Warming up", "Ends by itself at 88 °C, or after 25 minutes.", big = "${f0(last?.ect)} °C",
                readouts = listOf(
                    Readout("Time", "${f0(last?.tS?.div(60))} min"),
                    Readout("Rate", if (last != null && minuteAgo != null) "${f1(last.ect - minuteAgo.ect)} °C/min" else "–"),
                ),
                progress = last?.let { ((it.ect - (first ?: it.ect)) / (88 - (first ?: 0.0))).toFloat().coerceIn(0f, 1f) }, secondary = "Finish now", ask = Ask.COLD_START,
            )
        }
        return WarmUpAnalysis.evaluate(s)
    }

    private companion object {
        const val WARM = 50.0
    }
}
