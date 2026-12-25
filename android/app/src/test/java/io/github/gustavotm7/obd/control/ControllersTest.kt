package io.github.gustavotm7.obd.control

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.diag.EcuKind
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.report.Inspection
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.workflows.Ask
import io.github.gustavotm7.obd.workflows.UserAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The real app graph and controllers against the demo cars: what the screens will show. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ControllersTest {
    private val g = ApplicationProvider.getApplicationContext<Application>().graph
    private val c = g.controllers

    @After fun close() = runBlocking {
        c.workflows.close()
        g.session.disconnect()
        c.diag.forgetModules()
        c.diag.forgetCleared()
        c.diag.newConnection()
        c.diag.autoScan.set(true)
    }

    private fun ecu(kind: EcuKind) = c.diag.ecus().first { it.kind == kind }
    private fun codes(kind: EcuKind) = ecu(kind).codes.map { it.dtc.code }
    private suspend fun idle(what: String) = until(what) { c.diag.scan.value.busy == null }

    /** Connected without the automatic scan; the app only found out which car it is. */
    private suspend fun met(car: DemoCar, faults: Boolean = true) {
        c.diag.autoScan.set(false)
        connect(car, faults)
        until("the VIN is known") { c.diag.scan.value.let { it.vin == car.vin && it.busy == null } }
    }

    private suspend fun connect(car: DemoCar, faults: Boolean = true, unanswered: Set<String> = emptySet()) =
        g.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = faults, car = car, unanswered = unanswered))

    private suspend fun until(what: String, condition: () -> Boolean) {
        try {
            withTimeout(30_000) { while (!condition()) delay(10) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Never happened: $what. Live ${c.live.state.value.let { "${it.running} ${it.message}" }}, engine ${c.diag.engine.value}, scan ${c.diag.scan.value}")
        }
    }

    private suspend fun scanned(car: DemoCar) = until("scan of $car") {
        c.diag.scan.value.let { it.lastScanMs != null && it.busy == null && it.vin == car.vin }
    }

    @Test fun theSecondCarStartsClean() = runBlocking {
        connect(DemoCar.HONDA_29BIT)
        scanned(DemoCar.HONDA_29BIT)
        assertTrue(c.diag.engine.value.codes!!.all.isNotEmpty())
        c.diag.setPlateVin(DemoCar.HONDA_29BIT.vin)
        val honda = c.diag.scan.value.modules.map { it.req }.toSet()

        c.diag.autoScan.set(false)
        connect(DemoCar.VW_11BIT, faults = false)
        until("the first car's data is gone") { c.diag.engine.value.vin == DemoCar.VW_11BIT.vin && c.diag.engine.value.codes == null }
        assertTrue(c.diag.scan.value.modules.isEmpty())
        assertNull(c.diag.plateVin.value)
        assertTrue(c.reports.data().let { it.codeCount == 0 && it.vinOnCar == null && it.readiness == null })

        c.diag.scan()
        scanned(DemoCar.VW_11BIT)
        assertEquals(DemoCar.VW_11BIT.vin, c.diag.engine.value.vin)
        assertEquals(emptyList<Any>(), c.diag.engine.value.codes!!.stored) // the first car had P0301
        assertTrue(c.diag.scan.value.modules.none { it.req in honda })
    }

    @Test fun plateScannedBeforeConnectingIsKept() = runBlocking {
        c.diag.autoScan.set(false)
        c.diag.setPlateVin(DemoCar.VW_11BIT.vin)
        connect(DemoCar.VW_11BIT)
        delay(200)
        assertEquals(DemoCar.VW_11BIT.vin, c.diag.plateVin.value)
    }

    @Test fun oneLoopAtATime() = runBlocking {
        c.diag.autoScan.set(false)
        connect(DemoCar.GENESIS)
        c.live.start()
        until("live data runs") { c.live.state.value.running && c.live.state.value.values.containsKey(0x0C) }
        c.monitors.read()
        until("the monitor tests are read, live data stopped") { c.monitors.state.value.report != null && !c.live.state.value.running }
        c.live.start()
        until("live data runs again") { c.live.state.value.running }
        c.capture.arm()
        until("the capture runs, live data stopped") { c.capture.state.value.armed && !c.live.state.value.running }
        assertNull("being replaced is not an error", c.live.state.value.message)
        c.capture.disarm()
    }

    /** Boost, power and torque are calculated from what was read; min and max stay until they are reset. */
    @Test fun calculatedLiveValues() = runBlocking {
        c.diag.autoScan.set(false)
        met(DemoCar.GENESIS)
        c.live.select(listOf(0x0C, Virtual.BOOST, Virtual.POWER, Virtual.TORQUE))
        c.live.start()
        until("all values") { c.live.state.value.values.keys.containsAll(Virtual.ALL) }
        val st = c.live.state.value
        val (cv, nm, rpm) = listOf(Virtual.POWER, Virtual.TORQUE, 0x0C).map { st.values.getValue(it) }
        assertEquals("torque, power and speed belong together", cv * 735.5, nm * rpm * 2 * Math.PI / 60, cv * 735.5 * 0.05)
        assertTrue(st.values.getValue(Virtual.BOOST) in -1.0..1.5)
        assertTrue(st.min.getValue(Virtual.BOOST) <= st.max.getValue(Virtual.BOOST))
        c.live.stop()
        assertFalse("only what this car has can be chosen", 0x14 in c.live.pickable())
        assertTrue(0x15 in c.live.pickable())
        assertFalse("the app's own reading is not a live value", 0x03 in c.live.pickable())
        assertTrue(c.live.pickable().containsAll(Virtual.ALL))
    }

    /** A trigger typed in °F is compared with °C, and what was typed follows a change of units. */
    @Test fun typedValuesAreInTheUnitsShown() = runBlocking {
        c.diag.autoScan.set(false)
        c.useUnits(Units.US)
        c.capture.set { it.copy(channel = 0x05, threshold = "100") } // 38 °C
        val car = DemoTransport(responseDelayMs = 1, startMonitoring = false)
        car.demoPids = mapOf(0x05 to listOf(70)) // 30 °C
        g.connect(car)
        c.capture.arm()
        until("below the trigger") { c.capture.state.value.current == 30.0 }
        assertFalse(c.capture.state.value.triggered)
        car.demoPids = mapOf(0x05 to listOf(80)) // 40 °C, 104 °F
        until("triggered") { c.capture.state.value.triggered }
        c.capture.disarm()
        until("disarmed") { !c.capture.state.value.armed }

        c.reports.setOdometer("52817")
        assertEquals(85_000.0, c.reports.data().dashKm!!.toDouble(), 1.0)
        c.useUnits(Units.METRIC)
        assertEquals("38", c.capture.state.value.threshold)
        assertEquals(85_000.0, c.reports.state.value.dash.toDouble(), 1.0)
    }

    /** Turning the phone ends the page and opens it again in the same moment: the results must still come. */
    @Test fun monitorTestsReadAgainAtOnce() = runBlocking {
        c.diag.autoScan.set(false)
        connect(DemoCar.GENESIS)
        c.monitors.read()
        until("reading") { c.monitors.state.value.busy?.startsWith("Mode 06") == true }
        c.monitors.stop()
        c.monitors.read()
        until("the results") { c.monitors.state.value.let { it.report != null && it.busy == null } }
        assertNull(c.monitors.state.value.error)
    }

    /** Leaving the Live tab and coming straight back, or arming and disarming at once. */
    @Test fun quickStopAndStart() = runBlocking {
        c.diag.autoScan.set(false)
        connect(DemoCar.GENESIS)
        repeat(10) {
            c.live.start()
            c.live.stop()
            c.live.start()
        }
        delay(500)
        assertTrue(c.live.state.value.running)
        c.capture.arm()
        c.capture.disarm()
        until("everything stopped") { !c.capture.state.value.armed && !c.live.state.value.running }
        c.live.start()
        c.live.stop()
        delay(500)
        assertEquals(false, c.live.state.value.running)
    }

    @Test fun losingTheLinkEndsLiveDataWithAMessage() = runBlocking {
        c.diag.autoScan.set(false)
        connect(DemoCar.GENESIS)
        c.live.start()
        until("live data runs") { c.live.state.value.values.isNotEmpty() }
        g.session.disconnect()
        until("live data ended") { !c.live.state.value.running }
        assertNotNull(c.live.state.value.message)
    }

    @Test fun clearingTellsWhatCameBack() = runBlocking {
        connect(DemoCar.HONDA_29BIT)
        scanned(DemoCar.HONDA_29BIT)
        c.diag.askClear(c.diag.ecus().filter { it.codes.isNotEmpty() }.map { it.key }.toSet())
        assertEquals("nothing happens before the yes", listOf("P0301", "P0171"), codes(EcuKind.ENGINE))
        c.diag.clear()
        until("cleared") { c.diag.scan.value.let { it.busy == null && it.cleared != null } }
        // The demo's VSA code is a live fault: it returns at once, and the comparison must say so.
        val r = c.diag.scan.value.cleared!!.compare(c.diag.ecus())
        assertEquals(setOf("ABS / ESC"), r.back.keys)
        assertEquals("engine and gearbox codes are gone", 3, r.gone)
        assertTrue(r.unread.isEmpty())
        assertNull(c.diag.scan.value.message)
    }

    /** ABS and airbag chosen before anything was scanned: only these are read, and nothing is said about the rest. */
    @Test fun onlyTheChosenEcusAreRead() = runBlocking {
        met(DemoCar.VW_11BIT)
        assertEquals("the usual ECUs are offered", EcuKind.USUAL, c.diag.ecus().map { it.kind })
        c.diag.pick(Ecus.keyOf(EcuKind.BRAKES))
        c.diag.pick(Ecus.keyOf(EcuKind.CLIMATE))
        c.diag.scanOnly(c.diag.scan.value.picked)
        until("read") { c.diag.scan.value.let { it.lastScanMs != null && it.busy == null } }
        assertEquals(listOf("C1012"), codes(EcuKind.BRAKES))
        assertEquals("the choice stays on the ECU that was found", setOf("713", Ecus.keyOf(EcuKind.CLIMATE)), c.diag.scan.value.picked)
        assertEquals(Ecu.State.ABSENT, ecu(EcuKind.CLIMATE).state)
        assertEquals(Ecu.State.UNKNOWN, ecu(EcuKind.AIRBAG).state)
        assertNull("the engine was not asked", c.diag.engine.value.codes)

        // A chosen scan takes the place of a running one.
        c.diag.scan()
        until("scanning") { c.diag.scan.value.reading != null }
        c.diag.scanOnly(setOf(Ecus.keyOf(EcuKind.AIRBAG)))
        until("the airbag was read") { c.diag.scan.value.busy == null && ecu(EcuKind.AIRBAG).state == Ecu.State.READ }
        assertFalse("stopped before the whole car was searched", c.diag.scan.value.searched)
    }

    /** The small Clear button beside one ECU. */
    @Test fun clearingOneEcuLeavesTheOthers() = runBlocking {
        connect(DemoCar.GENESIS)
        scanned(DemoCar.GENESIS)
        assertEquals(listOf("C1513"), codes(EcuKind.BRAKES))
        c.diag.askClear(setOf("7D1"))
        c.diag.clear()
        until("cleared") { c.diag.scan.value.let { it.busy == null && it.cleared != null } }
        assertEquals(emptyList<String>(), codes(EcuKind.BRAKES))
        assertEquals(Ecu.State.READ, ecu(EcuKind.BRAKES).state)
        assertEquals("the engine keeps its codes", listOf("P0301", "P0171"), codes(EcuKind.ENGINE))
        g.logger.flush()
        val log = g.logger.file.readText()
        assertTrue("saved before it was cleared", log.contains("codes before clearing") && log.contains("C1513"))
        val since = log.substring(log.lastIndexOf("codes before clearing"))
        assertFalse("mode 04 was not sent", since.contains(",04,"))

        // The comparison survives the app being closed: it is kept for this car.
        assertEquals(c.diag.scan.value.cleared, g.clearedCodes(DemoCar.GENESIS.vin))
        assertNull(g.clearedCodes(DemoCar.VW_11BIT.vin))
    }

    /** Engine and gearbox share mode 04; clearing one must not clear the other behind the user's back. */
    @Test fun clearingTheEngineLeavesTheGearbox() = runBlocking {
        connect(DemoCar.VW_11BIT)
        scanned(DemoCar.VW_11BIT)
        assertEquals(listOf("P0715"), codes(EcuKind.GEARBOX))
        c.diag.askClear(setOf(Ecus.ENGINE))
        c.diag.clear()
        until("cleared") { c.diag.scan.value.let { it.busy == null && it.cleared != null } }
        assertEquals(emptyList<String>(), codes(EcuKind.ENGINE))
        assertEquals(listOf("P0715"), codes(EcuKind.GEARBOX))
        assertTrue("the freeze frame was kept in the log", g.logger.run { flush(); file.readText().contains("freeze frame before clearing") })
        c.diag.askClear(setOf("7E1"))
        c.diag.clear()
        until("the gearbox too") { c.diag.scan.value.busy == null && codes(EcuKind.GEARBOX).isEmpty() }
    }

    /** A yes to clearing is done at once, also in the middle of a long search; the search then goes on. */
    @Test fun clearingDoesNotWaitForTheScan() = runBlocking {
        connect(DemoCar.VW_11BIT)
        until("the engine is read") { c.diag.scan.value.busy != null && c.diag.engine.value.codes != null }
        c.diag.askClear(setOf(Ecus.ENGINE))
        c.diag.clear()
        until("cleared") { c.diag.scan.value.cleared != null }
        assertFalse("cleared before the search was over", c.diag.scan.value.searched)
        scanned(DemoCar.VW_11BIT)
        assertTrue("and the search went on", c.diag.scan.value.searched)
        assertEquals(7, c.diag.ecus().size)
        assertEquals(emptyList<String>(), codes(EcuKind.ENGINE))
        assertEquals(listOf("C1012"), codes(EcuKind.BRAKES))
        assertTrue(c.reports.data().unread.isEmpty())
    }

    /** The report uses the scan that was just made, and reads what it left out. */
    @Test fun reportReadsWhatIsMissing() = runBlocking {
        connect(DemoCar.VW_11BIT)
        scanned(DemoCar.VW_11BIT)
        c.diag.setModuleSelected(Address("713", "77D"), false)
        c.diag.scan(automatic = true)
        idle("scan without ABS")
        val before = c.diag.scan.value.modules.associate { it.req to it.readAt }
        c.reports.read()
        until("report read") { c.reports.state.value.let { it.busy == null && it.extra != null } }
        assertEquals("read a moment ago: not again", before.getValue("715"), c.diag.scan.value.modules.first { it.req == "715" }.readAt)
        assertTrue("part numbers belong in a report", c.diag.scan.value.modules.all { it.identified })
        val titles = Inspection.evaluate(c.reports.data()).map { it.title }
        assertTrue(titles.toString(), titles.contains("4 codes in 3 ECUs") && titles.contains("Codes were cleared recently"))
        c.reports.setVin("WVWZZZAUZHW000001")
        c.reports.setOdometer("30 km")
        val typed = Inspection.evaluate(c.reports.data()).map { it.title }
        assertTrue(typed.toString(), typed.contains("VIN matches the engine ECU") && typed.any { it.startsWith("Impossible: 42 km") })

        // After a clear the engine counts from zero: the report must not keep the old numbers.
        c.diag.askClear(setOf(Ecus.ENGINE))
        c.diag.clear()
        until("cleared") { c.diag.scan.value.let { it.busy == null && it.cleared != null } }
        c.reports.read()
        until("read again") { c.reports.state.value.let { it.busy == null && it.extra?.distanceSinceClearKm == 0 } }
    }

    /** Stop ends the scan and what waits behind it (here the report's own reading); nothing stays "busy". */
    @Test fun stopEndsTheRunningScanToo() = runBlocking {
        connect(DemoCar.VW_11BIT)
        until("scanning") { c.diag.scan.value.reading != null }
        c.reports.read() // waits for the scan
        delay(30)
        c.diag.stopScan()
        until("stopped") { c.diag.scan.value.busy == null }
        val read = c.diag.scan.value.modules.size
        delay(300)
        assertNull("still stopped", c.diag.scan.value.busy)
        assertEquals("and nothing goes on in the background", read, c.diag.scan.value.modules.size)
        assertFalse(c.diag.scan.value.searched)
        until("the report is done with what there is") { c.reports.state.value.let { it.busy == null && it.extra != null } }
        c.diag.scan()
        scanned(DemoCar.VW_11BIT)
        assertEquals(7, c.diag.ecus().size)
    }

    /** Fast fingers: tasks that are replaced or stopped before they even started leave nothing behind. */
    @Test fun manyTapsInARow() = runBlocking {
        met(DemoCar.VW_11BIT)
        repeat(40) { i ->
            c.diag.readNow(Ecus.keyOf(EcuKind.BRAKES))
            c.diag.scan()
            if (i % 2 == 0) c.diag.stopScan()
        }
        c.diag.stopScan()
        until("quiet") { c.diag.scan.value.busy == null }
        c.diag.readNow(Ecus.keyOf(EcuKind.BRAKES))
        until("one read is still one read") { c.diag.scan.value.busy == null && codes(EcuKind.BRAKES) == listOf("C1012") }
        assertEquals(setOf("713"), c.diag.scan.value.picked)
    }

    /** A new car while one task runs and another waits: neither may write into the new car's data. */
    @Test fun aNewConnectionEndsEverythingThatWaits() = runBlocking {
        connect(DemoCar.HONDA_29BIT)
        until("scanning") { c.diag.scan.value.reading != null }
        c.reports.read()
        delay(30)
        c.diag.autoScan.set(false)
        connect(DemoCar.VW_11BIT, faults = false)
        until("the new car is known") { c.diag.scan.value.let { it.vin == DemoCar.VW_11BIT.vin && it.busy == null } }
        delay(300)
        assertTrue(c.diag.scan.value.modules.toString(), c.diag.scan.value.modules.isEmpty())
        assertNull(c.diag.engine.value.codes)
        assertNull(c.diag.scan.value.busy)
        assertNull(c.reports.state.value.extra)
    }

    @Test fun reportOnACarThatWasNeverScanned() = runBlocking {
        met(DemoCar.VW_11BIT)
        c.reports.read()
        until("report read") { c.reports.state.value.let { it.busy == null && it.extra != null } }
        assertEquals(7, c.diag.ecus().size)
        assertTrue(c.reports.data().unread.isEmpty())
    }

    /** A guided test on the demo car, through the same controller the screen uses. */
    @Test fun misfireTestSavesAndClearsTheEngineCodes() = runBlocking {
        c.connection.connectDemo()
        scanned(DemoCar.GENESIS)
        c.workflows.timeScale = 0.02
        c.workflows.start(WorkflowId.MISFIRE)
        val w = c.workflows.running.value!!.workflow
        until("the swap") { w.state.value.step?.ask == Ask.SWAP_COIL }
        w.act(UserAction.PRIMARY)
        until("finished") { w.state.value.done }
        assertTrue(w.state.value.toString(), w.state.value.findings!!.first().title.contains("stayed on #1"))
        assertEquals("the car page knows", setOf(Ecus.ENGINE), c.diag.scan.value.cleared!!.entries.map { it.key }.toSet())
        assertEquals(emptyList<String>(), codes(EcuKind.ENGINE))
        c.workflows.timeScale = 1.0
    }

    @Test fun terminalBlocksWrites() = runBlocking {
        c.diag.autoScan.set(false)
        connect(DemoCar.GENESIS)
        c.terminal.submit(listOf("2EF190"))
        until("blocked") { c.terminal.lines.value.any { it.text.startsWith("Blocked:") } }
        c.terminal.submit(listOf("04"))
        until("asked first") { c.terminal.pending.value != null }
    }

    /** Someone else's file, tried on this car, saved, and confirmed on it. */
    @Test fun obdbFileToConfirmedValue() = runBlocking {
        c.diag.autoScan.set(false)
        g.customPids = emptyList()
        g.connect(DemoTransport(speedKmh = 20.0, responseDelayMs = 1, startMonitoring = false))
        // Own values are kept for each car, so it has to be known which one this is.
        until("the VIN is read") { c.diag.engine.value.vin == DemoCar.GENESIS.vin && c.diag.scan.value.busy == null }
        c.customPids.import("""{"commands":[
            {"hdr":"7D1","rax":"7D9","cmd":{"21":"01"},"signals":[
              {"id":"S","name":"Speed","fmt":{"bix":32,"len":8,"max":255,"unit":"kilometersPerHour"}},
              {"id":"W","name":"Wrong","fmt":{"bix":24,"len":8,"max":20}}]},
            {"hdr":"7D1","rax":"7D9","cmd":{"21":"77"},"signals":[{"id":"N","name":"Not there","fmt":{"len":8}}]}]}""")
        c.customPids.tryCandidates()
        until("the file was tried") { c.customPids.state.value.candidates?.tried == true && c.customPids.state.value.busy == null }
        val r = c.customPids.state.value.candidates!!
        assertEquals(listOf("Speed" to 20.0), r.found.map { it.signal.pid.name to it.value })
        assertEquals(1, r.answered)
        assertEquals(1, r.implausible)
        c.customPids.tick(0)
        c.customPids.saveTicked()
        val p = g.customPids.single()
        assertEquals("reported by others", p.trustLabel(c.customPids.car))
        assertEquals(" · not confirmed", c.customPids.warning(p.id))
        assertNull(c.customPids.save(p, confirmed = true))
        assertEquals("", c.customPids.warning(p.id))
        assertNull(c.customPids.save(g.customPids.single().copy(formula = "D"), confirmed = false)) // another formula: a new guess
        assertEquals("a guess", g.customPids.single().trustLabel(c.customPids.car))
        c.customPids.delete(g.customPids.single())
    }

    @Test fun findsTheBrakeSwitch() = runBlocking {
        val demo = DemoTransport(speedKmh = 0.0, responseDelayMs = 1, startMonitoring = false)
        c.diag.autoScan.set(false)
        g.connect(demo)
        until("the VIN is known") { c.diag.scan.value.vin == DemoCar.GENESIS.vin }
        c.diag.scan()
        scanned(DemoCar.GENESIS)
        c.finder.choose(c.diag.scan.value.modules.first { it.req == "7D1" })
        fun done() = c.finder.state.value.busy == null
        c.finder.sweep()
        until("blocks read") { done() && c.finder.state.value.swept }
        assertEquals(setOf("2101", "2102"), c.finder.state.value.blocks.keys)
        c.finder.capture(first = true)
        until("A") { done() && c.finder.state.value.a != null }
        demo.demoBrake = true
        c.finder.capture(first = false)
        until("B") { done() && c.finder.state.value.b != null }
        val p = c.finder.pid(c.finder.state.value.rows.first())
        assertEquals(listOf("7D1", "2101", "F"), listOf(p.header, p.request, p.formula))
        // Standing still, no live value changed, so nothing is suggested for the scale.
        assertTrue(c.finder.state.value.rows.all { it.hint == null })
    }

    @Test fun carRecordIsWritten() = runBlocking {
        c.diag.autoScan.set(false)
        assertNull("not connected", c.records.write())
        met(DemoCar.VW_11BIT)
        val text = c.records.write()!!.readText() // reads the car first
        val r = io.github.gustavotm7.obd.support.CarRecord.decode(text)
        assertTrue(text, r.name.contains("demo") && r.modules.size == c.diag.scan.value.modules.size && r.replies.size > 20)
        assertTrue(r.facts.any { it.key.startsWith("adapter check") })
        assertTrue(text, !text.contains(DemoCar.VW_11BIT.vin.takeLast(6)))
    }
}
