package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AnalysisTest {
    private fun top(f: List<Finding>) = f.first()

    @Test fun battery() {
        val good = BatteryAnalysis.evaluate(12.7, 10.4, 14.2, 13.9)
        assertTrue(good.none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertEquals(Severity.BAD, top(BatteryAnalysis.evaluate(11.8, 10.4, 14.2, 13.9)).severity)
        assertTrue(BatteryAnalysis.evaluate(12.6, 9.3, 14.2, null).any { it.title.contains("weak") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 12.6, null).any { it.title.contains("not charging") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 15.4, null).any { it.title.contains("too high") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 14.3, 13.6).any { it.title.contains("pull charging down") })
    }

    @Test fun trims() {
        fun t(total: Double) = Trims(total / 2, total / 2, 50)
        assertEquals("Fuel trims normal", top(TrimAnalysis.evaluate(t(4.0), t(2.0))).title)
        assertTrue(top(TrimAnalysis.evaluate(t(18.0), t(4.0))).title.contains("unmetered air"))
        assertTrue(top(TrimAnalysis.evaluate(t(16.0), t(15.0))).title.contains("fuel delivery or MAF"))
        assertTrue(top(TrimAnalysis.evaluate(t(3.0), t(14.0))).title.contains("under load"))
        assertTrue(top(TrimAnalysis.evaluate(t(-15.0), t(-12.0))).title.contains("Rich"))
    }

    @Test fun misfire() {
        // 46, then records: MID, TID, unit, value(2), min(2), max(2)
        val msg = listOf(0x46, 0xA2, 0x0B, 0x24, 0, 20, 0, 0, 0, 0xFF, 0xA2, 0x0C, 0x24, 0, 45, 0, 0, 0, 0xFF)
        assertEquals(listOf(MisfireCount(1, 45, 20)), MisfireAnalysis.parse(msg))
        val counts = listOf(MisfireCount(1, 45, 20), MisfireCount(2, 0, 0), MisfireCount(3, 2, 1), MisfireCount(4, 0, 0))
        assertEquals(1, MisfireAnalysis.worst(counts)!!.cylinder)
        assertEquals(null, MisfireAnalysis.worst(listOf(MisfireCount(1, 10, 0), MisfireCount(2, 8, 0))))
        assertTrue(top(MisfireAnalysis.evaluateSwap(1, 2, listOf(MisfireCount(1, 1, 0), MisfireCount(2, 40, 0)))).title.contains("replace the coil"))
        assertTrue(top(MisfireAnalysis.evaluateSwap(1, 2, listOf(MisfireCount(1, 40, 0), MisfireCount(2, 0, 0)))).title.contains("not the coil"))
    }

    @Test fun prePurchase() {
        val base = PrePurchaseData("KMHHT6KD4EU115970", null, emptyList(), mapOf("Engine" to emptyList()), false, emptyList(), 8650, 255, 9000, 0, 12.6)
        assertTrue(PrePurchaseAnalysis.evaluate(base).none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        val cleared = PrePurchaseAnalysis.evaluate(base.copy(distanceSinceClearKm = 42, warmupsSinceClear = 3, incompleteMonitors = listOf("Catalyst")))
        assertEquals("Codes were cleared recently", top(cleared).title)
        assertEquals(Severity.BAD, cleared.first { it.title.startsWith("Readiness") }.severity)
        assertTrue(PrePurchaseAnalysis.evaluate(base.copy(vinExpected = "KMHHT6KD4EU999999")).any { it.title == "VIN mismatch" })
        assertTrue(PrePurchaseAnalysis.evaluate(base.copy(vinExpected = "kmhht6kd4eu115970")).any { it.title == "VIN matches the engine ECU" })
        assertTrue(PrePurchaseAnalysis.evaluate(base.copy(moduleVins = listOf("ABS / ESC" to "KMHHT6KD4EU000001"))).any { it.title.contains("different VIN") })
    }
}

/** The workflows end to end on the faulted demo car, with a robot pressing the buttons. */
class WorkflowRunTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun connect(): Pair<ElmSession, SessionLogger> = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("wf").toFile(), "GenesisBK2")
        val s = ElmSession(scope, log)
        s.connect(DemoTransport(responseDelayMs = 3, faults = true), Vehicles.GenesisBK2)
        s to log
    }

    private suspend fun drive(wf: Workflow, onStep: (StepView) -> UserAction = { UserAction.Primary }): List<Finding> {
        wf.timeScale = 0.05
        wf.start(scope)
        return withTimeout(60_000) {
            var lastPrompt: StepView? = null
            while (!wf.state.value.done) {
                val st = wf.state.value.step
                if (st != null && (st.primary != null || st.secondary != null) && st !== lastPrompt) {
                    lastPrompt = st
                    wf.act(onStep(st))
                }
                delay(20)
            }
            wf.state.value.findings ?: error(wf.state.value.error ?: "no findings")
        }
    }

    @Test fun prePurchaseOnTheDemoCar() = runBlocking {
        val (s, log) = connect()
        val wf = PrePurchaseWorkflow(ObdService(s, log, Vehicles.GenesisBK2), ModuleScanner(s, log, Vehicles.GenesisBK2), Vehicles.GenesisBK2)
        val f = drive(wf) { st -> wf.input = if (st.numeric) "30" else "KMHHT6KD4EU115970"; UserAction.Primary }
        val titles = f.map { it.title }
        // The demo car counted 42 km since its code clear: more than the 30 km typed for the dash.
        assertTrue(titles.toString(), titles.any { it.startsWith("Impossible: 42 km since codes were cleared") })
        assertEquals(30, wf.data!!.dashKm)
        assertTrue(wf.modulesRead.isNotEmpty())
        assertTrue(titles.toString(), titles.contains("Codes were cleared recently"))
        assertTrue(titles.contains("Check-engine light is on"))
        assertTrue(titles.contains("VIN matches the engine ECU"))
        assertTrue(titles.any { it.startsWith("3 fault code(s)") })
        assertEquals(Severity.BAD, f.first().severity)
        s.disconnect()
    }

    @Test fun misfireCoilSwapOnTheDemoCar() = runBlocking {
        val (s, log) = connect()
        val wf = MisfireWorkflow(ObdService(s, log, Vehicles.GenesisBK2), Vehicles.GenesisBK2.cylinders)
        val f = drive(wf)
        // The demo's cylinder 1 problem is not the coil: it stays after the swap.
        assertTrue(f.map { it.title }.toString(), f.first().title.contains("stayed on #1"))
        // Only the engine's 4 cylinders are listed (the demo ECU also reports a slot for #5).
        assertTrue(f.none { it.title.contains("#5") })
        s.disconnect()
    }

    @Test fun batteryAndTrimsRunToTheEnd() = runBlocking {
        val (s, log) = connect()
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        val b = drive(BatteryWorkflow(obd))
        assertTrue(b.any { it.title.startsWith("Resting 12.40 V") })
        // Demo coolant is 50 °C: skip the warm-up wait.
        val t = drive(FuelTrimWorkflow(obd)) { st -> if (st.secondary == "Measure anyway") UserAction.Secondary else UserAction.Primary }
        assertTrue(t.map { it.title }.toString(), t.any { it.title.startsWith("Idle:") })
        s.disconnect()
    }
}
