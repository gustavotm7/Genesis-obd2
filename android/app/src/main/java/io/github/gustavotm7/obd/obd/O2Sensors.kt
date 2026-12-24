package io.github.gustavotm7.obd.obd

/**
 * Which oxygen sensors an engine has, and the PID that reads each. The same PID means another place
 * depending on the car: PID 13 lists up to four sensors on two banks, PID 1D two on four banks. A
 * car has one of the two.
 */
object O2Sensors {
    data class Sensor(val bank: Int, val place: Int, val pid: Int, val wide: Boolean) {
        /** "B1S2": bank 1, behind the catalyst. */
        val name: String get() = "B${bank}S$place"
    }

    /** From the [supported] PIDs and the bit masks in the replies to PID 13 and 1D (null: not answered). */
    fun of(supported: Set<Int>, mask13: Int?, mask1D: Int?): List<Sensor> {
        val fourBanks = mask13 == null && mask1D != null
        val mask = mask13 ?: mask1D ?: 0xFF
        return (0..7).mapNotNull { n ->
            if (mask and (1 shl n) == 0) return@mapNotNull null
            val (bank, place) = if (fourBanks) n / 2 + 1 to n % 2 + 1 else n / 4 + 1 to n % 4 + 1
            val wide = listOf(0x24 + n, 0x34 + n).firstOrNull { it in supported }
            val narrow = (0x14 + n).takeIf { it in supported }
            // In front of the catalyst the wide-band value says more, behind it the plain voltage.
            when {
                wide != null && (place == 1 || narrow == null) -> Sensor(bank, place, wide, wide = true)
                narrow != null -> Sensor(bank, place, narrow, wide = false)
                else -> null
            }
        }
    }
}
