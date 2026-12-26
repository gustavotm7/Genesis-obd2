package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.MonitorTests
import kotlin.math.abs
import kotlin.math.roundToInt

/** What one oxygen sensor did while it was watched: volts, or lambda for a wide-band one, over seconds. */
class O2Trace(points: List<Pair<Double, Double>>) {
    private val values = points.map { it.second }.sorted()

    /** Neighbouring readings. Over a longer break (the engine speed was off) nothing is known. */
    private val steps = points.zipWithNext().filter { (a, b) -> b.first - a.first <= 1.0 }
    private val seconds = steps.sumOf { (a, b) -> b.first - a.first }

    val min: Double get() = values.first()
    val max: Double get() = values.last()
    val mean: Double get() = values.average()

    /** Where it is most of the time, without single outliers. */
    val low: Double get() = values[((values.size - 1) * 0.05).roundToInt()]
    val high: Double get() = values[((values.size - 1) * 0.95).roundToInt()]

    /** Readings per second. */
    val rate: Double get() = if (seconds > 0) steps.size / seconds else 0.0

    /** How far the signal went in all, per second: nothing for a flat line, much for a busy one. */
    val travel: Double get() = if (seconds > 0) steps.sumOf { (a, b) -> abs(b.second - a.second) } / seconds else 0.0

    /** Changes between lean and rich in 10 seconds, for volts. In between it is neither. */
    val changes: Double

    init {
        var rich: Boolean? = null
        var n = 0
        for ((_, v) in points) {
            val now = if (v > RICH_V) true else if (v < LEAN_V) false else continue
            if (rich != null && now != rich) n++
            rich = now
        }
        changes = if (seconds > 0) n * 10 / seconds else 0.0
    }

    private companion object {
        const val RICH_V = 0.55
        const val LEAN_V = 0.35
    }
}

/** One bank: the sensor in front of the catalyst and the one behind it, at steady speed and during the throttle presses. */
class BankO2(
    val bank: Int, val wideFront: Boolean,
    /** Null when the engine does not report that sensor, or when the step was skipped. */
    val front: O2Trace?, val rear: O2Trace?,
    val frontPress: O2Trace?, val rearPress: O2Trace?,
    /** The engine reports the voltage of a sensor behind the catalyst. */
    val hasRear: Boolean = true,
)

/**
 * Judges the catalyst by the sensor behind it. A working catalyst stores oxygen, so the rear sensor
 * stays calm while the mixture in front swings; a worn one lets the swings through. Before that,
 * the sensors themselves have to be in order. The limits:
 * - rear signal against the front one: a typical limit is 0.75, where 0 is good and 1 is bad (Ford,
 *   OBD system operation summary, gasoline 2020–2023);
 * - a front narrow-band sensor changes at least 8 times in 10 seconds at 2,500 rpm (Toyota manuals);
 * - a rear sensor moves by more than 0.2 V when the throttle is pressed quickly three times (GM / Saab).
 */
object CatalystAnalysis {
    private const val WORN = 0.75
    private const val AGEING = 0.5
    private const val FRONT_CHANGES = 8
    private const val REACTS_V = 0.2
    private const val REACTS_LAMBDA = 0.03

    /** Slower than this, changes are missed. */
    private const val MIN_RATE = 3.0

    /** A sensor may change six times a second. Read less often than that, a quick one looks slow. */
    private const val SURE_RATE = 7.0

    private const val BEFORE_REPLACING = " Before replacing it: no misfire codes, no exhaust leak up to the rear sensor, normal fuel trims. They imitate a worn catalyst, or ruin the next one."

    /** [closedLoop]: whether the ECU was controlling the mixture; null if the car does not say. */
    fun evaluate(banks: List<BankO2>, own: List<MonitorTests.Test>, closedLoop: Boolean?): List<Finding> {
        val measured = mutableListOf<Finding>()
        if (closedLoop == false) measured += Finding(
            Severity.WARN, "The engine runs without mixture control (open loop)",
            "Then the front sensor does not swing, and nothing can be said about the catalyst. Warm the engine up, or fix the other codes first.",
        )
        for (b in banks) {
            fun named(f: Finding) = if (banks.size < 2) f else f.copy(title = "Bank ${b.bank}: " + f.title.replaceFirstChar { it.lowercase() })
            val front = front(b, closedLoop)
            val rear = rear(b)
            listOfNotNull(front, rear).mapTo(measured, ::named)
            if (closedLoop != false && front?.severity != Severity.BAD && rear?.severity != Severity.BAD) catalyst(b)?.let { measured += named(it) }
        }
        if (banks.isEmpty()) measured += Finding(Severity.WARN, "This engine does not report its oxygen sensors")
        else if (banks.all { it.front == null && it.rear == null }) measured += Finding(Severity.WARN, "The sensors were not measured")
        val all = measured + own(own)
        val fine = banks.any { it.rear != null } && all.all { it.severity == Severity.OK }
        return ((if (fine) listOf(Finding(Severity.OK, "Catalyst and oxygen sensors work")) else emptyList()) + all).sorted()
    }

