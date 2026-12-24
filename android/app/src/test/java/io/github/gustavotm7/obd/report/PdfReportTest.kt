package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

/** A report on the demo car, laid out as the PDF report (Robolectric, native graphics). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class PdfReportTest {
    @Test fun writesAPdf() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("pdf").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ElmSession(scope, log)
        s.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = true), Vehicles.GenesisBK2)
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        val scanner = ModuleScanner(s, log, Vehicles.GenesisBK2)
        val modules = mutableListOf<ModuleInfo>()
        scanner.identify(scanner.scan()) { modules += it }
        val pids = obd.readLive(listOf(0x21, 0x30, 0x31, 0x4E)).mapValues { it.value.value.toInt() }
        val data = InspectionData(
            vinEcu = obd.vin(), vinOnCar = "KMHHT6KD4EU100000", dashKm = 30, ecus = Ecus.of(obd.codes(), 1, modules, complete = true), readiness = obd.readiness(),
            distanceSinceClearKm = pids[0x31], warmupsSinceClear = pids[0x30], minutesSinceClear = pids[0x4E], distanceWithMilKm = pids[0x21],
            batteryV = obd.voltage(), monitors = obd.monitorReport(), info = obd.vehicleInfo(),
        )
        val input = ReportInput(createdMs = System.currentTimeMillis(), profileName = Vehicles.GenesisBK2.displayName, data = data, appVersion = "test")
        val titles = input.findings.map { it.title }
        // The demo car counted 42 km since its code clear: more than the 30 km typed for the dash.
        assertTrue(titles.toString(), titles.any { it.startsWith("Impossible: 42 km since codes were cleared") })
        assertTrue(titles.toString(), titles.containsAll(listOf("Codes were cleared recently", "Check-engine light is on", "VIN matches the engine ECU", "3 codes in 2 ECUs")))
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
