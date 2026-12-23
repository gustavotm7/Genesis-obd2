package io.github.gustavotm7.obd.track

import java.util.Locale
import kotlin.math.sqrt

/** One timed lap. Times in seconds; [sectorS] has one entry per sector (null if a line was missed). */
data class Lap(
    val number: Int,
    val startMs: Double,
    val endMs: Double,
    val sectorS: List<Double?>,
    val maxKmh: Double?,
    val minKmh: Double?,
) {
    val timeS: Double get() = (endMs - startMs) / 1000.0
}

/** What a fix caused, for a live display. */
sealed interface LapEvent {
    /** The first start/finish crossing: timing begins (the out lap before it is not timed). */
    data class Started(val tMs: Double) : LapEvent
    data class Sector(val lapNumber: Int, val index: Int, val splitS: Double) : LapEvent
    data class Completed(val lap: Lap) : LapEvent
}

/**
 * Times laps from GPS fixes. Between two fixes the car is assumed to move in a straight line at a
 * steady speed, so a line crossing is timed at the point where the path meets the line, not at the
 * next fix: at 1 Hz and 150 km/h the fix-to-fix step is 42 m, and this keeps the timing error to
 * the GPS position error instead.
 *
 * Crossings count only in the driving direction of the line. A start/finish crossing ends a lap
 * only after [Track.minLapS] seconds and [minLapM] metres of driving, so shuffling back and forth
 * over the line in a car park never makes a lap. Fixes with an accuracy worse than
 * [maxAccuracyM] are skipped.
 */
class LapTimer(val track: Track, private val maxAccuracyM: Double = 30.0, private val minLapM: Double = 200.0) {
    private val proj = Projection(track.startFinish.lat, track.startFinish.lon)
    private val sf = track.startFinish.ends(proj)
    private val sfDir = track.startFinish.direction()
    private val sectors = track.sectors.map { it.ends(proj) to it.direction() }

    private var last: Fix? = null
    private var lastP: P? = null
    private var lapStart: Double? = null
    private var nextSector = 0
    private var sectorTimes = mutableListOf<Double?>()
    private var lastSplitMs = 0.0
    private var maxKmh: Double? = null
    private var minKmh: Double? = null
    /** Metres driven since the lap started. */
    private var distanceM = 0.0

    val laps = mutableListOf<Lap>()

    /** The running lap's start, for a live clock. */
    val currentLapStartMs: Double? get() = lapStart

    fun feed(f: Fix): List<LapEvent> {
        if (f.accuracyM != null && f.accuracyM > maxAccuracyM) return emptyList()
        val p = proj.toP(f)
        val prev = last
        val prevP = lastP
        last = f
        lastP = p
        if (lapStart != null) f.speedKmh?.let { v ->
            maxKmh = maxOf(maxKmh ?: v, v)
            minKmh = minOf(minKmh ?: v, v)
        }
        if (prev == null || prevP == null || f.tMs <= prev.tMs) return emptyList()
        val move = p - prevP
        if (lapStart != null) distanceM += move.length
        val out = mutableListOf<LapEvent>()
        fun at(frac: Double) = prev.tMs + frac * (f.tMs - prev.tMs)

        // Sector lines (only the next expected one, so lines that cross the path twice are fine).
        if (lapStart != null && nextSector < sectors.size) {
            val (ends, dir) = sectors[nextSector]
            crossing(prevP, p, ends.first, ends.second)?.takeIf { move dot dir > 0 }?.let { frac ->
                val t = at(frac)
                val split = (t - lastSplitMs) / 1000.0
                sectorTimes.add(split)
                lastSplitMs = t
                out += LapEvent.Sector(laps.size + 1, nextSector, split)
                nextSector++
            }
        }

        crossing(prevP, p, sf.first, sf.second)?.takeIf { move dot sfDir > 0 }?.let { frac ->
            val t = at(frac)
            val start = lapStart
            when {
                start == null -> {
                    begin(t)
                    out += LapEvent.Started(t)
                }
                // Too soon or too short: a false crossing (car park, GPS noise near the line).
                (t - start) / 1000.0 < track.minLapS || distanceM < minLapM -> Unit
                else -> {
                    // Sectors missed this lap stay null; the last sector ends at the line.
                    while (sectorTimes.size < sectors.size) sectorTimes.add(null)
                    val lastSector = if (sectors.isEmpty()) emptyList() else listOf((t - lastSplitMs) / 1000.0)
                    val splits = if (nextSector == sectors.size) sectorTimes + lastSector else sectorTimes + listOf(null)
                    val lap = Lap(laps.size + 1, start, t, splits, maxKmh, minKmh)
                    laps += lap
                    out += LapEvent.Completed(lap)
                    begin(t)
                }
            }
        }
        return out
    }

    private fun begin(t: Double) {
        lapStart = t
        lastSplitMs = t
        nextSector = 0
        sectorTimes = mutableListOf()
        maxKmh = null
        minKmh = null
        distanceM = 0.0
    }

    companion object {
        /** All laps in a recorded set of fixes. */
        fun laps(track: Track, fixes: List<Fix>): List<Lap> = LapTimer(track).also { t -> fixes.forEach { t.feed(it) } }.laps
    }
}

/** Numbers for a set of laps. */
data class LapSummary(
    val laps: List<Lap>,
    val best: Lap?,
    /** Sum of the best sector times, when every lap sector has a time somewhere. */
    val theoreticalBestS: Double?,
    /** Standard deviation of the lap times, seconds. */
    val spreadS: Double?,
) {
    companion object {
        fun of(laps: List<Lap>): LapSummary {
            val best = laps.minByOrNull { it.timeS }
            val n = laps.maxOfOrNull { it.sectorS.size } ?: 0
            val theoretical = if (n == 0) null else (0 until n).map { i -> laps.mapNotNull { it.sectorS.getOrNull(i) }.minOrNull() }
                .takeIf { it.all { s -> s != null } }?.sumOf { it!! }
            val spread = if (laps.size < 2) null else {
                val mean = laps.map { it.timeS }.average()
                sqrt(laps.sumOf { (it.timeS - mean) * (it.timeS - mean) } / (laps.size - 1))
            }
            return LapSummary(laps, best, theoretical, spread)
        }
    }
}

/** "1:23.456" */
fun lapText(s: Double?): String {
    if (s == null || s.isNaN()) return "–"
    val m = (s / 60).toInt()
    val rest = s - m * 60
    return if (m > 0) "%d:%06.3f".format(Locale.US, m, rest) else "%.3f".format(Locale.US, rest)
}
