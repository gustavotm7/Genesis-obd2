package io.github.gustavotm7.obd.diag

/** A stored trouble code, e.g. C1207 with KWP status E8. */
data class Dtc(
    val code: String,
    val status: Int,
    val protocol: Protocol,
    /** UDS only: the third DTC byte (failure type). */
    val failureType: Int? = null,
) {
    enum class Protocol { KWP, UDS, OBD }

    val description: String? get() = DtcDescriptions.describe(code)
    val statusHex: String get() = "%02X".format(status)

    /** Readable status bits for this protocol. */
    val statusText: String
        get() = when (protocol) {
            Protocol.KWP -> kwpStatus(status)
            Protocol.UDS -> udsStatus(status)
            Protocol.OBD -> "" // modes 03/07/0A carry no status byte
        }

    /** Short status labels for the code list: Active, Stored, Pending, Lamp… */
    val chips: List<String>
        get() = when (protocol) {
            Protocol.KWP -> listOfNotNull(
                when ((status shr 5) and 3) { 3 -> "Active"; 2 -> "Pending"; 1 -> "Stored"; else -> null },
                if (status and 0x80 != 0) "Lamp" else null,
            )
            Protocol.UDS -> listOfNotNull(
                if (status and 0x01 != 0) "Active" else null,
                if (status and 0x08 != 0) "Confirmed" else null,
                if (status and 0x04 != 0) "Pending" else null,
                if (status and 0x80 != 0) "Lamp" else null,
            )
            Protocol.OBD -> emptyList()
        }

    companion object {
        /**
         * Only codes confirmed for this car are described; anything else shows as its code.
         * C1206 vs C1207 matters: open/short means the wiring or sensor circuit is broken;
         * range/performance means the circuit is fine but the signal is implausible.
         */
        val DESCRIPTIONS = mapOf(
            "C1206" to "RL wheel speed sensor: open or short circuit (wiring or sensor circuit broken)",
            "C1207" to "RL wheel speed sensor: range/performance (circuit intact, signal implausible)",
            "C1513" to "Brake light switch",
        )

        /** Two DTC bytes: the top two bits pick P/C/B/U, so 52 07 is C1207 and 55 13 is C1513. */
        fun code(hi: Int, lo: Int): String {
            val letter = "PCBU"[(hi shr 6) and 3]
            return "%c%d%X%02X".format(letter, (hi shr 4) and 3, hi and 0x0F, lo)
        }

        /** KWP2000 (ISO 14230-3) statusOfDTC: bit 7 lamp, bits 6-5 storage state. */
        fun kwpStatus(s: Int): String {
            val parts = mutableListOf<String>()
            parts += when ((s shr 5) and 3) {
                0 -> "not detected"
                1 -> "stored, not present now"
                2 -> "present, not yet stored"
                else -> "present and stored"
            }
            if (s and 0x80 != 0) parts += "warning lamp on"
            if (s and 0x10 != 0) parts += "bit 4 set"
            return parts.joinToString(", ")
        }

        /** UDS (ISO 14229) DTC status bits. */
        fun udsStatus(s: Int): String {
            val names = listOf(
                "test failed", "failed this cycle", "pending", "confirmed",
                "not completed since clear", "failed since clear", "not completed this cycle", "warning lamp on",
            )
            return names.filterIndexed { i, _ -> s and (1 shl i) != 0 }.joinToString(", ").ifEmpty { "no bits set" }
        }

        /** KWP 58 reply: 58, count, then (hi, lo, status) per code. */
        fun parseKwp(msg: List<Int>): List<Dtc>? {
            if (msg.size < 2 || msg[0] != 0x58) return null
            val n = msg[1]
            return (0 until n).mapNotNull { k ->
                val o = 2 + k * 3
                if (o + 2 < msg.size) Dtc(code(msg[o], msg[o + 1]), msg[o + 2], Protocol.KWP) else null
            }
        }

        /** UDS 59 02 reply: 59, 02, availability mask, then (b1, b2, b3, status) per code. */
        fun parseUds(msg: List<Int>): List<Dtc>? {
            if (msg.size < 3 || msg[0] != 0x59 || msg[1] != 0x02) return null
            return msg.drop(3).chunked(4).filter { it.size == 4 }.map {
                Dtc(code(it[0], it[1]), it[3], Protocol.UDS, failureType = it[2])
            }
        }
    }
}
