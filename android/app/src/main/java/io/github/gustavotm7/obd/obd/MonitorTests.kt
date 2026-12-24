package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.util.unitShown
import io.github.gustavotm7.obd.util.valueShown
import java.util.Locale

/**
 * OBD Mode 06 (on-board monitor test results, CAN format), Mode 05 (oxygen sensor tests on
 * K-line / older protocols) and Mode 09 (calibration IDs, CVNs, in-use performance counts).
 * All read-only. Pure decoding here; [ObdService] does the requests.
 */
object MonitorTests {

    // ------------------------------------------------------------------ Mode 06 (CAN)

    /** One test: the ECU's value and its own pass limits. */
    data class Test(
        val mid: Int,
        val tid: Int,
        val uasid: Int,
        val rawValue: Int,
        val rawMin: Int,
        val rawMax: Int,
    ) {
        private val signed get() = uasid >= 0x80
        private fun s(v: Int) = if (signed && v >= 0x8000) v - 0x10000 else v
        val scaling: Scaling? get() = SCALING[uasid]
        val value get() = scale(rawValue)
        val min get() = scale(rawMin)
        val max get() = scale(rawMax)
        val unit get() = scaling?.unit ?: ""

        /** Value and limits all zero: the test has not run since the codes were cleared (SAE J1979). */
        val ran: Boolean get() = rawValue != 0 || rawMin != 0 || rawMax != 0

        /** Judged on the raw numbers, so it holds even for an unknown unit. A test that did not run has neither passed nor failed. */
        val passed: Boolean get() = ran && s(rawValue) in s(rawMin)..s(rawMax)
        val failed: Boolean get() = ran && !passed

        /** For the log. */
        val outcome: String get() = if (passed) "ok" else if (ran) "FAIL" else "not run"

        /** Passed, but within 10 % of a limit. */
        val close: Boolean get() = passed && !informational && (margin ?: 1.0) < 0.10

        /**
         * How far inside the limits the value sits: 0 at a limit, 1 at the far end, negative
         * when it fails. Null when the limits leave no room (min = max).
         */
        val margin: Double?
            get() {
                val v = s(rawValue); val lo = s(rawMin); val hi = s(rawMax)
                if (hi <= lo) return null
                val span = (hi - lo).toDouble()
                return when {
                    // A lower limit of 0 on an unsigned value (counts, leak size, …) is not a limit to
                    // worry about: 0 is the best result. Only the distance to the upper limit counts.
                    !signed && rawMin == 0 -> (hi - v) / span
                    // Likewise an upper limit at the top of the range means only the lower one matters.
                    (!signed && rawMax == 0xFFFF) || (signed && rawMax == 0x7FFF) -> (v - lo) / span
                    else -> minOf(v - lo, hi - v) / span
                }
            }

        /** True when the limits are the full range, i.e. the ECU reports a value without a test. */
        val informational: Boolean get() = rawMin == 0 && (rawMax == 0xFFFF || rawMax == 0x7FFF)

        private fun scale(raw: Int): Double {
            val sc = scaling ?: return s(raw).toDouble()
            return s(raw) * sc.factor + sc.offset
        }

        val shownUnit get() = unitShown(unit)

        /** [x], one of the numbers above, as a person reads it; its unit is [shownUnit]. */
        fun fmt(x: Double): String {
            val f = (scaling?.factor ?: 1.0) * (valueShown(1.0, unit) - valueShown(0.0, unit))
            val digits = when {
                f >= 1 -> 0
                f >= 0.1 -> 1
                f >= 0.01 -> 2
                else -> 3
            }
            return "%.${digits}f".format(Locale.US, valueShown(x, unit))
        }

        /** "Minimum voltage in test: 0.20 V, limits 0.00–0.40". */
        fun limits(): String = "$tidName: ${fmt(value)} $shownUnit, limits ${fmt(min)}–${fmt(max)}".replace("  ", " ").replace(" ,", ",")

        val midName get() = midName(mid)
        val tidName get() = tidName(mid, tid)
    }

    data class Scaling(val factor: Double, val unit: String, val offset: Double = 0.0)

