package io.github.gustavotm7.obd.control

import android.content.Context
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.elm.AdapterInfo
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.fileStamp
import io.github.gustavotm7.obd.report.PdfReport
import io.github.gustavotm7.obd.report.ReportInput
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Collects what was read into a report, and writes it as a PDF. */
class ReportController(
    private val g: AppGraph,
    private val context: Context,
    private val diag: DiagnosticsController,
    private val vinLookup: VinLookupController,
) {
    private val adapter: AdapterInfo? get() = (g.session.state.value as? SessionState.Ready)?.info

    private fun base(title: String) = ReportInput(
        title = title,
        createdMs = System.currentTimeMillis(),
        profileName = g.profile.displayName,
        appVersion = BuildConfig.VERSION_NAME,
        protocol = diag.detectedProtocol() ?: adapter?.protocol,
        adapter = adapter?.let { "${it.version} · ${it.transport}" },
        simulated = adapter?.simulated == true,
    )

    /** The report for what has been read so far (Codes screen). */
    fun health(): ReportInput {
        val e = diag.engine.value
        return base("Vehicle health report").copy(
            vinEcu = e.vin, vinPlate = diag.plateVin.value, info = e.info,
            readiness = e.readiness, engine = e.codes, modules = diag.scan.value.modules,
            recalls = vinLookup.recallsFor(e.vin),
        )
    }

    /** The report for a finished pre-purchase check. */
    fun prePurchase(wf: PrePurchaseWorkflow, findings: List<Finding>): ReportInput {
        val d = wf.data
        return base("Pre-purchase inspection").copy(
            vinEcu = d?.vinEcu, vinPlate = d?.vinExpected?.takeIf { it.isNotBlank() } ?: diag.plateVin.value,
            dashKm = d?.dashKm, info = d?.info,
            batteryV = d?.batteryV, readiness = wf.readinessRead, distanceSinceClearKm = d?.distanceSinceClearKm,
            engine = wf.engineCodes, modules = wf.modulesRead, monitors = d?.monitors,
            findings = findings, recalls = vinLookup.recallsFor(d?.vinEcu),
        )
    }

    /** Writes the report as a PDF in the app's cache (shared through the file provider). */
    suspend fun writePdf(r: ReportInput): File = withContext(Dispatchers.IO) {
        val car = (r.vinEcu ?: g.profile.id).filter { it.isLetterOrDigit() }
        PdfReport.write(context, r, File(File(context.cacheDir, "reports"), "OBDBench_${car}_${fileStamp(r.createdMs)}.pdf"))
    }
}
