package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
import io.github.gustavotm7.obd.vin.Nhtsa
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Everything a report can show; any part may be missing. */
data class ReportInput(
    val title: String,
    val createdMs: Long,
    val profileName: String,
    val appVersion: String = "",
    val vinEcu: String? = null,
    val vinPlate: String? = null,
    val dashKm: Int? = null,
    val info: VehicleInfo? = null,
    val protocol: String? = null,
    val adapter: String? = null,
    val batteryV: Double? = null,
    val readiness: Readiness? = null,
    val distanceSinceClearKm: Int? = null,
    val engine: EngineCodes? = null,
    val modules: List<ModuleInfo> = emptyList(),
    val monitors: MonitorTests.Report? = null,
    /** Pre-purchase verdict, worst first. Empty for a plain health report. */
    val findings: List<Finding> = emptyList(),
    val recalls: List<Nhtsa.Recall>? = null,
    /** Read from the demo or a replay: the report says so first. */
    val simulated: Boolean = false,
)

/** One block of a report section. */
sealed interface Line {
    data class Kv(val key: String, val value: String, val severity: Severity? = null) : Line
    data class Para(val text: String, val severity: Severity? = null, val small: Boolean = false) : Line
    data class Item(val severity: Severity, val title: String, val detail: String = "") : Line
    data class Code(val code: String, val description: String, val tags: List<String>, val severity: Severity) : Line
}

data class Section(val title: String, val lines: List<Line>)

/**
 * Builds the sections of an inspection report from what the app read. Used for the PDF and the
 * plain-text share; no Android dependencies, so it is unit-tested.
 */
object InspectionReport {
    private fun f0(v: Double) = "%,.0f".format(Locale.US, v)

    fun sections(r: ReportInput): List<Section> = listOfNotNull(
        if (r.simulated) Section("Demo data", listOf(Line.Item(Severity.WARN, "Not a real car", "Made with the demo adapter or a replay."))) else null,
        summary(r), vehicle(r), codes(r), readiness(r), monitors(r), recalls(r),
    )

    private fun summary(r: ReportInput): Section {
        if (r.findings.isNotEmpty()) return Section("Verdict", r.findings.map { Line.Item(it.severity, it.title, it.detail) })
        val engineCount = r.engine?.all?.size ?: 0
        val moduleCount = r.modules.sumOf { it.codes?.codes?.size ?: 0 }
        val total = engineCount + moduleCount
        val unread = (if (r.engine?.storedRead == false) 1 else 0) + r.modules.count { it.codes?.ok != true && !it.obdEcu }
        val systems = (if (engineCount > 0) 1 else 0) + r.modules.count { (it.codes?.codes?.size ?: 0) > 0 }
        val line = when {
            r.engine == null && r.modules.isEmpty() -> Line.Para("Nothing read yet.", Severity.INFO)
            total == 0 && unread > 0 -> Line.Item(Severity.WARN, "No fault codes found, but $unread system(s) could not be read", "They are listed under Fault codes.")
            total == 0 -> Line.Item(Severity.OK, "No fault codes", "Engine and ${r.modules.size} module(s) read.")
            else -> Line.Item(Severity.BAD, "$total fault code(s) in $systems system(s)", "Engine and ${r.modules.size} module(s) read.")
        }
        val mil = r.readiness?.let { if (it.milOn) Line.Item(Severity.BAD, "Check-engine light is on") else null }
        return Section("Summary", listOfNotNull(line, mil))
    }

