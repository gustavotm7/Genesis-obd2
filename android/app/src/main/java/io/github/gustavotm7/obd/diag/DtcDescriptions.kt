package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.vin.Brand

/**
 * Descriptions of common generic (SAE J2012) codes, and what a code's structure says when the
 * code itself is not listed. Only generic codes are here: manufacturer codes (P1xxx, most B/C/U
 * codes) mean different things per brand, so they are labelled as such rather than guessed.
 */
object DtcDescriptions {
    private val GENERIC: Map<String, String> = buildMap {
        put("P0010", "Intake camshaft position actuator circuit (bank 1)")
        put("P0011", "Intake camshaft timing over-advanced or system performance (bank 1)")
        put("P0012", "Intake camshaft timing over-retarded (bank 1)")
        put("P0013", "Exhaust camshaft position actuator circuit (bank 1)")
        put("P0014", "Exhaust camshaft timing over-advanced or system performance (bank 1)")
        put("P0016", "Crankshaft / camshaft position correlation (bank 1 sensor A)")
        put("P0017", "Crankshaft / camshaft position correlation (bank 1 sensor B)")
        put("P0030", "O2 sensor heater control circuit (bank 1 sensor 1)")
        put("P0036", "O2 sensor heater control circuit (bank 1 sensor 2)")
        put("P0068", "MAP / MAF – throttle position correlation")
        put("P0087", "Fuel rail / system pressure too low")
        put("P0088", "Fuel rail / system pressure too high")
        put("P0100", "Mass air flow sensor circuit")
        put("P0101", "Mass air flow sensor range / performance")
        put("P0102", "Mass air flow sensor circuit low")
        put("P0103", "Mass air flow sensor circuit high")
        put("P0105", "Manifold pressure sensor circuit")
        put("P0106", "Manifold pressure sensor range / performance")
        put("P0107", "Manifold pressure sensor circuit low")
        put("P0108", "Manifold pressure sensor circuit high")
        put("P0110", "Intake air temperature sensor circuit")
        put("P0111", "Intake air temperature sensor range / performance")
        put("P0112", "Intake air temperature sensor circuit low")
        put("P0113", "Intake air temperature sensor circuit high")
        put("P0115", "Coolant temperature sensor circuit")
        put("P0116", "Coolant temperature sensor range / performance")
        put("P0117", "Coolant temperature sensor circuit low")
        put("P0118", "Coolant temperature sensor circuit high")
        put("P0120", "Throttle / pedal position sensor A circuit")
        put("P0121", "Throttle / pedal position sensor A range / performance")
        put("P0122", "Throttle / pedal position sensor A circuit low")
        put("P0123", "Throttle / pedal position sensor A circuit high")
        put("P0125", "Insufficient coolant temperature for closed-loop fuel control")
        put("P0128", "Coolant thermostat: temperature below regulating temperature")
        put("P0130", "O2 sensor circuit (bank 1 sensor 1)")
        put("P0131", "O2 sensor circuit low voltage (bank 1 sensor 1)")
        put("P0132", "O2 sensor circuit high voltage (bank 1 sensor 1)")
        put("P0133", "O2 sensor slow response (bank 1 sensor 1)")
        put("P0134", "O2 sensor no activity (bank 1 sensor 1)")
        put("P0135", "O2 sensor heater circuit (bank 1 sensor 1)")
        put("P0136", "O2 sensor circuit (bank 1 sensor 2)")
        put("P0137", "O2 sensor circuit low voltage (bank 1 sensor 2)")
        put("P0138", "O2 sensor circuit high voltage (bank 1 sensor 2)")
        put("P0139", "O2 sensor slow response (bank 1 sensor 2)")
        put("P0141", "O2 sensor heater circuit (bank 1 sensor 2)")
        put("P0171", "System too lean (bank 1)")
        put("P0172", "System too rich (bank 1)")
        put("P0174", "System too lean (bank 2)")
        put("P0175", "System too rich (bank 2)")
        for (c in 1..8) put("P020$c", "Injector circuit – cylinder $c")
        put("P0219", "Engine overspeed condition")
        put("P0230", "Fuel pump primary circuit")
        put("P0234", "Turbocharger / supercharger A overboost condition")
        put("P0243", "Turbocharger / supercharger wastegate solenoid A")
        put("P0299", "Turbocharger / supercharger A underboost condition")
        put("P0300", "Random / multiple cylinder misfire detected")
        for (c in 1..8) put("P030$c", "Cylinder $c misfire detected")
        put("P0325", "Knock sensor 1 circuit (bank 1)")
        put("P0326", "Knock sensor 1 range / performance (bank 1)")
        put("P0327", "Knock sensor 1 circuit low (bank 1)")
        put("P0328", "Knock sensor 1 circuit high (bank 1)")
        put("P0335", "Crankshaft position sensor A circuit")
        put("P0336", "Crankshaft position sensor A range / performance")
        put("P0340", "Camshaft position sensor A circuit (bank 1)")
        put("P0341", "Camshaft position sensor A range / performance (bank 1)")
        put("P0400", "Exhaust gas recirculation flow")
        put("P0401", "Exhaust gas recirculation flow insufficient")
        put("P0420", "Catalyst system efficiency below threshold (bank 1)")
        put("P0430", "Catalyst system efficiency below threshold (bank 2)")
        put("P0440", "Evaporative emission system")
        put("P0441", "Evaporative emission system incorrect purge flow")
        put("P0442", "Evaporative emission system leak detected (small leak)")
        put("P0443", "Evaporative emission purge control valve circuit")
        put("P0446", "Evaporative emission vent control circuit")
        put("P0449", "Evaporative emission vent valve / solenoid circuit")
        put("P0451", "Evaporative emission tank pressure sensor range / performance")
        put("P0455", "Evaporative emission system leak detected (large leak)")
        put("P0456", "Evaporative emission system leak detected (very small leak)")
        put("P0460", "Fuel level sensor A circuit")
        put("P0480", "Cooling fan 1 control circuit")
        put("P0500", "Vehicle speed sensor A")
        put("P0501", "Vehicle speed sensor A range / performance")
        put("P0505", "Idle air control system")
        put("P0506", "Idle air control system rpm lower than expected")
        put("P0507", "Idle air control system rpm higher than expected")
        put("P0520", "Engine oil pressure sensor / switch circuit")
        put("P0560", "System voltage")
        put("P0562", "System voltage low")
        put("P0563", "System voltage high")
        put("P0600", "Serial communication link")
        put("P0601", "Internal control module memory checksum error")
        put("P0602", "Control module programming error")
        put("P0603", "Internal control module keep-alive memory error")
        put("P0605", "Internal control module read-only memory error")
        put("P0606", "Control module processor")
        put("P0641", "Sensor reference voltage A circuit / open")
        put("P0650", "Malfunction indicator lamp control circuit")
        put("P0700", "Transmission control system (MIL request)")
        put("P0705", "Transmission range sensor A circuit")
        put("P0715", "Input / turbine speed sensor A circuit")
        put("P0720", "Output speed sensor circuit")
        put("P0740", "Torque converter clutch circuit / open")
        put("P0750", "Shift solenoid A")
        put("P0830", "Clutch pedal switch A circuit")
        put("P0850", "Park / neutral switch input circuit")
        put("P2096", "Post-catalyst fuel trim system too lean (bank 1)")
        put("P2097", "Post-catalyst fuel trim system too rich (bank 1)")
        put("P2135", "Throttle / pedal position sensor A / B voltage correlation")
        put("P2138", "Throttle / pedal position sensor D / E voltage correlation")
        put("P2187", "System too lean at idle (bank 1)")
        put("P2188", "System too rich at idle (bank 1)")
        put("P2195", "O2 sensor signal stuck lean (bank 1 sensor 1)")
        put("P2196", "O2 sensor signal stuck rich (bank 1 sensor 1)")
        put("P2279", "Intake air system leak")
        put("U0001", "High-speed CAN communication bus")
        put("U0100", "Lost communication with ECM / PCM A")
        put("U0101", "Lost communication with TCM")
        put("U0121", "Lost communication with ABS control module")
        put("U0140", "Lost communication with body control module")
        put("U0151", "Lost communication with restraints control module")
        put("U0155", "Lost communication with instrument panel cluster")
        put("U0164", "Lost communication with HVAC control module")
        put("U0401", "Invalid data received from ECM / PCM A")
        put("U0415", "Invalid data received from ABS control module")
    }

