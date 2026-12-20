package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.diag.AbsDiagnostics
import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.WheelMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class Phase4Test {
    @Test fun busInitOkIsNotAnError() {
        val r = ElmParser.parse("0100", "BUS INIT: ...OK\r41 00 BE 1F B8 10\r")
        assertNull(r.error)
        assertEquals(listOf("41 00 BE 1F B8 10"), r.lines)
        assertTrue(ElmParser.parse("0100", "BUS INIT: ...ERROR\r").error != null)
    }

    @Test fun powerEstimate() {
        // 100 g/s of air at λ 1: 100 / 14.7 × 43 kJ × 0.30 = 87.8 kW = 119 CV.
        val p = Power.estimate(mapOf(0x0C to 6000.0, 0x10 to 100.0), 1.998)!!
        assertEquals("MAF", p.method)
        assertEquals(119.3, p.cv, 0.2)
        assertEquals(139.7, p.torqueNm!!, 0.5)
        // Rich mixture adds no power; lean divides it.
        assertEquals(p.cv, Power.estimate(mapOf(0x0C to 6000.0, 0x10 to 100.0, 0x24 to 0.78), 1.998)!!.cv, 1e-9)
        assertEquals(p.cv / 1.1, Power.estimate(mapOf(0x0C to 6000.0, 0x10 to 100.0, 0x24 to 1.1), 1.998)!!.cv, 1e-6)
        // Without MAF: speed-density from MAP 200 kPa, 25 °C, 6000 rpm on 1.998 L.
        val sd = Power.estimate(mapOf(0x0C to 6000.0, 0x0B to 200.0, 0x0F to 25.0), 1.998)!!
        assertEquals("MAP (speed-density)", sd.method)
        assertEquals(210.0, sd.airGs, 1.0)
        assertNull(Power.estimate(mapOf(0x0B to 200.0), 1.998))
    }

    @Test fun profiles() {
        assertEquals(Vehicles.GenesisBK2, Vehicles.byId(null))
        assertEquals(Vehicles.S2000, Vehicles.byId("S2000"))
        assertEquals(4, Vehicles.all.map { it.id }.toSet().size)
        assertTrue(Vehicles.all.all { it.id.all(Char::isLetterOrDigit) }) // used in the CSV name
    }

    @Test fun s2000OnKLine() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("k").toFile(), "S2000")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ElmSession(scope, log)
        s.connect(DemoTransport(responseDelayMs = 5, startMonitoring = false), Vehicles.S2000)
        val info = (s.state.value as SessionState.Ready).info
        assertEquals("3", info.protocolNumber)
        assertTrue(info.vehicleResponds)
        val obd = ObdService(s, log, Vehicles.S2000)
        val live = obd.readLive(listOf(0x0C, 0x05, 0x0D))
        assertEquals(800.0, live[0x0C]!!.value, 0.0)
        assertEquals(50.0, live[0x05]!!.value, 0.0)
        assertTrue(obd.codes().stored.isEmpty())
        assertNull(obd.vin())
        // No wheel or ABS mapping for this car: both refuse cleanly.
        val mon = WheelMonitor(scope, s, log, Vehicles.S2000, 2.0)
        assertFalse(mon.supported)
        mon.start()
        assertFalse(mon.isRunning)
        assertFalse(AbsDiagnostics(s, log, Vehicles.S2000).readCodes().ok)
        s.disconnect()
    }

    @Test fun kLineCodesOverSeveralLines() {
        assertEquals(
            listOf("P0301", "P0420", "P0171", "P0505"),
            listOf(listOf(0x03, 0x01, 0x04, 0x20, 0x01, 0x71), listOf(0x05, 0x05, 0x00, 0x00, 0x00, 0x00))
                .flatMap { ObdService.parseCodes(it, can = false) }.map { it.code },
        )
    }
}
