package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.VehicleInfo
import java.util.Locale
import kotlin.math.abs

/** In display order, least important first: results are sorted most important first. */
enum class Severity { INFO, OK, WARN, BAD }

/** One conclusion of a workflow. */
data class Finding(val severity: Severity, val title: String, val detail: String = "")

private fun f1(v: Double) = "%.1f".format(Locale.US, v)
private fun f2(v: Double) = "%.2f".format(Locale.US, v)

/** Worst severity first: the verdict is the first finding. */
fun List<Finding>.sorted(): List<Finding> = sortedByDescending { it.severity.ordinal }

/**
 * Battery and charging, from the adapter's voltage at the OBD socket (ATRV). Thresholds are the
 * usual workshop rules for a 12 V lead-acid battery at about 20 °C.
 */
object BatteryAnalysis {
    fun evaluate(rest: Double?, crankMin: Double?, idle: Double?, loaded: Double?): List<Finding> {
        val out = mutableListOf<Finding>()
        rest?.let {
            out += when {
                it >= 12.6 -> Finding(Severity.OK, "Resting ${f2(it)} V: fully charged")
                it >= 12.4 -> Finding(Severity.INFO, "Resting ${f2(it)} V: about 75 % charged")
                it >= 12.0 -> Finding(Severity.WARN, "Resting ${f2(it)} V: about 50 % charged", "Charge the battery and retest before judging it.")
                else -> Finding(Severity.BAD, "Resting ${f2(it)} V: discharged", "Below 12.0 V the battery is flat or has a failed cell.")
            }
        }
        crankMin?.let {
            out += when {
                it >= 10.0 -> Finding(Severity.OK, "Cranking minimum ${f2(it)} V")
                it >= 9.6 -> Finding(Severity.WARN, "Cranking minimum ${f2(it)} V: marginal", "Healthy batteries stay above 10 V while cranking.")
                else -> Finding(Severity.BAD, "Cranking minimum ${f2(it)} V: weak", "Below 9.6 V: weak battery, poor connections, or a starter drawing too much current.")
            }
        }
        idle?.let {
            out += when {
                it > 15.0 -> Finding(Severity.BAD, "Charging ${f2(it)} V: too high", "Over 15 V: regulator fault, overcharging.")
                it >= 13.5 -> Finding(Severity.OK, "Charging ${f2(it)} V at idle")
                it >= 13.0 -> Finding(Severity.WARN, "Charging ${f2(it)} V at idle: low", "Expected 13.5–14.8 V. Check the alternator, belt and connections.")
                else -> Finding(Severity.BAD, "Charging ${f2(it)} V at idle: not charging", "The alternator is not charging.")
            }
        }
        if (loaded != null) {
            val drop = if (idle != null) idle - loaded else null
            out += when {
                loaded < 13.0 -> Finding(Severity.BAD, "Charging ${f2(loaded)} V with loads on: low", "The alternator cannot hold the electrical load.")
                drop != null && drop > 0.5 -> Finding(Severity.WARN, "Loads pull charging down ${f2(drop)} V", "More than 0.5 V: a weak alternator or a slipping belt.")
                else -> Finding(Severity.OK, "Charging ${f2(loaded)} V with loads on")
            }
        }
        out += Finding(Severity.INFO, "Measured at the OBD socket by the adapter", "Compare once with a multimeter on the battery posts: clone adapters can read 0.1–0.3 V off.")
        return out.sorted()
    }
}

/** Average trims in one condition. */
data class Trims(val stft: Double, val ltft: Double, val samples: Int) {
    val total get() = stft + ltft
}

/**
 * Fuel trim diagnosis for lean / rich codes (P0171–P0175). Positive trims mean the ECU is adding
 * fuel (the engine runs lean without it).
 */
object TrimAnalysis {
    private const val LIMIT = 10.0

