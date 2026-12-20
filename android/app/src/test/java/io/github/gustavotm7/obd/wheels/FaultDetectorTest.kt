package io.github.gustavotm7.obd.wheels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drives [FaultDetector] and [DriveReportBuilder] together with simulated frames. */
class Bench {
    val calc = PulseSpeedCalculator(intArrayOf(92, 92, 94, 94), 2.0)
    val det = FaultDetector()
    val report = DriveReportBuilder(0, calc)
    val sim = Sim()
    val events = mutableListOf<WheelEvent>()
    private val frozen = DoubleArray(4) { Double.NaN }

    fun freeze(w: Int) { frozen[w] = sim.hold(w) }
    fun release(w: Int) { frozen[w] = Double.NaN }

    fun drive(seconds: Double, kmh: DoubleArray) {
        repeat((seconds * 50).toInt()) {
            val (t, n) = sim.frame(kmh)
            for (w in 0 until 4) if (!frozen[w].isNaN()) {
                sim.set(w, frozen[w])
                n[w] = frozen[w].toLong().toInt() and 0xFF
            }
            val s = calc.onFrame(t, n)
            val e = det.onStep(s, t, n.joinToString(" ") { "%02X".format(it) })
            report.onStep(s, e, det)
            events += e
        }
    }

    fun count(t: EventType) = events.count { it.type == t }
}

class FaultDetectorTest {
    @Test fun healthyDriveHasNoEvents() {
        val b = Bench()
        b.drive(30.0, doubleArrayOf(80.0, 80.0, 79.92, 80.0))
        assertTrue(b.events.map { it.message }.toString(), b.events.isEmpty())
    }

    @Test fun abSLatchIsOneOnsetNotContinuousDropout() {
        // As on the highway log: RL matches RR, then freezes and stays frozen for a minute.
        val b = Bench()
        b.drive(20.0, kmh4(102.0))
        b.freeze(RL)
        b.drive(60.0, kmh4(102.0))
        assertEquals(1, b.count(EventType.FAULT_ONSET))
        assertEquals(0, b.count(EventType.STALL))
        assertEquals(0, b.count(EventType.DEVIATION))
        val onset = b.events.first { it.type == EventType.FAULT_ONSET }
        assertEquals(RL, onset.wheel)
        assertEquals(102.0, onset.speedKmh!!, 1.0)
        assertEquals(1.0, onset.ratioBefore!!, 0.01)
        assertTrue(b.det.latched(RL))
        // Snapshot: 2 s before the freeze at ~50 frames/s, plus the 0.5 s to confirm it.
        assertTrue("snapshot ${onset.snapshot.size}", onset.snapshot.size in 120..130)
        assertTrue(onset.snapshot.first().tMs <= onset.tMs - 1980)
        val r = b.report.build()
        assertEquals(1, r.onsets[RL])
        assertEquals(60.0, r.latchedS[RL], 0.6)
        assertEquals(102.0, r.faults[0].speedKmh!!, 1.0)
    }

    @Test fun resumeAfterClearIsCredited() {
        val b = Bench()
        b.drive(20.0, kmh4(100.0))
        b.freeze(RL)
        b.drive(10.0, kmh4(100.0))
        b.det.lastClearMs = b.sim.t
        b.drive(2.0, kmh4(100.0)) // the module takes a moment to release it
        b.release(RL)
        b.drive(10.0, kmh4(100.0))
        val resumed = b.events.single { it.type == EventType.RESUMED }
        assertEquals(true, resumed.afterClear)
        assertTrue(!b.det.latched(RL))
        val r = b.report.build()
        assertEquals(12.0, r.faults.single().latchedS!!, 0.2)
        assertEquals(0, b.count(EventType.DEVIATION))
    }

    @Test fun threeHighwayFaultsWithHealthyStraightsBetween() {
        val b = Bench()
        val healthy = doubleArrayOf(100.0, 100.0, 99.9, 100.0)
        for (speed in listOf(100.0, 115.0, 102.0)) {
            b.drive(60.0, healthy)
            b.drive(5.0, doubleArrayOf(speed, speed, speed * 0.999, speed))
            b.freeze(RL)
            b.drive(20.0, kmh4(speed))
            b.det.lastClearMs = b.sim.t
            b.release(RL)
        }
        b.drive(30.0, healthy)
        val r = b.report.build()
        assertEquals(listOf(100.0, 115.0, 102.0), r.faults.map { Math.round(it.speedKmh!!).toDouble() })
        assertEquals(0.999, r.rlRrStraight!!, 0.0005)
        assertEquals(0, r.stalls.sum())
        assertTrue(r.verdict(), r.verdict().startsWith("RL 3 fault(s) at 100, 115, 102 km/h"))
    }

    @Test fun oneFrameStallIsAStallNotAFault() {
        val b = Bench()
        b.drive(10.0, kmh4(50.0)) // ~13 pulses per frame
        b.freeze(RL)
        b.drive(0.02, kmh4(50.0))
        b.release(RL)
        b.drive(5.0, kmh4(50.0))
        assertEquals(1, b.count(EventType.STALL))
        assertEquals(0, b.count(EventType.FAULT_ONSET))
        assertEquals(RL, b.events.first().wheel)
    }

    @Test fun shortFreezeBelowHalfASecondIsAStall() {
        val b = Bench()
        b.drive(10.0, kmh4(60.0))
        b.freeze(RR)
        b.drive(0.3, kmh4(60.0))
        b.release(RR)
        b.drive(5.0, kmh4(60.0))
        assertEquals(1, b.count(EventType.STALL))
        assertEquals(0, b.count(EventType.FAULT_ONSET))
    }

    @Test fun noFaultWhenTheCarStops() {
        val b = Bench()
        b.drive(10.0, kmh4(40.0))
        b.drive(10.0, kmh4(0.0))
        b.drive(10.0, kmh4(3.0))
        assertTrue(b.events.isEmpty())
    }

    @Test fun deviationOnStraight() {
        val b = Bench()
        b.drive(6.0, doubleArrayOf(60.0, 60.0, 58.0, 60.0)) // RL −3.3 %
        assertEquals(1, b.count(EventType.DEVIATION))
    }

    @Test fun noDeviationInATurn() {
        val b = Bench()
        b.drive(6.0, doubleArrayOf(57.6, 62.4, 57.6, 62.4))
        assertEquals(0, b.count(EventType.DEVIATION))
    }

    @Test fun onsetCarriesWallTime() {
        val b = Bench()
        b.drive(5.0, kmh4(100.0))
        b.freeze(RL)
        b.drive(1.0, kmh4(100.0))
        assertNotNull(b.events.single().snapshot.lastOrNull())
    }
}
