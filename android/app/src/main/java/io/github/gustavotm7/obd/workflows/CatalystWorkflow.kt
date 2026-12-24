package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.util.shown

/**
 * Catalyst (P0420) and oxygen sensors: the ECU's own results, then the sensors at steady speed, then
 * their reaction to three quick throttle presses, which tells a dead sensor from a worn catalyst.
 */
class CatalystWorkflow(private val obd: ObdService) :
    Workflow("Catalyst and oxygen sensors", listOf("The ECU's own results", "At 2,500 rpm", "Three throttle presses")) {
    private class S(val t: Double, val v: Map<Int, Double>) {
        val rpm: Double get() = v[0x0C] ?: 0.0
    }

    override suspend fun run(): List<Finding> {
        show(StepView(0, "Reading the ECU's own results"))
        val sensors = obd.o2Sensors().filter { it.place <= 2 && it.bank <= 2 }
        val own = obd.monitorTests { it in 0x01..0x10 || it in 0x21..0x24 || it in 0x41..0x50 }
        result(0, when { own.any { it.failed } -> "failed"; own.any { it.ran } -> "passed"; own.isEmpty() -> "none"; else -> "not run" })
        if (sensors.isEmpty()) return CatalystAnalysis.evaluate(emptyList(), own, null)

        val supported = obd.supportedPids()
        val pids = listOf(0x0C) + sensors.map { it.pid }
        val t0 = System.nanoTime()
        // Nothing but what is needed: on an old car every value more makes the sensors' curves coarser.
        suspend fun sample(more: List<Int> = emptyList()) = S((System.nanoTime() - t0) / 1e9 / timeScale, obd.readLive(pids + more).mapValues { it.value.value })
        val twoBanks = sensors.map { it.bank }.distinct().size > 1
        fun values(s: S?) = sensors.map { o ->
            val v = s?.v?.get(o.pid)
            Readout((if (o.place == 1) "Front sensor" else "Rear sensor") + if (twoBanks) ", bank ${o.bank}" else "", if (o.wide) "λ ${f2(v)}" else "${f2(v)} V")
        }
        fun hold(s: S?, text: String, p: Float?, skip: String) =
            StepView(1, "Hold 2,500 rpm in neutral", text, big = "${f0(s?.rpm)} rpm", readouts = values(s), progress = p, secondary = skip, ask = Ask.HOLD_2500)

        awaitWarm(obd, 1)
        // A catalyst works only when it is hot: by its own temperature if the car reports it, else after a minute.
        if (CAT_TEMP in supported) await({ sample(listOf(CAT_TEMP)) }, holdS = 1.0, seen = { it.rpm in BAND && (it.v[CAT_TEMP] ?: 0.0) >= 400 }) { s ->
            hold(s, "Heating the catalyst to ${shown(400.0, "°C")}: ${shown(s?.v?.get(CAT_TEMP), "°C")}.", null, "Measure now")
        } else collect(60.0, { sample() }, { it.rpm in BAND }) { s, p -> hold(s, "First a minute, to heat the catalyst.", p, "Measure now") }
        val loop = if (FUEL_SYSTEM in supported) obd.readLive(listOf(FUEL_SYSTEM))[FUEL_SYSTEM]?.value?.toInt() else null
        val steady = collect(30.0, { sample() }, { it.rpm in BAND }) { s, p -> hold(s, "Measuring. Counts between 2,200 and 2,800.", p, "Skip") }
        fun trace(list: List<S>, pid: Int?) = pid?.let { p -> list.mapNotNull { s -> s.v[p]?.let { s.t to it } } }?.takeIf { it.size >= 10 }?.let(::O2Trace)
        sensors.firstOrNull { it.place == 2 }?.let { rear -> trace(steady, rear.pid) }?.let { result(1, "rear ${f2(it.low)}–${f2(it.high)} V") } ?: result(1, "${steady.size} readings")

        var presses = 0
        var high = false
        val pressing = mutableListOf<S>()
        await(
            sample = {
                sample().also { s ->
                    pressing += s
                    if (s.rpm > 3000) high = true else if (high && s.rpm < 2000) { high = false; presses++ }
                }
            },
            holdS = 3.0, maxS = 120.0, seen = { presses >= 3 && !high },
        ) { s ->
            StepView(
                2, "Press the throttle quickly three times", "In neutral, up to about 4,000 rpm. Let go each time, and let it idle in between.",
                big = "$presses of 3", readouts = values(s), secondary = "Skip", ask = Ask.REV,
            )
        }
        result(2, if (presses > 0) "$presses of 3" else "skipped")

        val banks = sensors.groupBy { it.bank }.toSortedMap().map { (bank, list) ->
            val front = list.firstOrNull { it.place == 1 }
            val rear = list.firstOrNull { it.place == 2 && !it.wide }
            val pressed = if (presses > 0) pressing else emptyList()
            BankO2(bank, front?.wide == true, trace(steady, front?.pid), trace(steady, rear?.pid), trace(pressed, front?.pid), trace(pressed, rear?.pid), hasRear = rear != null)
        }
        return CatalystAnalysis.evaluate(banks, own, when (loop) { null, 0 -> null; 2, 16 -> true; else -> false })
    }

    private companion object {
        const val CAT_TEMP = 0x3C
        const val FUEL_SYSTEM = 0x03
        val BAND = 2200.0..2800.0
    }
}
