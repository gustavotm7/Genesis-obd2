package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.util.shown
import java.util.Locale
import kotlin.math.abs

/** A raw wheel frame kept for fault snapshots. */
class RawFrame(val tMs: Long, val wallMs: Long, val counts: IntArray, val raw: String)

enum class EventType {
    /** Counter frozen ≥ 0.5 s while the others moved: one event per fault. */
    FAULT_ONSET,
    /** Counter frozen for less than 0.5 s while the others advanced ≥ 3 in a frame. */
    STALL,
    /** A latched counter moved again. */
    RESUMED,
    /** RL vs RR more than 2 % on a straight. */
    DEVIATION,
}

class WheelEvent(
    val type: EventType,
    val wheel: Int,
    /** Monotonic time of the event; for an onset, of the first frozen frame. */
    val tMs: Long,
    val wallMs: Long,
    val message: String,
    /** Onset: average speed of the other three wheels just before the freeze. */
    val speedKmh: Double? = null,
    /** Onset: this wheel's ratio to its axle partner in the 0.5 s before the freeze. */
    val ratioBefore: Double? = null,
    /** Onset: frames from 2 s before the freeze up to its confirmation. */
    val snapshot: List<RawFrame> = emptyList(),
    /** Resumed: how long the counter was frozen. */
    val latchedMs: Long? = null,
    /** Resumed: whether the app cleared the ABS codes shortly before. */
    val afterClear: Boolean? = null,
)

/**
 * Wheel fault detection built around how this car's ESC module behaves (seen on the car):
 * when it flags a wheel sensor fault it FREEZES that wheel's counter in 4B1 until the DTC is
 * cleared or the ignition is cycled. So a fault is a *freeze episode*:
 *
 * - it opens on a frame where the wheel's counter does not move while the other three do
 *   (each ≥ 1 pulse, average speed > 5 km/h);
 * - frozen for less than [onsetMs] (0.5 s, the dropout window) and then moving again: a STALL,
 *   if in some frame of it the others advanced by ≥ 3;
 * - still frozen at [onsetMs] with the others above 5 km/h: one FAULT_ONSET, with a snapshot of
 *   the last 2 s of frames; from then the wheel is LATCHED, which is not counted as more
 *   dropouts however long it lasts;
 * - a latched counter that moves again: RESUMED, noting whether codes were just cleared.
 *
 * Deviation (RL vs RR > 2 % on a straight, FL/FR within 1 %, over 2 s, ≥ 20 km/h, for half a second) is paused while
 * any episode is open and for 2.5 s after, because the 2 s window still holds the freeze.
 */
