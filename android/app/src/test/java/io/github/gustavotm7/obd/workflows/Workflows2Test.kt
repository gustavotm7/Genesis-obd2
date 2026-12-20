package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.diag.AbsDiagnostics
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.WheelMonitor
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

class Analysis2Test {
    private fun top(f: List<Finding>) = f.first()
    private val cold = KoeoReadings(0.0, 12.0, 13.0, 12.0, 101.0, 101.0, 15.0, 0.2)

    @Test fun sensorSanity() {
        assertTrue(SensorSanity.evaluate(cold).none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertTrue(top(SensorSanity.evaluate(cold.copy(map = 94.0))).title.startsWith("MAP 94 kPa vs barometric"))
        val iatOff = SensorSanity.evaluate(cold.copy(iat = 31.0))
        assertTrue(iatOff.first { it.title.startsWith("Temperature sensors differ") }.detail.contains("Intake air is the odd one out"))
        assertTrue(SensorSanity.evaluate(cold.copy(ect = -40.0)).any { it.title == "Coolant reads -40 °C" })
        assertEquals("The engine is running", top(SensorSanity.evaluate(cold.copy(rpm = 800.0))).title)
        assertTrue(SensorSanity.evaluate(cold.copy(ect = 85.0)).any { it.title.startsWith("Engine not cold") })
        assertTrue(SensorSanity.evaluate(cold.copy(maf = 3.0)).any { it.title.startsWith("MAF reads 3.00") })
    }

    private fun curve(minutes: Int, f: (Double) -> Double) = (0..minutes * 6).map { TempSample(it * 10.0, f(it * 10.0)) }

    @Test fun warmUp() {
        // Healthy: 15 → 90 °C in ~9 min, then holds.
        assertTrue(WarmUpAnalysis.evaluate(curve(12) { t -> minOf(15 + t / 7.2, 90.0) }).first().title.startsWith("Reached 80 °C in"))
        // Stuck open: rises to 62 °C and stalls.
        assertTrue(top(WarmUpAnalysis.evaluate(curve(20) { t -> minOf(15 + t / 10, 62.0) })).title.contains("thermostat stuck open"))
        assertTrue(WarmUpAnalysis.evaluate(curve(12) { t -> minOf(15 + t / 5, 115.0) }).any { it.title.startsWith("Overheating") })
    }

    private fun pull(lambdaUnderBoost: Double, timingDrop: Boolean): List<PullSample> = (0..40).map { i ->
        val rpm = 2000.0 + i * 110
        val boost = minOf(1.0, i * 0.08)
        PullSample(i * 0.25, rpm, 101 + boost * 100, 101.0, 30.0 + i * 0.2, if (timingDrop && i == 20) 2.0 else 10.0, 95.0,
            if (boost > 0.3) lambdaUnderBoost else 1.0, rpm / 30)
    }

    @Test fun turboPull() {
        val good = PullAnalysis.evaluate(pull(0.79, false))
        assertTrue(good.any { it.title.startsWith("Peak boost 1.00 bar") })
        assertTrue(good.any { it.title == "Mixture rich under boost (λ ≤ 0.79)" })
        assertTrue(good.none { it.severity == Severity.BAD })
        assertEquals("Lean under boost: λ up to 0.92", top(PullAnalysis.evaluate(pull(0.92, false))).title)
        assertTrue(PullAnalysis.evaluate(pull(0.79, true)).any { it.title.startsWith("Timing pulled 8°") })
        assertEquals("No full-throttle pull recorded", top(PullAnalysis.evaluate(pull(0.79, false).map { it.copy(tps = 20.0) })).title)
    }

    @Test fun repairDiff() {
        val before = mapOf("Engine" to setOf("P0301", "P0171"), "ABS / ESC (7D1)" to setOf("C1513"))
        val fixed = RepairDiff.evaluate(before, mapOf("Engine" to emptySet(), "ABS / ESC (7D1)" to emptySet()), cleared = true)
        assertTrue(fixed.any { it.title == "Repair verified: no codes returned" })
        val back = RepairDiff.evaluate(before, mapOf("Engine" to setOf("P0301"), "ABS / ESC (7D1)" to emptySet()), cleared = true)
        assertEquals("Engine: P0301 came back", top(back).title)
        assertTrue(RepairDiff.evaluate(before, mapOf("Engine" to setOf("P0420")), cleared = true).any { it.title == "Engine: new P0420" })
    }

    @Test fun wheelDrive() {
        assertTrue(top(WheelDriveAnalysis.evaluate(listOf(104.0), 12.0, 20.0, emptyList())).title == "RL fault reproduced at 104 km/h")
        assertTrue(top(WheelDriveAnalysis.evaluate(emptyList(), 35.0, 25.0, emptyList())).title.startsWith("No fault in 35.0 km"))
        assertEquals(Severity.WARN, top(WheelDriveAnalysis.evaluate(emptyList(), 5.0, 5.0, emptyList())).severity)
    }

    @Test fun driveCycleHints() {
        assertTrue(DriveCycleHints.hint("Evaporative system").contains("Cold start"))
        assertTrue(DriveCycleHints.hint("O2 sensor heater").contains("idle"))
    }
}

/** The new workflows end to end on demo cars. */
class Workflows2RunTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun connect(t: DemoTransport): Pair<ElmSession, SessionLogger> = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("wf2").toFile(), "GenesisBK2")
        val s = ElmSession(scope, log)
        s.connect(t, Vehicles.GenesisBK2)
        s to log
    }

    private suspend fun drive(wf: Workflow, scale: Double = 0.05, onStep: (StepView) -> UserAction = { UserAction.Primary }): List<Finding> {
        wf.timeScale = scale
        wf.start(scope)
        return withTimeout(90_000) {
            var lastPrompt: StepView? = null
            while (!wf.state.value.done) {
                val st = wf.state.value.step
                if (st != null && st.primary != null && st !== lastPrompt) {
                    lastPrompt = st
                    wf.act(onStep(st))
                }
                delay(20)
            }
            wf.state.value.findings ?: error(wf.state.value.error ?: "no findings")
        }
    }

    @Test fun sensorSanityNoticesTheRunningEngine() = runBlocking {
        val (s, log) = connect(DemoTransport(responseDelayMs = 3))
        val f = drive(SensorSanityWorkflow(ObdService(s, log, Vehicles.GenesisBK2)))
        assertEquals("The engine is running", f.first().title) // the demo engine idles at 800 rpm
        s.disconnect()
    }

    @Test fun afterRepairOnTheFaultedCar() = runBlocking {
        val (s, log) = connect(DemoTransport(responseDelayMs = 3, faults = true))
        var absCleared = false
        val f = drive(AfterRepairWorkflow(ObdService(s, log, Vehicles.GenesisBK2), ModuleScanner(s, log, Vehicles.GenesisBK2), Vehicles.GenesisBK2) { absCleared = true })
        assertTrue(f.map { it.title }.toString(), f.any { it.title == "Repair verified: no codes returned" })
        assertTrue(f.any { it.title.startsWith("Engine: P0301, P0171 gone") || it.title.startsWith("Engine: P0171, P0301 gone") })
        assertTrue(absCleared)
        s.disconnect()
    }

    @Test fun readinessDriveStopsWithWhatIsLeft() = runBlocking {
        val (s, log) = connect(DemoTransport(responseDelayMs = 3))
        val f = drive(ReadinessDriveWorkflow(ObdService(s, log, Vehicles.GenesisBK2)), scale = 0.001)
        assertTrue(f.map { it.title }.toString(), f.any { it.title == "Evaporative system still incomplete" })
        s.disconnect()
    }

    @Test fun wheelSensorDriveWithoutFault() = runBlocking {
        val (s, log) = connect(DemoTransport(responseDelayMs = 3, speedKmh = 110.0))
        val wheels = WheelMonitor(scope, s, log, Vehicles.GenesisBK2, 2.0, windowMs = 700)
        val f = drive(WheelSensorWorkflow(wheels, AbsDiagnostics(s, log, Vehicles.GenesisBK2)), scale = 0.0015)
        assertTrue(f.map { it.title }.toString(), f.first().title.startsWith("No fault, but only"))
        assertTrue(!wheels.isRunning)
        s.disconnect()
    }

    @Test fun warmUpAndTurboPullRunToTheEnd() = runBlocking {
        val (s, log) = connect(DemoTransport(responseDelayMs = 3))
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        // Demo coolant sits at 50 °C: recorded briefly, not warm.
        val w = drive(WarmUpWorkflow(obd), scale = 0.004)
        assertTrue(w.map { it.title }.toString(), w.any { it.title.startsWith("Coolant 50 → 50 °C") })
        // The demo idles at 15 % throttle: no pull.
        val t = drive(TurboPullWorkflow(obd, Vehicles.GenesisBK2), scale = 0.05)
        assertEquals("No full-throttle pull recorded", t.first().title)
        s.disconnect()
    }
}
