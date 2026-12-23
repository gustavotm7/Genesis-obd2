package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.diag.DiagResult
import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.ModuleClient
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.NameSource
import io.github.gustavotm7.obd.obd.EcuCodes
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportTest {
    @After fun reset() = DtcDescriptions.useFor(Brand.OTHER, emptyMap())

    private fun input() = ReportInput(
        title = "Pre-purchase inspection", createdMs = 1_766_000_000_000, profileName = "Any OBD-II car (auto-detect)",
        vinEcu = "KMHHT6KD4EU100000", vinPlate = "KMHHT6KD4EU100000", dashKm = 85_000,
        info = VehicleInfo("OBD-II (CARB)", "Petrol", 85_020.0), batteryV = 12.1,
        readiness = Readiness(true, 1, true, listOf(Readiness.Monitor("Catalyst", true), Readiness.Monitor("Evaporative system", false))),
        engine = EngineCodes(
            listOf(Dtc("P0301", 0, Dtc.Protocol.OBD)), emptyList(), emptyList(), emptyList(),
            others = listOf(EcuCodes("7E9", "Transmission (TCM)", listOf(Dtc("P0715", 0, Dtc.Protocol.OBD)), emptyList(), emptyList())),
        ),
        modules = listOf(
            ModuleInfo("7D1", "7D9", "ABS / ESC", NameSource.CONFIRMED, "KWP",
                listOf(ModuleClient.Ident("VIN", "1A 90", "KMHHT6KD4EU999999")),
                DiagResult(true, listOf(Dtc("C1207", 0xE8, Dtc.Protocol.KWP)), "KWP", "1 code(s)")),
            ModuleInfo("7D2", "7DA", "Airbag (SRS)", NameSource.LIKELY, "KWP", emptyList(), DiagResult(true, emptyList(), "KWP", "No codes stored")),
            ModuleInfo("7C6", "7CE", "Instrument cluster", NameSource.LIKELY, "UDS", emptyList(),
                DiagResult(true, listOf(Dtc("B1601", 0x2F, Dtc.Protocol.UDS, failureType = 0x13)), "UDS", "1 code(s)")),
        ),
        findings = listOf(Finding(Severity.BAD, "3 fault code(s)"), Finding(Severity.OK, "Odometer matches the engine ECU")),
    )

    @Test fun sections() {
        val s = InspectionReport.sections(input())
        assertEquals(listOf("Verdict", "Vehicle", "Fault codes", "Emissions readiness"), s.map { it.title })
        val vehicle = s[1].lines.filterIsInstance<Line.Kv>().associate { it.key to it }
        assertEquals("Hyundai / Kia", vehicle.getValue("Make").value)
        assertEquals(Severity.OK, vehicle.getValue("VIN (on the car)").severity)
        assertEquals(Severity.WARN, vehicle.getValue("VIN (ABS / ESC)").severity)  // module from another car
        assertTrue("VIN in modules" !in vehicle)                                     // no module VIN matched
        assertEquals("85,000 km", vehicle.getValue("Odometer (dash)").value)
        assertEquals(Severity.WARN, vehicle.getValue("Battery").severity)
        val codes = s[2].lines
        val codeLines = codes.filterIsInstance<Line.Code>()
        assertEquals(listOf("P0301", "P0715", "C1207", "B1601-13"), codeLines.map { it.code })
        assertTrue(codeLines.last().description.endsWith("· circuit open"))
        assertTrue(codes.filterIsInstance<Line.Item>().any { it.title == "No codes: Airbag (SRS)" })
    }

    @Test fun healthReportWithoutVerdict() {
        val s = InspectionReport.sections(input().copy(findings = emptyList(), title = "Vehicle health report"))
        val first = s.first()
        assertEquals("Summary", first.title)
        assertEquals("4 fault code(s) in 3 system(s)", (first.lines[0] as Line.Item).title)
        assertEquals("Check-engine light is on", (first.lines[1] as Line.Item).title)
    }

    @Test fun unreadIsNeverReportedAsClean() {
        val none = EngineCodes(emptyList(), emptyList(), emptyList(), emptyList(), storedRead = false)
        val airbag = ModuleInfo("7D2", "7DA", "Airbag (SRS)", NameSource.LIKELY, null, emptyList(), DiagResult(false, message = "no reply"))
        val s = InspectionReport.sections(ReportInput("Vehicle health report", 0, "x", engine = none, modules = listOf(airbag)))
        val items = s.flatMap { it.lines }.filterIsInstance<Line.Item>()
        assertTrue(items.none { it.severity == Severity.OK })
        assertTrue(items.any { it.title == "No fault codes found, but 2 system(s) could not be read" })
        assertTrue(items.any { it.title.startsWith("Airbag (SRS) (7D2): codes could not be read") })
    }

    @Test fun textVersion() {
        val t = InspectionReport.text(input())
        assertTrue(t.startsWith("Pre-purchase inspection — OBD Bench"))
        assertTrue(t.contains("[BAD] 3 fault code(s)"))
        assertTrue(t.contains("P0715"))
        assertTrue(t.trimEnd().endsWith(InspectionReport.DISCLAIMER))
    }

    @Test fun codeLists() {
        val (m, skipped) = DtcDescriptions.parseList(
            """
            # Hyundai chassis
            C1207,RL wheel speed sensor range/performance
            "C1513";"Brake light switch"
            P1326	Knock sensor detection system
            not a code,x
            C1xyz,bad
            """.trimIndent(),
        )
        assertEquals(setOf("C1207", "C1513", "P1326"), m.keys)
        assertEquals("Brake light switch", m["C1513"])
        assertEquals(2, skipped)
        DtcDescriptions.useFor(Brand.HYUNDAI_KIA, m)
        assertEquals("RL wheel speed sensor range/performance", Dtc("C1207", 0, Dtc.Protocol.KWP).description) // the user's list wins
        assertEquals("Knock sensor detection system", Dtc("P1326", 0, Dtc.Protocol.OBD).description)
        assertEquals("signal erratic", DtcDescriptions.failureType(0x2F))
        assertNull(DtcDescriptions.failureType(0xEE))
        assertEquals(m, DtcDescriptions.parseList(DtcDescriptions.encodeList(m)).first)
    }
}
