package io.github.gustavotm7.obd.control

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The profile follows the car: by its VIN, at once, without a tap or a restart. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VehicleTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val g = app.graph
    private val c = g.controllers

    @After fun close() = runBlocking { g.session.disconnect() }

    /** A demo car that the app takes for a real one, so that it is remembered. */
    private class RealCar(private val demo: DemoTransport) : Transport by demo { override val simulated = false }

    private fun car(car: DemoCar) = RealCar(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = true, car = car))

    /** Connects and waits until the automatic scan is over. */
    private suspend fun connect(t: Transport) {
        val before = g.session.connectionId
        val lastScan = c.diag.scan.value.lastScanMs
        g.connect(t)
        until("connected") { g.session.connectionId != before && g.session.state.value is SessionState.Ready }
        until("scanned") { c.diag.scan.value.let { it.busy == null && ((it.lastScanMs != null && it.lastScanMs != lastScan) || it.message != null) } }
    }

    private suspend fun until(what: String, condition: () -> Boolean) = withTimeout(40_000) {
        while (!condition()) delay(10)
        assertTrue(what, condition())
    }

    private fun log() = g.logger.run { flush(); file }

    @Test fun eachCarBringsItsOwnTools() = runBlocking {
        assertEquals(Vehicles.AnyCar, g.profile)
        val first = log()
        connect(car(DemoCar.GENESIS))
        assertEquals(Vehicles.GenesisBK2, g.profile)
        assertTrue(g.wheels.supported && c.workflows.available(WorkflowId.TURBO_PULL) && c.workflows.available(WorkflowId.WHEEL_SENSOR))
        assertEquals("7D1", c.diag.absKey)
        // The session began before the car was known: same file, now with its name.
        assertFalse(first.exists())
        val genesis = log()
        assertTrue(genesis.name, genesis.name == first.name.replace("AnyCar", "GenesisBK2"))
        assertTrue(genesis.readText().let { ",app_start," in it && ",connect," in it })
        c.live.select(listOf(0x0C, 0x0B))

        // The next car is another one.
        delay(1100) // a file's name has the second in it
        connect(car(DemoCar.HONDA_29BIT))
        assertEquals(Vehicles.AnyCar, g.profile)
        assertFalse(g.wheels.supported || c.workflows.available(WorkflowId.TURBO_PULL))
        assertEquals(null, c.diag.absKey)
        assertTrue("the values chosen for the Genesis are not this car's", c.live.state.value.selected.size > 2)
        val honda = log()
        assertTrue(honda.name, honda.name.startsWith("OBD_AnyCar_"))
        assertTrue("its whole connection is in its own file", honda.readText().let { ",connect," in it && ",ATI," in it && "SHHFK7H50KU000001" in it && "KMHHT6KD4EU100000" !in it })
        assertTrue(genesis.exists())

        // And back: its choice of values is there again.
        connect(car(DemoCar.GENESIS))
        assertEquals(Vehicles.GenesisBK2, g.profile)
        assertEquals(listOf(0x0C, 0x0B), c.live.state.value.selected)
        c.wheels()
    }

    private suspend fun AppControllers.wheels() {
        g.wheels.start()
        until("wheel speeds") { g.wheels.state.value.speeds != null }
        g.wheels.stop()
        g.wheels.join()
        assertEquals("the adapter is in order afterwards", 800.0, g.obd.readLive(listOf(0x0C)).getValue(0x0C).value, 30.0)
    }

    /** The last car is known without connecting, and its protocol is tried first; any other one is still found. */
    @Test fun remembersTheLastCarAndItsProtocol() = runBlocking {
        connect(car(DemoCar.GENESIS))
        assertEquals("6", g.prefs.getString("protocol", null))
        val next = AppGraph(app)
        assertEquals(Vehicles.GenesisBK2, next.profile)
        assertTrue(next.logger.file.name.startsWith("OBD_GenesisBK2_"))
        next.logger.close()

        delay(1100)
        connect(car(DemoCar.HONDA_29BIT))
        val rows = log().readText()
        assertTrue("first the usual one", ",ATSP6," in rows)
        assertTrue("then all of them", rows.indexOf(",ATSP0,") > rows.indexOf(",ATSP6,"))
        assertEquals("7", g.prefs.getString("protocol", null))
        assertTrue(c.diag.engine.value.codes!!.stored.map { it.code } == listOf("P0301"))

        connect(car(DemoCar.HONDA_29BIT))
        assertFalse("no search the second time", ",ATSP0," in log().readText().substringAfterLast(",connect,"))
    }

    /** A demo is only a look: it changes nothing for the real car. */
    @Test fun aDemoIsNotRemembered() = runBlocking {
        connect(car(DemoCar.HONDA_29BIT))
        connect(DemoTransport(responseDelayMs = 1, startMonitoring = false))
        assertEquals("the demo shows all its tools", Vehicles.GenesisBK2, g.profile)
        assertEquals("AnyCar" to "7", g.prefs.getString("last_vehicle", null) to g.prefs.getString("protocol", null))
    }

    /** Ignition off: nothing is known about the car, so nothing changes. */
    @Test fun aSilentCarChangesNothing() = runBlocking {
        connect(car(DemoCar.GENESIS))
        val file = log()
        connect(RealCar(DemoTransport(responseDelayMs = 1, startMonitoring = false, unanswered = setOf("0100", "0902"))))
        assertEquals(Vehicles.GenesisBK2, g.profile)
        assertEquals(file, log())
        assertTrue(c.diag.scan.value.message!!, c.diag.scan.value.message!!.contains("does not answer"))
        val tries = log().readText().substringAfterLast(",connect,").lines().count { ",ELM,,0100," in it }
        assertEquals("when connecting, with the usual protocol, and with all of them", 3, tries)
        assertNotEquals("not taken for a car without a VIN", "", g.prefs.getString("last_vehicle", null))
    }

    @Test fun chosenByHand() = runBlocking {
        c.live.select(listOf(0x0D))
        g.choose(Vehicles.S2000, vin = null)
        until("applied") { g.profile == Vehicles.S2000 }
        assertEquals("S2000", g.prefs.getString("vehicle", null))
        assertTrue(g.logger.file.name.startsWith("OBD_S2000_"))
        // The VIN still decides when there is one. (The demo car would answer on the S2000's K-line too, a real one does not.)
        g.prefs.edit().putString("protocol", "6").commit()
        connect(car(DemoCar.GENESIS))
        assertEquals(Vehicles.GenesisBK2, g.profile)
        g.choose(Vehicles.AnyCar, vin = DemoCar.GENESIS.vin)
        delay(200)
        assertEquals(Vehicles.GenesisBK2, g.profile)
    }

    @Test fun whichProfileForWhichCar() {
        val genesis = "KMHHT6KD4EU100000"
        val honda = "SHHFK7H50KU000001"
        for (chosen in Vehicles.all) {
            assertEquals("the VIN decides", Vehicles.GenesisBK2, Vehicles.forCar(chosen, genesis))
            assertEquals("no VIN: what was chosen", chosen, Vehicles.forCar(chosen, null))
        }
        assertEquals("a Honda, and nothing tells it is no FA5", Vehicles.CivicSiFA5, Vehicles.forCar(Vehicles.CivicSiFA5, honda))
        assertEquals("not an AP1", Vehicles.AnyCar, Vehicles.forCar(Vehicles.S2000, honda))
        assertEquals("not a BMW", Vehicles.AnyCar, Vehicles.forCar(Vehicles.E46_330i, honda))
        assertEquals(Vehicles.AnyCar, Vehicles.forCar(Vehicles.GenesisBK2, honda))
        assertEquals("ATSP6", Vehicles.link("6").initCommands.single { it.startsWith("ATSP") })
        assertEquals(Vehicles.AnyCar, Vehicles.link(null))
    }
}
