package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.workflows.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OdometerTest {
    private fun data(dash: Int?, ecu: Double?, sinceClear: Int? = null, withMil: Int? = null, ignitions: Int? = null) = InspectionData(
        distanceSinceClearKm = sinceClear, distanceWithMilKm = withMil, dashKm = dash, info = ecu?.let { VehicleInfo(null, null, it) },
        monitors = ignitions?.let { MonitorTests.Report(iupr = MonitorTests.Iupr(it, it, emptyList())) },
    )

    private fun f(d: InspectionData) = Inspection.odometer(d)

    @Test fun dashAgainstEcu() {
        assertEquals(Severity.OK, f(data(85_000, 85_020.0)).single().severity)
        val bad = f(data(60_000, 85_000.0)).single()
        assertEquals(Severity.BAD, bad.severity)
        assertTrue(bad.title.startsWith("Odometer mismatch"))
        assertEquals(Severity.INFO, f(data(null, 85_000.0)).single().severity)
    }

    @Test fun impossibleDistances() {
        assertTrue(f(data(20_000, null, sinceClear = 31_000)).any { it.severity == Severity.BAD && it.title.contains("since codes were cleared") })
        assertTrue(f(data(20_000, null, withMil = 25_000)).any { it.severity == Severity.BAD && it.title.contains("check-engine light") })
        // 65 535 means "at least that much": not used.
        assertTrue(f(data(20_000, null, sinceClear = 65535)).none { it.severity == Severity.BAD })
        assertTrue(f(data(20_000, null, sinceClear = 19_000)).none { it.severity == Severity.BAD })
    }

    @Test fun startsPerKm() {
        assertTrue(f(data(1_500, null, ignitions = 1_200)).any { it.severity == Severity.WARN })
        assertTrue(f(data(80_000, null, ignitions = 9_000)).none { it.severity == Severity.WARN })
    }

    @Test fun nothingToCompare() {
        assertEquals("Odometer not checked", f(data(null, null)).single().title)
    }
}
