package io.github.gustavotm7.obd.can

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** How one byte (or 16-bit pair) behaved in one capture. */
data class FieldStats(
    val frames: Int,
    val distinct: Int,
    /** Fraction of consecutive frames where the value changed. */
    val changeRate: Double,
    val mean: Double,
    val std: Double,
    val min: Int,
    val max: Int,
    /** Steps by the same amount (mod size) almost every frame: an alive counter. */
    val counterLike: Boolean,
)

/** A field that differs between capture A and B. [start] is 0-based; [length] 1 or 2 bytes. */
data class DiffRank(
    val id: String,
    val start: Int,
    val length: Int,
    val a: FieldStats,
    val b: FieldStats,
    val score: Double,
) {
    val label: String
        get() = if (length == 1) "$id byte ${start + 1}" else "$id bytes ${start + 1}–${start + 2} (16-bit)"

    fun summary(): String = "A: %s · B: %s".format(Locale.US, describe(a), describe(b))

    private fun describe(s: FieldStats) =
        if (s.distinct <= 1) "constant ${"%d".format(s.min)}"
        else "%d–%d, mean %.1f, changes %.0f %%".format(Locale.US, s.min, s.max, s.mean, s.changeRate * 100) +
            if (s.counterLike) " (counter)" else ""
}

/**
 * Ranks the bytes and 16-bit big-endian pairs of every ID by how differently they behaved in
 * capture A and capture B (e.g. parked vs rolling, wheel straight vs turned). The score adds the
 * mean shift in standard deviations, the change in how often the value changes, and the change in
 * how many distinct values it takes. Alive counters and checksums change in both captures and are
 * scaled down, so they do not swamp real signals.
 */
object ByteDiff {
    fun stats(values: List<Int>, modulo: Int): FieldStats? {
        if (values.isEmpty()) return null
        val n = values.size
        val mean = values.average()
        val std = sqrt(values.sumOf { (it - mean) * (it - mean) } / n)
        var changes = 0
        val steps = HashMap<Int, Int>()
        for (i in 1 until n) {
            val d = ((values[i] - values[i - 1]) % modulo + modulo) % modulo
            if (d != 0) changes++
            steps[d] = (steps[d] ?: 0) + 1
        }
        val rate = if (n > 1) changes.toDouble() / (n - 1) else 0.0
        val topStep = steps.entries.maxByOrNull { it.value }
        val counter = n > 8 && rate > 0.8 && topStep != null && topStep.key != 0 && topStep.value >= 0.7 * (n - 1)
        return FieldStats(n, values.toSet().size, rate, mean, std, values.min(), values.max(), counter)
    }

    private fun field(frames: List<IntArray>, start: Int, length: Int): List<Int> =
        frames.filter { it.size >= start + length }.map { f -> if (length == 1) f[start] else f[start] * 256 + f[start + 1] }

    fun rank(a: Map<String, List<IntArray>>, b: Map<String, List<IntArray>>, limit: Int = 40): List<DiffRank> {
        val out = mutableListOf<DiffRank>()
        for (id in a.keys.intersect(b.keys)) {
            val fa = a.getValue(id)
            val fb = b.getValue(id)
            val width = minOf(fa.maxOfOrNull { it.size } ?: 0, fb.maxOfOrNull { it.size } ?: 0)
            // A pair with a byte that never moves is that other byte alone, times 256.
            val moves = BooleanArray(width) { i -> (field(fa, i, 1) + field(fb, i, 1)).distinct().size > 1 }
            for (length in 1..2) {
                for (start in 0..width - length) {
                    if (length == 2 && !(moves[start] && moves[start + 1])) continue
                    val modulo = if (length == 1) 256 else 65536
                    val sa = stats(field(fa, start, length), modulo) ?: continue
                    val sb = stats(field(fb, start, length), modulo) ?: continue
                    var score = abs(sb.mean - sa.mean) / (sa.std + sb.std + 1.0) +
                        5 * abs(sb.changeRate - sa.changeRate) +
                        abs(ln(sb.distinct.toDouble()) - ln(sa.distinct.toDouble()))
                    if (sa.counterLike && sb.counterLike) score *= 0.05
                    if (length == 2) score *= 0.9 // prefer the single byte when both explain it
                    if (score > 0.05) out += DiffRank(id, start, length, sa, sb, score)
                }
            }
        }
        return out.sortedByDescending { it.score }.take(limit)
    }
}