    /**
     * How far a sensor moved in all. Null when nothing is proven: the throttle presses were skipped, or it
     * moved less than [enough] but was read so slowly that a short press fits between two readings.
     */
    private fun moved(steady: O2Trace, press: O2Trace?, enough: Double): Double? =
        press?.let { maxOf(it.max, steady.max) - minOf(it.min, steady.min) }?.takeIf { it >= enough || press.rate >= MIN_RATE }

    private fun front(b: BankO2, closedLoop: Boolean?): Finding? {
        val s = b.front ?: return null
        val moved = moved(s, b.frontPress, if (b.wideFront) REACTS_LAMBDA else REACTS_V)
        if (b.wideFront) return when {
            moved != null && moved < REACTS_LAMBDA -> Finding(Severity.BAD, "The front sensor does not react", "Lambda stayed at ${f2(s.mean)} while the throttle was pressed. Check its plug and wiring, then the sensor.")
            closedLoop != false && s.mean !in 0.95..1.05 ->
                Finding(Severity.WARN, "The front sensor reads lambda ${f2(s.mean)} at steady speed", "It should be about 1.00. Compare with the fuel trims: they show whether the mixture or the sensor is off.")
            else -> Finding(Severity.OK, "The front sensor works", "Lambda ${f2(s.mean)} at steady speed" + (b.frontPress?.let { ", ${f2(it.min)} to ${f2(it.max)} during the throttle presses." } ?: "."))
        }
        val often = "It changed ${f0(s.changes)} times between lean and rich in 10 seconds."
        return when {
            moved != null && moved < REACTS_V -> Finding(
                Severity.BAD, "The front sensor does not react",
                "It stays at ${f2(s.mean)} V. " + when {
                    s.mean < 0.2 -> "Always lean: an exhaust leak in front of it, or the sensor."
                    s.mean > 0.6 -> "Always rich: the mixture, or the sensor."
                    else -> "That is what the ECU shows with a broken wire or a cold sensor: check the plug and the heater fuse."
                },
            )
            closedLoop == false -> null
            s.changes >= FRONT_CHANGES -> Finding(Severity.OK, "The front sensor works", often)
            s.rate < SURE_RATE -> Finding(Severity.INFO, "The front sensor was read too slowly to count its changes", "${f1(s.rate)} readings per second.")
            else -> Finding(
                Severity.WARN, "The front sensor changes slowly",
                "$often $FRONT_CHANGES or more is normal at 2,500 rpm. Some cars report a wide-band sensor this way; then it is in order.",
            )
        }
    }

    private fun rear(b: BankO2): Finding? {
        if (!b.hasRear) return Finding(Severity.INFO, "This engine does not report a rear sensor", "The catalyst can only be judged by the ECU's own test.")
        val s = b.rear ?: return null
        if (b.rearPress == null) return null
        val moved = moved(s, b.rearPress, REACTS_V)
            ?: return Finding(Severity.INFO, "The rear sensor was read too slowly to see whether it reacts", "${f1(b.rearPress.rate)} readings per second. Hold each throttle press for two seconds, and test again.")
        val range = "It moved by ${f2(moved)} V during the throttle presses; more than ${f1(REACTS_V)} V is normal."
        return when {
            // A cold or broken sensor makes no voltage: it reads 0 V, or the 0.45 V that the ECU puts on the wire.
            moved < REACTS_V / 2 && s.mean in 0.6..1.0 -> Finding(
                Severity.WARN, "The rear sensor hardly moved",
                "It stayed at ${f2(s.mean)} V. It makes that voltage itself, so it is not dead, but a strong catalyst can hide short presses. " +
                    "To be sure, watch it in Live on the road: with the foot off the pedal it must fall to about 0.1 V.",
            )
            moved < REACTS_V / 2 -> Finding(Severity.BAD, "The rear sensor does not react", "$range Check its plug, wiring and heater first: without it the catalyst cannot be judged.")
            moved < REACTS_V -> Finding(Severity.WARN, "The rear sensor reacts weakly", range)
            else -> Finding(Severity.OK, "The rear sensor works", "${f2(minOf(s.min, b.rearPress.min))} to ${f2(maxOf(s.max, b.rearPress.max))} V during the throttle presses.")
        }
    }

