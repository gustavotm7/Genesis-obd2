package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.diag.ClearedCodes
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.util.distanceShown
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import io.github.gustavotm7.obd.workflows.sorted
import java.util.Locale
import kotlin.math.abs

/** Everything a report is made from. Any part may be missing. */
data class InspectionData(
    val vinEcu: String? = null,
    /** VIN from the windshield, a door sticker or typed in. */
    val vinOnCar: String? = null,
    /** Odometer typed in from the dash, km. */
    val dashKm: Int? = null,
    val ecus: List<Ecu> = emptyList(),
    /** Why only the engine and what answers with it could be read: an old car, or an adapter that cannot do more. */
    val onlyEngine: String? = null,
    val readiness: Readiness? = null,
    val distanceSinceClearKm: Int? = null,
    val warmupsSinceClear: Int? = null,
    val minutesSinceClear: Int? = null,
    val distanceWithMilKm: Int? = null,
    val batteryV: Double? = null,
    /** Mode 06 / 09 results: failing monitor tests, ignition count, calibration. */
    val monitors: MonitorTests.Report? = null,
    /** They were asked for, and the replies could not be read. */
    val monitorsUnread: Boolean = false,
    /** Includes the engine ECU's own odometer (PID A6, cars from about 2019). */
    val info: VehicleInfo? = null,
    /** Codes cleared with this app, and what became of them. */
    val cleared: ClearedCodes.Result? = null,
) {
    val withCodes: List<Ecu> get() = ecus.filter { it.codes.isNotEmpty() }
    val codeCount: Int get() = ecus.sumOf { it.codes.size }

    /** On this car, but without an answer about codes: never counted as clean. */
    val unread: List<Ecu>
        get() = ecus.filter { it.state == Ecu.State.UNREAD || (it.state == Ecu.State.UNKNOWN && (it.address != null || it.obd)) }

    /** VINs that modules store, where they give a whole one. */
    val moduleVins: List<Pair<Ecu, String>>
        get() = ecus.mapNotNull { e -> e.module?.ident?.firstOrNull { it.label == "VIN" }?.text?.takeIf { it.length == 17 }?.let { e to it } }
}

/** What the data means, for someone who repairs the car or thinks about buying it. */
object Inspection {
    /** The headline: how many codes, where, and whether every ECU could be asked. */
    fun codes(d: InspectionData): Finding {
        val read = d.ecus.count { it.state == Ecu.State.READ }
        return when {
            d.codeCount > 0 -> Finding(
                Severity.BAD, "${plural(d.codeCount, "code")} in ${plural(d.withCodes.size, "ECU")}",
                d.withCodes.joinToString("; ") { e -> "${e.name}: ${e.codes.joinToString { it.dtc.code }}" },
            )
            read == 0 -> Finding(Severity.WARN, "No ECU could be read")
            d.unread.isNotEmpty() || d.onlyEngine != null -> Finding(Severity.WARN, "No codes found, but not everything could be read")
            else -> Finding(Severity.OK, "No codes in the ${plural(read, "ECU")} read")
        }
    }

