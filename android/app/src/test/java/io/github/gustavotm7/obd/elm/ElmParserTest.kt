package io.github.gustavotm7.obd.elm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElmParserTest {
    @Test fun dropsEchoAndBlankLines() {
        val r = ElmParser.parse("ATI", "ATI\rELM327 v1.5\r\r")
        assertEquals(listOf("ELM327 v1.5"), r.lines)
        assertNull(r.error)
    }

    @Test fun echoWithSpacesIsDropped() {
        val r = ElmParser.parse("01 00", "0100\r41 00 BE 3F A8 13\r\r")
        assertEquals(listOf("41 00 BE 3F A8 13"), r.lines)
    }

    @Test fun dropsSearching() {
        val r = ElmParser.parse("0100", "SEARCHING...\r7E8 06 41 00 BE 3F A8 13\r")
        assertEquals(listOf("7E8 06 41 00 BE 3F A8 13"), r.lines)
    }

    @Test fun okDetected() {
        assertTrue(ElmParser.parse("ATE0", "ATE0\rOK\r\r").isOk)
        assertTrue(ElmParser.parse("ATE0", "OK\r\n\r\n").isOk)
    }

    @Test fun errorsDetected() {
        assertEquals(ElmError.UNKNOWN_COMMAND, ElmParser.parse("ATCRA", "?\r").error)
        assertEquals(ElmError.NO_DATA, ElmParser.parse("0100", "NO DATA\r").error)
        assertEquals(ElmError.UNABLE_TO_CONNECT, ElmParser.parse("0100", "SEARCHING...\rUNABLE TO CONNECT\r").error)
        assertEquals(ElmError.BUFFER_FULL, ElmParser.parse("ATMA", "4B1 00\rBUFFER FULL\r").error)
        assertEquals(ElmError.STOPPED, ElmParser.parse("ATD", "4B1 F0 09 33 CD 00 00 00 F9\rSTOPPED\r").error)
    }

    @Test fun parsesSpacedFrame() {
        val f = ElmParser.parseFrame("4B1 F0 09 33 CD 00 00 00 F9")!!
        assertEquals("4B1", f.id)
        assertEquals(listOf(0xF0, 0x09, 0x33, 0xCD, 0, 0, 0, 0xF9), f.data.toList())
    }

    @Test fun parsesPackedFrameAndRejectsJunk() {
        assertEquals(listOf(0x01, 0x02), ElmParser.parseFrame("4b10102")!!.data.toList())
        assertNull(ElmParser.parseFrame("BUFFER FULL"))
        assertNull(ElmParser.parseFrame("OK"))
        assertNull(ElmParser.parseFrame("4B1"))
    }

    @Test fun normalise() {
        assertEquals("ATSH7D1", ElmParser.normalise(" at sh 7d1 "))
    }
}
