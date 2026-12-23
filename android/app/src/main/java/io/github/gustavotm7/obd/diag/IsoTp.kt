package io.github.gustavotm7.obd.diag

/**
 * Rebuilds one diagnostic message from the lines an ELM327 prints with CAN auto-formatting on
 * (ATCAF1) and headers off (ATH0):
 * - single frame: `58 01 52 07 E8` (no PCI byte);
 * - multi frame: a length line `00A`, then `0: 58 02 52 07 E8 55`, `1: 13 E8 00 00 00 00 00` …
 * With headers on (`7D9 05 58 01 52 07 E8`) or CAF off, the PCI bytes are decoded instead.
 * Returns null if the lines hold no message.
 */
object IsoTp {
    private val HEX_BYTES = Regex("^(?:[0-9A-F]{2}\\s*)+$", RegexOption.IGNORE_CASE)
    private val LENGTH = Regex("^[0-9A-F]{3}$", RegexOption.IGNORE_CASE)
    private val INDEXED = Regex("^([0-9A-F]):\\s*((?:[0-9A-F]{2}\\s*)+)$", RegexOption.IGNORE_CASE)
    private val WITH_ID = Regex("^([0-9A-F]{3}|[0-9A-F]{8})\\s+((?:[0-9A-F]{2}\\s*)+)$", RegexOption.IGNORE_CASE)

    private val PENDING = Regex(
        "^(?:(?:[0-9A-F]{3}|[0-9A-F]{8})\\s+)?(?:03\\s+)?7F\\s+[0-9A-F]{2}\\s+78(?:\\s+[0-9A-F]{2})*$", RegexOption.IGNORE_CASE,
    )

    private val ID29 = Regex("^([0-9A-F]{2}) ([0-9A-F]{2}) ([0-9A-F]{2}) ([0-9A-F]{2}) ", RegexOption.IGNORE_CASE)

    /** With 29-bit headers the adapter prints "18 DA F1 10 …": joins the ID into one token. */
    fun joinId29(line: String): String = ID29.replace(line.trim(), "$1$2$3$4 ")

    /** True for a reply that is only "response pending": the module needs more time. */
    fun isPending(msg: List<Int>?): Boolean = msg != null && msg.size >= 3 && msg[0] == 0x7F && msg[2] == 0x78

    private fun bytes(s: String) = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toInt(16) }

    fun reassemble(lines: List<String>): List<Int>? {
        val all = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (all.isEmpty()) return null
        // "Response pending" (7F xx 78) only says the real answer is still coming: use that answer.
        val clean = all.filterNot { PENDING.matches(it) }.ifEmpty { all.take(1) }

        // CAF1 + H0 multi-frame
        val lenLine = clean.firstOrNull { LENGTH.matches(it) && !HEX_BYTES.matches(it) }
        val indexed = clean.mapNotNull { INDEXED.matchEntire(it) }
        if (lenLine != null && indexed.isNotEmpty()) {
            val len = lenLine.toInt(16)
            val data = indexed.flatMap { bytes(it.groupValues[2]) }
            return data.take(len).takeIf { it.size == len }
        }

        // Headers on, or CAF off: decode PCI bytes.
        val framed = clean.mapNotNull { l -> WITH_ID.matchEntire(l)?.let { bytes(it.groupValues[2]) } }
        if (framed.isNotEmpty()) return fromPci(framed)

        // CAF1 + H0 single frame
        val single = clean.firstOrNull { HEX_BYTES.matches(it) } ?: return null
        return bytes(single)
    }

    private fun fromPci(frames: List<List<Int>>): List<Int>? {
        val first = frames.first()
        if (first.isEmpty()) return null
        return when (first[0] shr 4) {
            0 -> first.drop(1).take(first[0] and 0x0F)
            1 -> {
                val len = ((first[0] and 0x0F) shl 8) or first[1]
                val data = first.drop(2).toMutableList()
                frames.drop(1).filter { it.isNotEmpty() && it[0] shr 4 == 2 }.forEach { data += it.drop(1) }
                data.take(len).takeIf { it.size == len }
            }
            else -> null
        }
    }
}
