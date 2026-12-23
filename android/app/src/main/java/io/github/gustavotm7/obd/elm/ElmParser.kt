package io.github.gustavotm7.obd.elm

/** Error words an ELM327 prints instead of data. */

enum class ElmError(val text: String) {
    NO_DATA("NO DATA"),
    UNKNOWN_COMMAND("?"),
    ERROR("ERROR"),
    STOPPED("STOPPED"),
    BUFFER_FULL("BUFFER FULL"),
    UNABLE_TO_CONNECT("UNABLE TO CONNECT"),
    CAN_ERROR("CAN ERROR"),
    BUS_INIT_ERROR("BUS INIT: ...ERROR"),
    BUS_BUSY("BUS BUSY"),
    BUS_ERROR("BUS ERROR"),
    DATA_ERROR("DATA ERROR"),
    FB_ERROR("FB ERROR"),
    RX_ERROR("<RX ERROR"),
    LV_RESET("LV RESET"),
    ACT_ALERT("ACT ALERT"),
    TIMEOUT("TIMEOUT"),
}

/** One parsed reply: the command, the meaningful lines, and an error if the adapter reported one. */
data class ElmResponse(
    val command: String,
    val lines: List<String>,
    val error: ElmError?,
    val raw: String,
    val elapsedMs: Long,
) {
    val ok: Boolean get() = error == null
    val text: String get() = lines.joinToString(" | ")

    /** True when the adapter answered a plain AT command with OK. */
    val isOk: Boolean get() = error == null && lines.any { it.equals("OK", ignoreCase = true) }
}

/** A CAN frame line as printed with headers on, e.g. "4B1 F0 09 33 CD 00 00 00 F9". */
data class CanFrame(val id: String, val data: IntArray, val rawData: String) {
    override fun equals(other: Any?) =
        other is CanFrame && id == other.id && data.contentEquals(other.data)

    override fun hashCode() = 31 * id.hashCode() + data.contentHashCode()
}

object ElmParser {
    const val PROMPT = '>'

    private val SPLIT = Regex("[\r\n]+")
    private val FRAME_SPACED = Regex("^([0-9A-F]{3})\\s+((?:[0-9A-F]{2}\\s*){1,8})$", RegexOption.IGNORE_CASE)
    private val FRAME_PACKED = Regex("^([0-9A-F]{3})((?:[0-9A-F]{2}){1,8})$", RegexOption.IGNORE_CASE)

    /**
     * Parses the text an adapter returned before its '>' prompt.
     * Drops the command echo (in case echo is still on), "SEARCHING...", the K-line
     * "BUS INIT: ...OK" notice and empty lines. A failed init ("BUS INIT: ...ERROR") is kept.
     */
    fun parse(command: String, raw: String, elapsedMs: Long = 0): ElmResponse {
        val cmdNorm = normalise(command)
        val lines = raw.split(SPLIT)
            .map { it.replace("\u0000", "").trim() }
            .filter { it.isNotEmpty() }
            .filterNot { normalise(it) == cmdNorm && cmdNorm.isNotEmpty() }
            .filterNot { it.startsWith("SEARCHING", ignoreCase = true) }
            .filterNot { it.startsWith("BUS INIT", ignoreCase = true) && !it.contains("ERROR", ignoreCase = true) }
        return ElmResponse(command, lines, detectError(lines), raw, elapsedMs)
    }

    fun detectError(lines: List<String>): ElmError? {
        for (line in lines) {
            val u = line.uppercase()
            if (u == "?") return ElmError.UNKNOWN_COMMAND
            for (e in ElmError.entries) {
                if (e == ElmError.UNKNOWN_COMMAND || e == ElmError.TIMEOUT) continue
                if (u.contains(e.text)) return e
            }
        }
        return null
    }

    /** Upper-case without spaces: "at sh 7d1" -> "ATSH7D1". */
    fun normalise(command: String): String = command.filterNot { it.isWhitespace() }.uppercase()

    /** Parses a monitored frame line (headers on, spaces on or off). Returns null for anything else. */
    fun parseFrame(line: String): CanFrame? {
        val clean = line.substringBefore('<').trim()
        val m = FRAME_SPACED.matchEntire(clean) ?: FRAME_PACKED.matchEntire(clean) ?: return null
        val hex = m.groupValues[2].filterNot { it.isWhitespace() }
        val bytes = IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
        return CanFrame(
            m.groupValues[1].uppercase(),
            bytes,
            bytes.joinToString(" ") { "%02X".format(it) },
        )
    }
}
