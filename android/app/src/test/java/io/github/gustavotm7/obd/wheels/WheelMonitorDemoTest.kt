package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class WheelMonitorDemoTest {
    @Test fun monitorsThenLeavesTheAdapterUsable() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("w").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ElmSession(scope, log)
        session.connect(DemoTransport(responseDelayMs = 5, speedKmh = 36.0), Vehicles.GenesisBK2)
        val mon = WheelMonitor(scope, session, log, Vehicles.GenesisBK2, 2.0, windowMs = 700)

        mon.start()
        delay(4000)
        val live = mon.state.value
        assertTrue(live.status, live.running)
        val sp = live.speeds!!
        for (i in 0 until 4) assertEquals("wheel $i: ${sp.toList()}", 36.0, sp[i], 36.0 * 0.12)
        assertTrue("fps ${live.framesPerS}", live.framesPerS > 30)

        mon.stop()
        while (mon.isRunning) delay(50)
        val r = mon.state.value.report!!
        assertTrue("windows ${r.windows}", r.windows >= 4)
        assertEquals(0, r.stalls.sum())
        assertEquals(0, r.faults.size)
        assertTrue(r.frames > 120)

        // Filters cleared: normal requests work again.
        assertEquals("ELM327 v1.5", session.command("ATI").text)
        assertEquals("7E8 06 41 00 BE 3F A8 13", session.command("0100").text)

        log.flush()
        val csv = log.file.readText()
        assertTrue(csv.contains(",CAN,4B1,frame,"))
        assertTrue(csv.contains(",CALC,4B1,RL_speed,,"))
        assertTrue(csv.contains(",REPORT,4B1,Verdict,"))
        session.disconnect()
    }
}