    fun evaluate(idle: Trims?, cruise: Trims?): List<Finding> {
        val out = mutableListOf<Finding>()
        fun line(name: String, t: Trims) = "$name: STFT ${f1(t.stft)} %, LTFT ${f1(t.ltft)} %, total ${f1(t.total)} %"
        idle?.let { out += Finding(Severity.INFO, line("Idle", it)) }
        cruise?.let { out += Finding(Severity.INFO, line("2 500 rpm", it)) }
        if (idle == null || cruise == null) return out.sorted()
        val i = idle.total
        val c = cruise.total
        out += when {
            abs(i) <= LIMIT && abs(c) <= LIMIT -> Finding(Severity.OK, "Fuel trims normal", "Both within ±10 %.")
            i > LIMIT && c < i - 5 -> Finding(
                Severity.BAD, "Lean at idle, better at 2 500 rpm: unmetered air",
                "Typical of a vacuum leak, which matters most at idle. Smoke-test the intake: PCV hoses, brake booster line, " +
                    "intake gaskets, and on a turbo engine the diverter/blow-off valve and charge pipes.",
            )
            i > LIMIT && c > LIMIT -> Finding(
                Severity.BAD, "Lean at idle and at 2 500 rpm: fuel delivery or MAF",
                "Lean everywhere points to low fuel pressure (pump, filter, regulator), restricted injectors, or a MAF reading low.",
            )
            c > LIMIT -> Finding(
                Severity.BAD, "Lean mainly under load: fuel supply",
                "Check fuel pressure under load and the fuel pump; a dirty MAF can also read low at higher flow.",
            )
            i < -LIMIT || c < -LIMIT -> Finding(
                Severity.BAD, "Rich: the ECU is removing fuel",
                "Check for a leaking injector, high fuel pressure, a purge valve stuck open, a MAF reading high, or a slow O2 sensor.",
            )
            else -> Finding(Severity.WARN, "Trims slightly outside ±10 %", "Recheck after a longer warm-up.")
        }
        return out.sorted()
    }
}

/** Mode 06 misfire counts for one cylinder. */
data class MisfireCount(val cylinder: Int, val current: Int?, val average: Int?)

object MisfireAnalysis {
    /**
     * Mode 06 reply on CAN: 46, then records of 9 bytes: OBDMID, TID, unit, value (2), min (2),
     * max (2). OBDMID A2–AD are cylinders 1–12; TID 0B = average over the last 10 driving cycles,
     * 0C = current/last driving cycle.
     */
    fun parse(msg: List<Int>): List<MisfireCount> {
        if (msg.firstOrNull() != 0x46) return emptyList()
        val byCyl = LinkedHashMap<Int, Pair<Int?, Int?>>()
        msg.drop(1).chunked(9).filter { it.size == 9 }.forEach { r ->
            val mid = r[0]
            if (mid !in 0xA2..0xAD) return@forEach
            val cyl = mid - 0xA1
            val value = r[3] * 256 + r[4]
            val (cur, avg) = byCyl[cyl] ?: (null to null)
            byCyl[cyl] = when (r[1]) {
                0x0C -> value to avg
                0x0B -> cur to value
                else -> cur to avg
            }
        }
        return byCyl.map { (c, v) -> MisfireCount(c, v.first, v.second) }
    }

    /** The cylinder with the most misfires this cycle, if clearly above the others. */
    fun worst(counts: List<MisfireCount>): MisfireCount? {
        val withCounts = counts.filter { (it.current ?: 0) > 0 }
        val top = withCounts.maxByOrNull { it.current ?: 0 } ?: return null
        val second = withCounts.filter { it != top }.maxOfOrNull { it.current ?: 0 } ?: 0
        return top.takeIf { (it.current ?: 0) >= 5 && (it.current ?: 0) >= 2 * second }
    }

