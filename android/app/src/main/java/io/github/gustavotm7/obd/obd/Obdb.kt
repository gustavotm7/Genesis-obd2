package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.vin.Json

/**
 * Reads a signal set from the OBDb project (github.com/OBDb, `signalsets/v3/default.json`) that the
 * user picked. The data is CC BY-SA 4.0 and is not bundled with the app. It says what other owners
 * reported, mostly for other model years, so every value stays "reported by others" until it is
 * confirmed on this car.
 */
object Obdb {
    /** One value of a reply. [unconfirmed]: OBDb itself marks it as still to be checked for this year. */
    data class Signal(val pid: CustomPid, val min: Double?, val max: Double?, val invalidFrom: Double?, val unconfirmed: Boolean) {
        /** The value could be real: inside the range OBDb gives, and not its "no value" mark. */
        fun plausible(v: Double): Boolean =
            (min == null || v >= min) && (max == null || v <= max) && (invalidFrom == null || v < invalidFrom)
    }

    /** One read-only request to the module at [header]. */
    data class Command(val header: String, val request: String, val signals: List<Signal>)

    /** [skipped] counts values the app cannot use (other services, layouts it cannot write as a formula). */
    data class SignalSet(val commands: List<Command>, val skipped: Int) {
        val signals: Int get() = commands.sumOf { it.signals.size }
        val unconfirmed: Int get() = commands.sumOf { c -> c.signals.count { it.unconfirmed } }
    }

    fun looksLike(text: String): Boolean = text.trimStart().startsWith("{") && text.contains("\"commands\"")

