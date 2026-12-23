package io.github.gustavotm7.obd.vin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VinTest {
    @Test fun checkDigit() {
        assertTrue(Vin.checkDigitValid("KMHHT6KD4EU100000")) // the Genesis
        assertTrue(Vin.checkDigitValid("1M8GDM9AXKP042788")) // textbook example, check digit X
        assertFalse(Vin.checkDigitValid("KMHHT6KD5EU100000"))
        assertFalse(Vin.checkDigitValid("KMHHT6KD4EU10000")) // 16 chars
        assertFalse(Vin.isValidFormat("KMHHT6KD4EU10000O")) // O never appears in a VIN
    }

    @Test fun normaliseOcrMistakes() {
        assertEquals("KMHHT6KD4EU100000", Vin.normalise("kmh ht6-kd4 EU1OOOOO"))
    }

    @Test fun candidatesFromWindshieldText() {
        val ocr = """
            VEHICLE IDENTIFICATION NUMBER
            KMHHT6KD4EU1000 0O
            MADE IN KOREA
        """.trimIndent()
        assertEquals("KMHHT6KD4EU100000", Vin.candidates(ocr).first())
        // A VIN split over two lines is still found.
        assertEquals("KMHHT6KD4EU100000", Vin.candidates("KMHHT6KD4\nEU100000").first())
        assertTrue(Vin.candidates("NO VIN HERE 12345").isEmpty())
    }

    @Test fun validCheckDigitRanksFirst() {
        val c = Vin.candidates("XKMHHT6KD4EU100000")
        assertEquals("KMHHT6KD4EU100000", c.first())
    }

    @Test fun stabiliser() {
        val s = VinStabiliser()
        assertNull(s.offer(listOf("KMHHT6KD4EU100000")))
        assertEquals(VinStabiliser.Result("KMHHT6KD4EU100000", true, false), s.offer(listOf("KMHHT6KD4EU100000")))
        // Without a valid check digit it needs four identical frames.
        val t = VinStabiliser()
        repeat(3) { assertNull(t.offer(listOf("KMHHT6KD5EU100000"))) }
        assertFalse(t.offer(listOf("KMHHT6KD5EU100000"))!!.checkDigitOk)
        // A barcode with a valid check digit is accepted at once.
        assertTrue(VinStabiliser().offer(listOf("KMHHT6KD4EU100000"), fromBarcode = true)!!.fromBarcode)
    }
}
