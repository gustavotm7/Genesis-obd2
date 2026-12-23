package io.github.gustavotm7.obd.support

import io.github.gustavotm7.obd.log.Source

/**
 * Takes personal details out of log rows before they go into a problem report: the last six
 * characters of any VIN (the car's own serial number), the position in GPS rows, and half of each
 * Bluetooth address. What is left still identifies the car model and the adapter type.
 */
object Scrub {
    private val VIN = Regex("(?<![A-Za-z0-9])([A-HJ-NPR-Z0-9]{11})([A-HJ-NPR-Z0-9]{6})(?![A-Za-z0-9])")
    private val MAC = Regex("\\b((?:[0-9A-Fa-f]{2}:){3})(?:[0-9A-Fa-f]{2}:){2}[0-9A-Fa-f]{2}\\b")

    /** Requests whose raw replies contain a VIN in hex: mode 09 02, UDS 22 F1 90, KWP 1A 90. */
    private val VIN_REQUESTS = setOf("0902", "22F190", "1A90")

    fun text(s: String): String {
        val noVin = VIN.replace(s) { m -> if (m.value.any { it.isLetter() } && m.value.any { it.isDigit() }) m.groupValues[1] + "XXXXXX" else m.value }
        return MAC.replace(noVin) { it.groupValues[1] + "XX:XX:XX" }
    }

    /** One CSV row of a session log, or null when it must be left out. */
    fun row(line: String): String? {
        val f = line.split(",", limit = 6)
        if (f.size < 5) return text(line)
        val (time, source, id, name) = f
        // Rows with a position: GPS fixes and the lap timer.
        if (source == Source.GPS || source == Source.LAP) return null
        // Raw replies may carry a response-count digit after the request ("09021").
        if (VIN_REQUESTS.any { name.replace(" ", "").startsWith(it) }) return "$time,$source,$id,$name,(VIN reply left out),,"
        return text(line)
    }
}
