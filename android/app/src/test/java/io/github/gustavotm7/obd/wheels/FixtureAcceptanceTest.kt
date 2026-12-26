package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Phase 1 acceptance: the real logs in /testdata (recorded on the car with the web tool) must give
 * the results in testdata/README.md, which come from testdata/analyze_4b1.py.
 */
class FixtureAcceptanceTest {
    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, "testdata/fixtures/$name")
            if (f.exists()) return f
            dir = dir.parentFile
        }
        error("testdata/fixtures/$name not found")
    }

    private val cfg = Vehicles.GenesisBK2.wheels!!

    /** Code clears from the ABS events file, so resumes are credited to them. */
    private fun clearTimes(): List<Long> = fixture("genesis_highway_abs_events.csv").readLines().drop(1)
        .map { it.split(",") }.filter { it.size >= 3 && it[1] == "ABS" && it[2] == "clear" }.map { it[0].toLong() }

    private fun summary(r: DriveReport) = r.toText()

    @Test fun decodesTheFixtureFormat() {
        val f = LogReader.readFrames(fixture("genesis_4b1_highway_faults.csv").readText())
        assertEquals(4968, f.size)
        assertEquals(listOf(0x25, 0x80, 0x18, 0x81, 0, 0, 0, 0x3E), f[0].data.toList())
        assertEquals(15000, LogReader.readFrames(fixture("genesis_4b1_city_clean.csv").readText()).size)
    }

    @Test fun highwayHasThreeRlOnsets() {
        val frames = LogReader.readFrames(fixture("genesis_4b1_highway_faults.csv").readText())
        val res = LogAnalysis.analyse(frames, cfg, 2.0, clearTimes())
        val r = res.report
        println(summary(r))
        res.events.forEach { println("EVENT ${it.type} ${it.message}") }

        // 3 RL fault onsets at about 100, 120 and 105 km/h, nothing on the other wheels.
        assertEquals(summary(r), 3, r.faults.size)
        assertTrue(r.faults.all { it.wheel == RL })
        val speeds = r.faults.map { it.speedKmh!! }
        listOf(100.0, 120.0, 105.0).zip(speeds).forEach { (want, got) -> assertEquals(summary(r), want, got, 5.0) }
        // RL matched RR right up to each fault.
        r.faults.forEach { assertEquals(1.0, it.ratioBefore!!, 0.02) }
        // About 29 s latched in total, reported as latched, not as dropouts or stalls.
        assertEquals(summary(r), 29.0, r.latchedS[RL], 2.0)
        assertEquals(0, r.stalls.sum())
        assertEquals(0, r.deviations)
        // Healthy running between the faults: about 0.999. (analyze_4b1.py prints 0.998 because it
        // counts the latch jumps to FF as pulses and keeps a half-frozen window; without those,
        // its own method gives 0.9996. See testdata/APP_RESULTS.md.)
        assertEquals(summary(r), 0.999, r.rlRrStraight!!, 0.002)
        assertEquals(summary(r), 0.999, r.flFrStraight!!, 0.0015)
        // The script says 126, from short windows: frames arrive unevenly over Bluetooth. The car sends one every
        // 20 ms, and counting frames instead of trusting their arrival gives 117 to 119.
        assertEquals(118.0, r.maxKmh, 2.0)
        assertEquals(3, res.events.count { it.type == EventType.FAULT_ONSET })
    }

    @Test fun cityHasNoFaults() {
        val frames = LogReader.readFrames(fixture("genesis_4b1_city_clean.csv").readText())
        val res = LogAnalysis.analyse(frames, cfg, 2.0)
        val r = res.report
        println(summary(r))
        res.events.forEach { println("EVENT ${it.type} ${it.message}") }
        assertEquals(summary(r), 0, r.faults.size)
        assertEquals(0.0, r.latchedS[RL], 0.0)
        assertEquals(0, r.stalls.sum())
        assertEquals(0, r.deviations)
        assertEquals(summary(r), 0.9997, r.rlRrStraight!!, 0.0015)
        assertEquals(summary(r), 0.999, r.flFrStraight!!, 0.0015)
        assertEquals(85.0, r.maxKmh, 2.0)
    }
}