    /** SAE J1979 unit and scaling IDs (the common ones); signed versions are 0x80 + n. */
    val SCALING: Map<Int, Scaling> = buildMap {
        put(0x01, Scaling(1.0, "")); put(0x02, Scaling(0.1, "")); put(0x03, Scaling(0.01, "")); put(0x04, Scaling(0.001, ""))
        put(0x05, Scaling(0.0000305, "")); put(0x06, Scaling(0.000305, ""))
        put(0x07, Scaling(0.25, "rpm")); put(0x08, Scaling(0.01, "km/h")); put(0x09, Scaling(1.0, "km/h"))
        put(0x0A, Scaling(0.122, "mV")); put(0x0B, Scaling(0.001, "V")); put(0x0C, Scaling(0.01, "V"))
        put(0x0D, Scaling(0.00390625, "mA")); put(0x0E, Scaling(0.001, "A")); put(0x0F, Scaling(0.01, "A"))
        put(0x10, Scaling(1.0, "ms")); put(0x11, Scaling(100.0, "ms")); put(0x12, Scaling(1.0, "s"))
        put(0x13, Scaling(1.0, "mΩ")); put(0x14, Scaling(1.0, "Ω")); put(0x15, Scaling(1.0, "kΩ"))
        put(0x16, Scaling(0.1, "°C", -40.0)); put(0x17, Scaling(0.01, "kPa")); put(0x18, Scaling(0.0117, "kPa"))
        put(0x19, Scaling(0.079, "kPa")); put(0x1A, Scaling(1.0, "kPa")); put(0x1B, Scaling(10.0, "kPa"))
        put(0x1C, Scaling(0.01, "°")); put(0x1D, Scaling(0.5, "°")); put(0x1E, Scaling(0.0000305, "λ"))
        put(0x1F, Scaling(0.05, "AFR")); put(0x20, Scaling(0.0039062, "")); put(0x21, Scaling(1.0, "mHz"))
        put(0x22, Scaling(1.0, "Hz")); put(0x23, Scaling(1.0, "kHz")); put(0x24, Scaling(1.0, "counts"))
        put(0x25, Scaling(1.0, "km")); put(0x26, Scaling(0.1, "mV/ms")); put(0x27, Scaling(0.01, "g/s"))
        put(0x28, Scaling(1.0, "g/s")); put(0x29, Scaling(0.25, "Pa/s")); put(0x2A, Scaling(0.001, "kg/h"))
        put(0x2B, Scaling(1.0, "switches")); put(0x2C, Scaling(0.01, "g/cyl")); put(0x2D, Scaling(0.01, "mg/stroke"))
        put(0x2F, Scaling(0.01, "%")); put(0x30, Scaling(0.001526, "%")); put(0x31, Scaling(0.001, "L"))
        put(0x34, Scaling(1.0, "min")); put(0x35, Scaling(10.0, "ms")); put(0x36, Scaling(0.01, "g"))
        put(0x37, Scaling(0.1, "g")); put(0x38, Scaling(1.0, "g")); put(0x3A, Scaling(0.001, "g"))
        put(0x3C, Scaling(0.1, "µs")); put(0x3D, Scaling(0.01, "mA")); put(0x3F, Scaling(0.01, "L"))
        put(0x40, Scaling(1.0, "ppm"))
        // Signed
        put(0x81, Scaling(1.0, "")); put(0x82, Scaling(0.1, "")); put(0x83, Scaling(0.01, "")); put(0x84, Scaling(0.001, ""))
        put(0x85, Scaling(0.0000305, "")); put(0x86, Scaling(0.000305, ""))
        put(0x8A, Scaling(0.122, "mV")); put(0x8B, Scaling(0.001, "V")); put(0x8C, Scaling(0.01, "V"))
        put(0x8D, Scaling(0.00390625, "mA")); put(0x8E, Scaling(0.001, "A")); put(0x90, Scaling(1.0, "ms"))
        put(0x96, Scaling(0.1, "°C")); put(0x9C, Scaling(0.01, "°")); put(0x9D, Scaling(0.5, "°"))
        put(0xA8, Scaling(1.0, "g/s")); put(0xA9, Scaling(0.25, "Pa/s")); put(0xAF, Scaling(0.01, "%"))
        put(0xB0, Scaling(0.003052, "%")); put(0xFC, Scaling(0.01, "kPa")); put(0xFD, Scaling(0.001, "kPa"))
        put(0xFE, Scaling(0.25, "Pa"))
    }

