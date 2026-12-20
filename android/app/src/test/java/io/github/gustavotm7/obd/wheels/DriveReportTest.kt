package io.github.gustavotm7.obd.wheels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveReportTest {
    private fun turn(v: Double, left: Boolean): DoubleArray {
        val k = if (left) -0.04 else 0.04
        return doubleArrayOf(v * (1 + k), v * (1 - k), v * (1 + k), v * (1 - k))
    }

    @Test fun reproducesTheCityAnalysis() {
        // Straights with RL/RR 0.999, RL low only in left turns, a stop and two crawls.
        val b = Bench()
        b.drive(5.0, kmh4(0.0))
        b.drive(60.0, doubleArrayOf(60.0, 60.0, 59.94, 60.0))
        b.drive(10.0, turn(40.0, left = true))
        b.drive(30.0, doubleArrayOf(60.0, 60.0, 59.94, 60.0))
        b.drive(10.0, turn(40.0, left = false))
        b.drive(5.0, kmh4(6.0))
        b.drive(5.0, kmh4(40.0))
        b.drive(3.0, kmh4(6.0))
        val r = b.report.build()

        assertEquals(0.999, r.rlRrStraight!!, 0.0005)
        assertEquals(1.0, r.flFrStraight!!, 0.001)
        assertTrue("left ${r.rlRrLeft}", r.rlRrLeft!! < 0.95)
        assertTrue("right ${r.rlRrRight}", r.rlRrRight!! > 1.05)
        assertEquals(0, r.stalls.sum())
        assertEquals(0, r.faults.size)
        assertEquals(0, r.deviations)
        assertEquals(2, r.lowSpeedSegments)
        assertEquals(50.0, r.framesPerS, 0.5)
        assertEquals(128.0, r.durationS, 0.1)
        assertTrue(r.verdict(), r.verdict().startsWith("No faults seen"))
    }

    @Test fun latchedFramesAreLeftOutOfTheRatios() {
        val b = Bench()
        b.drive(30.0, doubleArrayOf(80.0, 80.0, 79.92, 80.0))
        b.freeze(RL)
        b.drive(30.0, kmh4(80.0))
        b.release(RL)
        b.det.lastClearMs = b.sim.t
        b.drive(30.0, doubleArrayOf(80.0, 80.0, 79.92, 80.0))
        val r = b.report.build()
        assertEquals(1, r.faults.size)
        assertEquals(0.999, r.rlRrStraight!!, 0.0005)
    }

    @Test fun ratiosNeedData() {
        val b = Bench()
        b.drive(2.0, kmh4(0.0))
        val r = b.report.build()
        assertNull(r.rlRrStraight)
        assertTrue(r.toText().contains("RL/RR on straights: —"))
    }

    @Test fun calibration() {
        // The wheels say 51 km/h, GPS says 50: the tyres are smaller than assumed.
        assertEquals(2.0 * 50 / 51, Calibration.newCircumference(2.0, 51.0, 50.0)!!, 1e-9)
        assertNull(Calibration.newCircumference(2.0, 5.0, 5.0))   // too slow to trust
        assertNull(Calibration.newCircumference(2.0, 50.0, 100.0)) // implausible tyre
    }
}
