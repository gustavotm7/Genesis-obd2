package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.LogReader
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
import java.io.File
import java.nio.file.Files

/**
 * End to end: the recorded highway drive goes through the demo adapter (ATMA output, BUFFER
 * FULL handling, stop character), the session and the live wheel monitor, the same path as on
 * the car. Played 4× faster (about 30 s); the monitor's clock runs 4× faster too, so speeds stay real.
 * A parser or monitor change that breaks real-car data fails here.
 */
class FixtureReplayTest {
    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "testdata/fixtures/$name")
            if (f.exists()) return f
            dir = dir.parentFile
        }
        error("testdata/fixtures/$name not found")
    }

    @Test fun highwayDriveThroughTheLivePath() = runBlocking {
        val speed = 4.0
        val frames = LogReader.compressGaps(LogReader.readFrames(fixture("genesis_4b1_highway_faults.csv").readText()))
        val durationMs = frames.last().tMs - frames.first().tMs
        val log = SessionLogger(Files.createTempDirectory("fx").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ElmSession(scope, log)
        session.connect(
            DemoTransport(responseDelayMs = 2, replay = frames, replayName = "highway", replaySpeed = speed),
            Vehicles.GenesisBK2,
        )
        val t0 = System.nanoTime()
        val mon = WheelMonitor(
            scope, session, log, Vehicles.GenesisBK2, 2.0,
            monoClock = { ((System.nanoTime() - t0) / 1e6 * speed).toLong() },
            windowMs = 1500,
        )
        mon.start()
        delay((durationMs / speed).toLong() + 1500)
        mon.stop()
        while (mon.isRunning) delay(50)
        val r = mon.state.value.report!!
        println(r.toText())
        // The same three RL fault onsets as the offline analysis (FixtureAcceptanceTest).
        assertEquals(r.toText(), 3, r.faults.size)
        assertTrue(r.faults.all { it.wheel == RL })
        listOf(100.0, 120.0, 105.0).zip(r.faults.map { it.speedKmh!! }).forEach { (want, got) -> assertEquals(r.toText(), want, got, 10.0) }
        assertTrue(r.toText(), r.frames > frames.size * 0.8)
        session.disconnect()
    }
}