    /** Monitor names from SAE J1979 (OBDMIDs). */
    fun midName(mid: Int): String = when (mid) {
        in 0x01..0x10 -> "O2 sensor B${(mid - 1) / 4 + 1}S${(mid - 1) % 4 + 1}"
        in 0x21..0x24 -> "Catalyst bank ${mid - 0x20}"
        in 0x31..0x34 -> "EGR bank ${mid - 0x30}"
        in 0x35..0x38 -> "VVT bank ${mid - 0x34}"
        0x39 -> "EVAP leak 0.150\" (3.8 mm)"
        0x3A -> "EVAP leak 0.090\" (2.3 mm)"
        0x3B -> "EVAP leak 0.040\" (1.0 mm)"
        0x3C -> "EVAP leak 0.020\" (0.5 mm)"
        0x3D -> "EVAP purge flow"
        in 0x41..0x50 -> "O2 sensor heater B${(mid - 0x41) / 4 + 1}S${(mid - 0x41) % 4 + 1}"
        in 0x61..0x64 -> "Heated catalyst bank ${mid - 0x60}"
        in 0x71..0x74 -> "Secondary air ${mid - 0x70}"
        in 0x81..0x84 -> "Fuel system bank ${mid - 0x80}"
        0x85, 0x86 -> "Boost pressure control bank ${mid - 0x84}"
        0x90, 0x91 -> "NOx adsorber bank ${mid - 0x8F}"
        0x98, 0x99 -> "NOx catalyst bank ${mid - 0x97}"
        0xA1 -> "Misfire (general)"
        in 0xA2..0xAD -> "Misfire cylinder ${mid - 0xA1}"
        0xB0, 0xB1 -> "PM filter bank ${mid - 0xAF}"
        else -> "Monitor %02X".format(mid)
    }

    /** Standard test IDs; 0x80 and above are the manufacturer's own. */
    fun tidName(mid: Int, tid: Int): String = when {
        mid in 0xA1..0xAD && tid == 0x0B -> "Misfires, average of last 10 drive cycles"
        mid in 0xA1..0xAD && tid == 0x0C -> "Misfires, current/last drive cycle"
        tid == 0x01 -> "Rich-to-lean threshold voltage"
        tid == 0x02 -> "Lean-to-rich threshold voltage"
        tid == 0x03 -> "Low voltage for switch time"
        tid == 0x04 -> "High voltage for switch time"
        tid == 0x05 -> "Rich-to-lean switch time"
        tid == 0x06 -> "Lean-to-rich switch time"
        tid == 0x07 -> "Minimum voltage in test"
        tid == 0x08 -> "Maximum voltage in test"
        tid == 0x09 -> "Time between transitions"
        tid == 0x0A -> "Sensor period"
        else -> "Test %02X (maker-defined)".format(tid)
    }

    /**
     * A reply to `06 MID` on CAN: 46, then 9-byte records MID TID UASID VALUE(2) MIN(2) MAX(2).
     */
    fun parse06(m: List<Int>): List<Test> {
        if (m.firstOrNull() != 0x46) return emptyList()
        return m.drop(1).chunked(9).filter { it.size == 9 }.map {
            Test(it[0], it[1], it[2], it[3] * 256 + it[4], it[5] * 256 + it[6], it[7] * 256 + it[8])
        }
    }

    /** Monitors that have at least one result that ran. */
    fun byMonitor(tests: List<Test>): Map<Int, List<Test>> = tests.groupBy { it.mid }.toSortedMap()

    // ------------------------------------------------------------------ Mode 05 (non-CAN O2)

