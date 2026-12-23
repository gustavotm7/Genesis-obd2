package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ModuleScanTest {
    @org.junit.Before fun hyundaiCodes() = DtcDescriptions.useFor(io.github.gustavotm7.obd.vin.Brand.HYUNDAI_KIA, emptyMap())

    private val log = SessionLogger(Files.createTempDirectory("m").toFile(), "GenesisBK2")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun session() = runBlocking {
        ElmSession(scope, log).also { it.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2) }
    }

    @Test fun candidatesAvoidBroadcastIds() {
        val s = ModuleScanner(session(), log, Vehicles.GenesisBK2)
        val all = s.candidates()
        assertEquals(48, all.size)
        assertTrue(all.containsAll(listOf("7D1", "7E0", "7C6", "770")))
        // If 7A8 were broadcast traffic, 7A0 (which answers on 7A8) is not probed.
        assertFalse("7A0" in s.candidates(setOf("7A8")))
        assertFalse("7B3" in s.candidates(setOf("7b3")))
        // Every candidate is in the diagnostic range, above all normal traffic on this car.
        assertTrue(all.all { it.toInt(16) >= 0x770 })
        assertTrue(Vehicles.GenesisBK2.busIds.all { it.toInt(16) < 0x600 })
    }

    @Test fun names() {
        val s = ModuleScanner(session(), log, Vehicles.GenesisBK2)
        assertEquals("ABS / ESC" to NameSource.CONFIRMED, s.nameFor("7D1", null))
        assertEquals("Engine (ECM)" to NameSource.STANDARD, s.nameFor("7E0", null))
        assertEquals("Airbag (SRS)" to NameSource.LIKELY, s.nameFor("7D2", "95910-2M100"))
        assertEquals("Instrument cluster" to NameSource.LIKELY, s.nameFor("7C6", "94011-2M000"))
        assertEquals("Unknown module" to NameSource.UNKNOWN, s.nameFor("7B3", "12345"))
        assertNull(ModuleScanner.partGroup(null))
    }

    @Test fun asciiOrHex() {
        assertEquals("58920-2M300", ModuleClient.text("58920-2M300".map { it.code }))
        assertEquals("01 02 9A", ModuleClient.text(listOf(1, 2, 0x9A)))
    }

    @Test fun scanFindsEveryDemoModule() = runBlocking {
        val s = session()
        val scanner = ModuleScanner(s, log, Vehicles.GenesisBK2)
        val found = scanner.scan(broadcastIds = Vehicles.GenesisBK2.busIds)
        assertEquals(listOf("7C6", "7D1", "7D2", "7E0"), found.map { it.req })
        val byReq = found.associateBy { it.req }
        assertEquals("ABS / ESC", byReq.getValue("7D1").name)
        assertEquals("58920-2M300", byReq.getValue("7D1").partNumber)
        assertEquals("KWP", byReq.getValue("7D1").protocol)
        assertEquals("Airbag (SRS)", byReq.getValue("7D2").name)
        assertEquals("UDS", byReq.getValue("7C6").protocol) // falls back to UDS identification
        assertEquals("94011-2M000", byReq.getValue("7C6").partNumber)
        assertEquals("UDS", byReq.getValue("7C6").codes!!.protocol) // and to UDS codes
        assertTrue(found.all { it.codes!!.ok && it.codes.codes.isEmpty() })
        assertEquals("KMHHT6KD4EU115970", byReq.getValue("7E0").ident.first { it.label == "VIN" }.text)

        // Clearing one module uses the UDS fallback where KWP is refused.
        assertTrue(scanner.clearCodes(byReq.getValue("7C6")).ok)
        // The adapter is back to normal afterwards.
        assertEquals("7E8 06 41 00 BE 3F A8 13", s.command("0100").text)

        val report = HealthReport.build(Vehicles.GenesisBK2, 0, null, "KMHHT6KD4EU115970", found, null, null, null)
        assertTrue(report, report.contains("Summary: no fault codes in 4 module(s)"))
        assertTrue(report.contains("7D2/7DA Airbag (SRS) (likely)"))
        s.disconnect()
    }

    @Test fun healthReportWithC1207() {
        val esc = ModuleInfo(
            "7D1", "7D9", "ABS / ESC", NameSource.CONFIRMED, "KWP",
            listOf(ModuleClient.Ident("Part number", "1A 87", "58920-2M300")),
            DiagResult(true, Dtc.parseKwp(listOf(0x58, 0x01, 0x52, 0x07, 0xE8))!!, "KWP", "1 code(s)"),
        )
        val airbag = ModuleInfo("7D2", "7DA", "Airbag (SRS)", NameSource.LIKELY, "KWP", emptyList(), DiagResult(true, emptyList(), "KWP", "No codes stored"))
        val r = HealthReport.build(Vehicles.GenesisBK2, 0, null, null, listOf(esc, airbag), null, null, null)
        assertTrue(r, r.contains("Summary: codes in ABS / ESC"))
        assertTrue(r.contains("C1207 status E8 · RL wheel speed sensor: range/performance"))
        assertTrue(r.contains("present and stored, warning lamp on"))
        assertTrue(r.contains("Airbag (SRS) (likely)"))
    }
}
