package io.github.gustavotm7.obd.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Calendar

class SessionLoggerTest {
    private fun date(): java.util.Date = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 18, 9, 5, 7)
    }.time

    @Test fun fileNameFormat() {
        assertEquals("OBD_GenesisBK2_20261218_090507.csv", SessionLogger.fileName("GenesisBK2", date()))
        assertEquals("OBD_S2000_20261218_090507.csv", SessionLogger.fileName("S 2000!", date()))
    }

    @Test fun csvQuoting() {
        assertEquals("plain", SessionLogger.csv("plain"))
        assertEquals("\"a,b\"", SessionLogger.csv("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", SessionLogger.csv("say \"hi\""))
        assertEquals("a\\rb", SessionLogger.csv("a\rb"))
    }

    @Test fun createsFileWithHeaderAndRows() {
        val dir = Files.createTempDirectory("logtest").toFile()
        val log = SessionLogger(dir, "GenesisBK2", date())
        log.log(Source.ELM, name = "ATI", rawHex = "ELM327 v1.5", value = "42", unit = "ms", timestampMs = 1000)
        log.flush()
        val lines = log.file.readLines()
        assertTrue(log.file.name.startsWith("OBD_GenesisBK2_"))
        assertEquals("timestamp_ms,source,id,name,raw_hex,value,unit", lines[0])
        assertEquals("1000,ELM,,ATI,ELM327 v1.5,42,ms", lines[1])
        log.close()
    }
}
