package io.github.gustavotm7.obd.control

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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

    @After fun close() = runBlocking { g.session.disconnect() }

    private suspend fun connect(car: DemoCar, faults: Boolean = true, unanswered: Set<String> = emptySet()) =
        g.session.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = faults, car = car, unanswered = unanswered), g.profile)

    private suspend fun until(what: String, condition: () -> Boolean) {
        try {
            withTimeout(30_000) { while (!condition()) delay(10) }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            throw AssertionError("Never happened: $what. Live ${c.live.state.value.let { "${it.running} ${it.message}" }}, gauges ${c.gauges.state.value}, engine ${c.diag.engine.value}, scan ${c.diag.scan.value}")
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
        until("the first car's data is gone") { c.diag.engine.value.vin == null && c.diag.engine.value.codes == null }
        assertTrue(c.diag.scan.value.modules.isEmpty())
        assertNull(c.diag.plateVin.value)
        assertNull(c.reports.health().vinEcu)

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
        c.gauges.start()
        until("gauges run, live data stopped") { c.gauges.state.value.running && !c.live.state.value.running }
        until("the gauges read boost") { c.gauges.state.value.peakBoostBar != null }
        c.gauges.stop()
        until("gauges stopped") { !c.gauges.state.value.running }
        assertNull("stopping is not an error", c.gauges.state.value.message)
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
        c.diag.clearAll()
        until("cleared") { c.diag.scan.value.busy == null && c.diag.scan.value.message != null }
        val left = c.diag.engine.value.codes!!.let { it.stored + it.pending }
        assertEquals(c.diag.scan.value.message, left.isEmpty(), !c.diag.scan.value.message!!.contains("Engine:"))
        // The demo's VSA code is a live fault: it returns at once, and the message must say so.
        val back = c.diag.scan.value.modules.filter { it.codes!!.codes.isNotEmpty() }
        assertTrue(back.isNotEmpty())
        back.forEach { assertTrue(c.diag.scan.value.message!!.contains("${it.name}: 1 code(s) came straight back")) }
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
        g.session.connect(DemoTransport(speedKmh = 20.0, responseDelayMs = 1, startMonitoring = false), g.profile)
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
        assertNotNull("the VIN is not known yet", c.customPids.save(p, confirmed = true))

        c.diag.scan()
        until("the VIN is read") { c.diag.engine.value.vin == DemoCar.GENESIS.vin && c.diag.scan.value.busy == null }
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
        g.session.connect(demo, g.profile)
        delay(300) // the controllers forget the last car first, which would cancel a scan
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
        connect(DemoCar.VW_11BIT)
        delay(300)
        assertNull("nothing scanned yet", c.records.write())
        c.diag.scan()
        scanned(DemoCar.VW_11BIT)
        val text = c.records.write()!!.readText()
        val r = io.github.gustavotm7.obd.support.CarRecord.decode(text)
        assertTrue(text, r.name.contains("demo") && r.modules.size == c.diag.scan.value.modules.size && r.replies.size > 20)
        assertTrue(r.facts.any { it.key.startsWith("adapter check") })
        assertTrue(text, !text.contains(DemoCar.VW_11BIT.vin.takeLast(6)))
    }
}
