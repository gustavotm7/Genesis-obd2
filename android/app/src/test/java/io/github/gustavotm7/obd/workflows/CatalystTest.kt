package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.O2Sensors
import io.github.gustavotm7.obd.obd.Pids
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalyst test judged on made-up signals: what each kind of fault must, and must not, be called. */
class CatalystTest {
    /** [seconds] of a signal, read [rate] times per second. */
    private fun trace(seconds: Double = 30.0, rate: Double = 10.0, v: (Double) -> Double) = O2Trace((0 until (seconds * rate).toInt()).map { it / rate to v(it / rate) })

    /** A narrow-band front sensor: between 0.1 and 0.9 V, [hz] times per second. */
    private fun swinging(hz: Double = 0.8, share: Double = 1.0) = { t: Double -> 0.5 + 0.4 * share * sin(2 * PI * hz * t) }

    private val goodFront = trace(v = swinging())
    private val calmRear = trace { t -> 0.7 + 0.02 * sin(2 * PI * t / 8) }
    private val frontPress = trace(10.0) { t -> if (t % 3 < 1) 0.9 else 0.05 }
    private val rearPress = trace(10.0) { t -> if (t % 3 < 1) 0.85 else 0.1 }

    private fun narrow(front: O2Trace? = goodFront, rear: O2Trace? = calmRear, fp: O2Trace? = frontPress, rp: O2Trace? = rearPress, bank: Int = 1) = BankO2(bank, false, front, rear, fp, rp)
    private fun wide(rear: O2Trace? = calmRear, rp: O2Trace? = rearPress, lambda: Double = 1.0) =
        BankO2(1, true, trace { t -> lambda + 0.02 * sin(2 * PI * t) }, rear, trace(10.0) { t -> if (t % 3 < 1) 0.86 else 1.9 }, rp)

    private fun judge(vararg b: BankO2, own: List<MonitorTests.Test> = emptyList(), closedLoop: Boolean? = true) = CatalystAnalysis.evaluate(b.toList(), own, closedLoop)
    private fun text(f: List<Finding>) = f.joinToString("\n") { "${it.severity} ${it.title} — ${it.detail}" }
    private fun List<Finding>.says(what: String) = any { it.title.contains(what, ignoreCase = true) }

    @Test fun measures() {
        assertEquals(16.0, goodFront.changes, 1.5) // twice per swing
        assertEquals(10.0, goodFront.rate, 0.1)
        assertEquals(0.0, calmRear.changes, 0.0)
        assertTrue(calmRear.travel < goodFront.travel / 20)
        // A break in the readings is not measured time, and the jump across it is no movement.
        val broken = O2Trace((0..49).map { it / 10.0 to 0.2 } + (0..49).map { 20 + it / 10.0 to 0.8 })
        assertEquals(10.0, broken.rate, 0.1)
        assertEquals(0.0, broken.travel, 1e-9)
    }

    @Test fun goodCatalyst() {
        for (b in listOf(narrow(), wide())) {
            val f = judge(b)
            assertEquals(text(f), "Catalyst and oxygen sensors work", f.first().title)
            assertTrue(text(f), f.all { it.severity == Severity.OK })
        }
    }

    @Test fun wornCatalyst() {
        val copied = trace { t -> swinging(share = 0.9)(t - 0.3) } // the same swings, a little smaller and later
        val n = judge(narrow(rear = copied))
        assertEquals(text(n), Severity.BAD, n.first().severity)
        assertTrue(text(n), n.first().title.startsWith("The catalyst is worn"))
        assertTrue(text(n), n.first().detail.contains("Before replacing it"))
        val w = judge(wide(rear = trace(v = swinging())))
        assertTrue(text(w), w.first().title.startsWith("The catalyst is worn"))
        val ageing = judge(narrow(rear = trace(v = swinging(share = 0.6))))
        assertTrue(text(ageing), ageing.first().title.startsWith("The catalyst is ageing"))
    }

    /** A dead rear sensor is as flat as one behind a good catalyst: that must never be called a good catalyst. */
    @Test fun deadRearSensorIsNotAGoodCatalyst() {
        for (b in listOf(narrow(rear = trace { 0.45 }, rp = trace(10.0) { 0.46 }), wide(rear = trace { 0.45 }, rp = trace(10.0) { 0.46 }))) {
            val f = judge(b)
            assertEquals(text(f), "The rear sensor does not react", f.first().title)
            assertFalse(text(f), f.says("catalyst works") || f.says("catalyst is"))
        }
        // Without the throttle presses it is not known whether the sensor works, and the result says so.
        val skipped = judge(narrow(fp = null, rp = null))
        assertTrue(text(skipped), skipped.first { it.title.startsWith("The catalyst works") }.detail.contains("was not checked"))
    }