    /**
     * Maker codes confirmed on a real car. They hold for that maker only: C1207 is something else
     * on another make. C1206 vs C1207 matters: open/short means the wiring or sensor circuit is
     * broken; range/performance means the circuit is fine but the signal is implausible.
     */
    private val BY_BRAND: Map<Brand, Map<String, String>> = mapOf(
        Brand.HYUNDAI_KIA to mapOf(
            "C1206" to "RL wheel speed sensor: open or short circuit (wiring or sensor circuit broken)",
            "C1207" to "RL wheel speed sensor: range/performance (circuit intact, signal implausible)",
            "C1513" to "Brake light switch",
        ),
    )

    /** Maker codes for the connected car: the list the user imported, then the confirmed ones. */
    @Volatile private var maker: Map<String, String> = emptyMap()

    /** Sets whose maker codes apply (from the VIN or the vehicle profile), plus the user's own list for it. */
    fun useFor(brand: Brand, imported: Map<String, String>) {
        maker = BY_BRAND[brand].orEmpty() + imported
    }

    /** Known description, or null. Maker codes are described only for the maker they belong to. */
    fun describe(code: String): String? = maker[code] ?: GENERIC[code]

    /**
     * Common failure types (the third byte of a UDS code, e.g. C1012-2F), as widely used from SAE
     * J2012. The full table is in the SAE J2012 digital annex; unlisted values show as hex.
     */
    private val FAILURE_TYPES = mapOf(
        0x00 to "no subtype", 0x01 to "general electrical failure", 0x02 to "general signal failure",
        0x04 to "system internal failure", 0x11 to "circuit short to ground", 0x12 to "circuit short to battery",
        0x13 to "circuit open", 0x14 to "circuit short to ground or open", 0x15 to "circuit short to battery or open",
        0x16 to "circuit voltage below threshold", 0x17 to "circuit voltage above threshold",
        0x1C to "circuit voltage out of range", 0x29 to "signal invalid", 0x2F to "signal erratic",
        0x31 to "no signal", 0x62 to "signal compare failure", 0x64 to "signal plausibility failure",
        0x71 to "actuator stuck", 0x87 to "missing message", 0x88 to "bus off",
        0x92 to "performance or incorrect operation", 0x96 to "component internal failure",
    )

