package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.can.ScaleHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** OBDb files, how far a value is trusted, and scaling hints. The files here are made up. */
class CarDataTest {
    private fun value(formula: String, vararg data: Int) = Formula.parse(formula).eval(data.toList())
    private fun f(bit: Int, len: Int, little: Boolean = false, signed: Boolean = false, mul: Double = 1.0, div: Double = 1.0, add: Double = 0.0) =
        Obdb.formula(bit, len, little, signed, mul, div, add)!!

    @Test fun bitLayoutsBecomeFormulas() {
        assertEquals("B/2", f(8, 8, div = 2.0))
        assertEquals("A-40", f(0, 8, add = -40.0))
        assertEquals(1.0, value(f(6, 1), 0x02), 0.0)
        assertEquals(5.0, value(f(1, 3), 0x5F), 0.0)
        assertEquals(0x1234 / 10.0, value(f(8, 16, div = 10.0), 0, 0x12, 0x34), 1e-9)
        assertEquals(0x3412.toDouble(), value(f(0, 16, little = true), 0x12, 0x34), 0.0)
        assertEquals(0x010203.toDouble(), value(f(0, 24), 1, 2, 3), 0.0)
        assertEquals(4294967295.0, value(f(0, 32), 255, 255, 255, 255), 0.0)
        assertEquals(-1.0, value(f(0, 8, signed = true), 0xFF), 0.0)
        assertEquals(-2.0, value(f(0, 16, signed = true), 0xFF, 0xFE), 0.0)
        assertEquals(-2.0, value(f(0, 16, little = true, signed = true), 0xFE, 0xFF), 0.0)
        assertEquals(-1.0, value(f(4, 12, signed = true), 0x0F, 0xFF), 0.0)
        assertEquals(7.0, value(f(8 * 57, 8), *IntArray(60) { if (it == 57) 7 else 0 }), 0.0) // byte BF
        assertNull(Obdb.formula(3, 16, true, false, 1.0, 1.0, 0.0))
        assertEquals("ZZ", Formula.name(Formula.MAX_INDEX))
        assertThrows(IllegalArgumentException::class.java) { Formula.parse("AAA") }
    }

    private val file = """{"notice":"x","commands":[
        {"hdr":"7D1","rax":"7D9","cmd":{"22":"C101"},"freq":1,"filter":{"from":2012,"to":2015},"signals":[
          {"id":"FL","name":"Front left","fmt":{"bix":0,"len":8,"max":205,"min":-50,"add":-50,"unit":"kilometersPerHour"}},
          {"id":"P","name":"Pressure","fmt":{"bix":8,"len":8,"max":50,"nullmax":50,"div":5,"unit":"psi"}}]},
        {"hdr":"DA10","rax":"10","cmd":{"22":"2028"},"dbgfilter":{"from":2014},"signals":[{"id":"T","name":"T","fmt":{"len":8,"unit":"fahrenheit"}}]},
        {"hdr":"7E0","rax":"7E8","cmd":{"21":"01"},"filter":{"from":2020,"to":2010},"signals":[{"id":"X","name":"X","fmt":{"len":8}}]},
        {"hdr":"7D1","rax":"700","cmd":{"22":"0001"},"signals":[{"id":"Y","name":"Y","fmt":{"len":8}}]},
        {"hdr":"7D1","cmd":{"31":"0101"},"signals":[{"id":"Z","name":"Z","fmt":{"len":8}}]}]}"""

    @Test fun obdbFileForOneModelYear() {
        assertTrue(Obdb.looksLike(file))
        val s = Obdb.parse(file, 2014)
        assertEquals(listOf("7D1" to "22C101", "18DA10F1" to "222028"), s.commands.map { it.header to it.request })
        assertEquals(2, s.skipped) // another reply address, and a request that is not a read
        assertEquals(1, s.unconfirmed)
        val (speed, pressure) = s.commands[0].signals
        val reply = listOf(0x62, 0xC1, 0x01, 110, 160)
        assertEquals(60.0, speed.pid.evaluate(reply)!!, 0.0)
        assertEquals("km/h", speed.pid.unit)
        assertEquals("kPa", pressure.pid.unit)
        assertEquals(220.632, pressure.pid.evaluate(reply)!!, 0.001) // 32 psi
        assertTrue(pressure.plausible(220.0))
        assertFalse(pressure.plausible(50 * 6.894757)) // "no value"
        assertFalse(speed.plausible(250.0))
        assertEquals(100.0, s.commands[1].signals[0].pid.evaluate(listOf(0x62, 0x20, 0x28, 212))!!, 0.001)
        assertTrue(s.commands.all { c -> c.signals.all { it.pid.trust == Trust.REPORTED && CustomPid.validate(it.pid.header, it.pid.request, it.pid.formula) == null } })
        assertEquals(listOf("222028", "2101"), Obdb.parse(file, 2008).commands.map { it.request }) // outside 2011–2019
        assertThrows(IllegalArgumentException::class.java) { Obdb.parse("{\"commands\":3}", null) }
    }

    @Test fun trustBelongsToOneCar() {
        val old = CustomPid.decode("8192\tOil\tEOT\t°C\t7E0\t221234\tA-40")!! // saved by an older version
        assertEquals(Trust.GUESS, old.trust)
        assertFalse(old.confirmedOn("KMHHT6KD4EU100000"))
        val p = old.copy(trust = Trust.REPORTED, confirmedOn = "KMHHT6KD4EU100000")
        assertEquals(p, CustomPid.decode(p.encode()))
        assertEquals("confirmed on this car", p.trustLabel("KMHHT6KD4EU100000"))
        assertEquals("confirmed on another car", p.trustLabel("SHHFK7H50KU000001"))
        assertEquals("confirmed on another car", p.trustLabel(null))
        assertEquals("reported by others", p.copy(confirmedOn = "").trustLabel(null))
        assertFalse(p.copy(confirmedOn = "").confirmedOn(null))
    }

    @Test fun scaleHints() {
        val speed = ScaleHint.Reference("Vehicle speed", "km/h", 0.0, 60.0)
        val coolant = ScaleHint.Reference("Coolant", "°C", 80.0, 80.0)
        assertEquals("A*0.01", ScaleHint.best(0.0, 6000.0, listOf(speed, coolant))!!.apply("A"))
        assertEquals("A-40", ScaleHint.best(60.0, 130.0, listOf(ScaleHint.Reference("Coolant", "°C", 20.0, 90.0)))!!.apply("A"))
        assertNull("a reference that did not change proves nothing", ScaleHint.best(120.0, 120.0, listOf(coolant)))
        assertNull(ScaleHint.best(3.0, 200.0, listOf(speed)))
    }
}