    /** The commands that apply to [year] (all of them when it is null). */
    fun parse(text: String, year: Int?): SignalSet {
        val root = Json.parse(text) as? Map<*, *>
        val commands = root?.get("commands") as? List<*> ?: throw IllegalArgumentException("This is not an OBDb signal set")
        var skipped = 0
        val out = mutableListOf<Command>()
        for (c in commands.filterIsInstance<Map<*, *>>()) {
            val signals = (c["signals"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
            val filter = c["filter"] as? Map<*, *>
            val debug = c["dbgfilter"] as? Map<*, *>
            val inDebug = debug != null && year != null && matches(debug, year)
            if (year != null && filter != null && !matches(filter, year) && !inDebug) continue
            val header = (c["hdr"] as? String)?.uppercase()?.let { if (it.length == 4 && it.startsWith("DA")) "18${it}F1" else it }
            val cmd = (c["cmd"] as? Map<*, *>)?.entries?.singleOrNull()
            val request = cmd?.let { "${it.key}${it.value}".uppercase() }
            if (header == null || request == null || !repliesAsUsual(header, c["rax"] as? String) || CustomPid.validate(header, request, "A") != null) {
                skipped += signals.size
                continue
            }
            val unsure = c["dbg"] == true || inDebug || (debug != null && year == null)
            val list = signals.mapNotNull { s -> signal(s, header, request, unsure).also { if (it == null) skipped++ } }
            if (list.isNotEmpty()) out += Command(header, request, list)
        }
        // The same request can be listed twice (for other cars of the make): ask it once.
        val merged = out.groupBy { it.header to it.request }.map { (k, c) -> Command(k.first, k.second, c.flatMap { it.signals }.distinctBy { it.pid.name to it.pid.formula }) }
        return SignalSet(merged, skipped)
    }

    /** The app listens on request ID + 8 (11-bit) or the mirrored ID (29-bit); [rax] must say the same. */
    private fun repliesAsUsual(header: String, rax: String?): Boolean = when {
        rax == null -> true
        header.length == 8 -> rax.equals(header.substring(4, 6), true)
        else -> header.toIntOrNull(16)?.plus(8) == rax.toIntOrNull(16)
    }

    /** {from, to, years}: a from later than to means everything outside that range. */
    private fun matches(f: Map<*, *>, year: Int): Boolean {
        if ((f["years"] as? List<*>).orEmpty().any { (it as? Double)?.toInt() == year }) return true
        val from = (f["from"] as? Double)?.toInt()
        val to = (f["to"] as? Double)?.toInt()
        return when {
            from == null && to == null -> false
            from == null -> year <= to!!
            to == null -> year >= from
            from <= to -> year in from..to
            else -> year >= from || year <= to
        }
    }

    private fun signal(s: Map<*, *>, header: String, request: String, unsure: Boolean): Signal? {
        val fmt = s["fmt"] as? Map<*, *> ?: return null
        fun num(k: String) = fmt[k] as? Double
        val (unit, factor, offset) = UNITS[fmt["unit"] as? String] ?: Triple("", 1.0, 0.0)
        val formula = formula(
            bit = num("bix")?.toInt() ?: 0, length = num("len")?.toInt() ?: return null,
            littleEndian = fmt["blsb"] == true, signed = fmt["sign"] == true,
            mul = (num("mul") ?: 1.0) * factor, div = num("div") ?: 1.0, add = (num("add") ?: 0.0) * factor + offset,
        ) ?: return null
        fun convert(v: Double?) = v?.let { it * factor + offset }
        val name = (s["name"] as? String)?.takeIf { it.isNotBlank() } ?: s["id"] as? String ?: return null
        val pid = CustomPid(0, name, name.take(10), unit, header, request, formula, Trust.REPORTED)
        return Signal(pid, convert(num("min")), convert(num("max")), convert(num("nullmax")), unsure)
    }

    /**
     * [length] bits from [bit] (0 is the top bit of A) as a formula for [CustomPid], then
     * × [mul] ÷ [div] + [add]. Null when the bits cannot be written that way.
     */
    fun formula(bit: Int, length: Int, littleEndian: Boolean, signed: Boolean, mul: Double, div: Double, add: Double): String? {
        if (bit < 0 || length !in 1..40 || div == 0.0) return null
        val first = bit / 8
        val last = (bit + length - 1) / 8
        if (last > Formula.MAX_INDEX) return null
        val whole = bit % 8 == 0 && length % 8 == 0
        if (littleEndian && !whole) return null
        val bytes = (first..last).map(Formula::name).let { if (littleEndian) it.reversed() else it }
        val joined = bytes.reduce { a, b -> "($a*256+$b)" }
        val below = (last + 1) * 8 - (bit + length)
        val shifted = if (below == 0) joined else "($joined>>$below)"
        val raw = when {
            length == 1 -> "{${bytes[0]}:${7 - bit % 8}}"
            whole -> joined
            else -> "($shifted&${(1L shl length) - 1})"
        }
        // The top bit counts as minus 2^length.
        val value = if (signed) "($raw-${1L shl length}*{${if (littleEndian) bytes[0] else Formula.name(first)}:${7 - bit % 8}})" else raw
        val scaled = value + (if (mul != 1.0) "*${number(mul) ?: return null}" else "") + (if (div != 1.0) "/${number(div) ?: return null}" else "")
        return when {
            add > 0 -> "$scaled+${number(add)}"
            add < 0 -> "$scaled-${number(-add)}"
            else -> scaled
        }
    }

    /** The formula language has no exponents, and negative factors need parentheses. */
    private fun number(v: Double): String? = if (v < 0) number(-v)?.let { "(-$it)" } else
        java.math.BigDecimal(v).round(java.math.MathContext(9)).stripTrailingZeros().toPlainString()

    /** OBDb unit to the app's unit, with the factor and offset to metric. */
    private val UNITS = mapOf(
        "volts" to Triple("V", 1.0, 0.0), "millivolts" to Triple("mV", 1.0, 0.0), "celsius" to Triple("°C", 1.0, 0.0),
        "fahrenheit" to Triple("°C", 5.0 / 9, -160.0 / 9), "percent" to Triple("%", 1.0, 0.0), "degrees" to Triple("°", 1.0, 0.0),
        "milliseconds" to Triple("ms", 1.0, 0.0), "seconds" to Triple("s", 1.0, 0.0), "minutes" to Triple("min", 1.0, 0.0),
        "hours" to Triple("h", 1.0, 0.0), "amps" to Triple("A", 1.0, 0.0), "ampereHours" to Triple("Ah", 1.0, 0.0),
        "kilometersPerHour" to Triple("km/h", 1.0, 0.0), "milesPerHour" to Triple("km/h", 1.609344, 0.0),
        "kilometers" to Triple("km", 1.0, 0.0), "miles" to Triple("km", 1.609344, 0.0), "millimeters" to Triple("mm", 1.0, 0.0),
        "rpm" to Triple("rpm", 1.0, 0.0), "psi" to Triple("kPa", 6.894757, 0.0), "bars" to Triple("bar", 1.0, 0.0),
        "kilopascal" to Triple("kPa", 1.0, 0.0), "newtonMeters" to Triple("Nm", 1.0, 0.0), "liters" to Triple("L", 1.0, 0.0),
        "kilowatts" to Triple("kW", 1.0, 0.0), "watts" to Triple("W", 1.0, 0.0), "kilowattHours" to Triple("kWh", 1.0, 0.0),
        "hertz" to Triple("Hz", 1.0, 0.0), "kiloohms" to Triple("kΩ", 1.0, 0.0), "gravity" to Triple("g", 1.0, 0.0),
        "metersPerSecondSquared" to Triple("m/s²", 1.0, 0.0),
    )
}