    fun failureType(b: Int?): String? = b?.let { FAILURE_TYPES[it] }

    /**
     * Reads a code list: one code per line, then a comma, semicolon or tab, then the text
     * ("C1207,RL wheel speed sensor range/performance"). Quotes are allowed. Returns the codes
     * read and the number of lines skipped.
     */
    fun parseList(text: String): Pair<Map<String, String>, Int> {
        val out = LinkedHashMap<String, String>()
        var skipped = 0
        val code = Regex("^[PCBU][0-9A-F]{4}$")
        for (raw in text.lines()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith("#")) continue
            val sep = line.indexOfFirst { it == ',' || it == ';' || it == '\t' }
            if (sep < 0) { skipped++; continue }
            val c = line.substring(0, sep).trim().trim('"').uppercase()
            val d = line.substring(sep + 1).trim().trim('"').replace("\"\"", "\"")
            if (!code.matches(c) || d.isEmpty()) { skipped++; continue }
            out[c] = d
        }
        return out to skipped
    }

    fun encodeList(m: Map<String, String>) = m.entries.joinToString("\n") { "${it.key}\t${it.value.replace("\n", " ")}" }

    /** What the code's letters and digits say, for codes without a description. */
    fun structure(code: String): String {
        if (code.length != 5) return ""
        val system = when (code[0]) {
            'P' -> "Powertrain"
            'C' -> "Chassis"
            'B' -> "Body"
            'U' -> "Network"
            else -> return ""
        }
        val generic = when (code[0]) {
            'P' -> code[1] == '0' || code[1] == '2' || (code[1] == '3' && code[2] >= '4')
            else -> code[1] == '0' || code[1] == '3'
        }
        return "$system · " + if (generic) "generic (SAE) code" else "manufacturer-specific code"
    }

    val size: Int get() = GENERIC.size
}
