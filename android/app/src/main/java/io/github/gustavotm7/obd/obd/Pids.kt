package io.github.gustavotm7.obd.obd

import java.util.Locale

/** One decoded value. */
data class PidValue(val pid: Int, val name: String, val value: Double, val unit: String, val raw: List<Int>) {
    val short: String get() = Pids.ALL[pid]?.short ?: name

    fun text(): String = when {
        unit == "rpm" || unit == "km/h" || unit == "°C" || unit == "kPa" -> "%.0f".format(Locale.US, value)
        unit == "λ" -> "%.3f".format(Locale.US, value)
        unit == "V" -> "%.2f".format(Locale.US, value)
        else -> "%.1f".format(Locale.US, value)
    }
}

/**
 * A mode 01 / 02 PID: SAE J1979 formula on data bytes A, B, C, D. Metric units throughout. [live]:
 * worth showing as a live value; the others are only read by the app itself.
 */
class Pid(val pid: Int, val name: String, val unit: String, val bytes: Int, val short: String, val live: Boolean = true, val decode: (List<Int>) -> Double)

object Pids {
    private fun a(d: List<Int>) = d[0].toDouble()
    private fun ab(d: List<Int>) = (d[0] * 256 + d[1]).toDouble()

    /** The usual place of the sensor behind the n-th oxygen sensor PID (see [O2Sensors] for the other layout). */
    private fun o2Place(n: Int) = "B${n / 4 + 1}S${n % 4 + 1}"

