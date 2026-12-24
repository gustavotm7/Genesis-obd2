package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.util.distanceShown
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
import io.github.gustavotm7.obd.vin.Nhtsa
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A report: what was read, what it means, and how it was read. */
data class ReportInput(
    val createdMs: Long,
    val profileName: String,
    val data: InspectionData,
    /** Worst first. */
    val findings: List<Finding> = Inspection.evaluate(data),
    val appVersion: String = "",
    val protocol: String? = null,
    val adapter: String? = null,
    val recalls: List<Nhtsa.Recall>? = null,
    /** Read from the demo or a replay: the report says so first. */
    val simulated: Boolean = false,
) {
    val title: String get() = "Vehicle report"
}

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
        Section("Verdict", r.findings.map { Line.Item(it.severity, it.title, it.detail) }),
        vehicle(r), codes(r.data), readiness(r.data), monitors(r.data), parts(r.data), recalls(r),
    )

    private fun vehicle(r: ReportInput): Section {
        val d = r.data
        val vin = d.vinEcu
        val lines = mutableListOf<Line>()
        lines += Line.Kv("Profile", r.profileName)
        vin?.let { v ->
            Makes.brand(v).takeIf { it != Brand.OTHER }?.let { lines += Line.Kv("Make", it.label) }
            ObdService.modelYear(v)?.let { lines += Line.Kv("Model year", it.toString()) }
            lines += Line.Kv("VIN (engine ECU)", v)
        }
        d.vinOnCar?.takeIf { it.isNotBlank() }?.let { p ->
            val sev = when { vin == null -> null; p.equals(vin, true) -> Severity.OK; else -> Severity.BAD }
            lines += Line.Kv("VIN (on the car)", p + when (sev) { Severity.OK -> "  ✓ matches"; Severity.BAD -> "  ≠ engine ECU"; else -> "" }, sev)
        }
        // Modules that store a VIN: list the ones that differ, count the ones that match.
        d.moduleVins.filter { (_, mv) -> vin != null && mv != vin }.forEach { (e, mv) ->
            lines += Line.Kv("VIN (${e.name})", "$mv  ≠ engine ECU", Severity.WARN)
        }
        val matching = d.moduleVins.count { (_, mv) -> vin == null || mv == vin }
        if (matching > 0) lines += Line.Kv("VIN in modules", "matches in $matching", Severity.OK)
        d.dashKm?.let { lines += Line.Kv("Odometer (dash)", distanceShown(it.toDouble())) }
        d.info?.odometerKm?.let { lines += Line.Kv("Odometer (engine ECU)", distanceShown(it)) }
        d.distanceSinceClearKm?.let { lines += Line.Kv("Since codes cleared", distanceShown(it.toDouble()) + if (it >= 65535) " or more" else "") }
        d.info?.obdStandard?.let { lines += Line.Kv("OBD standard", it) }
        d.info?.fuelType?.let { lines += Line.Kv("Fuel", it) }
        r.protocol?.let { lines += Line.Kv("Protocol", it) }
        d.batteryV?.let { lines += Line.Kv("Battery", "%.2f V".format(Locale.US, it), if (it < 12.2) Severity.WARN else null) }
        r.adapter?.let { lines += Line.Kv("Adapter", it) }
        return Section("Vehicle", lines)
    }

    private fun codeLine(f: Ecu.Found): Line.Code {
        val d = f.dtc
        val desc = (d.description ?: DtcDescriptions.structure(d.code)) +
            (DtcDescriptions.failureType(d.failureType)?.let { " · $it" } ?: "")
        val sev = if (f.tags.any { it in setOf("Active", "Confirmed", "Stored", Ecu.PERMANENT) }) Severity.BAD else Severity.WARN
        return Line.Code(d.code + (d.failureType?.let { "-%02X".format(it) } ?: ""), desc, f.tags, sev)
    }

    private fun address(e: Ecu) = listOfNotNull(e.address?.let { "${it.req}/${it.resp}" }, e.module?.protocol).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }

    private fun codes(d: InspectionData): Section? {
        if (d.ecus.none { it.state == Ecu.State.READ || it.state == Ecu.State.UNREAD }) return null
        val lines = mutableListOf<Line>()
        d.withCodes.forEach { e ->
            lines += Line.Para(e.name + address(e))
            lines += e.codes.map(::codeLine)
        }
        d.unread.forEach { e -> lines += Line.Item(Severity.WARN, "${e.name}${address(e)}: codes could not be read", e.problem ?: "not asked") }
        val clean = d.ecus.filter { it.state == Ecu.State.READ && it.codes.isEmpty() }
        if (clean.isNotEmpty()) lines += Line.Item(Severity.OK, "No codes: " + clean.joinToString { it.name })
        return Section("Fault codes", lines)
    }

    private fun readiness(d: InspectionData): Section? {
        val rd = d.readiness ?: return null
        val lines = mutableListOf<Line>()
        lines += Line.Kv("Check-engine light", if (rd.milOn) "ON" else "off", if (rd.milOn) Severity.BAD else Severity.OK)
        val done = rd.monitors.filter { it.complete }.map { it.name }
        lines += Line.Kv("Complete", done.joinToString().ifEmpty { "none" })
        lines += Line.Kv("Not complete", rd.incomplete.joinToString().ifEmpty { "none" }, if (rd.incomplete.isEmpty()) Severity.OK else Severity.WARN)
        return Section("Emissions readiness", lines)
    }

    private fun monitors(d: InspectionData): Section? {
        val m = d.monitors ?: return null
        val lines = mutableListOf<Line>()
        if (m.tests.isNotEmpty() || m.o2.isNotEmpty()) {
            val ran = m.tests.size - m.notRun.size + m.o2.size
            lines += when {
                m.failed.isNotEmpty() -> Line.Item(Severity.BAD, "${plural(m.failed.size, "self-test")} failing")
                m.close.isNotEmpty() -> Line.Item(Severity.WARN, "None failing, ${m.close.size} close to a limit")
                ran == 0 -> Line.Item(Severity.WARN, "No self-test has run since the last code clear")
                else -> Line.Item(Severity.OK, "All $ran self-test results within limits")
            }
            if (m.notRun.isNotEmpty() && ran > 0) lines += Line.Item(Severity.INFO, "${m.notRun.size} not run since the last code clear")
            (m.failed + m.close).forEach { t ->
                lines += Line.Item(
                    if (t.passed) Severity.WARN else Severity.BAD, "${t.midName}: ${t.tidName}",
                    "${t.fmt(t.value)} ${t.shownUnit}, limits ${t.fmt(t.min)}–${t.fmt(t.max)}".replace("  ", " "),
                )
            }
        }
        m.ecuName?.let { lines += Line.Kv("ECU", it) }
        m.calIds.forEach { lines += Line.Kv("Calibration ID", it) }
        m.cvns.forEach { lines += Line.Kv("CVN", it) }
        m.iupr?.let { lines += Line.Kv("Engine starts counted", "${it.ignitions}") }
        return if (lines.isEmpty()) null else Section("Self-tests and software", lines)
    }

    /** Part numbers and software of the modules that give them: a replaced module shows here. */
    private fun parts(d: InspectionData): Section? {
        val lines = d.ecus.mapNotNull { e ->
            val text = e.module?.ident.orEmpty().filter { it.label != "VIN" && it.label != "System name" }.joinToString(" · ") { it.text }
            if (text.isEmpty()) null else Line.Kv(e.name + (e.address?.let { " (${it.req})" } ?: ""), text)
        }
        return if (lines.isEmpty()) null else Section("Part numbers", lines)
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