    private fun catalyst(b: BankO2): Finding? {
        val rear = b.rear ?: return null
        val front = b.front?.takeIf { !b.wideFront && it.rate >= MIN_RATE && it.changes >= FRONT_CHANGES / 2 }
        val (level, how) = when {
            // Both are volts, read at the same moments: how much of the front signal is left behind the catalyst?
            front != null -> {
                val share = rear.travel / front.travel
                (if (share >= WORN) Severity.BAD else if (share >= AGEING) Severity.WARN else Severity.OK) to
                    "The rear signal moves ${f0(share * 100)} % as much as the front one. 0 % is ideal, ${f0(WORN * 100)} % a typical limit for the code."
            }
            rear.rate < MIN_RATE -> (if (rear.high - rear.low < 0.25) Severity.OK else Severity.WARN) to
                "The rear sensor was between ${f2(rear.low)} and ${f2(rear.high)} V, but it was read too slowly to count its changes."
            // Lambda and volts cannot be compared. A rear sensor as busy as a front one has no catalyst in front of it.
            else -> (if (rear.changes >= FRONT_CHANGES) Severity.BAD else if (rear.changes >= FRONT_CHANGES / 2) Severity.WARN else Severity.OK) to
                "The rear sensor changed ${f0(rear.changes)} times in 10 seconds, between ${f2(rear.low)} and ${f2(rear.high)} V. In front of a catalyst $FRONT_CHANGES times is normal, behind it hardly any."
        }
        val unproven = when {
            b.rearPress == null -> " Whether the rear sensor itself works was not checked."
            (moved(rear, b.rearPress, REACTS_V) ?: 0.0) < REACTS_V / 2 -> " That holds only if the rear sensor itself works."
            else -> ""
        }
        return when (level) {
            Severity.BAD -> Finding(level, "The catalyst is worn: the rear sensor follows the mixture", how + BEFORE_REPLACING)
            Severity.WARN -> Finding(level, "The catalyst is ageing: the rear sensor is not calm", how + BEFORE_REPLACING)
            else -> Finding(level, "The catalyst works: the rear sensor stays calm", how + unproven)
        }
    }

    /** The ECU's own results: made while driving, with limits that belong to this very car. */
    private fun own(tests: List<MonitorTests.Test>): List<Finding> {
        val out = mutableListOf<Finding>()
        val (catalyst, sensors) = tests.partition { it.mid in 0x21..0x24 }
        fun add(level: Severity, title: String, list: List<MonitorTests.Test>) {
            for ((mid, t) in list.groupBy { it.mid }) out += Finding(level, title.replace("#", MonitorTests.midName(mid)), t.joinToString("; ") { it.limits() } + ".")
        }
        val failed = catalyst.filter { it.failed }
        val close = catalyst.filter { it.close }
        add(Severity.BAD, "The ECU's own test failed: #", failed)
        add(Severity.WARN, "The ECU's own test is close to its limit: #", close)
        if (failed.isEmpty() && close.isEmpty() && catalyst.isNotEmpty()) out +=
            if (catalyst.any { it.ran }) Finding(Severity.OK, "The catalyst passed the ECU's own test", catalyst.filter { it.ran }.joinToString("; ") { it.limits() } + ".")
            else Finding(Severity.INFO, "The ECU has not tested the catalyst since the last code clear")
        for ((mid, t) in sensors.filter { it.failed }.groupBy { it.mid }) {
            val heater = if (mid in 0x41..0x50) " Check the heater's fuse, and its resistance at the plug: a few ohms." else ""
            out += Finding(Severity.BAD, "The ECU's own test failed: ${MonitorTests.midName(mid)}", t.joinToString("; ") { it.limits() } + "." + heater)
        }
        if (sensors.none { it.failed } && sensors.any { it.ran }) out += Finding(Severity.OK, "Sensors and heaters passed the ECU's own tests")
        return out
    }
}
