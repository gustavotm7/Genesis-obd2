package io.github.gustavotm7.obd.diag

/**
 * Rebuilds diagnostic messages from the lines an ELM327 prints. Cheap adapters lose characters and
 * whole lines, so a message counts only when its length and its line numbers are right.
 *
 * With headers on (ATH1), as the app reads everything on CAN, each line has the sender, the length
 * and the data: `7D9 05 58 01 52 07 E8`, or with 29-bit IDs `18 DA F1 28 05 …`.
 *
 * With headers off and auto formatting on, a single frame is only its data (`58 01 52 07 E8`), and a
 * longer message has a length line `00A` and numbered lines `0: 58 02 …`, `1: 13 E8 …`.
 */
object IsoTp {
    private val LENGTH = Regex("^[0-9A-F]{3}$", RegexOption.IGNORE_CASE)
    private val INDEXED = Regex("^([0-9A-F]):\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val WITH_ID = Regex("^([0-9A-F]{3}|[0-9A-F]{8})\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val SPACED = Regex("^[0-9A-F]{2}(?:\\s+[0-9A-F]{2})*$", RegexOption.IGNORE_CASE)
    private val PACKED = Regex("^(?:[0-9A-F]{2})+$", RegexOption.IGNORE_CASE)
    private val ID29 = Regex("^([0-9A-F]{2}) ([0-9A-F]{2}) ([0-9A-F]{2}) ([0-9A-F]{2}) ", RegexOption.IGNORE_CASE)

    /** A CAN frame as printed with headers on. */
    data class Frame(val id: String, val data: List<Int>)

    /** With 29-bit headers the adapter prints "18 DA F1 10 …": joins the ID into one token. */
    fun joinId29(line: String): String = ID29.replace(line.trim(), "$1$2$3$4 ")

    /** The bytes of "58 01 52" or "580152". Null when a character is missing or does not belong there. */
    fun bytes(s: String): List<Int>? {
        val t = s.trim()
        return when {
            SPACED.matches(t) -> t.split(Regex("\\s+"))
            PACKED.matches(t) -> t.chunked(2)
            else -> return null
        }.map { it.toInt(16) }
    }

    /**
     * A line with a header, or null if it is damaged. An 8-digit ID must be one that a car's ECU
     * answers with (18DAF1xx), or [from]: a damaged short one can look like it.
     */
    fun frame(line: String, from: String? = null): Frame? {
        val m = WITH_ID.matchEntire(joinId29(line)) ?: return null
        val id = m.groupValues[1].uppercase()
        if (id.length == 8 && !id.startsWith("18DAF1") && id != from) return null
        return bytes(m.groupValues[2])?.takeIf { it.size <= 8 }?.let { Frame(id, it) }
    }

    /** Every line is whole and belongs to a complete message. Headers on. */
    fun complete(lines: List<String>): Boolean {
        val frames = lines.map { frame(it) ?: return false }
        return frames.isNotEmpty() && frames.groupBy { it.id }.values.all { fromPci(answer(it)) != null }
    }

    /** The message from [from], with headers on; null if it is not there or not complete. */
    fun reassemble(lines: List<String>, from: String): List<Int>? {
        val own = lines.mapNotNull { frame(it, from) }.filter { it.id == from.uppercase() }
        return if (own.isEmpty()) null else fromPci(answer(own))
    }

    /** "Response pending" (7F xx 78) only says that the real answer is still coming: use that answer. */
    private fun answer(frames: List<Frame>): List<List<Int>> = frames.map { it.data }.let { all ->
        all.filterNot { it.size >= 4 && it[0] == 0x03 && it[1] == 0x7F && it[3] == 0x78 }.ifEmpty { all.take(1) }
    }

    /** True for a reply that is only "response pending": the module needs more time. */
    fun isPending(msg: List<Int>?): Boolean = msg != null && msg.size >= 3 && msg[0] == 0x7F && msg[2] == 0x78

    /** The message in lines whose format is not known: headers on or off. */
    fun reassemble(lines: List<String>): List<Int>? {
        val all = lines.map { it.trim() }.filter { it.isNotEmpty() }
        val framed = all.mapNotNull { l -> WITH_ID.matchEntire(l)?.let { m -> bytes(m.groupValues[2])?.let { Frame(m.groupValues[1], it) } } }
        if (framed.isNotEmpty()) return fromPci(answer(framed))

        val clean = all.filterNot { isPending(bytes(it)?.takeIf { b -> b.size == 3 }) }.ifEmpty { all.take(1) }
        val length = clean.firstOrNull { LENGTH.matches(it) }?.toInt(16)
        val indexed = clean.mapNotNull { INDEXED.matchEntire(it) }
        if (length != null && indexed.isNotEmpty()) {
            val data = mutableListOf<Int>()
            indexed.forEachIndexed { n, m ->
                if (m.groupValues[1].toInt(16) != n and 0x0F) return null
                data += bytes(m.groupValues[2]) ?: return null
            }
            return data.take(length).takeIf { it.size == length }
        }
        return clean.firstNotNullOfOrNull { bytes(it) }
    }

    /**
     * One message from its frames: the first byte is the length, or the kind and number of the frame. A
     * frame is filled up to 8 bytes, or ends exactly with the data: any other length is damage.
     */
    private fun fromPci(frames: List<List<Int>>): List<Int>? {
        val first = frames.first()
        return when (first[0] shr 4) {
            0 -> (first[0] and 0x0F).let { len ->
                if (len in 1..7 && (first.size == 8 || first.size == len + 1) && frames.all { it == first }) first.subList(1, 1 + len) else null
            }
            1 -> {
                if (first.size != 8) return null
                val len = ((first[0] and 0x0F) shl 8) or first[1]
                val data = first.drop(2).toMutableList()
                var n = 1
                for (f in frames.drop(1)) {
                    if (data.size >= len) return null // more than there can be
                    if (f[0] != 0x20 or (n and 0x0F)) return null // one is missing, or came twice
                    if (f.size != 8 && f.size - 1 != len - data.size) return null
                    data += f.drop(1)
                    n++
                }
                data.take(len).takeIf { it.size == len }
            }
            else -> null
        }
    }
}
