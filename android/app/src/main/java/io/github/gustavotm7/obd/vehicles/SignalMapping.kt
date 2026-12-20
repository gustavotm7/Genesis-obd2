package io.github.gustavotm7.obd.vehicles

import java.util.Locale

/**
 * A CAN signal mapped with the explorer: value = raw × [scale] + [offset], where raw is the byte at
 * [startByte] (1-based, as in the plan's notes) or the 16-bit value of it and the next byte.
 */
data class SignalMapping(
    val name: String,
    val id: String,
    val startByte: Int,
    val length: Int,
    val bigEndian: Boolean = true,
    val signed: Boolean = false,
    val scale: Double = 1.0,
    val offset: Double = 0.0,
    val unit: String = "",
) {
    fun raw(data: IntArray): Int? {
        val i = startByte - 1
        if (i < 0 || i + length > data.size) return null
        var v = if (length == 1) data[i] else if (bigEndian) data[i] * 256 + data[i + 1] else data[i + 1] * 256 + data[i]
        if (signed) {
            val bits = 8 * length
            if (v >= 1 shl (bits - 1)) v -= 1 shl bits
        }
        return v
    }

    fun decode(data: IntArray): Double? = raw(data)?.let { it * scale + offset }

    fun describe(): String = "$id byte $startByte" + (if (length == 2) "–${startByte + 1} ${if (bigEndian) "BE" else "LE"}" else "") +
        (if (signed) " signed" else "") + " × ${fmt(scale)} + ${fmt(offset)} $unit"

    /** One line for storage: fields separated by '|'. */
    fun encode(): String = listOf(name.replace("|", "/"), id, startByte, length, bigEndian, signed, scale, offset, unit.replace("|", "/")).joinToString("|")

    companion object {
        private fun fmt(v: Double) = if (v == Math.floor(v)) "%.0f".format(Locale.US, v) else "%.4g".format(Locale.US, v)

        fun decodeLine(line: String): SignalMapping? {
            val f = line.split("|")
            if (f.size != 9) return null
            return runCatching {
                SignalMapping(f[0], f[1], f[2].toInt(), f[3].toInt(), f[4].toBoolean(), f[5].toBoolean(), f[6].toDouble(), f[7].toDouble(), f[8])
            }.getOrNull()
        }

        fun encodeAll(list: List<SignalMapping>) = list.joinToString("\n") { it.encode() }
        fun decodeAll(text: String) = text.lines().filter { it.isNotBlank() }.mapNotNull { decodeLine(it) }
    }
}