    val ALL: Map<Int, Pid> = (listOf(
        Pid(0x03, "Fuel system status", "", 2, "FUEL SYS", live = false) { a(it) },
        Pid(0x04, "Engine load", "%", 1, "LOAD") { a(it) * 100 / 255 },
        Pid(0x05, "Coolant", "°C", 1, "ECT") { a(it) - 40 },
        Pid(0x06, "Short-term fuel trim", "%", 1, "STFT B1") { (a(it) - 128) * 100 / 128 },
        Pid(0x07, "Long-term fuel trim", "%", 1, "LTFT B1") { (a(it) - 128) * 100 / 128 },
        Pid(0x08, "Short-term fuel trim, bank 2", "%", 1, "STFT B2") { (a(it) - 128) * 100 / 128 },
        Pid(0x09, "Long-term fuel trim, bank 2", "%", 1, "LTFT B2") { (a(it) - 128) * 100 / 128 },
        Pid(0x0B, "Intake manifold pressure", "kPa", 1, "MAP") { a(it) },
        Pid(0x0C, "Engine speed", "rpm", 2, "RPM") { ab(it) / 4 },
        Pid(0x0D, "Vehicle speed", "km/h", 1, "VSS") { a(it) },
        Pid(0x0E, "Ignition timing", "°", 1, "SPARK ADV") { a(it) / 2 - 64 },
        Pid(0x0F, "Intake air temperature", "°C", 1, "IAT") { a(it) - 40 },
        Pid(0x10, "Air flow", "g/s", 2, "MAF") { ab(it) / 100 },
        Pid(0x11, "Throttle position", "%", 1, "TPS") { a(it) * 100 / 255 },
        Pid(0x21, "Distance with MIL on", "km", 2, "MIL DIST") { ab(it) },
        Pid(0x30, "Warm-ups since codes cleared", "", 1, "WARMUPS") { a(it) },
        Pid(0x31, "Distance since codes cleared", "km", 2, "CLR DIST") { ab(it) },
        Pid(0x4D, "Time run with MIL on", "min", 2, "MIL TIME") { ab(it) },
        Pid(0x4E, "Time since codes cleared", "min", 2, "CLR TIME") { ab(it) },
        Pid(0x24, "Lambda (O2 S1, wide band)", "λ", 4, "λ O2S1") { ab(it) * 2 / 65536 },
        Pid(0x33, "Barometric pressure", "kPa", 1, "BARO") { a(it) },
        Pid(0x34, "Lambda (O2 S1, current)", "λ", 4, "λ O2S1 (I)") { ab(it) * 2 / 65536 },
        Pid(0x3C, "Catalyst temperature B1S1", "°C", 2, "CAT TEMP") { ab(it) / 10 - 40 },
        Pid(0x3D, "Catalyst temperature B2S1", "°C", 2, "CAT B2S1") { ab(it) / 10 - 40 },
        Pid(0x3E, "Catalyst temperature B1S2", "°C", 2, "CAT B1S2") { ab(it) / 10 - 40 },
        Pid(0x3F, "Catalyst temperature B2S2", "°C", 2, "CAT B2S2") { ab(it) / 10 - 40 },
        Pid(0x42, "Control module voltage", "V", 2, "ECU V") { ab(it) / 1000 },
        Pid(0x43, "Absolute load", "%", 2, "ABS LOAD") { ab(it) * 100 / 255 },
        Pid(0x44, "Commanded lambda", "λ", 2, "λ CMD") { ab(it) * 2 / 65536 },
        Pid(0x46, "Ambient air temperature", "°C", 1, "AAT") { a(it) - 40 },
        Pid(0x5C, "Oil temperature", "°C", 1, "EOT") { a(it) - 40 },
        Pid(0xA6, "Odometer", "km", 4, "ODO") { (it[0].toLong() shl 24 or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0 },
    ) + (0..7).map { n ->
        Pid(0x14 + n, "O2 sensor ${o2Place(n)}", "V", 2, "O2 ${o2Place(n)}") { d -> a(d) / 200 }
    } + (1..7).flatMap { n ->
        listOf(
            Pid(0x24 + n, "Lambda (O2 ${o2Place(n)}, wide band)", "λ", 4, "λ ${o2Place(n)}") { d -> ab(d) * 2 / 65536 },
            Pid(0x34 + n, "Lambda (O2 ${o2Place(n)}, current)", "λ", 4, "λ ${o2Place(n)} (I)") { d -> ab(d) * 2 / 65536 },
        )
    }).associateBy { it.pid }

    /** What the Engine tab polls, in order, if the car supports it. */
    val LIVE = listOf(0x0C, 0x0D, 0x05, 0x0F, 0x0B, 0x33, 0x0E, 0x11, 0x04, 0x06, 0x07, 0x24, 0x34, 0x44, 0x42, 0x5C, 0x10)

    /** A smaller set that a pull on the road needs; the link speed test uses it. */
    val DASH = listOf(0x0C, 0x0B, 0x33, 0x0E, 0x0F, 0x24, 0x34, 0x11, 0x05, 0x10, 0x43, 0x0D)

    fun decode(pid: Int, data: List<Int>): PidValue? {
        val p = ALL[pid] ?: return null
        if (data.size < p.bytes.coerceAtMost(2)) return null
        return PidValue(pid, p.name, p.decode(data), p.unit, data.take(p.bytes))
    }

    /**
     * Splits a mode 01/02 reply (after the 41/42 byte) into PIDs. For mode 02 each PID is followed
     * by the frame number. Returns null if a PID is unknown, because its length is then unknown.
     */
    fun split(body: List<Int>, freezeFrame: Boolean = false): Map<Int, List<Int>>? {
        val out = LinkedHashMap<Int, List<Int>>()
        var i = 0
        while (i < body.size) {
            val pid = body[i]
            val len = if (pid % 0x20 == 0) 4 else ALL[pid]?.bytes ?: return if (out.isEmpty()) null else out
            val start = i + 1 + if (freezeFrame) 1 else 0
            if (start + len > body.size) break
            out[pid] = body.subList(start, start + len)
            i = start + len
        }
        return out
    }

    /** Supported-PID bitmap (reply to 00, 20, 40 …): bit 7 of the first byte is base + 1. */
    fun supported(base: Int, bitmap: List<Int>): Set<Int> {
        val s = mutableSetOf<Int>()
        bitmap.take(4).forEachIndexed { byte, v ->
            for (bit in 0 until 8) if (v and (0x80 shr bit) != 0) s += base + byte * 8 + bit + 1
        }
        return s
    }
}

/** Mode 01 PID 01: MIL, number of stored codes and readiness monitors. */
data class Readiness(val milOn: Boolean, val dtcCount: Int, val spark: Boolean, val monitors: List<Monitor>) {
    data class Monitor(val name: String, val complete: Boolean)

    val incomplete: List<String> get() = monitors.filter { !it.complete }.map { it.name }

    companion object {
        fun decode(d: List<Int>): Readiness? {
            if (d.size < 4) return null
            val (a, b, c, dd) = d
            val spark = b and 0x08 == 0
            val mons = mutableListOf<Monitor>()
            val common = listOf("Misfire", "Fuel system", "Components")
            common.forEachIndexed { i, n -> if (b and (1 shl i) != 0) mons += Monitor(n, b and (1 shl (i + 4)) == 0) }
            val names = if (spark) {
                listOf("Catalyst", "Heated catalyst", "Evaporative system", "Secondary air", "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR / VVT")
            } else {
                listOf("NMHC catalyst", "NOx/SCR", "(reserved)", "Boost pressure", "(reserved)", "Exhaust gas sensor", "PM filter", "EGR / VVT")
            }
            names.forEachIndexed { i, n -> if (c and (1 shl i) != 0 && !n.startsWith("(")) mons += Monitor(n, dd and (1 shl i) == 0) }
            return Readiness(a and 0x80 != 0, a and 0x7F, spark, mons)
        }
    }
}