    fun evaluateBaseline(counts: List<MisfireCount>, codes: List<String>): List<Finding> {
        val out = mutableListOf<Finding>()
        val misfireCodes = codes.filter { it.startsWith("P030") }
        if (misfireCodes.isNotEmpty()) out += Finding(Severity.WARN, "Misfire codes: ${misfireCodes.joinToString()}")
        if (counts.isEmpty()) {
            out += Finding(Severity.INFO, "No Mode 06 misfire counters from this ECU", "Use the codes and the coil swap without counts.")
        } else {
            out += Finding(Severity.INFO, "Counts this cycle: " + counts.joinToString("  ") { "#${it.cylinder} ${it.current ?: "–"}" })
            val w = worst(counts)
            out += if (w != null) Finding(Severity.BAD, "Cylinder ${w.cylinder} misfires (${w.current} this cycle)")
            else if (counts.any { (it.current ?: 0) > 0 }) Finding(Severity.WARN, "Misfires spread over several cylinders", "Points to something common: fuel pressure, vacuum leak, ignition supply, or a mechanical cause.")
            else Finding(Severity.OK, "No misfires counted this cycle")
        }
        return out.sorted()
    }

    /** After moving the coil from [from] to [to]: did the misfire follow it? */
    fun evaluateSwap(from: Int, to: Int, after: List<MisfireCount>): List<Finding> {
        val atFrom = after.firstOrNull { it.cylinder == from }?.current ?: 0
        val atTo = after.firstOrNull { it.cylinder == to }?.current ?: 0
        val out = mutableListOf(Finding(Severity.INFO, "After the swap: #$from $atFrom, #$to $atTo"))
        out += when {
            atTo >= 5 && atTo > 2 * atFrom -> Finding(Severity.BAD, "The misfire moved to #$to with the coil: replace the coil")
            atFrom >= 5 && atFrom > 2 * atTo -> Finding(
                Severity.BAD, "The misfire stayed on #$from: not the coil",
                "Next: swap the spark plug, then check the injector (swap or noid light) and compression on #$from.",
            )
            atFrom + atTo < 5 -> Finding(Severity.WARN, "Too few misfires to tell", "Run longer or drive under load, then check again.")
            else -> Finding(Severity.WARN, "Misfires on both cylinders", "Inconclusive: check both coils and plugs.")
        }
        return out.sorted()
    }
}

/** What a used-car check found. */
data class PrePurchaseData(
    val vinEcu: String?,
    val vinExpected: String?,
    val moduleVins: List<Pair<String, String>>,
    /** Codes per system that was read; systems that did not answer are in [unread] instead. */
    val codesBySystem: Map<String, List<String>>,
    val milOn: Boolean?,
    val incompleteMonitors: List<String>,
    val distanceSinceClearKm: Int?,
    val warmupsSinceClear: Int?,
    val minutesSinceClear: Int?,
    val distanceWithMilKm: Int?,
    val batteryV: Double?,
    /** Mode 06 / 09 results, if read: failing monitor tests, ignition count, calibration. */
    val monitors: MonitorTests.Report? = null,
    /** Odometer typed in from the dash, km. */
    val dashKm: Int? = null,
    /** Odometer reported by the engine ECU (PID A6, cars from about 2019), km. */
    val ecuOdometerKm: Double? = null,
    val info: VehicleInfo? = null,
    /** Systems whose codes could not be read: never counted as clean. */
    val unread: List<String> = emptyList(),
    /** False when the readiness monitors could not be read. */
    val readinessRead: Boolean = true,
)

