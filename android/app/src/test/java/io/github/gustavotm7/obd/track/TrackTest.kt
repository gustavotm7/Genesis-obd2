package io.github.gustavotm7.obd.track

import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.SessionLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Track core (T1): geometry, line crossings, lap and sector timing on synthetic drives with exact
 * geometry, false-crossing rejection, summaries, JSON and the GPS rows in the session log.
 */
class TrackTest {
    private val lat0 = 45.0
    private val lon0 = 9.0
    private val proj = Projection(lat0, lon0)

    /** A fix at local metres (x east, y north) and time t seconds. */
    private fun fix(x: Double, y: Double, t: Double, kmh: Double? = null, acc: Double? = 3.0): Fix {
        val (lat, lon) = proj.toLatLon(P(x, y))
        return Fix(t * 1000, lat, lon, kmh, null, acc)
    }

    /**
     * Laps around a circle of [r] m at constant [speed] m/s, sampled at [hz], starting [startDeg]
     * before the line. The start/finish line is at the top of the circle, driving east (clockwise).
     */
    private fun circleDrive(laps: Int, r: Double = 200.0, speed: Double = 30.0, hz: Double = 1.0, startDeg: Double = 30.0, phaseS: Double = 0.37): List<Fix> {
        val period = 2 * PI * r / speed
        val total = laps * period + (startDeg / 360) * period + 2
        val out = mutableListOf<Fix>()
        var t = phaseS
        while (t < total) {
            // Angle clockwise from north; the line is at 0° (top), the car starts startDeg before it.
            val a = (t / period) * 2 * PI - startDeg * PI / 180
            out += fix(r * sin(a), r * cos(a), t, speed * 3.6)
            t += 1 / hz
        }
        return out
    }

    private fun circleTrack(r: Double = 200.0, sectorsDeg: List<Double> = emptyList()): Track {
        fun gateAt(deg: Double): Gate {
            val a = deg * PI / 180
            val (lat, lon) = proj.toLatLon(P(r * sin(a), r * cos(a)))
            return Gate(lat, lon, (deg + 90) % 360) // clockwise: the driving direction is 90° on from the radius
        }
        return Track("Circle", gateAt(0.0), sectorsDeg.map(::gateAt), minLapS = 20.0)
    }

    // ------------------------------------------------------------------ geometry

    @Test fun projectionRoundTrip() {
        val p = proj.toP(45.001, 9.002)
        val (lat, lon) = proj.toLatLon(p)
        assertEquals(45.001, lat, 1e-9)
        assertEquals(9.002, lon, 1e-9)
    }

    @Test fun projectionScale() {
        // 0.001° of latitude is about 111 m; of longitude at 45° about 78.6 m.
        assertEquals(111.19, proj.toP(45.001, 9.0).y, 0.05)
        assertEquals(78.63, proj.toP(45.0, 9.001).x, 0.05)
    }

    @Test fun crossingFraction() {
        assertEquals(0.25, crossing(P(0.0, -1.0), P(0.0, 3.0), P(-5.0, 0.0), P(5.0, 0.0))!!, 1e-12)
    }

    @Test fun crossingMissesShortLine() {
        assertNull(crossing(P(10.0, -1.0), P(10.0, 1.0), P(-5.0, 0.0), P(5.0, 0.0)))
    }

    @Test fun crossingParallelIsNull() {
        assertNull(crossing(P(0.0, 0.0), P(10.0, 0.0), P(0.0, 1.0), P(10.0, 1.0)))
    }

    @Test fun crossingOutsideSegmentIsNull() {
        assertNull(crossing(P(0.0, 1.0), P(0.0, 3.0), P(-5.0, 0.0), P(5.0, 0.0)))
    }

    @Test fun gateIsAcrossTheDrivingDirection() {
        val g = Gate(lat0, lon0, 90.0, widthM = 20.0) // driving east: the line runs north-south
        val (a, b) = g.ends(proj)
        assertEquals(0.0, a.x, 1e-6)
        assertEquals(0.0, b.x, 1e-6)
        assertEquals(20.0, (b - a).length, 1e-6)
        assertEquals(1.0, g.direction().x, 1e-12)
    }

    // ------------------------------------------------------------------ laps

    @Test fun exactLapTimesAt1Hz() {
        // 200 m radius at 30 m/s: one lap is 2π·200/30 = 41.8879 s.
        val laps = LapTimer.laps(circleTrack(), circleDrive(5))
        assertEquals(5, laps.size)
        val expected = 2 * PI * 200 / 30
        // The path between fixes is a chord, not the arc: the error is the same each lap and tiny.
        laps.forEach { assertEquals(expected, it.timeS, 0.005) }
    }

    @Test fun exactLapTimesAt10Hz() {
        val laps = LapTimer.laps(circleTrack(), circleDrive(3, hz = 10.0))
        assertEquals(3, laps.size)
        laps.forEach { assertEquals(2 * PI * 200 / 30, it.timeS, 0.001) }
    }

    @Test fun startedEventThenLaps() {
        val t = LapTimer(circleTrack())
        val events = circleDrive(2).flatMap { t.feed(it) }
        assertTrue(events.first() is LapEvent.Started)
        assertEquals(2, events.count { it is LapEvent.Completed })
    }

    @Test fun outLapIsNotTimed() {
        // Starting 300° before the line: the first crossing only starts the timing.
        val laps = LapTimer.laps(circleTrack(), circleDrive(2, startDeg = 300.0))
        assertEquals(2, laps.size)
        assertEquals(1, laps.first().number)
    }

    @Test fun wrongDirectionDoesNotCount() {
        // The same circle driven anticlockwise crosses the line the wrong way.
        val reversed = circleDrive(3).map { it.copy(lon = 2 * lon0 - it.lon) }
        assertTrue(LapTimer.laps(circleTrack(), reversed).isEmpty())
    }

