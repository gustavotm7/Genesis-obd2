package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow
import io.github.gustavotm7.obd.workflows.UserAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files

/** A real pre-purchase check on the demo car, laid out as the PDF report (Robolectric, native graphics). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class PdfReportTest {
    @Test fun writesAPdf() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("pdf").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ElmSession(scope, log)
        s.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = true), Vehicles.GenesisBK2)
        val wf = PrePurchaseWorkflow(ObdService(s, log, Vehicles.GenesisBK2), ModuleScanner(s, log, Vehicles.GenesisBK2), Vehicles.GenesisBK2)
        wf.start(scope)
        var findings: List<io.github.gustavotm7.obd.workflows.Finding>? = null
        repeat(600) {
            if (findings == null) {
                val st = wf.state.value
                st.step?.takeIf { it.primary != null }?.let { step ->
                    wf.input = if (step.numeric) "30" else "KMHHT6KD4EU115970"
                    wf.act(UserAction.Primary)
                }
                findings = st.findings
                delay(20)
            }
        }
        val f = findings!!
        val input = ReportInput(
            title = "Pre-purchase inspection", createdMs = System.currentTimeMillis(), profileName = Vehicles.GenesisBK2.displayName,
            appVersion = "test", vinEcu = wf.data?.vinEcu, vinPlate = wf.data?.vinExpected, dashKm = wf.data?.dashKm, info = wf.data?.info,
            readiness = wf.readinessRead, engine = wf.engineCodes, modules = wf.modulesRead, monitors = wf.data?.monitors, findings = f,
            batteryV = wf.data?.batteryV, distanceSinceClearKm = wf.data?.distanceSinceClearKm,
        )
        // Robolectric has no PDF engine, so the same drawing goes onto bitmaps (A4 at 2×).
        val outDir = File(System.getProperty("pdf.out") ?: Files.createTempDirectory("pdfout").toString())
        val pages = mutableListOf<android.graphics.Bitmap>()
        PdfReport.draw(RuntimeEnvironment.getApplication(), input, object : PdfReport.Pages {
            override fun begin(number: Int, width: Int, height: Int): android.graphics.Canvas {
                val b = android.graphics.Bitmap.createBitmap(width * 2, height * 2, android.graphics.Bitmap.Config.ARGB_8888)
                pages += b
                return android.graphics.Canvas(b).apply { drawColor(android.graphics.Color.WHITE); scale(2f, 2f) }
            }
            override fun end() {}
        })
        assertTrue(pages.isNotEmpty())
        pages.forEachIndexed { i, b -> File(outDir, "page${i + 1}.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        s.disconnect()
    }
}
