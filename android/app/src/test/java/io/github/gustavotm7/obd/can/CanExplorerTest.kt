package io.github.gustavotm7.obd.can

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.SignalMapping
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CanExplorerTest {
    @Test fun counterIsRecognised() {
        val s = ByteDiff.stats((0 until 50).map { (it * 0x11) and 0xFF }, 256)!!
        assertTrue(s.counterLike)
        assertTrue(!ByteDiff.stats(List(50) { 7 }, 256)!!.counterLike)
    }

    @Test fun rankingFindsTheSignalNotTheCounter() {
        fun frames(speed: Int, n: Int) = (0 until n).map { k -> intArrayOf(0, speed shr 8, speed and 0xFF, 0x10, k and 0xFF) }
        val a = mapOf("1F1" to frames(0, 50), "153" to (0 until 50).map { intArrayOf(0x20, it and 0xFF) })
        val b = mapOf("1F1" to frames(5000, 50).mapIndexed { i, f -> f.also { it[2] = (it[2] + i) and 0xFF } }, "153" to (0 until 50).map { intArrayOf(0x20, (it + 99) and 0xFF) })
        val r = ByteDiff.rank(a, b)
        assertEquals("1F1", r.first().id)
        assertTrue(r.first().start in 1..2)
        // Counters (1F1 byte 5, 153 byte 2) change in both captures: never near the top.
        assertTrue(r.take(3).none { it.start == 4 || it.id == "153" })
    }

    @Test fun mappingDecodeAndStorage() {
        val speed = SignalMapping("Speed", "1F1", 2, 2, bigEndian = true, scale = 0.01, unit = "km/h")
        assertEquals(50.0, speed.decode(intArrayOf(0, 0x13, 0x88, 0))!!, 1e-9)
        val steer = SignalMapping("Steering", "2B0", 1, 2, bigEndian = false, signed = true, scale = 0.1, unit = "°")
        assertEquals(-90.0, steer.decode(intArrayOf(0x7C, 0xFC))!!, 1e-9)
        val back = SignalMapping.decodeAll(SignalMapping.encodeAll(listOf(speed, steer)))
        assertEquals(listOf(speed, steer), back)
    }

    @Test fun discoverAndCaptureOnTheDemoBus() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("c").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        suspend fun session(kmh: Double) = ElmSession(scope, log).also {
            it.connect(DemoTransport(responseDelayMs = 5, speedKmh = kmh), Vehicles.GenesisBK2)
        }

        val parked = session(0.0)
        val ex = CanExplorer(parked, log, Vehicles.GenesisBK2)
        val ids = ex.discover(bursts = 6, burstMs = 300).map { it.id }
        assertEquals(DemoTransport.BUS_IDS.sorted(), ids)
        val probe = listOf("153", "1F1", "2B0", "316")
        val a = ex.capture("parked", probe, perIdMs = 500)
        // Normal requests still work after unfiltered monitoring.
        assertEquals("7E8 06 41 00 BE 3F A8 13", parked.command("0100").text)
        parked.disconnect()

        val rolling = session(50.0)
        val b = CanExplorer(rolling, log, Vehicles.GenesisBK2).capture("rolling", probe, perIdMs = 500)
        rolling.disconnect()

        assertTrue(a.total > 40 && b.total > 40)
        val top = ByteDiff.rank(a.frames, b.frames)
        assertTrue(top.take(3).toString(), top.take(3).all { it.id == "1F1" || it.id == "316" })
        assertTrue(top.toString(), top.take(5).none { it.a.counterLike && it.b.counterLike })
    }
}