    @Test fun carParkShufflingIsRejected() {
        // Back and forth over the line every 4 s for a minute: only one forward crossing every 8 s,
        // all closer than the minimum lap time, so no lap.
        val g = Track("Line", Gate(lat0, lon0, 0.0), minLapS = 20.0)
        val fixes = (0 until 60).map { i -> fix(0.0, if ((i / 4) % 2 == 0) -5.0 + (i % 4) * 3.0 else 4.0 - (i % 4) * 3.0, i.toDouble()) }
        assertTrue(LapTimer.laps(g, fixes).isEmpty())
    }

    @Test fun poorFixesAreSkipped() {
        val drive = circleDrive(3).map { it.copy(accuracyM = 80.0) }
        assertTrue(LapTimer.laps(circleTrack(), drive).isEmpty())
    }

    @Test fun maxAndMinSpeedPerLap() {
        val lap = LapTimer.laps(circleTrack(), circleDrive(2)).first()
        assertEquals(108.0, lap.maxKmh!!, 1e-6)
        assertEquals(108.0, lap.minKmh!!, 1e-6)
    }

    // ------------------------------------------------------------------ sectors and summary

    @Test fun sectorSplitsAddUpToTheLap() {
        val laps = LapTimer.laps(circleTrack(sectorsDeg = listOf(120.0, 240.0)), circleDrive(3))
        assertEquals(3, laps.size)
        laps.forEach { l ->
            assertEquals(3, l.sectorS.size)
            assertEquals(l.timeS, l.sectorS.sumOf { it!! }, 1e-6)
            l.sectorS.forEach { assertEquals(l.timeS / 3, it!!, 0.01) }
        }
    }

    @Test fun sectorEvents() {
        val t = LapTimer(circleTrack(sectorsDeg = listOf(180.0)))
        val ev = circleDrive(1).flatMap { t.feed(it) }
        assertEquals(1, ev.count { it is LapEvent.Sector })
    }

    @Test fun theoreticalBestFromBestSectors() {
        fun lap(n: Int, a: Double, b: Double) = Lap(n, 0.0, (a + b) * 1000, listOf(a, b), null, null)
        val s = LapSummary.of(listOf(lap(1, 20.0, 21.0), lap(2, 19.5, 22.0), lap(3, 20.5, 20.8)))
        assertEquals(40.3, s.theoreticalBestS!!, 1e-9)
        assertEquals(1, s.best!!.number) // 41.0 s, against 41.5 and 41.3
        assertNotNull(s.spreadS)
    }

    @Test fun theoreticalBestNeedsEverySector() {
        val l = Lap(1, 0.0, 40_000.0, listOf(20.0, null), null, null)
        assertNull(LapSummary.of(listOf(l)).theoreticalBestS)
        assertNull(LapSummary.of(listOf(l)).spreadS)
    }

    @Test fun lapTextFormat() {
        assertEquals("1:23.456", lapText(83.456))
        assertEquals("41.888", lapText(41.8879))
        assertEquals("–", lapText(null))
    }

    // ------------------------------------------------------------------ storage and logs

    @Test fun trackJsonRoundTrip() {
        val t = Track("Autódromo \"Test\"", Gate(45.1234567, 9.7654321, 271.5, 25.0), listOf(Gate(45.2, 9.8, 10.0)), 35.0)
        val back = Track.fromJson(t.toJson())!!
        assertEquals(t.name, back.name)
        assertEquals(t.startFinish.lat, back.startFinish.lat, 1e-7)
        assertEquals(271.5, back.startFinish.bearingDeg, 1e-9)
        assertEquals(1, back.sectors.size)
        assertEquals(35.0, back.minLapS, 1e-9)
        assertEquals(listOf(t.name), Track.listFromText(Track.listToText(listOf(t))).map { it.name })
        assertNull(Track.fromJson("{not json"))
    }

    @Test fun gpsRowsInTheSessionLog() {
        val csv = SessionLogger.HEADER + "\n" + listOf(
            SessionLogger.formatRow(1, "GPS", "", "start", "", "", ""),
            SessionLogger.formatRow(2, "GPS", "", "fix", "45.0000000;9.0000000;90.0;3.5;1000", "108.0", "km/h"),
            SessionLogger.formatRow(3, "CAN", "4B1", "frame", "00 11 22", "", ""),
            SessionLogger.formatRow(4, "GPS", "", "fix", "45.0000100;9.0000100;;;2000", "", "km/h"),
        ).joinToString("\n")
        val fixes = LogReader.readGps(csv)
        assertEquals(2, fixes.size)
        assertEquals(1000.0, fixes[0].tMs, 0.0)
        assertEquals(108.0, fixes[0].speedKmh!!, 0.0)
        assertEquals(90.0, fixes[0].bearingDeg!!, 0.0)
        assertNull(fixes[1].bearingDeg)
    }

    @Test fun lapsFromALoggedDrive() {
        // A drive written to the log format and read back gives the same laps.
        val rows = circleDrive(3).mapIndexed { i, f ->
            SessionLogger.formatRow(i.toLong(), "GPS", "", "fix", "%.7f;%.7f;;3.0;%.0f".format(java.util.Locale.US, f.lat, f.lon, f.tMs), "108.0", "km/h")
        }
        val fixes = LogReader.readGps(SessionLogger.HEADER + "\n" + rows.joinToString("\n"))
        val laps = LapTimer.laps(circleTrack(), fixes)
        assertEquals(3, laps.size)
        // Logged positions are rounded to 1e-7° (about 1 cm) and times to 1 ms.
        laps.forEach { assertEquals(2 * PI * 200 / 30, it.timeS, 0.01) }
    }
}
