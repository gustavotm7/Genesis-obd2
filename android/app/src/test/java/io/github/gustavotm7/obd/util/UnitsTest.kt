package io.github.gustavotm7.obd.util

import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.report.Inspection
import io.github.gustavotm7.obd.report.InspectionData
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.wheels.Bench
import io.github.gustavotm7.obd.workflows.DriveCycleHints
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.KoeoReadings
import io.github.gustavotm7.obd.workflows.PullAnalysis
import io.github.gustavotm7.obd.workflows.PullSample
import io.github.gustavotm7.obd.workflows.SensorSanity
import io.github.gustavotm7.obd.workflows.TempSample
import io.github.gustavotm7.obd.workflows.WarmUpAnalysis
import io.github.gustavotm7.obd.workflows.WheelDriveAnalysis
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A metric unit behind a number, a dash or a bracket: must not be on the screen with US units. */
val METRIC_UNIT = Regex("""[\d–(] ?(km/h|km|°C|kPa|bar|CV|N·m|mm)(?![\w/·])""")

/** Values are metric inside, and converted only for the person who reads or types them. */
class UnitsTest {
    @After fun metric() { Units.current = Units.METRIC }

    @Test fun shownInEachSystem() {
        fun all(v: Double, unit: String) = Units.entries.map { Units.current = it; shown(v, unit) }
        assertEquals(listOf("100 km/h", "62 mph", "62 mph"), all(100.0, "km/h"))
        assertEquals(listOf("88 °C", "190 °F", "88 °C"), all(88.0, "°C"))
        assertEquals(listOf("1.00 bar", "14.5 psi", "14.5 psi"), all(1.0, "bar"))
        assertEquals(listOf("100 kPa", "14.5 psi", "14.5 psi"), all(100.0, "kPa"))
        assertEquals(listOf("245 CV", "242 hp", "242 hp"), all(245.0, "CV"))
        assertEquals(listOf("350 N·m", "258 lb·ft", "258 lb·ft"), all(350.0, "N·m"))
        for ((v, unit, text) in listOf(Triple(1.003, "λ", "1.003 λ"), Triple(12.4, "V", "12.40 V"), Triple(-3.1, "%", "-3.1 %"), Triple(812.0, "rpm", "812 rpm"), Triple(5.0, "", "5.0"))) {
            assertEquals(List(3) { text }, all(v, unit))
        }
        Units.current = Units.US
        assertEquals("– °F", shown(null, "°C"))
        assertEquals("31.1", numberShown(50.0, "km/h", 1))
        assertEquals("52,817 mi", distanceShown(85_000.0))
        // A difference has no offset, and a speed to drive at is a round number.
        assertEquals("9 °F", differenceShown(5.0, "°C"))
        assertEquals("35–55 mph", rangeShown(60, 90, "km/h"))
        assertEquals("60–75 mph", rangeShown(100, 120, "km/h"))
        Units.current = Units.METRIC
        assertEquals("5 °C", differenceShown(5.0, "°C"))
        assertEquals("60–90 km/h", rangeShown(60, 90, "km/h"))
        assertEquals("85,000 km", distanceShown(85_000.0))
    }

    @Test fun typedComesBackAsItWas() {
        for (u in Units.entries) for (unit in listOf("km/h", "km", "°C", "kPa", "bar", "CV", "N·m", "V")) for (v in listOf(-12.5, 0.0, 87.0, 4321.0)) {
            assertEquals("$u $unit", v, valueTyped(valueShown(v, unit, u), unit, u), 1e-6)
        }
        assertEquals("52817", retyped("85000", "km", Units.METRIC, Units.US))
        assertEquals("14.5", retyped("1,0", "bar", Units.METRIC, Units.UK))
        assertEquals("same unit in both, nothing to do", "52817", retyped("52817", "km", Units.US, Units.UK))
        assertEquals("4000", retyped("4000", "rpm", Units.METRIC, Units.US))
        assertEquals("", retyped("", "km", Units.METRIC, Units.US))
    }

    @Test fun byCountry() {
        assertEquals(listOf(Units.US, Units.UK, Units.METRIC, Units.METRIC, Units.METRIC), listOf("us", "GB", "BR", "de", "").map(Units::of))
    }