class FaultDetector(
    private val onsetMs: Long = 500,
    private val movingKmh: Double = 5.0,
    private val stallOthersPulses: Int = 3,
    private val straightTolerance: Double = 0.01,
    private val deviationLimit: Double = 0.02,
    private val minDeviationKmh: Double = 20.0,
    private val snapshotMs: Long = 2000,
    /** A deviation must last: one jump, as at the start of a fault, is none. */
    private val deviationMs: Long = 500,
) {
    private class Episode(val startT: Long, val startWall: Long) {
        var bigStep = false // others advanced ≥ 3 in some frame
        var latched = false
        /** Frozen time actually observed: long gaps without frames are not counted. */
        var frozenMs = 0L
    }

    private val episodes = arrayOfNulls<Episode>(4)
    private val recent = ArrayDeque<RawFrame>()
    private var lastSpeeds: DoubleArray? = null
    private var lastPulses: LongArray? = null
    private var quietUntil = 0L
    private var deviationActive = false
    private var deviationSince: Long? = null

    /** Monotonic time of the last ABS code clear, set by the monitor. */
    @Volatile var lastClearMs: Long = Long.MIN_VALUE

    fun latched(wheel: Int) = episodes[wheel]?.latched == true
    fun anyLatched() = episodes.any { it?.latched == true }

    /** True while any freeze episode is open (pending or latched): frames are left out of ratios. */
    fun anyOpen() = episodes.any { it != null }

    /** True while a pending episode (not yet stall or onset) is open. */
    fun anyPending() = episodes.any { it != null && !it.latched }

    val deviating get() = deviationActive

    fun onStep(s: SpeedStep, wallMs: Long, raw: String): List<WheelEvent> {
        val out = mutableListOf<WheelEvent>()
        recent.addLast(RawFrame(s.tMs, wallMs, s.counts, raw))
        while (recent.isNotEmpty() && s.tMs - recent.first().tMs > snapshotMs + onsetMs + 500) recent.removeFirst()

        val d = s.deltas
        val sp = s.speeds
        if (!s.reset) for (ep in episodes) if (ep != null) ep.frozenMs += s.gapMs
        if (d != null) {
            for (i in 0 until 4) {
                val others = (0 until 4).filter { it != i }
                val ep = episodes[i]
                if (d[i] > 0) {
                    if (ep != null) {
                        if (ep.latched) {
                            val afterClear = s.tMs - lastClearMs in 0..60_000
                            out += WheelEvent(
                                EventType.RESUMED, i, s.tMs, wallMs,
                                "${WHEELS[i]} counter moving again after %.1f s frozen".format(Locale.US, ep.frozenMs / 1000.0) +
                                    if (afterClear) " (after code clear)" else " (no code clear seen)",
                                latchedMs = ep.frozenMs, afterClear = afterClear,
                            )
                        } else if (ep.bigStep) {
                            out += WheelEvent(EventType.STALL, i, ep.startT, ep.startWall, "${WHEELS[i]} stall (${ep.frozenMs} ms)")
                        }
                        episodes[i] = null
                        quietUntil = s.tMs + 2500
                    }
                    continue
                }
                // d[i] == 0
                val othersMoving = others.all { d[it] >= 1 } &&
                    (lastSpeeds?.let { ls -> others.map { ls[it] }.average() > movingKmh } ?: false)
                if (ep == null) {
                    if (othersMoving) {
                        episodes[i] = Episode(s.tMs, wallMs).also {
                            if (others.all { o -> d[o] >= stallOthersPulses }) it.bigStep = true
                            onOpen(i, it)
                        }
                    }
                } else if (!ep.latched) {
                    if (others.all { d[it] >= stallOthersPulses }) ep.bigStep = true
                    if (ep.frozenMs >= onsetMs && othersFast(sp, others)) {
                        ep.latched = true
                        out += onset(i, ep, s.tMs)
                    }
                }
            }
        }

        // Deviation
        val ls = s.longSpeeds
        if (ls != null && !anyOpen() && s.tMs >= quietUntil) {
            val front = (ls[FL] + ls[FR]) / 2
            val straight = front >= minDeviationKmh && ls[FR] > 0 && abs(ls[FL] / ls[FR] - 1) <= straightTolerance
            if (straight && ls[RR] > 0) {
                val dev = ls[RL] / ls[RR] - 1
                if (abs(dev) <= deviationLimit) deviationSince = null else if (deviationSince == null) deviationSince = s.tMs
                if (!deviationActive && deviationSince.let { it != null && s.tMs - it >= deviationMs }) {
                    out += WheelEvent(
                        EventType.DEVIATION, RL, s.tMs, wallMs,
                        "RL vs RR %+.1f %% on a straight at %s".format(Locale.US, dev * 100, shown(front, "km/h")),
                    )
                    deviationActive = true
                } else if (abs(dev) < deviationLimit * 0.75) {
                    deviationActive = false
                }
            } else {
                deviationSince = null
            }
        } else {
            deviationSince = null
        }

        // Remember the speeds from before a freeze opened, for the onset report. A wheel that
        // stays latched does not block this for the others.
        if (sp != null && !anyPending()) {
            lastSpeeds = sp.copyOf()
            lastPulses = s.windowPulses?.copyOf()
        }
        return out
    }

    private val beforeSpeeds = arrayOfNulls<DoubleArray>(4)
    private val beforePulses = arrayOfNulls<LongArray>(4)

    private fun onOpen(i: Int, @Suppress("UNUSED_PARAMETER") ep: Episode) {
        beforeSpeeds[i] = lastSpeeds?.copyOf()
        beforePulses[i] = lastPulses?.copyOf()
    }

    private fun othersFast(sp: DoubleArray?, others: List<Int>): Boolean {
        val ref = sp ?: lastSpeeds ?: return false
        return others.all { ref[it] > movingKmh }
    }

    private fun onset(i: Int, ep: Episode, now: Long): WheelEvent {
        val others = (0 until 4).filter { it != i }
        val before = beforeSpeeds[i]
        val speed = before?.let { b -> others.map { b[it] }.average() }
        val partner = when (i) { FL -> FR; FR -> FL; RL -> RR; else -> RL }
        val ratio = beforePulses[i]?.let { p -> if (p[partner] > 0) p[i].toDouble() / p[partner] else null }
        val snap = recent.filter { it.tMs >= ep.startT - snapshotMs && it.tMs <= now }
        val msg = "${WHEELS[i]} fault at " + (speed?.let { shown(it, "km/h") } ?: "unknown speed") +
            (ratio?.let { " (${WHEELS[i]}/${WHEELS[partner]} %.3f just before)".format(Locale.US, it) } ?: "") +
            ": counter latched by ABS module"
        return WheelEvent(EventType.FAULT_ONSET, i, ep.startT, ep.startWall, msg, speed, ratio, snap)
    }
}
