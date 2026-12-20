package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.RecordedFrame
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

class ReplayTransportTest {
    @Test fun replayedLatchReachesTheLiveMonitor() = runBlocking {
        // 9 s at 100 km/h, RL frozen from 4 s on, recorded at 47 frames/s.
        val sim = Sim()
        var frozen: Double? = null
        val frames = (0 until 9 * 47).map { k ->
            if (k == 4 * 47) frozen = sim.hold(RL)
            val (t, n) = sim.frame(kmh4(100.0), periodMs = if (k % 47 == 0) 22 else 21)
            frozen?.let { sim.set(RL, it); n[RL] = it.toLong().toInt() and 0xFF }
            val data = n.toList() + listOf(0, 0, 0, k and 0xFF)
            RecordedFrame(t, data.toIntArray(), data.joinToString(" ") { "%02X".format(it) })
        }
        val log = SessionLogger(Files.createTempDirectory("r").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ElmSession(scope, log)
        session.connect(DemoTransport(responseDelayMs = 5, replay = frames, replayName = "test.csv"), Vehicles.GenesisBK2)
        val mon = WheelMonitor(scope, session, log, Vehicles.GenesisBK2, 2.0, windowMs = 1500)
        mon.start()
        delay(8500)
        mon.stop()
        while (mon.isRunning) delay(50)
        val r = mon.state.value.report!!
        assertEquals(r.toText(), 1, r.faults.size)
        assertEquals(RL, r.faults[0].wheel)
        assertEquals(100.0, r.faults[0].speedKmh!!, 8.0) // arrival-time jitter in a coroutine test
        assertTrue(r.toText(), r.frames > 250)
        session.disconnect()
    }
}
