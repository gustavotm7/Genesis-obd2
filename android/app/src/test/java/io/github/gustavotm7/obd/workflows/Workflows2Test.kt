package io.github.gustavotm7.obd.workflows

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Analysis2Test {
    private fun top(f: List<Finding>) = f.first()
    private val cold = KoeoReadings(0.0, 12.0, 13.0, 12.0, 101.0, 101.0, 15.0, 0.2)

    @Test fun sensorSanity() {
        assertTrue(SensorSanity.evaluate(cold).none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertTrue(top(SensorSanity.evaluate(cold.copy(map = 94.0))).title.startsWith("MAP 94 kPa vs barometric"))
        val iatOff = SensorSanity.evaluate(cold.copy(iat = 31.0))
        assertTrue(iatOff.first { it.title.startsWith("Temperature sensors differ") }.detail.contains("Intake air is the odd one out"))
        assertTrue(SensorSanity.evaluate(cold.copy(ect = -40.0)).any { it.title == "Coolant reads -40 °C" })
        assertEquals("The engine is running", top(SensorSanity.evaluate(cold.copy(rpm = 800.0))).title)
        assertTrue(SensorSanity.evaluate(cold.copy(ect = 85.0)).any { it.title.startsWith("Engine not cold") })
        assertTrue(SensorSanity.evaluate(cold.copy(maf = 3.0)).any { it.title.startsWith("MAF reads 3.00") })
    }

    private fun curve(minutes: Int, f: (Double) -> Double) = (0..minutes * 6).map { TempSample(it * 10.0, f(it * 10.0)) }

    @Test fun warmUp() {
        // Healthy: 15 → 90 °C in ~9 min, then holds.
        assertTrue(WarmUpAnalysis.evaluate(curve(12) { t -> minOf(15 + t / 7.2, 90.0) }).first().title.startsWith("Reached 80 °C in"))
        // Stuck open: rises to 62 °C and stalls.
        assertTrue(top(WarmUpAnalysis.evaluate(curve(20) { t -> minOf(15 + t / 10, 62.0) })).title.contains("thermostat stuck open"))
        assertTrue(WarmUpAnalysis.evaluate(curve(12) { t -> minOf(15 + t / 5, 115.0) }).any { it.title.startsWith("Overheating") })
    }

    private fun pull(lambdaUnderBoost: Double, timingDrop: Boolean): List<PullSample> = (0..40).map { i ->
        val rpm = 2000.0 + i * 110
        val boost = minOf(1.0, i * 0.08)
        PullSample(i * 0.25, rpm, 101 + boost * 100, 101.0, 30.0 + i * 0.2, if (timingDrop && i == 20) 2.0 else 10.0, 95.0,
            if (boost > 0.3) lambdaUnderBoost else 1.0, rpm / 30)
    }

    @Test fun turboPull() {
        val good = PullAnalysis.evaluate(pull(0.79, false))
        assertTrue(good.any { it.title.startsWith("Peak boost 1.00 bar") })
        assertTrue(good.any { it.title == "Mixture rich under boost (λ ≤ 0.79)" })
        assertTrue(good.none { it.severity == Severity.BAD })
        assertEquals("Lean under boost: λ up to 0.92", top(PullAnalysis.evaluate(pull(0.92, false))).title)
        assertTrue(PullAnalysis.evaluate(pull(0.79, true)).any { it.title.startsWith("Timing pulled 8°") })
        // One lean reading between rich ones is the start of the pull, not a lean engine.
        val once = pull(0.79, false).let { l -> val n = l.indexOfFirst { it.map - it.baro > 30 }; l.mapIndexed { i, x -> if (i == n) x.copy(lambda = 1.0) else x } }
        assertTrue(PullAnalysis.evaluate(once).any { it.title.startsWith("Mixture rich under boost") })
        // Timing that was not read, or only now and then, is not "no drops".
        for (p in listOf(pull(0.79, true).map { it.copy(timing = null) }, pull(0.79, true).filterIndexed { i, _ -> i % 4 == 0 })) {
            val f = PullAnalysis.evaluate(p)
            assertTrue(f.toString(), f.none { it.title == "No sudden timing drops" } && f.any { it.title.startsWith("The timing was not read often enough") })
        }
        assertEquals("No full-throttle pull recorded", top(PullAnalysis.evaluate(pull(0.79, false).map { it.copy(tps = 20.0) })).title)
    }

    @Test fun wheelDrive() {
        assertTrue(top(WheelDriveAnalysis.evaluate(listOf(104.0), 12.0, 20.0, emptyList())).title == "RL fault reproduced at 104 km/h")
        assertTrue(top(WheelDriveAnalysis.evaluate(emptyList(), 35.0, 25.0, emptyList())).title.startsWith("No fault in 35.0 km"))
        assertEquals(Severity.WARN, top(WheelDriveAnalysis.evaluate(emptyList(), 5.0, 5.0, emptyList())).severity)
    }

    @Test fun driveCycleHints() {
        assertTrue(DriveCycleHints.hint("Evaporative system").contains("Cold start"))
        assertTrue(DriveCycleHints.hint("O2 sensor heater").contains("idle"))
    }
}