    private fun vehicle(r: ReportInput): Section {
        val vin = r.vinEcu
        val lines = mutableListOf<Line>()
        lines += Line.Kv("Profile", r.profileName)
        vin?.let { v ->
            Makes.brand(v).takeIf { it != Brand.OTHER }?.let { lines += Line.Kv("Make", it.label) }
            ObdService.modelYear(v)?.let { lines += Line.Kv("Model year", it.toString()) }
            lines += Line.Kv("VIN (engine ECU)", v)
        }
        r.vinPlate?.takeIf { it.isNotBlank() }?.let { p ->
            val sev = when { vin == null -> null; p.equals(vin, true) -> Severity.OK; else -> Severity.BAD }
            lines += Line.Kv("VIN (on the car)", p + when (sev) { Severity.OK -> "  ✓ matches"; Severity.BAD -> "  ≠ engine ECU"; else -> "" }, sev)
        }
        // Modules that store a VIN: list the ones that differ, count the ones that match.
        val moduleVins = r.modules.mapNotNull { m -> m.ident.firstOrNull { it.label == "VIN" }?.text?.takeIf { it.length == 17 }?.let { m to it } }
        moduleVins.filter { (_, mv) -> vin != null && mv != vin }.forEach { (m, mv) ->
            lines += Line.Kv("VIN (${m.name})", "$mv  ≠ engine ECU", Severity.WARN)
        }
        val matching = moduleVins.count { (_, mv) -> vin == null || mv == vin }
        if (matching > 0) lines += Line.Kv("VIN in modules", "matches in $matching module(s)", Severity.OK)
        r.dashKm?.let { lines += Line.Kv("Odometer (dash)", "${f0(it.toDouble())} km") }
        r.info?.odometerKm?.let { lines += Line.Kv("Odometer (engine ECU)", "${f0(it)} km") }
        r.distanceSinceClearKm?.let { lines += Line.Kv("Since codes cleared", if (it >= 65535) "65,535 km or more" else "${f0(it.toDouble())} km") }
        r.info?.obdStandard?.let { lines += Line.Kv("OBD standard", it) }
        r.info?.fuelType?.let { lines += Line.Kv("Fuel", it) }
        r.protocol?.let { lines += Line.Kv("Protocol", it) }
        r.batteryV?.let { lines += Line.Kv("Battery", "%.2f V".format(Locale.US, it), if (it < 12.2) Severity.WARN else null) }
        r.adapter?.let { lines += Line.Kv("Adapter", it) }
        return Section("Vehicle", lines)
    }

    private fun codeLine(d: Dtc, kind: String?): Line.Code {
        val desc = (d.description ?: DtcDescriptions.structure(d.code)) +
            (DtcDescriptions.failureType(d.failureType)?.let { " · $it" } ?: "")
        val tags = listOfNotNull(kind) + d.chips
        val sev = when {
            kind == "Pending" -> Severity.WARN
            d.chips.any { it == "Active" || it == "Confirmed" || it == "Stored" } || kind == "Stored" || kind == "Permanent" -> Severity.BAD
            else -> Severity.WARN
        }
        return Line.Code(d.code + (d.failureType?.let { "-%02X".format(it) } ?: ""), desc, tags, sev)
    }

    private fun codes(r: ReportInput): Section? {
        if (r.engine == null && r.modules.isEmpty()) return null
        val lines = mutableListOf<Line>()
        val clean = mutableListOf<String>()
        r.engine?.let { e ->
            val rows = e.stored.map { codeLine(it, "Stored") } + e.pending.map { codeLine(it, "Pending") } + e.permanent.map { codeLine(it, "Permanent") }
            if (!e.storedRead) lines += Line.Item(Severity.WARN, "Engine: codes could not be read", "An empty list here does not mean there are none.")
            if (rows.isEmpty()) { if (e.storedRead) clean += "Engine" } else { lines += Line.Para("Engine (OBD-II)", small = false); lines += rows }
            e.others.forEach { o ->
                val orows = o.stored.map { codeLine(it, "Stored") } + o.pending.map { codeLine(it, "Pending") } + o.permanent.map { codeLine(it, "Permanent") }
                if (orows.isEmpty()) clean += o.name else { lines += Line.Para("${o.name} (OBD-II, ${o.ecu})"); lines += orows }
            }
        }
        r.modules.forEach { m ->
            val c = m.codes
            when {
                (c == null || !c.ok) && m.obdEcu -> Unit // its codes were read over OBD-II, above
                c == null || !c.ok -> lines += Line.Item(Severity.WARN, "${m.name} (${m.req}): codes could not be read", c?.message ?: "no reply")
                c.codes.isEmpty() -> clean += m.name
                else -> {
                    lines += Line.Para("${m.name} (${m.req}/${m.resp}${m.protocol?.let { ", $it" } ?: ""})")
                    lines += c.codes.map { codeLine(it, null) }
                }
            }
        }
        if (clean.isNotEmpty()) lines += Line.Item(Severity.OK, "No codes: " + clean.joinToString(", "))
        return Section("Fault codes", lines)
    }