    /** A sensor that sits at 0.7 V makes that voltage itself. A strong catalyst may hide the presses, so it is not called dead. */
    @Test fun strongCatalystHidesThePresses() {
        val f = judge(narrow(rp = trace(10.0) { t -> 0.7 + 0.02 * sin(t) }))
        assertEquals(text(f), "The rear sensor hardly moved", f.first().title)
        assertEquals(text(f), Severity.WARN, f.first().severity)
        assertTrue(text(f), f.first { it.title.startsWith("The catalyst works") }.detail.contains("only if the rear sensor itself works"))
        assertFalse(text(f), f.says("oxygen sensors work"))
    }

    /** Skipped steps are told as such, never as something the car does not have or as a good result. */
    @Test fun skippedMeasurement() {
        val f = judge(BankO2(1, false, null, null, null, null), own = listOf(test(0x01, 5, 0, 9)))
        assertEquals(text(f), "The sensors were not measured", f.first().title)
        assertFalse(text(f), f.says("does not report") || f.says("catalyst works"))
        val noRear = judge(BankO2(1, false, goodFront, null, frontPress, null, hasRear = false))
        assertTrue(text(noRear), noRear.says("does not report a rear sensor"))
        assertFalse(text(noRear), noRear.says("catalyst works") || noRear.says("oxygen sensors work"))
    }

    @Test fun frontSensorFaults() {
        val open = judge(narrow(front = trace { 0.45 }, fp = trace(10.0) { 0.45 }))
        assertEquals(text(open), "The front sensor does not react", open.first().title)
        assertTrue(text(open), open.first().detail.contains("broken wire"))
        assertFalse("without a front sensor nothing is said about the catalyst", open.says("catalyst works") || open.says("catalyst is"))
        val slow = judge(narrow(front = trace(v = swinging(hz = 0.25))))
        assertTrue(text(slow), slow.says("The front sensor changes slowly"))
        val off = judge(wide(lambda = 1.12))
        assertTrue(text(off), off.says("lambda 1.12"))
    }

    /** Some cars with a wide-band sensor report it as a flat voltage. That must not be called a dead sensor. */
    @Test fun convertedWideBandSensorIsNotCalledDead() {
        val f = judge(narrow(front = trace { t -> 0.66 + 0.01 * sin(2 * PI * t) }, fp = trace(10.0) { t -> if (t % 3 < 1) 0.5 else 0.85 }))
        assertTrue(text(f), f.none { it.severity == Severity.BAD })
        assertTrue(text(f), f.first { it.title.contains("front sensor") }.detail.contains("wide-band"))
        assertTrue("the rear sensor alone still says something", f.says("The catalyst works"))
    }

    /** Behind a wide-band sensor, a calm rear sensor that drifts once in a while is still calm. */
    @Test fun slowDriftBehindAGoodCatalyst() {
        val drift = trace { t -> 0.5 + 0.3 * sin(2 * PI * t / 12) }
        assertTrue(judge(wide(rear = drift)).says("The catalyst works"))
        assertTrue(judge(wide(rear = trace(v = swinging(hz = 0.3)))).says("The catalyst is ageing"))
    }

    /** A quick sensor, read five times a second: it only looks slow. */
    @Test fun aQuickSensorIsNotCalledSlow() {
        val f = judge(narrow(front = trace(30.0, 5.0, swinging(hz = 2.45)), fp = null, rp = null))
        assertTrue(text(f), f.none { it.title == "The front sensor changes slowly" })
        assertTrue(text(f), f.says("too slowly") || f.says("The front sensor works"))
        assertTrue("read often enough, a slow one is called slow", judge(narrow(front = trace(v = swinging(hz = 0.2)))).says("The front sensor changes slowly"))
    }

