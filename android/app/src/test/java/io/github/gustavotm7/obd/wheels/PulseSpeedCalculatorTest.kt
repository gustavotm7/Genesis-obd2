package io.github.gustavotm7.obd.wheels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseSpeedCalculatorTest {
    private fun calc() = PulseSpeedCalculator(intArrayOf(92, 92, 94, 94), 2.0)

    @Test fun unwrapsEightBitCounters() {
        val c = calc()
        c.onFrame(0, intArrayOf(250, 0, 0, 0))
        val s = c.onFrame(20, intArrayOf(5, 0, 0, 0))
        assertEquals(11, s.deltas!![0]) // 250 → 255 → 0 → 5
        assertEquals(0, s.deltas[1])
    }

    @Test fun firstFrameHasNoDeltasOrSpeed() {
        val s = calc().onFrame(0, intArrayOf(1, 2, 3, 4))
        assertNull(s.deltas)
        assertNull(s.speeds)
        assertTrue(s.reset)
    }

    @Test fun simulated36KmhGives36() {
        // 36 km/h with 2.00 m and 94 pulses/rev: 470 pulses/s, exactly 235 per 0.5 s window.
        val c = calc()
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(200) { val (t, n) = sim.frame(kmh4(36.0)); last = c.onFrame(t, n) }
        for (i in 0 until 4) {
            assertEquals("wheel $i", "36.0", "%.1f".format(java.util.Locale.US, last!!.speeds!![i]))
            assertEquals("wheel $i (2 s)", "36.0", "%.1f".format(java.util.Locale.US, last.longSpeeds!![i]))
        }
    }

    @Test fun countingTeethInsteadOfPulsesWouldDoubleTheSpeed() {
        // The bug seen on the car: with 47 instead of 94, highway driving read ~200 km/h.
        val wrong = PulseSpeedCalculator(intArrayOf(46, 46, 47, 47), 2.0)
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(200) { val (t, n) = sim.frame(kmh4(100.0)); last = wrong.onFrame(t, n) }
        assertEquals(200.0, last!!.longSpeeds!![RR], 0.5)
    }

    @Test fun speedThroughManyWraps() {
        val c = calc()
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(1000) { val (t, n) = sim.frame(kmh4(180.0)); last = c.onFrame(t, n) } // ~47 pulses/frame
        assertEquals(180.0, last!!.longSpeeds!![FL], 0.2)
        assertTrue(!last.reset)
    }

    @Test fun longGapResets() {
        val c = calc()
        val sim = Sim()
        repeat(50) { val (t, n) = sim.frame(kmh4(36.0)); c.onFrame(t, n) }
        val (t, n) = sim.frame(kmh4(36.0), periodMs = 700)
        val s = c.onFrame(t, n)
        assertTrue(s.reset)
        assertNull(s.deltas)
    }

    @Test fun gapThatCouldHideAWrapResetsAtSpeed() {
        val c = calc()
        val sim = Sim()
        repeat(50) { val (t, n) = sim.frame(kmh4(115.0)); c.onFrame(t, n) } // ~1500 rear pulses/s
        val (t, n) = sim.frame(kmh4(115.0), periodMs = 170) // ~255 pulses: ambiguous
        assertTrue(c.onFrame(t, n).reset)
    }

    @Test fun shortGapAtLowSpeedIsKept() {
        val c = calc()
        val sim = Sim()
        repeat(50) { val (t, n) = sim.frame(kmh4(30.0)); c.onFrame(t, n) }
        val (t, n) = sim.frame(kmh4(30.0), periodMs = 250) // ~98 pulses: unambiguous
        val s = c.onFrame(t, n)
        assertTrue(!s.reset)
        assertNotNull(s.speeds)
    }

    @Test fun circumferenceScalesSpeed() {
        val c = PulseSpeedCalculator(intArrayOf(92, 92, 94, 94), 2.1)
        val sim = Sim()
        var last: SpeedStep? = null
        repeat(200) { val (t, n) = sim.frame(kmh4(36.0)); last = c.onFrame(t, n) }
        assertEquals(36.0 * 2.1 / 2.0, last!!.speeds!![FL], 0.05)
    }

    @Test fun latchJumpToFfIsNotCountedAsPulses() {
        // From the highway fixture: 00 55 3B 9C → 1B 6F FF B6, then RL held at FF.
        val c = calc()
        c.onFrame(0, intArrayOf(0x00, 0x55, 0x3B, 0x9C))
        val s = c.onFrame(15, intArrayOf(0x1B, 0x6F, 0xFF, 0xB6))
        assertEquals(listOf(27, 26, 0, 26), s.deltas!!.toList())
        assertTrue(s.glitches!![RL])
        val next = c.onFrame(46, intArrayOf(0x35, 0x89, 0xFF, 0xD0))
        assertEquals(0, next.deltas!![RL])
    }

    @Test fun turnsAndGapsAreNotGlitches() {
        val c = calc()
        c.onFrame(0, intArrayOf(0, 0, 0, 0))
        // After a 120 ms window-restart gap every wheel moves ~150: no glitch.
        assertNull(c.onFrame(120, intArrayOf(149, 150, 149, 151)).glitches)
        // Tight turn at low speed: inner 2, outer 4.
        assertNull(c.onFrame(140, intArrayOf(151, 154, 151, 155)).glitches)
    }
}