    private fun readiness(r: ReportInput): Section? {
        val rd = r.readiness ?: return null
        val lines = mutableListOf<Line>()
        lines += Line.Kv("Check-engine light", if (rd.milOn) "ON" else "off", if (rd.milOn) Severity.BAD else Severity.OK)
        val done = rd.monitors.filter { it.complete }.map { it.name }
        lines += Line.Kv("Complete", done.joinToString().ifEmpty { "none" })
        lines += Line.Kv("Not complete", rd.incomplete.joinToString().ifEmpty { "none" }, if (rd.incomplete.isEmpty()) Severity.OK else Severity.WARN)
        return Section("Emissions readiness", lines)
    }

    private fun monitors(r: ReportInput): Section? {
        val m = r.monitors ?: return null
        val lines = mutableListOf<Line>()
        if (m.tests.isNotEmpty() || m.o2.isNotEmpty()) {
            lines += when {
                m.failed.isNotEmpty() -> Line.Item(Severity.BAD, "${m.failed.size} self-test(s) failing")
                m.close.isNotEmpty() -> Line.Item(Severity.WARN, "All passing, ${m.close.size} close to a limit")
                else -> Line.Item(Severity.OK, "All ${m.tests.size + m.o2.size} self-test results within limits")
            }
            (m.failed + m.close).forEach { t ->
                lines += Line.Item(
                    if (t.passed) Severity.WARN else Severity.BAD, "${t.midName}: ${t.tidName}",
                    "${t.fmt(t.value)} ${t.unit}, limits ${t.fmt(t.min)}–${t.fmt(t.max)}".replace("  ", " "),
                )
            }
        }
        m.ecuName?.let { lines += Line.Kv("ECU", it) }
        m.calIds.forEach { lines += Line.Kv("Calibration ID", it) }
        m.cvns.forEach { lines += Line.Kv("CVN", it) }
        m.iupr?.let { lines += Line.Kv("Engine starts counted", "${it.ignitions}") }
        return if (lines.isEmpty()) null else Section("Self-tests and software", lines)
    }

    private fun recalls(r: ReportInput): Section? {
        val rs = r.recalls ?: return null
        if (rs.isEmpty()) return Section("Recalls (NHTSA)", listOf(Line.Item(Severity.OK, "No recalls listed for this make, model and year")))
        return Section(
            "Recalls (NHTSA)",
            rs.map { Line.Item(Severity.WARN, "${it.campaign} · ${it.component}", it.summary) } +
                Line.Para("Listed by make, model and year: a dealer can say whether this VIN still needs each one.", small = true),
        )
    }

    fun dateText(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

    /** The same report as plain text, for messaging apps. */
    fun text(r: ReportInput): String = buildString {
        appendLine("${r.title} — OBD Bench")
        appendLine(dateText(r.createdMs))
        for (s in sections(r)) {
            appendLine()
            appendLine(s.title.uppercase())
            for (l in s.lines) when (l) {
                is Line.Kv -> appendLine("- ${l.key}: ${l.value}")
                is Line.Para -> appendLine(l.text)
                is Line.Item -> appendLine("[${l.severity.name}] ${l.title}" + if (l.detail.isNotEmpty()) " — ${l.detail}" else "")
                is Line.Code -> appendLine("  ${l.code}  ${l.description}" + if (l.tags.isNotEmpty()) " (${l.tags.joinToString()})" else "")
            }
        }
        appendLine()
        appendLine(DISCLAIMER)
    }

    const val DISCLAIMER = "Read-only electronic scan with an OBD-II adapter. It does not replace a mechanical inspection, " +
        "and modules that did not answer are not covered."
}
