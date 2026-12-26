package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** One fault onset as it appears in the report. */
data class FaultSummary(val wheel: Int, val wallMs: Long, val speedKmh: Double?, val ratioBefore: Double?, val latchedS: Double?, val afterClear: Boolean?)

/** Summary of one wheel-monitor run. Ratios are null when there was not enough data. */
data class DriveReport(
    val startWallMs: Long,
    val durationS: Double,
    val frames: Long,
    val framesPerS: Double,
    val windows: Int,
    val gaps: Int,
    val longestGapMs: Long,
    val resets: Int,
    val faults: List<FaultSummary>,
    val latchedS: DoubleArray,
    val stalls: IntArray,
    val deviations: Int,
    val straightS: Double,
    val rlRrStraight: Double?,
    val flFrStraight: Double?,
    val rlRrLeft: Double?,
    val rlRrRight: Double?,
    val lowSpeedSegments: Int,
    val lowSpeedS: Double,
    val distanceKm: Double,
    val maxKmh: Double,
    val circumferenceM: Double,
) {
    val onsets: IntArray get() = IntArray(4) { w -> faults.count { it.wheel == w } }

    /** A real drive, or one with a fault: opening the page again must not start over and lose it. */
    val worthKeeping: Boolean get() = distanceKm >= 0.5 || faults.isNotEmpty()

    fun lines(): List<Pair<String, String>> {
        fun r(v: Double?) = v?.let { "%.4f".format(Locale.US, it) } ?: "—"
        fun perWheel(a: IntArray) = WHEELS.indices.joinToString("  ") { "${WHEELS[it]} ${a[it]}" }
        val time = SimpleDateFormat("HH:mm:ss", Locale.US)
        val out = mutableListOf(
            "Start" to SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(startWallMs)),
            "Duration" to "%d min %02d s".format(Locale.US, durationS.toLong() / 60, durationS.toLong() % 60),
            "Distance" to "${shown(distanceKm, "km", 2)} (max ${shown(maxKmh, "km/h")})",
            "Frames" to "$frames (%.1f /s)".format(Locale.US, framesPerS),
            "Monitor windows" to windows.toString(),
            "Gaps > 100 ms" to "$gaps (longest $longestGapMs ms, $resets counter resets)",
            "Fault onsets" to perWheel(onsets),
        )
        faults.forEachIndexed { n, f ->
            out += "  Fault ${n + 1}" to "${WHEELS[f.wheel]} at ${time.format(Date(f.wallMs))}, " +
                (f.speedKmh?.let { shown(it, "km/h") } ?: "speed unknown") +
                (f.ratioBefore?.let { ", ratio before %.3f".format(Locale.US, it) } ?: "") +
                (f.latchedS?.let { ", latched %.0f s".format(Locale.US, it) + if (f.afterClear == true) " until code clear" else " (resumed by itself)" } ?: ", still latched")
        }
        out += listOf(
            "Latched by ABS module" to WHEELS.indices.joinToString("  ") { "${WHEELS[it]} %.0f s".format(Locale.US, latchedS[it]) },
            "Stalls (< 0.5 s)" to perWheel(stalls),
            "Deviation alarms" to deviations.toString(),
            "Time on straights" to "%.0f s".format(Locale.US, straightS),
            "RL/RR on straights" to r(rlRrStraight),
            "FL/FR on straights" to r(flFrStraight),
            "RL/RR in left turns" to r(rlRrLeft),
            "RL/RR in right turns" to r(rlRrRight),
            "Low-speed segments" to "$lowSpeedSegments (%.0f s below ${shown(10.0, "km/h")} while moving)".format(Locale.US, lowSpeedS),
            "Circumference" to "%.3f m".format(Locale.US, circumferenceM),
        )
        return out
    }

    fun toText(): String = "Wheel speed report\n" + lines().joinToString("\n") { "${it.first}: ${it.second}" }

    /** One-line verdict for the top of the report. */
    fun verdict(): String {
        val problems = mutableListOf<String>()
        WHEELS.indices.forEach { i ->
            val f = faults.filter { it.wheel == i }
            if (f.isNotEmpty()) {
                problems += "${WHEELS[i]} ${f.size} fault(s) at " +
                    f.joinToString(", ") { x -> x.speedKmh?.let { numberShown(it, "km/h") } ?: "?" } + " " + unitShown("km/h")
            }
            if (stalls[i] > 0) problems += "${WHEELS[i]} ${stalls[i]} stall(s)"
        }
        if (deviations > 0) problems += "$deviations deviation alarm(s)"
        val ratio = rlRrStraight
        if (ratio != null && (ratio < 0.98 || ratio > 1.02)) problems += "RL/RR %.3f on straights".format(Locale.US, ratio)
        val ratioText = ratio?.let { ". RL/RR on straights %.3f".format(Locale.US, it) } ?: ""
        return if (problems.isEmpty()) {
            if (ratio == null) "No faults seen (not enough straight driving for the RL/RR ratio)" else "No faults seen$ratioText"
        } else {
            problems.joinToString(" · ") + if (faults.isNotEmpty()) ratioText else ""
        }
    }

    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
}

