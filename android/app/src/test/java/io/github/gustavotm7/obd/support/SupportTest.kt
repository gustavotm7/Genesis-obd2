package io.github.gustavotm7.obd.support

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** What goes into a problem report, and above all what does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SupportTest {
    private val vin = "KMHHT6KD4EU100000"
    private val support = Support(ApplicationProvider.getApplicationContext<Application>())

    @Test fun vinLosesItsSerialNumber() {
        assertEquals("vin KMHHT6KD4EUXXXXXX end", Scrub.text("vin $vin end"))
        assertEquals("OBD_GenesisBK2_20261223_101112.csv", Scrub.text("OBD_GenesisBK2_20261223_101112.csv"))
        assertEquals("no letters 12345678901234567", Scrub.text("no letters 12345678901234567"))
        assertEquals("7E8 06 41 00 BE 3F A8 13", Scrub.text("7E8 06 41 00 BE 3F A8 13"))
    }

    @Test fun bluetoothAddressIsShortened() = assertEquals("BLE VEEPEAK (8C:DE:52:XX:XX:XX)", Scrub.text("BLE VEEPEAK (8C:DE:52:01:02:03)"))

    @Test fun rawVinRepliesAndPositionsAreLeftOut() {
        for (cmd in listOf("0902", "09021", "22F190", "1A90")) {
            val r = Scrub.row("1,ELM,,$cmd,7E8 10 14 49 02 01 4B 4D 48,40,ms")!!
            assertFalse(r, r.contains("4B 4D"))
        }
        assertNull(Scrub.row("1,GPS,,fix,-23.5;-46.6;10;5;1,80,km/h"))
        assertNull(Scrub.row("1,LAP,,start,,Interlagos,"))
        assertEquals("1,ELM,,0105,7E8 03 41 05 5A,30,ms", Scrub.row("1,ELM,,0105,7E8 03 41 05 5A,30,ms"))
    }

    @Test fun reportHoldsTheCrashAndNoPrivateData() {
        support.saveCrash(IllegalStateException("boom for $vin"), 0)
        val log = File.createTempFile("log", ".csv").apply {
            writeText("1,DIAG,7E8,vin,,$vin,\n2,GPS,,fix,-23.5;-46.6,80,km/h\n3,ELM,,0100,7E8 06 41 00,30,ms\n")
        }
        val text = support.writeReport("it stopped", "AnyCar", null, null, log).readText()
        assertTrue(text, text.contains("it stopped") && text.contains("boom") && text.contains("0100"))
        assertFalse(text, text.contains("100000") || text.contains("-23.5"))
        support.forgetCrash()
        assertNull(support.crash)
    }

    @Test fun tailReadsWholeLinesOnly() {
        val f = File.createTempFile("tail", ".csv").apply { writeText((1..1000).joinToString("\n") { "line $it" }) }
        val t = Support.tail(f, 100)
        assertEquals("line 1000", t.last())
        assertTrue(t.all { it.matches(Regex("line \\d+")) })
        assertEquals(1000, Support.tail(f, 1_000_000).size)
    }
}