    fun evaluate(d: InspectionData): List<Finding> {
        val out = mutableListOf(codes(d))
        // Where only the engine can be reached, that is said once, below.
        val unread = if (d.onlyEngine == null) d.unread else d.unread.filter { it.obd }
        if (unread.isNotEmpty()) {
            out += Finding(
                Severity.WARN, "Could not be read: ${unread.joinToString { it.name }}",
                "They may have codes. Check that the ignition is on and read them again before deciding.",
            )
        }
        d.onlyEngine?.let { out += Finding(Severity.WARN, "ABS, airbag and the other ECUs were not read", it) }
        out += sinceClearing(d)
        out += vin(d)
        if (d.readiness?.milOn == true) out += Finding(Severity.BAD, "Check-engine light is on")

        val recent = (d.distanceSinceClearKm?.let { it < 200 } ?: false) || (d.warmupsSinceClear?.let { it < 10 } ?: false)
        if (recent) {
            out += Finding(
                Severity.BAD, "Codes were cleared recently",
                listOfNotNull(
                    d.distanceSinceClearKm?.let { "${distanceShown(it.toDouble())} ago" },
                    d.warmupsSinceClear?.let { "$it warm-ups ago" },
                    d.minutesSinceClear?.let { "${it / 60} h ${it % 60} min of engine running ago" },
                ).joinToString(", ") + ". Ask why: a fault may have been hidden before a sale.",
            )
        } else if (d.distanceSinceClearKm != null) {
            out += Finding(Severity.OK, "Codes last cleared ${distanceShown(d.distanceSinceClearKm.toDouble())}${if (d.distanceSinceClearKm >= 65535) " or more" else ""} ago")
        }
        val r = d.readiness
        out += when {
            r == null -> Finding(Severity.WARN, "Readiness could not be read", "The engine ECU did not answer, so a recent code clear cannot be ruled out.")
            r.incomplete.isNotEmpty() -> Finding(
                if (recent) Severity.BAD else Severity.WARN,
                "Readiness monitors not complete: ${r.incomplete.joinToString()}",
                "Normal shortly after a battery disconnect or a code clear; otherwise the car may not pass an emissions inspection.",
            )
            else -> Finding(Severity.OK, "All readiness monitors complete")
        }
        d.distanceWithMilKm?.takeIf { it > 0 }?.let { out += Finding(Severity.WARN, "Driven ${distanceShown(it.toDouble())} with the check-engine light on") }
        d.batteryV?.takeIf { it < 12.2 }?.let {
            out += Finding(Severity.WARN, "Battery at ${"%.1f".format(Locale.US, it)} V", "Engine off: about half charged or less. Engine running: it is not being charged. Tools → Battery tells more.")
        }
        out += odometer(d)
        out += monitors(d)
        return out.sorted()
    }

    private fun vin(d: InspectionData): List<Finding> {
        val out = mutableListOf<Finding>()
        val onCar = d.vinOnCar?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        out += when {
            d.vinEcu == null -> Finding(Severity.WARN, "No VIN was read from the engine ECU")
            onCar == null -> Finding(Severity.INFO, "VIN from the engine ECU", d.vinEcu)
            onCar.length != 17 -> Finding(Severity.WARN, "VIN not compared", "The VIN typed in has ${onCar.length} characters instead of 17. Engine ECU: ${d.vinEcu}")
            onCar != d.vinEcu -> Finding(Severity.BAD, "VIN mismatch", "Car: $onCar · engine ECU: ${d.vinEcu}. The ECU may have been swapped.")
            else -> Finding(Severity.OK, "VIN matches the engine ECU", d.vinEcu)
        }
        d.moduleVins.filter { (_, v) -> d.vinEcu != null && v != d.vinEcu }.forEach { (e, v) ->
            out += Finding(Severity.WARN, "${e.name} reports a different VIN", "$v: the module may come from another car.")
        }
        return out
    }

    private fun sinceClearing(d: InspectionData): List<Finding> {
        val c = d.cleared ?: return emptyList()
        val out = mutableListOf<Finding>()
        c.back.forEach { (ecu, codes) -> out += Finding(Severity.BAD, "$ecu: ${codes.joinToString()} came back after clearing", "The fault is still there, or it has a second cause.") }
        c.new.forEach { (ecu, codes) -> out += Finding(Severity.WARN, "$ecu: ${codes.joinToString()} is new since clearing") }
        if (c.gone > 0 && c.back.isEmpty()) out += Finding(Severity.OK, "${plural(c.gone, "cleared code")} did not come back")
        return out
    }