    data class O2Test(val tid: Int, val sensor: Int, val value: Int, val min: Int?, val max: Int?) {
        /** Volts for TIDs 01–04, 07, 08; seconds for 05, 06 (0.004 s) and 09, 0A (0.04 s). */
        val scaled: Double get() = value * factor
        private val factor: Double get() = when (tid) {
            0x05, 0x06 -> 0.004
            0x09, 0x0A -> 0.04
            else -> 0.005
        }
        val unit: String get() = when (tid) { 0x05, 0x06, 0x09, 0x0A -> "s"; else -> "V" }
        val passed: Boolean? get() = if (min != null && max != null && (min != 0 || max != 0)) value in min..max else null
        val sensorName: String get() = "B${(sensor - 1) / 4 + 1}S${(sensor - 1) % 4 + 1}"
        fun scaledLimit(v: Int) = v * factor
    }

    /** A reply line to `05 TID SENSOR`: 45 TID SENSOR VALUE [MIN MAX]. */
    fun parse05(m: List<Int>): O2Test? {
        if (m.size < 4 || m[0] != 0x45) return null
        return O2Test(m[1], m[2], m[3], m.getOrNull(4), m.getOrNull(5))
    }

    // ------------------------------------------------------------------ Mode 09

    /** Calibration IDs from a 49 04 reply: 16 ASCII bytes each, padded with 00. */
    fun parseCalIds(m: List<Int>): List<String> {
        if (m.size < 3 || m[0] != 0x49 || m[1] != 0x04) return emptyList()
        return m.drop(3).chunked(16).map { c -> c.filter { it in 0x20..0x7E }.joinToString("") { it.toChar().toString() }.trim() }
            .filter { it.isNotEmpty() }
    }

    /** CVNs from a 49 06 reply: 4 bytes each, shown as hex. */
    fun parseCvns(m: List<Int>): List<String> {
        if (m.size < 3 || m[0] != 0x49 || m[1] != 0x06) return emptyList()
        return m.drop(3).chunked(4).filter { it.size == 4 }.map { c -> c.joinToString("") { "%02X".format(it) } }
    }

    /** ECU name from a 49 0A reply (20 ASCII bytes, e.g. "ECM-EngineControl"). */
    fun parseEcuName(m: List<Int>): String? {
        if (m.size < 3 || m[0] != 0x49 || m[1] != 0x0A) return null
        return m.drop(3).filter { it in 0x20..0x7E }.joinToString("") { it.toChar().toString() }.trim().ifEmpty { null }
    }

    /** One in-use performance ratio: how often a monitor completed vs how often it could have. */
    data class Ratio(val name: String, val completions: Int, val conditions: Int) {
        val ratio: Double? get() = if (conditions > 0) completions.toDouble() / conditions else null
    }

    /** In-use performance tracking (49 08, spark ignition). */
    data class Iupr(val obdCond: Int, val ignitions: Int, val ratios: List<Ratio>)

    private val IUPR_NAMES = listOf(
        "Catalyst B1", "Catalyst B2", "O2 sensor B1", "O2 sensor B2", "EGR / VVT",
        "Secondary air", "EVAP", "Secondary O2 B1", "Secondary O2 B2",
    )

    fun parseIupr(m: List<Int>): Iupr? {
        if (m.size < 7 || m[0] != 0x49 || m[1] != 0x08) return null
        val words = m.drop(3).chunked(2).filter { it.size == 2 }.map { it[0] * 256 + it[1] }
        if (words.size < 2) return null
        val ratios = words.drop(2).chunked(2).filter { it.size == 2 }.mapIndexedNotNull { i, (comp, cond) ->
            IUPR_NAMES.getOrNull(i)?.let { Ratio(it, comp, cond) }
        }.filter { it.conditions > 0 || it.completions > 0 }
        return Iupr(words[0], words[1], ratios)
    }

    /** Everything read in one go, for the screen and the report. */
    data class Report(
        val tests: List<Test> = emptyList(),
        val o2: List<O2Test> = emptyList(),
        val calIds: List<String> = emptyList(),
        val cvns: List<String> = emptyList(),
        val ecuName: String? = null,
        val iupr: Iupr? = null,
        val notes: List<String> = emptyList(),
    ) {
        val failed: List<Test> get() = tests.filter { it.failed }
        val close: List<Test> get() = tests.filter { it.close }
        val notRun: List<Test> get() = tests.filter { !it.ran }
    }
}
