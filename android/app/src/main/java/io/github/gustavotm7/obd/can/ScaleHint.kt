package io.github.gustavotm7.obd.can

import java.util.Locale
import kotlin.math.abs

/**
 * Suggests what a raw byte or pair could be, by comparing it in two states with values every
 * OBD-II car gives (speed, rpm, temperatures …). Only a value that changed between the two states
 * says anything, so the rest never gives a hint. A hint is still a guess.
 */
object ScaleHint {
    data class Reference(val name: String, val unit: String, val a: Double, val b: Double)
    data class Hint(val ref: Reference, val scale: Double, val offset: Double, val error: Double) {
        fun apply(raw: String): String =
            raw + (if (scale != 1.0) "*${plain(scale)}" else "") + if (offset < 0) "-${plain(-offset)}" else ""

        override fun toString() = "Like %s: × %s%s (car: %.4g → %.4g %s)"
            .format(Locale.US, ref.name, plain(scale), if (offset < 0) " − ${plain(-offset)}" else "", ref.a, ref.b, ref.unit)
    }

    private fun plain(v: Double) = java.math.BigDecimal(v).round(java.math.MathContext(7)).stripTrailingZeros().toPlainString()

    private val SCALES = listOf(1.0, 2.0, 0.5, 0.25, 0.2, 0.125, 0.1, 0.0625, 0.05, 0.03125, 0.015625, 0.01, 0.0078125, 0.00390625, 0.001, 10.0, 40.0, 100 / 255.0)
    private val OFFSETS = listOf(0.0, -40.0, -48.0, -50.0)

    /** The best match for a field whose mean was [rawA] and [rawB], or null. */
    fun best(rawA: Double, rawB: Double, refs: List<Reference>): Hint? = refs.flatMap { r ->
        val change = abs(r.a - r.b)
        val tolerance = maxOf(abs(r.a), abs(r.b)) * 0.03 + 0.5
        if (change < 5 * tolerance) return@flatMap emptyList()
        SCALES.flatMap { k -> OFFSETS.map { o -> Hint(r, k, o, abs(rawA * k + o - r.a) + abs(rawB * k + o - r.b)) } }
            .filter { it.error <= tolerance }
    }.minByOrNull { it.error }
}