object PrePurchaseAnalysis {
    /**
     * Odometer checks that hold on any car: the dash against the engine ECU's own odometer, and
     * distances the ECU counted that cannot fit in the dash reading. Distances since a code clear
     * stop counting at 65 535 km, so only lower values are used.
     */
    fun odometerFindings(d: PrePurchaseData): List<Finding> {
        val out = mutableListOf<Finding>()
        val dash = d.dashKm
        val ecu = d.ecuOdometerKm
        if (dash != null && ecu != null) {
            val diff = Math.abs(dash - ecu)
            out += if (diff > maxOf(50.0, ecu * 0.01)) {
                Finding(
                    Severity.BAD, "Odometer mismatch: dash $dash km, engine ECU ${ecu.toLong()} km",
                    "A difference of ${diff.toLong()} km. The dash (or the cluster) may have been changed or wound back; ask for records.",
                )
            } else {
                Finding(Severity.OK, "Odometer matches the engine ECU", "Dash $dash km · ECU ${ecu.toLong()} km")
            }
        } else if (ecu != null) {
            out += Finding(Severity.INFO, "Engine ECU odometer: ${ecu.toLong()} km", "Compare it with the dash reading.")
        }
        if (dash != null) {
            val sinceClear = d.distanceSinceClearKm?.takeIf { it < 65535 }
            if (sinceClear != null && sinceClear > dash + 10) {
                out += Finding(
                    Severity.BAD, "Impossible: $sinceClear km since codes were cleared, but $dash km on the dash",
                    "The engine ECU counted more distance since its last code clear than the whole odometer shows: the odometer was wound back or replaced.",
                )
            }
            val withMil = d.distanceWithMilKm?.takeIf { it < 65535 }
            if (withMil != null && withMil > dash + 10) {
                out += Finding(
                    Severity.BAD, "Impossible: $withMil km driven with the check-engine light on, but $dash km on the dash",
                    "The odometer was wound back or replaced.",
                )
            }
            d.monitors?.iupr?.let { iu ->
                // Normal use is several km per engine start; far fewer with many starts is unusual.
                if (iu.ignitions >= 1000 && dash > 0 && dash.toDouble() / iu.ignitions < 2.0) {
                    out += Finding(
                        Severity.WARN, "${iu.ignitions} engine starts recorded for $dash km",
                        "Under 2 km per start. Possible with very short trips, but also a sign the odometer reads low. The counter itself resets with an ECU reset.",
                    )
                }
            }
        }
        if (dash == null && ecu == null) {
            out += Finding(Severity.INFO, "Odometer not checked", "Type the dash reading next time. Cars before about 2019 do not report the odometer over OBD-II; check service records and the cluster.")
        }
        return out
    }