    /** Every branch of the analyses, in US units: a text that was forgotten shows as a metric unit. */
    @Test fun noAnalysisForgetsAUnit() {
        Units.current = Units.US
        val texts = mutableListOf<String>()
        fun add(f: List<Finding>) { f.forEach { texts += it.title; texts += it.detail } }

        val cold = KoeoReadings(0.0, 12.0, 13.0, 12.0, 101.0, 101.0, 15.0, 0.2)
        for (r in listOf(cold, cold.copy(map = 94.0), cold.copy(baro = null), cold.copy(iat = 31.0), cold.copy(iat = 31.0, ambient = null), cold.copy(ect = -40.0), cold.copy(ect = 85.0))) add(SensorSanity.evaluate(r))
        assertTrue(texts.toString(), "MAP 14.6 psi matches barometric 14.6 psi" in texts)
        assertTrue(texts.toString(), "Coolant reads -40 °F" in texts)
        assertTrue(texts.toString(), "Temperature sensors differ by 34 °F" in texts)

        fun curve(minutes: Int, f: (Double) -> Double) = (0..minutes * 6).map { TempSample(it * 10.0, f(it * 10.0)) }
        for (c in listOf(
            curve(12) { minOf(15 + it / 7.2, 90.0) }, curve(20) { minOf(15 + it / 10, 62.0) }, curve(12) { minOf(15 + it / 5, 115.0) }, curve(25) { minOf(15 + it / 18, 90.0) },
            curve(5) { 15 + it / 20 }, curve(20) { minOf(20 + it / 20, 79.0) }, curve(12) { 60 + it / 30 },
        )) add(WarmUpAnalysis.evaluate(c))
        assertTrue(texts.toString(), texts.any { it.startsWith("Reached 176 °F in") })

        fun pull(lambda: Double, heat: Double) = (0..40).map { i ->
            val boost = if (i < 30) minOf(1.0, i * 0.08) else 0.5
            PullSample(i * 0.25, 2000.0 + i * 110, 101 + boost * 100, 101.0, 30.0 + i * heat, if (i == 20) 2.0 else 10.0, 95.0, if (boost > 0.3) lambda else 1.0, 60.0 + i * 5)
        }
        for (p in listOf(pull(0.79, 0.1), pull(0.92, 0.6))) add(PullAnalysis.evaluate(p))
        assertTrue(texts.toString(), texts.any { it.startsWith("Peak boost 14.5 psi at") })
        assertTrue(texts.toString(), "Intake air rose 43 °F during the pull" in texts)

        for (m in listOf("Catalyst", "O2 sensor", "O2 sensor heater", "Evaporative system", "EGR / VVT", "Secondary air", "Fuel system")) texts += DriveCycleHints.hint(m)
        add(WheelDriveAnalysis.evaluate(listOf(104.0, 118.0), 12.0, 20.0, emptyList()))
        add(WheelDriveAnalysis.evaluate(emptyList(), 35.0, 25.0, emptyList()))
        add(WheelDriveAnalysis.evaluate(emptyList(), 5.0, 5.0, emptyList()))
        assertTrue(texts.toString(), "RL fault reproduced at 65, 73 mph" in texts)

        val iupr = MonitorTests.Report(iupr = MonitorTests.Iupr(1500, 1500, emptyList()))
        for (d in listOf(
            InspectionData(dashKm = 30, distanceSinceClearKm = 42, distanceWithMilKm = 55), InspectionData(dashKm = 98_000, info = VehicleInfo(null, null, 121_000.0), distanceSinceClearKm = 65_535),
            InspectionData(dashKm = 85_000, info = VehicleInfo(null, null, 85_020.0), distanceSinceClearKm = 8_650), InspectionData(info = VehicleInfo(null, null, 85_020.0)),
            InspectionData(dashKm = 2_000, monitors = iupr), InspectionData(distanceSinceClearKm = 5_000, monitors = MonitorTests.Report(iupr = MonitorTests.Iupr(3, 3, emptyList()))),
        )) add(Inspection.evaluate(d))
        assertTrue(texts.toString(), texts.any { it.startsWith("Impossible: 26 mi since codes were cleared, but 19 mi on the dash") })
        assertTrue(texts.toString(), "Codes last cleared 40,722 mi or more ago" in texts)

        // The wheel monitor: a fault at speed, a wheel that turns too slowly, and the report about it.
        val b = Bench()
        b.drive(8.0, doubleArrayOf(80.0, 80.0, 74.0, 80.0))
        b.freeze(2)
        b.drive(4.0, doubleArrayOf(100.0, 100.0, 100.0, 100.0))
        b.events.mapTo(texts) { it.message }
        val report = b.report.build()
        texts += report.verdict()
        texts += report.toText()
        assertTrue(b.events.toString(), b.events.any { it.message.contains(" mph") })

        // Self-tests: a small pressure keeps enough digits to be told from its limit.
        val evap = MonitorTests.Test(0x3B, 0x80, 0x17, 20, 0, 35)
        texts += evap.limits()
        assertTrue(evap.limits(), evap.limits().endsWith("0.029 psi, limits 0.000–0.051"))

        val left = texts.filter { METRIC_UNIT.containsMatchIn(it) }
        assertTrue("still metric:\n" + left.joinToString("\n"), left.isEmpty())
    }
}
