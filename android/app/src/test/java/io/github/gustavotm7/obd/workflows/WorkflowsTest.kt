package io.github.gustavotm7.obd.workflows

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalysisTest {
    private fun top(f: List<Finding>) = f.first()

    @Test fun battery() {
        val good = BatteryAnalysis.evaluate(12.7, 10.4, 14.2, 13.9)
        assertTrue(good.none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertEquals(Severity.BAD, top(BatteryAnalysis.evaluate(11.8, 10.4, 14.2, 13.9)).severity)
        assertTrue(BatteryAnalysis.evaluate(12.6, 9.3, 14.2, null).any { it.title.contains("weak") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 12.6, null).any { it.title.contains("not charging") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 15.4, null).any { it.title.contains("too high") })
        assertTrue(BatteryAnalysis.evaluate(12.6, 10.2, 14.3, 13.6).any { it.title.contains("pull charging down") })
    }

    @Test fun trims() {
        fun t(total: Double) = Trims(total / 2, total / 2, 50)
        assertEquals("Fuel trims normal", top(TrimAnalysis.evaluate(t(4.0), t(2.0))).title)
        assertTrue(top(TrimAnalysis.evaluate(t(18.0), t(4.0))).title.contains("unmetered air"))
        assertTrue(top(TrimAnalysis.evaluate(t(16.0), t(15.0))).title.contains("fuel delivery or MAF"))
        assertTrue(top(TrimAnalysis.evaluate(t(3.0), t(14.0))).title.contains("under load"))
        assertTrue(top(TrimAnalysis.evaluate(t(-15.0), t(-12.0))).title.contains("Rich"))
    }

    @Test fun misfire() {
        // 46, then records: MID, TID, unit, value(2), min(2), max(2)
        val msg = listOf(0x46, 0xA2, 0x0B, 0x24, 0, 20, 0, 0, 0, 0xFF, 0xA2, 0x0C, 0x24, 0, 45, 0, 0, 0, 0xFF)
        assertEquals(listOf(MisfireCount(1, 45, 20)), MisfireAnalysis.parse(msg))
        val counts = listOf(MisfireCount(1, 45, 20), MisfireCount(2, 0, 0), MisfireCount(3, 2, 1), MisfireCount(4, 0, 0))
        assertEquals(1, MisfireAnalysis.worst(counts)!!.cylinder)
        // Cylinder 5 of a four-cylinder engine: zero, and no average. It goes, unless it counted something.
        val unused = MisfireCount(5, 0, null)
        for (known in listOf(null, 4)) assertEquals(counts, MisfireAnalysis.fitted(counts + unused, known))
        assertEquals(5, MisfireAnalysis.fitted(counts + MisfireCount(5, 3, null), null).size)
        assertEquals("a car that gives no averages at all", 5, MisfireAnalysis.fitted((1..5).map { MisfireCount(it, 0, null) }, null).size)
        assertEquals(null, MisfireAnalysis.worst(listOf(MisfireCount(1, 10, 0), MisfireCount(2, 8, 0))))
        assertTrue(MisfireAnalysis.decided(1, 2, listOf(MisfireCount(1, 0, 0), MisfireCount(2, 9, 0))))
        assertTrue(!MisfireAnalysis.decided(1, 2, listOf(MisfireCount(1, 5, 0), MisfireCount(2, 4, 0))))
        assertTrue(top(MisfireAnalysis.evaluateSwap(1, 2, listOf(MisfireCount(1, 1, 0), MisfireCount(2, 40, 0)))).title.contains("replace the coil"))
        assertTrue(top(MisfireAnalysis.evaluateSwap(1, 2, listOf(MisfireCount(1, 40, 0), MisfireCount(2, 0, 0)))).title.contains("not the coil"))
    }
}
