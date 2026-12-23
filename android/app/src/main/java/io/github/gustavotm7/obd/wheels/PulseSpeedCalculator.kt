package io.github.gustavotm7.obd.wheels

/** Wheel order used everywhere: FL, FR, RL, RR. */

val WHEELS = listOf("FL", "FR", "RL", "RR")
const val FL = 0
const val FR = 1
const val RL = 2
const val RR = 3

/** Result of feeding one wheel-counter frame into [PulseSpeedCalculator]. */
class SpeedStep(
    val tMs: Long,
    /** Raw 8-bit counters from the frame. */
    val counts: IntArray,
    /** Pulses since the previous frame, or null right after a reset (first frame or a long gap). */
    val deltas: IntArray?,
    /** km/h over the last ~0.5 s, or null until enough data. */
    val speeds: DoubleArray?,
    /** Pulses per wheel inside that 0.5 s window. */
    val windowPulses: LongArray?,
    val windowMs: Long,
    /** km/h over the last ~2 s; steadier, used for straight/turn detection and deviation. */
    val longSpeeds: DoubleArray?,
    /** Time since the previous frame (0 for the first). */
    val gapMs: Long,
    val reset: Boolean,
    /** Wheels whose counter jumped impossibly in this frame (counted as 0 pulses), or null. */
    val glitches: BooleanArray? = null,
)

/**
 * Turns 8-bit wheel pulse counters into speeds.
 *
 * Speed = pulses in the window ÷ window time ÷ pulses per revolution × circumference. On the
 * Genesis the counters count both edges of each tooth: 46 teeth → 92 pulses/rev front, 47 → 94
 * rear. Counters wrap at 255, so
 * each frame adds (new − old) mod 256. After a long gap the wrap count is unknowable, so the
 * history is reset: after more than [maxGapMs], or when the wheels at their last speed could have
 * turned more than 192 pulses (three quarters of a wrap) during the gap.
 *
 * A counter that jumps impossibly compared with the other three wheels in the same frame is a
 * glitch, not pulses, and counts as 0: more than twice the others' median and more than 16 above
 * it. This is what the ESC module does when it latches a wheel fault on this car: the counter is
 * set to FF (e.g. 3B → FF, a fake +196) and then held. The same rule catches the jump when a
 * latched counter starts again after the code is cleared.
 */
class PulseSpeedCalculator(
    /** Pulses per wheel revolution, FL FR RL RR (2 × teeth on the Genesis). */
    private val pulsesPerRev: IntArray,
    circumferenceM: Double,
    private val windowMs: Long = 500,
    private val longWindowMs: Long = 2000,
    private val maxGapMs: Long = 600,
) {
    @Volatile var circumferenceM: Double = circumferenceM

    private class Snap(val t: Long, val totals: LongArray)

    private val totals = LongArray(4)
    private var prevT = 0L
    private var prevCounts: IntArray? = null
    private val ring = ArrayDeque<Snap>()
    private var ratePerMs = 0.0 // highest wheel pulse rate seen in the last window

    fun reset() {
        prevCounts = null
        ring.clear()
        ratePerMs = 0.0
    }

    fun onFrame(tMs: Long, counts: IntArray): SpeedStep {
        val prev = prevCounts
        val gap = if (prev == null) 0L else tMs - prevT
        val reset = prev == null || gap < 0 || gap > maxGapMs || ratePerMs * gap > 192
        val deltas = if (reset) null else IntArray(4) { (counts[it] - prev[it] + 256) % 256 }
        var glitches: BooleanArray? = null
        if (deltas != null) {
            for (i in 0 until 4) {
                val others = (0 until 4).filter { it != i }.map { deltas[it] }.sorted()
                val median = others[1]
                if (deltas[i] > 2 * median && deltas[i] > median + 16) {
                    if (glitches == null) glitches = BooleanArray(4)
                    glitches[i] = true
                }
            }
            glitches?.let { g -> for (i in 0 until 4) if (g[i]) deltas[i] = 0 }
        }
        if (reset) {
            ring.clear()
        } else {
            for (i in 0 until 4) totals[i] += deltas!![i].toLong()
        }
        prevCounts = counts.copyOf()
        prevT = tMs
        ring.addLast(Snap(tMs, totals.copyOf()))
        // Keep just enough history for the long window.
        while (ring.size > 2 && tMs - ring[1].t >= longWindowMs) ring.removeFirst()

        val (speeds, pulses, wMs) = window(tMs, windowMs)
        val (longSpeeds, _, _) = window(tMs, longWindowMs)
        ratePerMs = if (pulses != null && wMs > 0) pulses.max().toDouble() / wMs else ratePerMs
        return SpeedStep(tMs, counts.copyOf(), deltas, speeds, pulses, wMs, longSpeeds, gap, reset, glitches)
    }

    /** Speeds over the oldest snapshot no more than [w] ms old; null until the span is ≥ 40 % of [w]. */
    private fun window(t: Long, w: Long): Triple<DoubleArray?, LongArray?, Long> {
        val start = ring.firstOrNull { t - it.t <= w } ?: return Triple(null, null, 0)
        val dt = t - start.t
        if (dt < w * 4 / 10) return Triple(null, null, dt)
        val pulses = LongArray(4) { totals[it] - start.totals[it] }
        val speeds = DoubleArray(4) { kmh(pulses[it], dt, it) }
        return Triple(speeds, pulses, dt)
    }

    fun kmh(pulses: Long, dtMs: Long, wheel: Int): Double =
        if (dtMs <= 0) 0.0 else pulses * 1000.0 / dtMs / pulsesPerRev[wheel] * circumferenceM * 3.6

    /** Metres travelled for [pulses] on [wheel]. */
    fun metres(pulses: Long, wheel: Int): Double = pulses.toDouble() / pulsesPerRev[wheel] * circumferenceM
}
