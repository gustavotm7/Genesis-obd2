package io.github.gustavotm7.obd.vin

/**

 * VIN rules (ISO 3779 / 49 CFR 565): 17 characters, digits and capital letters except I, O and Q.
 * Position 9 is a check digit in North America (and on many other cars); elsewhere it can be any
 * allowed character, so a failed check is a warning, not a rejection.
 */
object Vin {
    private val VALID = Regex("^[A-HJ-NPR-Z0-9]{17}$")
    private val WEIGHTS = intArrayOf(8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2)

    fun isValidFormat(v: String) = VALID.matches(v)

    private fun value(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        'A', 'J' -> 1
        'B', 'K', 'S' -> 2
        'C', 'L', 'T' -> 3
        'D', 'M', 'U' -> 4
        'E', 'N', 'V' -> 5
        'F', 'W' -> 6
        'G', 'P', 'X' -> 7
        'H', 'Y' -> 8
        'R', 'Z' -> 9
        else -> -1
    }

    /** Whether position 9 matches the weighted sum of the others (mod 11, 10 written as X). */
    fun checkDigitValid(v: String): Boolean {
        if (!isValidFormat(v)) return false
        val sum = v.indices.sumOf { value(v[it]) * WEIGHTS[it] }
        val r = sum % 11
        return v[8] == if (r == 10) 'X' else ('0' + r)
    }

    /**
     * Maps the letters a VIN can never contain to the digits OCR usually confused them with:
     * O and Q → 0, I → 1. Also drops spaces, dashes and other separators.
     */
    fun normalise(s: String): String = s.uppercase()
        .filter { it.isLetterOrDigit() }
        .map { when (it) { 'O', 'Q' -> '0'; 'I' -> '1'; else -> it } }
        .joinToString("")

    /**
     * VIN candidates in OCR text, best first. OCR often breaks a VIN with spaces or puts it on two
     * lines, so each line is taken with its spaces removed, and each pair of neighbouring lines
     * joined. Ranking: valid check digit first, then a candidate that fills its line exactly.
     */
    fun candidates(text: String): List<String> {
        val lines = text.lines().map { normalise(it) }.filter { it.isNotEmpty() }
        val sources = lines + lines.zipWithNext { a, b -> a + b }
        val score = LinkedHashMap<String, Int>()
        for (src in sources) {
            if (src.length < 17) continue
            for (i in 0..src.length - 17) {
                val c = src.substring(i, i + 17)
                if (!isValidFormat(c)) continue
                val sc = (if (checkDigitValid(c)) 2 else 0) + (if (src.length == 17) 1 else 0)
                score[c] = maxOf(score[c] ?: 0, sc)
            }
        }
        return score.entries.sortedByDescending { it.value }.map { it.key }
    }
}

/**
 * Settles on a VIN from a stream of camera frames: a candidate with a valid check digit is taken
 * after [validFrames] identical readings, one without after [invalidFrames], so a single bad read
 * never wins.
 */
class VinStabiliser(private val validFrames: Int = 2, private val invalidFrames: Int = 4) {
    private val counts = HashMap<String, Int>()

    data class Result(val vin: String, val checkDigitOk: Boolean, val fromBarcode: Boolean)

    /** Feed the candidates of one frame; returns a result once one is stable. */
    fun offer(candidates: List<String>, fromBarcode: Boolean = false): Result? {
        for (c in candidates.distinct()) {
            val n = (counts[c] ?: 0) + 1
            counts[c] = n
            val ok = Vin.checkDigitValid(c)
            // A barcode is read exactly, so one valid read is enough.
            if (fromBarcode && ok) return Result(c, true, true)
            if (n >= if (ok) validFrames else invalidFrames) return Result(c, ok, fromBarcode)
        }
        return null
    }

    fun reset() = counts.clear()
}
