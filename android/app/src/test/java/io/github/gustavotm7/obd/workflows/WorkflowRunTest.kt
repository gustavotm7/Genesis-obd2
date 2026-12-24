package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.diag.ModuleClient
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.util.METRIC_UNIT
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.WheelMonitor
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guided tests end to end on the demo car. The demo's driver does what each step asks; the test
 * itself taps only where the car cannot show the answer, and counts those taps.
 */
class WorkflowRunTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private inner class Rig(val car: DemoTransport, profile: VehicleProfile = Vehicles.GenesisBK2) {
        val log = SessionLogger(Files.createTempDirectory("wf").toFile(), profile.id)
        val session = ElmSession(scope, log)
        val obd = ObdService(session, log, profile)

        init { runBlocking { session.connect(car, profile) } }

        /** Runs [w]; [tap] answers each new title that shows a button. Returns the findings and the number of taps. */
        fun run(w: Workflow, scale: Double = 0.05, person: Boolean = true, seen: MutableSet<String> = mutableSetOf(), tap: (StepView) -> UserAction? = { null }): Pair<List<Finding>, Int> = runBlocking {
            w.timeScale = scale
            w.start(scope)
            val driver = if (person) scope.launch { DemoPerson(car).follow(w) } else null
            var taps = 0
            var answered: String? = null
            withTimeout(60_000) {
                while (!w.state.value.done) {
                    val st = w.state.value.step
                    if (st != null) seen += listOfNotNull(st.title, st.text, st.big) + st.readouts.map { "${it.label}: ${it.value}" } + st.checks.map { it.text } + w.state.value.results.values
                    if (st != null && st.title != answered && (st.primary != null || st.secondary != null)) {
                        tap(st)?.let { answered = st.title; taps++; w.act(it) }
                    }
                    delay(5)
                }
            }
            driver?.cancel()
            (w.state.value.findings ?: error(w.state.value.error ?: "no findings")) to taps
        }
    }

    private fun titles(f: List<Finding>) = f.joinToString("\n") { "${it.severity} ${it.title}" }

    /** All of them with US units: whatever a step or a result says, no metric unit is left. */
    @Test fun usUnits() {
        val seen = mutableSetOf<String>()
        try {
            Units.current = Units.US
            val wheels = { r: Rig -> WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 300) }
            val abs = object : AbsAccess {
                override suspend fun read() = listOf("C1207" to "Active")
                override suspend fun clear() = true
            }
            val tests = listOf<Pair<Double, (Rig) -> Workflow>>(
                0.05 to { r -> BatteryWorkflow(r.obd) }, 0.05 to { r -> FuelTrimWorkflow(r.obd) }, 0.1 to { r -> CatalystWorkflow(r.obd) }, 0.05 to { r -> SensorSanityWorkflow(r.obd) },
                0.01 to { r -> WarmUpWorkflow(r.obd) }, 0.1 to { r -> TurboPullWorkflow(r.obd, Vehicles.GenesisBK2) }, 0.0005 to { r -> WheelSensorWorkflow(wheels(r), abs) },
            )
            for ((scale, make) in tests) {
                val r = Rig(DemoTransport(responseDelayMs = 3))
                val (f, _) = r.run(make(r), scale, seen = seen) { if (it.primary != null) UserAction.PRIMARY else null }
                f.forEach { seen += it.title; seen += it.detail }
            }
        } finally {
            Units.current = Units.METRIC
        }
        for (t in listOf("Goes on by itself at 176 °F.", "Ends by itself at 190 °F, or after 25 minutes.", "Drive at 60–75 mph where legal")) assertTrue("$t\n$seen", t in seen)
        val left = seen.filter { METRIC_UNIT.containsMatchIn(it) }
        assertTrue("still metric:\n" + left.joinToString("\n"), left.isEmpty())
    }

    @Test fun batteryNeedsOneTap() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val w = BatteryWorkflow(r.obd)
        val (f, taps) = r.run(w) { if (it.primary == "Loads are on") UserAction.PRIMARY else null }
        assertEquals(1, taps)
        assertEquals("Battery and charging are fine", f.first().title)
        assertTrue(titles(f), f.any { it.title.startsWith("Resting 12.50 V") })
        assertTrue(titles(f), f.any { it.title.startsWith("Cranking minimum 10.20 V") })
        assertTrue(titles(f), f.any { it.title.startsWith("Charging 14.2") })
        assertTrue(titles(f), f.any { it.title == "Charging 13.90 V with loads on" })
        assertEquals(setOf(0, 1, 2, 3), w.state.value.results.keys)
        assertEquals("the adapter is in order afterwards", 800.0, runBlocking { r.obd.readLive(listOf(0x0C)) }[0x0C]!!.value, 0.0)
    }

    /** With the engine running and nobody to stop it, Skip leaves out what cannot be measured, and the result says so. */
    @Test fun batteryWithTheEngineRunning() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, _) = r.run(BatteryWorkflow(r.obd), person = false) { UserAction.SECONDARY }
        assertTrue(titles(f), f.any { it.title == "Resting and cranking not measured" })
        assertTrue(titles(f), f.none { it.title.startsWith("Resting 1") || it.title.startsWith("Cranking") })
    }

    /** Some cars switch the socket off while cranking: say so, and keep what was measured. */
    @Test fun batteryWhenTheAdapterDiesWhileCranking() {
        val car = DemoTransport(responseDelayMs = 3)
        val r = Rig(car)
        val w = BatteryWorkflow(r.obd)
        scope.launch {
            while (w.state.value.step?.ask != Ask.CRANK) delay(1)
            car.close()
        }
        val (f, _) = r.run(w)
        assertTrue(titles(f), f.any { it.title == "The adapter lost its connection while cranking" })
        assertTrue(titles(f), f.any { it.title.startsWith("Resting") })
    }

    @Test fun fuelTrimsNeedNoTap() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(FuelTrimWorkflow(r.obd))
        assertEquals(0, taps)
        assertTrue(titles(f), f.first().title.startsWith("Lean at idle, better at 2,500 rpm"))
        assertTrue(titles(f), f.any { it.title.startsWith("2,500 rpm:") })
    }

    @Test fun catalystAndSensorsNeedNoTap() {
        val r = Rig(DemoTransport(responseDelayMs = 3, faults = true))
        val w = CatalystWorkflow(r.obd)
        val (f, taps) = r.run(w, scale = 0.1)
        assertEquals(0, taps)
        // The demo's rear heater fails the ECU's own test, and the catalyst is close to its limit there; its rear sensor is calm.
        assertEquals(titles(f), "The ECU's own test failed: O2 sensor heater B1S2", f.first().title)
        for (t in listOf("The ECU's own test is close to its limit: Catalyst bank 1", "The catalyst works", "The rear sensor works", "The front sensor works")) {
            assertTrue("$t\n${titles(f)}", f.any { it.title.startsWith(t) })
        }
        assertEquals("3 of 3", w.state.value.results[2])
    }

    /** Someone who only holds the revs gets a result that says what was left out. */
    @Test fun catalystWithoutTheThrottlePresses() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(CatalystWorkflow(r.obd), scale = 0.1) { if (it.title.startsWith("Press the throttle")) UserAction.SECONDARY else null }
        assertEquals(1, taps)
        assertTrue(titles(f), f.first { it.title.startsWith("The catalyst works") }.detail.contains("was not checked"))
    }

    @Test fun misfireStaysAfterTheCoilSwap() {
        val r = Rig(DemoTransport(responseDelayMs = 3, faults = true))
        var cleared = 0
        val w = MisfireWorkflow(r.obd, Vehicles.GenesisBK2.cylinders) { cleared++; r.obd.clearCodes() }
        val (f, taps) = r.run(w) { if (it.primary != null) UserAction.PRIMARY else null }
        assertEquals("the clear is the only tap", 1 to 1, taps to cleared)
        // The demo's cylinder 1 problem is not the coil: it stays after the swap.
        assertTrue(titles(f), f.first().title.contains("stayed on #1"))
        // Only the engine's 4 cylinders are listed (the demo ECU also reports a slot for #5).
        assertTrue(f.none { it.title.contains("#5") })
    }

    @Test fun sensorsWaitForTheEngineToStop() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(SensorSanityWorkflow(r.obd))
        assertEquals(0, taps)
        assertEquals("The sensors agree", f.first().title)
        assertTrue(titles(f), f.any { it.title.startsWith("MAP 101 kPa matches") } && f.any { it.title == "Temperature sensors agree" })
    }

    @Test fun warmUpEndsByItself() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(WarmUpWorkflow(r.obd))
        assertEquals(0, taps)
        assertTrue(titles(f), f.any { it.title.startsWith("Reached 80 °C") })
    }

    @Test fun warmUpRefusesAWarmEngine() {
        val car = DemoTransport(responseDelayMs = 3)
        car.demoPids = mapOf(0x05 to listOf(112)) // 72 °C
        val r = Rig(car)
        val (f, _) = r.run(WarmUpWorkflow(r.obd), person = false)
        assertEquals("The engine is already warm: 72 °C", f.single().title)
    }

    @Test fun turboPullIsStartedAndEndedByTheFoot() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, taps) = r.run(TurboPullWorkflow(r.obd, Vehicles.GenesisBK2), scale = 0.3)
        assertEquals(0, taps)
        assertTrue(titles(f), f.first().let { it.severity == Severity.OK && it.title.startsWith("Peak boost 0.99 bar") })
        assertTrue(titles(f), f.any { it.title.startsWith("Mixture rich under boost") })
    }

    @Test fun readinessEndsWithWhatIsLeft() {
        val r = Rig(DemoTransport(responseDelayMs = 3))
        val (f, _) = r.run(ReadinessDriveWorkflow(r.obd), scale = 0.001) { UserAction.SECONDARY }
        assertTrue(titles(f), f.any { it.title == "Evaporative system still incomplete" })
    }

    private fun abs(r: Rig, onClear: () -> Unit = {}) = object : AbsAccess {
        private val client = ModuleClient(r.session, r.log, Vehicles.GenesisBK2)
        override suspend fun read() = client.readCodes("7D1", "7D9", "abs").takeIf { it.ok }?.codes?.map { it.code to it.chips.joinToString() }
        override suspend fun clear(): Boolean { onClear(); return client.clearCodes("7D1", "7D9", "abs").ok }
    }

    @Test fun wheelSensorDriveWithoutFault() {
        val r = Rig(DemoTransport(responseDelayMs = 3, speedKmh = 110.0, faults = true))
        val wheels = WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 700)
        var cleared = 0
        val w = WheelSensorWorkflow(wheels, abs(r) { cleared++ })
        w.ticked = setOf(2)
        val (f, taps) = r.run(w, scale = 0.0008) { if (it.primary != null) UserAction.PRIMARY else null }
        assertEquals("inspection and clearing in one tap; the drive ends by itself or with Finish", 1 to 1, taps to cleared)
        assertTrue(titles(f), f.any { it.title.startsWith("No fault, but only") })
        assertTrue(titles(f), f.any { it.title == "Inspection: Tone ring and bearing" })
        assertTrue(!wheels.isRunning)
    }

    @Test fun cancellingStopsTheWheelMonitor() = runBlocking {
        val r = Rig(DemoTransport(responseDelayMs = 3, speedKmh = 110.0))
        val wheels = WheelMonitor(scope, r.session, r.log, Vehicles.GenesisBK2, 2.0, windowMs = 300)
        val w = WheelSensorWorkflow(wheels, abs(r))
        w.start(scope)
        withTimeout(20_000) {
            while (w.state.value.step?.secondary == null) delay(5)
            w.act(UserAction.SECONDARY)
            while (!wheels.isRunning) delay(5)
            w.cancel()
            while (wheels.isRunning) delay(5)
        }
    }
}