    /** One reading a second, as on an old car: a short press falls between two of them, and a good sensor must not be blamed. */
    @Test fun slowReadingsDoNotAccuseASensor() {
        val seldom = trace(10.0, 1.0) { 0.7 }
        for (b in listOf(narrow(rear = seldom, rp = seldom), narrow(front = trace(30.0, 1.0) { 0.45 }, fp = trace(10.0, 1.0) { 0.45 }), wide(rp = seldom))) {
            val f = judge(b)
            assertTrue(text(f), f.none { it.severity == Severity.BAD || it.title.contains("react") && !it.title.contains("too slowly") })
            assertTrue(text(f), f.says("too slowly"))
        }
        // Slow, but it did move: that is proof enough.
        assertTrue(judge(narrow(rp = trace(10.0, 1.0) { t -> if (t % 3 < 1) 0.85 else 0.1 })).says("The rear sensor works"))
    }

    @Test fun openLoopAndSlowReading() {
        val f = judge(narrow(front = trace { 0.1 }, fp = frontPress), closedLoop = false)
        assertTrue(text(f), f.says("open loop"))
        assertFalse(text(f), f.says("catalyst works") || f.says("catalyst is") || f.says("changes slowly"))
        // Swings twice a second and is read twice a second: hardly any change is seen.
        val slow = judge(narrow(front = trace(rate = 2.0, v = swinging(hz = 1.95)), rear = trace(rate = 2.0) { 0.7 }))
        assertTrue(text(slow), slow.says("too slowly") && slow.says("The catalyst works"))
        assertTrue(text(slow), slow.none { it.severity == Severity.BAD || it.severity == Severity.WARN })
    }

    @Test fun twoBanksAreNamed() {
        val f = judge(narrow(), narrow(rear = trace(v = swinging()), bank = 2))
        assertTrue(text(f), f.first().title.startsWith("Bank 2: the catalyst is worn"))
        assertTrue(text(f), f.any { it.title.startsWith("Bank 1: the catalyst works") })
    }

    private fun test(mid: Int, value: Int, min: Int, max: Int) = MonitorTests.Test(mid, 0x80, 0x03, value, min, max)

    @Test fun theEcusOwnResults() {
        assertTrue(judge(narrow(), own = listOf(test(0x21, 90, 0, 75))).first().title.startsWith("The ECU's own test failed: Catalyst bank 1"))
        assertTrue(judge(narrow(), own = listOf(test(0x21, 72, 0, 75))).says("close to its limit"))
        assertTrue(judge(narrow(), own = listOf(test(0x21, 20, 0, 75))).says("The catalyst passed"))
        val heater = judge(narrow(), own = listOf(test(0x42, 40, 2, 12)))
        assertTrue(text(heater), heater.first().title.contains("O2 sensor heater B1S2") && heater.first().detail.contains("fuse"))
        // All zero after a code clear: neither passed nor failed.
        val cleared = judge(narrow(), own = listOf(test(0x21, 0, 0, 0), test(0x01, 0, 0, 0)))
        assertTrue(text(cleared), cleared.says("has not tested the catalyst"))
        assertFalse(text(cleared), cleared.says("passed") || cleared.says("failed"))
        // Without any sensor the ECU's own word is still worth telling.
        val none = judge(own = listOf(test(0x21, 90, 0, 75)))
        assertTrue(text(none), none.first().severity == Severity.BAD && none.says("does not report its oxygen sensors"))
    }

    @Test fun whereTheSensorsAre() {
        val genesis = O2Sensors.of(setOf(0x13, 0x15, 0x24, 0x34), 0x03, null)
        assertEquals(listOf("B1S1", "B1S2"), genesis.map { it.name })
        assertEquals(listOf(0x24 to true, 0x15 to false), genesis.map { it.pid to it.wide })
        // PID 13: up to four sensors on two banks. PID 1D: two on four banks. The same PID is another place.
        assertEquals(listOf("B1S1", "B1S2", "B2S1", "B2S2"), O2Sensors.of(setOf(0x14, 0x15, 0x18, 0x19), 0x33, null).map { it.name })
        assertEquals(listOf("B1S1", "B1S2", "B2S1", "B2S2"), O2Sensors.of(setOf(0x14, 0x15, 0x16, 0x17), null, 0x0F).map { it.name })
        assertTrue(O2Sensors.of(emptySet(), 0x03, null).isEmpty())
        assertEquals(0.70, Pids.decode(0x15, listOf(0x8C, 0xFF))!!.value, 1e-9)
        assertEquals(1.0, Pids.decode(0x35, listOf(0x80, 0x00, 0x80, 0x00))!!.value, 1e-9)
    }
}
