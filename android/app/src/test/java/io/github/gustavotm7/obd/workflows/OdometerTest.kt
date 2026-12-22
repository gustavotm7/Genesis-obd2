package io.github.gustavotm7.obd.workflows

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OdometerTest {
    private fun data(dash: Int?, ecu: Double?, sinceClear: Int? = null, withMil: Int? = null, ignitions: Int? = null) = PrePurchaseData(
        vinEcu = null, vinExpected = null, moduleVins = emptyList(), codesBySystem = emptyMap(), milOn = null,
        incompleteMonitors = emptyList(), distanceSinceClearKm = sinceClear, warmupsSinceClear = null, minutesSinceClear = null,
        distanceWithMilKm = withMil, batteryV = null, dashKm = dash, ecuOdometerKm = ecu,
        monitors = ignitions?.let {
            io.github.gustavotm7.obd.obd.MonitorTests.Report(iupr = io.github.gustavotm7.obd.obd.MonitorTests.Iupr(it, it, emptyList()))
        },
    )

    private fun f(d: PrePurchaseData) = PrePurchaseAnalysis.odometerFindings(d)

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
