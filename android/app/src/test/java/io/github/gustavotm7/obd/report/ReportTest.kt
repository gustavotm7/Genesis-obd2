package io.github.gustavotm7.obd.report

import io.github.gustavotm7.obd.diag.ClearedCodes
import io.github.gustavotm7.obd.diag.DiagResult
import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.diag.ModuleClient
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.NameSource
import io.github.gustavotm7.obd.obd.EcuCodes
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.workflows.Severity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportTest {
    @After fun reset() = DtcDescriptions.useFor(Brand.OTHER, emptyMap())

    private val engine = EngineCodes(
        listOf(Dtc("P0301", 0, Dtc.Protocol.OBD)), emptyList(), emptyList(), emptyList(),
        others = listOf(EcuCodes("7E9", "Transmission (TCM)", listOf(Dtc("P0715", 0, Dtc.Protocol.OBD)), emptyList(), emptyList())),
    )
    private val modules = listOf(
        ModuleInfo("7D1", "7D9", "ABS / ESC", NameSource.CONFIRMED, "KWP",
            listOf(ModuleClient.Ident("VIN", "1A 90", "KMHHT6KD4EU999999"), ModuleClient.Ident("Part number", "1A 87", "58920-2M300")),
            DiagResult(true, listOf(Dtc("C1207", 0xE8, Dtc.Protocol.KWP)), "KWP", "1 code(s)")),
        ModuleInfo("7D2", "7DA", "Airbag (SRS)", NameSource.LIKELY, "KWP", emptyList(), DiagResult(true, emptyList(), "KWP", "No codes stored")),
        ModuleInfo("7C6", "7CE", "Instrument cluster", NameSource.LIKELY, "UDS", emptyList(),
            DiagResult(true, listOf(Dtc("B1601", 0x2F, Dtc.Protocol.UDS, failureType = 0x13)), "UDS", "1 code(s)")),
    )

    private fun data(engine: EngineCodes? = this.engine, modules: List<ModuleInfo> = this.modules) = InspectionData(
        vinEcu = "KMHHT6KD4EU100000", vinOnCar = "KMHHT6KD4EU100000", dashKm = 85_000,
        info = VehicleInfo("OBD-II (CARB)", "Petrol", 85_020.0), batteryV = 12.1,
        readiness = Readiness(true, 1, true, listOf(Readiness.Monitor("Catalyst", true), Readiness.Monitor("Evaporative system", false))),
        ecus = Ecus.of(engine, 1, modules, complete = true),
    )

    private fun input(d: InspectionData = data()) = ReportInput(createdMs = 1_766_000_000_000, profileName = "Any OBD-II car (auto-detect)", data = d)

    @Test fun sections() {
        val s = InspectionReport.sections(input())
        assertEquals(listOf("Verdict", "Vehicle", "Fault codes", "Emissions readiness", "Part numbers"), s.map { it.title })
        assertEquals("4 codes in 4 ECUs", (s[0].lines.first() as Line.Item).title)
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
        assertEquals("58920-2M300", (s[4].lines.single() as Line.Kv).value)
    }

    @Test fun unreadIsNeverReportedAsClean() {
        val none = EngineCodes(emptyList(), emptyList(), emptyList(), emptyList(), storedRead = false)
        val airbag = ModuleInfo("7D2", "7DA", "Airbag (SRS)", NameSource.LIKELY, null, emptyList(), DiagResult(false, message = "no reply"))
        val s = InspectionReport.sections(ReportInput(0, "x", InspectionData(ecus = Ecus.of(none, 1, listOf(airbag), complete = true))))
        val items = s.flatMap { it.lines }.filterIsInstance<Line.Item>()
        assertTrue(items.none { it.severity == Severity.OK })
        assertEquals("No ECU could be read", items.first().title)
        val clean = EngineCodes(emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals("No codes found, but not everything could be read", Inspection.codes(InspectionData(ecus = Ecus.of(clean, 1, listOf(airbag), complete = true))).title)
        assertTrue(items.toString(), items.any { it.title == "Could not be read: Engine, Airbag (SRS)" })
        assertTrue(items.any { it.title.startsWith("Airbag (SRS) (7D2/7DA): codes could not be read") })
    }

    @Test fun textVersion() {
        val t = InspectionReport.text(input())
        assertTrue(t.startsWith("Vehicle report — OBD Bench"))
        assertTrue(t.contains("[BAD] 4 codes in 4 ECUs"))
        assertTrue(t.contains("P0715"))
        assertTrue(t.trimEnd().endsWith(InspectionReport.DISCLAIMER))
    }

    @Test fun inspectionVerdicts() {
        val clean = EngineCodes(emptyList(), emptyList(), emptyList(), emptyList())
        val base = InspectionData(
            vinEcu = "KMHHT6KD4EU100000", ecus = Ecus.of(clean, 1, emptyList(), complete = true), readiness = Readiness(false, 0, true, listOf(Readiness.Monitor("Catalyst", true))),
            distanceSinceClearKm = 8650, warmupsSinceClear = 255, minutesSinceClear = 9000, distanceWithMilKm = 0, batteryV = 12.6,
        )
        assertTrue(Inspection.evaluate(base).none { it.severity == Severity.BAD || it.severity == Severity.WARN })
        assertTrue(Inspection.evaluate(base).any { it.title == "No codes in the 1 ECU read" })
        val cleared = Inspection.evaluate(base.copy(distanceSinceClearKm = 42, warmupsSinceClear = 3, readiness = Readiness(false, 0, true, listOf(Readiness.Monitor("Catalyst", false)))))
        assertEquals("Codes were cleared recently", cleared.first().title)
        assertEquals(Severity.BAD, cleared.first { it.title.startsWith("Readiness") }.severity)
        assertTrue(Inspection.evaluate(base.copy(vinOnCar = "KMHHT6KD4EU999999")).any { it.title == "VIN mismatch" })
        assertTrue(Inspection.evaluate(base.copy(vinOnCar = "kmhht6kd4eu100000")).any { it.title == "VIN matches the engine ECU" })
        assertTrue(Inspection.evaluate(base.copy(distanceSinceClearKm = 42, dashKm = 30)).any { it.title.startsWith("Impossible: 42 km since codes were cleared") })
        val back = ClearedCodes.Result(mapOf("ABS / ESC" to setOf("C1513")), emptyMap(), 2, emptyList(), 1)
        assertTrue(Inspection.evaluate(base.copy(cleared = back)).any { it.severity == Severity.BAD && it.title == "ABS / ESC: C1513 came back after clearing" })
        assertTrue(Inspection.evaluate(base.copy(cleared = back.copy(back = emptyMap()))).any { it.severity == Severity.OK && it.title == "2 cleared codes did not come back" })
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