    /**
     * Odometer checks that hold on any car: the dash against the engine ECU's own odometer, and
     * distances the ECU counted that cannot fit in the dash reading. Distances since a code clear
     * stop counting at 65,535 km, so only lower values are used.
     */
    fun odometer(d: InspectionData): List<Finding> {
        val out = mutableListOf<Finding>()
        fun km(v: Number) = distanceShown(v.toDouble())
        val dash = d.dashKm
        val ecu = d.info?.odometerKm
        if (dash != null && ecu != null) {
            val diff = abs(dash - ecu)
            out += if (diff > maxOf(50.0, ecu * 0.01)) {
                Finding(
                    Severity.BAD, "Odometer mismatch: dash ${km(dash)}, engine ECU ${km(ecu)}",
                    "A difference of ${km(diff)}. The dash (or the cluster) may have been changed or wound back; ask for records.",
                )
            } else {
                Finding(Severity.OK, "Odometer matches the engine ECU", "Dash ${km(dash)} · ECU ${km(ecu)}")
            }
        } else if (ecu != null) {
            out += Finding(Severity.INFO, "Engine ECU odometer: ${km(ecu)}", "Compare it with the dash reading.")
        }
        if (dash != null) {
            val sinceClear = d.distanceSinceClearKm?.takeIf { it < 65535 }
            if (sinceClear != null && sinceClear > dash + 10) {
                out += Finding(
                    Severity.BAD, "Impossible: ${km(sinceClear)} since codes were cleared, but ${km(dash)} on the dash",
                    "The engine ECU counted more distance since its last code clear than the whole odometer shows: the odometer was wound back or replaced.",
                )
            }
            val withMil = d.distanceWithMilKm?.takeIf { it < 65535 }
            if (withMil != null && withMil > dash + 10) {
                out += Finding(
                    Severity.BAD, "Impossible: ${km(withMil)} driven with the check-engine light on, but ${km(dash)} on the dash",
                    "The odometer was wound back or replaced.",
                )
            }
            d.monitors?.iupr?.let { iu ->
                // Normal use is several km per engine start; far fewer with many starts is unusual.
                if (iu.ignitions >= 1000 && dash > 0 && dash.toDouble() / iu.ignitions < 2.0) {
                    out += Finding(
                        Severity.WARN, "${iu.ignitions} engine starts recorded for ${km(dash)}",
                        "Under ${shown(2.0, "km", 1)} per start. Possible with very short trips, but also a sign the odometer reads low. The counter itself resets with an ECU reset.",
                    )
                }
            }
        }
        if (dash == null && ecu == null) {
            out += Finding(Severity.INFO, "Odometer not checked", "Cars before about 2019 do not report it over OBD-II. With the dash reading, the app checks it against the distances the ECU counted.")
        }
        return out
    }

    private fun monitors(d: InspectionData): List<Finding> {
        val m = d.monitors ?: return if (d.monitorsUnread) listOf(Finding(Severity.WARN, "The ECU's own test results could not be read")) else emptyList()
        val out = mutableListOf<Finding>()
        m.failed.forEach { out += Finding(Severity.BAD, "Monitor test failing: ${it.midName}", it.limits()) }
        m.close.forEach { out += Finding(Severity.WARN, "Close to its limit: ${it.midName}", it.limits() + ". May set a code soon.") }
        if (m.notRun.isNotEmpty()) {
            out += Finding(Severity.INFO, "${plural(m.notRun.size, "self-test")} of ${m.tests.size} not run since the last code clear", "They say nothing yet.")
        }
        m.iupr?.let { iu ->
            // The counters only reset with an ECU reset/reflash or a battery disconnect (and on some cars a code clear).
            if (iu.ignitions < 50 && (d.distanceSinceClearKm ?: Int.MAX_VALUE) > 1000) {
                out += Finding(
                    Severity.WARN, "Monitor counters reset recently (${iu.ignitions} ignitions)",
                    "Yet codes were cleared ${distanceShown((d.distanceSinceClearKm ?: 0).toDouble())} ago: an ECU reset, reflash or battery work. Ask why.",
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
        return out
    }
}