/**
 * Builds a [DriveReport] frame by frame.
 *
 * Straight / left / right is decided per frame from the 2 s speeds, at ≥ [minClassifyKmh]:
 * FL/FR within 1 % is straight; FL slower than FR (inner wheel) is a left turn. The pulse ratios
 * are sums of pulses over those frames, like the offline analysis. Frames during a freeze
 * episode are left out of the ratios: a pending episode's frames are held back and kept only if
 * it turns out to be a short stall; a latched wheel's frames are dropped.
 * A low-speed segment is ≥ 1 s with the average wheel speed between 0.5 and 10 km/h.
 */
class DriveReportBuilder(
    private val startWallMs: Long,
    private val calc: PulseSpeedCalculator,
    private val minClassifyKmh: Double = 20.0,
    private val straightTolerance: Double = 0.01,
    private val lowSpeedKmh: Double = 10.0,
) {
    private var frames = 0L
    private var firstT = -1L
    private var lastT = -1L
    private var gaps = 0
    private var longestGap = 0L
    private var resets = 0
    var windows = 0
    private val faults = mutableListOf<FaultSummary>()
    private val latchedMs = LongArray(4)
    private val episodeLatchedMs = LongArray(4) // latched time of each wheel's current fault
    private val stalls = IntArray(4)
    private var deviations = 0

    private class Bins {
        val straight = LongArray(4)
        var straightMs = 0L
        val left = LongArray(4)
        val right = LongArray(4)
        fun addTo(o: Bins) {
            for (i in 0 until 4) { o.straight[i] += straight[i]; o.left[i] += left[i]; o.right[i] += right[i] }
            o.straightMs += straightMs
        }
    }

    private val bins = Bins()
    private var pending: Bins? = null

    private var lowStart = -1L
    private var lowCounted = false
    private var lowSegments = 0
    private var lowMs = 0L
    private var distanceM = 0.0
    private var maxKmh = 0.0

    fun onStep(s: SpeedStep, events: List<WheelEvent>, det: FaultDetector) {
        frames++
        if (firstT < 0) firstT = s.tMs
        if (lastT >= 0) {
            val gap = s.tMs - lastT
            if (gap > 100) gaps++
            longestGap = max(longestGap, gap)
        }
        if (s.reset && frames > 1) resets++
        lastT = s.tMs

        for (e in events) when (e.type) {
            EventType.FAULT_ONSET -> {
                faults += FaultSummary(e.wheel, e.wallMs, e.speedKmh, e.ratioBefore, null, null)
                latchedMs[e.wheel] += s.tMs - e.tMs // the confirmation time, from the first frozen frame
                episodeLatchedMs[e.wheel] = s.tMs - e.tMs
                pending = null // the held-back frames were the start of the fault
            }
            EventType.STALL -> stalls[e.wheel]++
            EventType.DEVIATION -> deviations++
            EventType.RESUMED -> {
                val i = faults.indexOfLast { it.wheel == e.wheel && it.latchedS == null }
                if (i >= 0) faults[i] = faults[i].copy(latchedS = episodeLatchedMs[e.wheel] / 1000.0, afterClear = e.afterClear)
            }
        }
        if (pending != null && !det.anyPending()) {
            pending!!.addTo(bins) // the episode was a stall: keep its frames
            pending = null
        }
        // Latched time counts only while frames come in: a long gap (joined log segments, an
        // ignition cycle, a lost link) is not time we saw the counter frozen.
        if (!s.reset) for (i in 0 until 4) if (det.latched(i)) { latchedMs[i] += s.gapMs; episodeLatchedMs[i] += s.gapMs }

        val d = s.deltas
        if (d != null) {
            distanceM += (calc.metres(d[FL].toLong(), FL) + calc.metres(d[FR].toLong(), FR)) / 2
            val target = when {
                det.anyLatched() -> null
                det.anyPending() -> pending ?: Bins().also { pending = it }
                else -> bins
            }
            val ls = s.longSpeeds
            if (target != null && ls != null && (ls[FL] + ls[FR]) / 2 >= minClassifyKmh && ls[FR] > 0) {
                val r = ls[FL] / ls[FR]
                val bin = when {
                    r < 1 - straightTolerance -> target.left
                    r > 1 + straightTolerance -> target.right
                    else -> { target.straightMs += s.gapMs; target.straight }
                }
                for (i in 0 until 4) bin[i] += d[i].toLong()
            }
        }

        s.speeds?.let { sp ->
            val healthy = (0 until 4).filter { !det.latched(it) }
            val avg = if (healthy.isEmpty()) 0.0 else healthy.map { sp[it] }.average()
            // The car's speed, not one wheel's, and over 2 s: frames arrive unevenly, which exaggerates a short window.
            s.longSpeeds?.let { l -> if (healthy.isNotEmpty()) maxKmh = max(maxKmh, healthy.map { l[it] }.average()) }
            if (avg > 0.5 && avg < lowSpeedKmh) {
                if (lowStart < 0) { lowStart = s.tMs; lowCounted = false }
                if (!lowCounted && s.tMs - lowStart >= 1000) { lowSegments++; lowCounted = true }
                lowMs += s.gapMs
            } else {
                lowStart = -1
            }
        }
    }

    fun build(): DriveReport {
        val dur = if (firstT >= 0) (lastT - firstT) / 1000.0 else 0.0
        fun ratio(a: Long, b: Long) = if (a + b >= 200 && b > 0) a.toDouble() / b else null
        return DriveReport(
            startWallMs = startWallMs,
            durationS = dur,
            frames = frames,
            framesPerS = if (dur > 0) frames / dur else 0.0,
            windows = windows,
            gaps = gaps,
            longestGapMs = longestGap,
            resets = resets,
            faults = faults.toList(),
            latchedS = DoubleArray(4) { latchedMs[it] / 1000.0 },
            stalls = stalls.copyOf(),
            deviations = deviations,
            straightS = bins.straightMs / 1000.0,
            rlRrStraight = ratio(bins.straight[RL], bins.straight[RR]),
            flFrStraight = ratio(bins.straight[FL], bins.straight[FR]),
            rlRrLeft = ratio(bins.left[RL], bins.left[RR]),
            rlRrRight = ratio(bins.right[RL], bins.right[RR]),
            lowSpeedSegments = lowSegments,
            lowSpeedS = lowMs / 1000.0,
            distanceKm = distanceM / 1000,
            maxKmh = maxKmh,
            circumferenceM = calc.circumferenceM,
        )
    }
}

/**
 * Circumference calibration: the new value scales the old one by reference ÷ measured speed.
 * The front wheels are used because on this rear-wheel-drive car they do not slip under power.
 */
object Calibration {
    fun newCircumference(currentM: Double, measuredFrontKmh: Double, referenceKmh: Double): Double? {
        if (measuredFrontKmh < 15 || referenceKmh < 15) return null
        val c = currentM * referenceKmh / measuredFrontKmh
        return c.takeIf { it in 1.5..2.6 } // plausible for car tyres
    }
}