    fun evaluate(d: PrePurchaseData): List<Finding> {
        val out = mutableListOf<Finding>()
        val exp = d.vinExpected?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        when {
            d.vinEcu == null -> out += Finding(Severity.WARN, "The engine ECU did not report a VIN")
            exp != null && exp.length != 17 -> out += Finding(Severity.WARN, "VIN not compared", "The VIN typed in has ${exp.length} characters instead of 17. Engine ECU: ${d.vinEcu}")
            exp != null && exp != d.vinEcu -> out += Finding(Severity.BAD, "VIN mismatch", "Car: $exp · engine ECU: ${d.vinEcu}. The ECU may have been swapped.")
            exp != null -> out += Finding(Severity.OK, "VIN matches the engine ECU", d.vinEcu)
            else -> out += Finding(Severity.INFO, "VIN from the engine ECU", d.vinEcu)
        }
        d.moduleVins.filter { (_, v) -> d.vinEcu != null && v.length == 17 && v != d.vinEcu }.forEach { (m, v) ->
            out += Finding(Severity.WARN, "$m reports a different VIN", "$v: the module may come from another car.")
        }

        val total = d.codesBySystem.values.sumOf { it.size }
        if (d.unread.isNotEmpty()) {
            out += Finding(
                Severity.WARN, "${d.unread.size} system(s) could not be read: ${d.unread.joinToString()}",
                "They may have codes. Check the ignition is on and run the check again before deciding.",
            )
        }
        if (total == 0 && d.unread.isEmpty()) out += Finding(Severity.OK, "No fault codes in the ${d.codesBySystem.size} system(s) read")
        else if (total > 0) out += Finding(Severity.BAD, "$total fault code(s)", d.codesBySystem.filter { it.value.isNotEmpty() }.entries.joinToString("; ") { "${it.key}: ${it.value.joinToString()}" })
        if (d.milOn == true) out += Finding(Severity.BAD, "Check-engine light is on")

        val recentKm = d.distanceSinceClearKm?.let { it < 200 } ?: false
        val recentWarm = d.warmupsSinceClear?.let { it < 10 } ?: false
        if (recentKm || recentWarm) {
            out += Finding(
                Severity.BAD, "Codes were cleared recently",
                listOfNotNull(
                    d.distanceSinceClearKm?.let { "$it km ago" },
                    d.warmupsSinceClear?.let { "$it warm-ups ago" },
                    d.minutesSinceClear?.let { "${it / 60} h ${it % 60} min of engine running ago" },
                ).joinToString(", ") + ". Ask why: a fault may have been hidden before the sale.",
            )
        } else if (d.distanceSinceClearKm != null) {
            out += Finding(Severity.OK, "Codes last cleared ${if (d.distanceSinceClearKm >= 65535) "65 535 km or more" else "${d.distanceSinceClearKm} km"} ago")
        }
        if (!d.readinessRead) {
            out += Finding(Severity.WARN, "Readiness could not be read", "The engine ECU did not answer, so a recent code clear cannot be ruled out. Run the check again.")
        } else if (d.incompleteMonitors.isNotEmpty()) {
            out += Finding(
                if (recentKm || recentWarm) Severity.BAD else Severity.WARN,
                "Readiness monitors not complete: ${d.incompleteMonitors.joinToString()}",
                "Normal shortly after a battery disconnect or a code clear; otherwise the car may not pass an emissions inspection.",
            )
        } else {
            out += Finding(Severity.OK, "All readiness monitors complete")
        }
        d.distanceWithMilKm?.takeIf { it > 0 }?.let { out += Finding(Severity.WARN, "Driven $it km with the check-engine light on") }
        d.batteryV?.let { if (it < 12.2) out += Finding(Severity.WARN, "Battery ${f2(it)} V with the engine off") }
        out += odometerFindings(d)
        d.monitors?.let { m ->
            m.failed.forEach { t ->
                out += Finding(Severity.BAD, "Monitor test failing: ${t.midName}", "${t.tidName}: ${t.fmt(t.value)} ${t.unit}, limits ${t.fmt(t.min)}–${t.fmt(t.max)}".replace("  ", " "))
            }
            m.close.forEach { t ->
                out += Finding(Severity.WARN, "Close to its limit: ${t.midName}", "${t.tidName}: ${t.fmt(t.value)} ${t.unit}, limits ${t.fmt(t.min)}–${t.fmt(t.max)}. May set a code soon.".replace("  ", " "))
            }
            m.iupr?.let { iu ->
                // The counters only reset with an ECU reset/reflash or a battery disconnect (and on some cars a code clear).
                if (iu.ignitions < 50 && (d.distanceSinceClearKm ?: Int.MAX_VALUE) > 1000) {
                    out += Finding(
                        Severity.WARN, "Monitor counters reset recently (${iu.ignitions} ignitions)",
                        "Yet codes were cleared ${d.distanceSinceClearKm} km ago: an ECU reset, reflash or battery work. Ask why.",
                    )
                } else if (iu.ignitions < 50) {
                    out += Finding(Severity.INFO, "Monitor counters: ${iu.ignitions} ignitions", "Consistent with the recent code clear.")
                }
            }
            if (m.calIds.isNotEmpty()) {
                out += Finding(
                    Severity.INFO, "ECU calibration ${m.calIds.joinToString()}" + (m.cvns.firstOrNull()?.let { " · CVN $it" } ?: ""),
                    "Compare with another car of the same model: a different CVN for the same calibration means modified software.",
                )
            }
        }
        return out.sorted()
    }
}
