package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.elm.ElmResponse
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.WifiTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Link tuning, Mode 05/06/09, freeze frames, custom PIDs, triggered capture, Wi-Fi address parsing. */
class ImprovementsTest {
    private fun connect(faults: Boolean = true, profile: io.github.gustavotm7.obd.vehicles.VehicleProfile = Vehicles.GenesisBK2, tuning: LinkTuning = LinkTuning(), delayMs: Long = 2):
        Triple<ElmSession, ObdService, SessionLogger> = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("t").toFile(), profile.id)
        val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        session.connect(DemoTransport(responseDelayMs = delayMs, startMonitoring = false, faults = faults), profile)
        Triple(session, ObdService(session, log, profile, tuning), log)
    }

    // ------------------------------------------------------------ link speed

    @Test fun ecuCountFromHeadersOrLines() {
        fun r(vararg l: String) = ElmResponse("0100", l.toList(), null, "", 0)
        assertEquals(1, ObdService.countEcus(r("7E8 06 41 00 BE 3F A8 13")))
        assertEquals(2, ObdService.countEcus(r("7E8 06 41 00 BE 3F A8 13", "7E9 06 41 00 80 00 00 01")))
        assertEquals(1, ObdService.countEcus(r("41 00 BE 3F A8 13")))
        assertNull(ObdService.countEcus(ElmResponse("0100", emptyList(), io.github.gustavotm7.obd.elm.ElmError.NO_DATA, "", 0)))
    }

    @Test fun framesPerRequest() {
        assertEquals(1, ObdService.framesFor(listOf(0x0C, 0x0D)))           // 41 0C aa bb 0D cc = 6 bytes
        assertEquals(2, ObdService.framesFor(listOf(0x0C, 0x0B, 0x33, 0x0E))) // 10 bytes
        assertEquals(3, ObdService.framesFor(listOf(0x0C, 0x0B, 0x33, 0x0E, 0x24, 0x11)))
    }

    @Test fun tuningRoundTrips() {
        val t = LinkTuning(DigitMode.FRAMES, 0x19)
        assertEquals(t, LinkTuning.decode(t.encode()))
        assertEquals(LinkTuning(), LinkTuning.decode(null))
        assertEquals(LinkTuning(DigitMode.OFF, null), LinkTuning.decode("OFF,"))
    }

    @Test fun digitIsCheckedThenUsed() = runBlocking {
        val (session, obd, _) = connect(faults = false)
        obd.supportedPids()
        assertEquals(1, obd.ecuCount)
        val first = obd.readLive(Pids.DASH)
        assertTrue(first.size >= 8)
        assertTrue(obd.tuning.value.digit == DigitMode.MESSAGES || obd.tuning.value.digit == DigitMode.FRAMES)
        // Same values with the digit as without.
        assertEquals(first.keys, obd.readLive(Pids.DASH).keys)
        session.disconnect()
    }

    @Test fun noReInitBetweenReads() = runBlocking {
        val (session, obd, log) = connect(faults = false)
        obd.readLive(listOf(0x0C, 0x0D))
        log.flush()
        val before = log.file.readLines().count { it.contains(",ELM,") && it.contains(",ATD,") }
        repeat(3) { obd.readLive(listOf(0x0C, 0x0D)) }
        log.flush()
        val after = log.file.readLines().count { it.contains(",ELM,") && it.contains(",ATD,") }
        assertEquals("live reads must not repeat the adapter init", before, after)
        session.disconnect()
    }

    @Test fun speedTestKeepsAFasterCleanSetting() = runBlocking {
        val (session, obd, _) = connect(faults = false, delayMs = 25) // measures time: at the pace of a real adapter
        val trials = mutableListOf<SpeedTrial>()
        val kept = obd.speedTest(listOf(0x0C, 0x0D, 0x0B), rounds = 6) { trials += it }
        assertTrue(trials.size >= 4)
        assertTrue(trials.all { it.misses == 0 })
        val plain = trials.first { it.label.startsWith("Plain") }
        val digit = trials.first { it.label.startsWith("Expected") }
        assertTrue("digit ${digit.hz} vs plain ${plain.hz}", digit.hz > plain.hz)
        assertTrue(kept.digit == DigitMode.MESSAGES || kept.digit == DigitMode.FRAMES)
        assertEquals(kept, obd.tuning.value)
        session.disconnect()
    }

    // ------------------------------------------------------------ Mode 06 / 09 / 05

    @Test fun mode06Decoding() {
        val t = MonitorTests.parse06(listOf(0x46, 0x21, 0x80, 0x06, 0x0B, 0x00, 0x00, 0x00, 0x0C, 0x00)).single()
        assertEquals("Catalyst bank 1", t.midName)
        assertTrue(t.passed)
        assertEquals(256.0 / 3072, t.margin!!, 1e-9)
        assertEquals(0x0B00 * 0.000305, t.value, 1e-9)
        // Signed unit: -64 within -512..0
        val s = MonitorTests.Test(0x3B, 0x80, 0xFE, 0xFFC0, 0xFE00, 0x0000)
        assertTrue(s.passed)
        assertEquals(-16.0, s.value, 1e-9)
        assertFalse(MonitorTests.Test(0x42, 0x81, 0x14, 40, 2, 12).passed)
        // A counter at 0 with limits 0–255 is the best result, not "close to a limit".
        assertEquals(1.0, MonitorTests.Test(0xA2, 0x0B, 0x24, 0, 0, 255).margin!!, 1e-9)
        assertEquals(0.0, MonitorTests.Test(0xA2, 0x0B, 0x24, 255, 0, 255).margin!!, 1e-9)
    }

    @Test fun mode09Decoding() {
        assertEquals(listOf("2C0SG14HD1"), MonitorTests.parseCalIds(listOf(0x49, 0x04, 0x01) + "2C0SG14HD1".map { it.code } + List(6) { 0 }))
        assertEquals(listOf("5E1A22C7"), MonitorTests.parseCvns(listOf(0x49, 0x06, 0x01, 0x5E, 0x1A, 0x22, 0xC7)))
        val iu = MonitorTests.parseIupr(listOf(0x49, 0x08, 0x14) + listOf(6, 11, 1, 6).flatMap { listOf(0, it) })!!
        assertEquals(11, iu.ignitions)
        assertEquals("Catalyst B1", iu.ratios.single().name)
    }

    @Test fun monitorReportFromTheDemoCar() = runBlocking {
        val (session, obd, _) = connect(faults = true)
        val r = obd.monitorReport()
        assertTrue(r.tests.any { it.mid == 0x21 })
        assertEquals(listOf(0x42), r.failed.map { it.mid })           // O2 heater B1S2
        assertTrue(r.close.any { it.mid == 0x21 })                    // catalyst near its limit
        assertEquals(listOf("2C0SG14HD1"), r.calIds)
        assertEquals(listOf("5E1A22C7"), r.cvns)
        assertEquals("ECM-EngineControl", r.ecuName)
        assertEquals(11, r.iupr!!.ignitions)
        session.disconnect()
    }

    @Test fun mode05OnKLine() = runBlocking {
        val (session, obd, _) = connect(faults = false, profile = Vehicles.S2000)
        val r = obd.monitorReport()
        assertTrue(r.tests.isEmpty())
        assertTrue(r.o2.any { it.tid == 0x05 && it.sensor == 1 && it.passed == true })
        session.disconnect()
    }

    @Test fun freezeFramesStopAfterFrameZero() = runBlocking {
        val (session, obd, _) = connect(faults = true)
        val fs = obd.freezeFrames()
        assertEquals(1, fs.size)
        assertEquals("P0301", fs[0].cause)
        session.disconnect()
    }

    // ------------------------------------------------------------ custom PIDs

    @Test fun formulas() {
        val d = listOf(0x1A, 0xF8, 0x80, 0x05)
        assertEquals(1726.0, Formula.parse("(A*256+B)/4").eval(d), 1e-9)
        assertEquals(-128.0, Formula.parse("signed(C)").eval(d), 1e-9)
        assertEquals(1.0, Formula.parse("{D:0}").eval(d), 1e-9)
        assertEquals(0.0, Formula.parse("{D:1}").eval(d), 1e-9)
        assertEquals(-26.0, Formula.parse("-A").eval(d), 1e-9)
        assertEquals(0x1AF8.toDouble(), Formula.parse("A<<8 | B").eval(d), 1e-9)
        assertEquals(10.0, Formula.parse("max(D*2, 3)").eval(d), 1e-9)
        assertEquals(26.0, Formula.parse("0x1A").eval(d), 1e-9)
        assertTrue(runCatching { Formula.parse("A +") }.isFailure)
        assertTrue(runCatching { Formula.parse("foo") }.isFailure)
        assertTrue(runCatching { Formula.parse("E").eval(d) }.isFailure) // no 5th byte
    }

    @Test fun customPidValidation() {
        assertNull(CustomPid.validate("7E0", "221234", "A*256+B"))
        assertNull(CustomPid.validate("", "010C", "(A*256+B)/4"))
        assertNotNull(CustomPid.validate("7E0", "2E1234", "A"))   // write: blocked
        assertNotNull(CustomPid.validate("7E0", "3101", "A"))     // routine: blocked
        assertNotNull(CustomPid.validate("7E0", "04", "A"))       // clear codes
        assertNotNull(CustomPid.validate("7E0", "22123", "A"))    // odd hex
        assertNotNull(CustomPid.validate("7E0", "221234", "A+"))  // bad formula
        assertNotNull(CustomPid.validate("7G0", "221234", "A"))   // bad header
    }

    @Test fun customPidEvaluatesItsReply() {
        val p = CustomPid(CustomPid.FIRST_ID, "Boost target", "BST TGT", "kPa", "7E0", "221234", "(A*256+B)/10")
        assertEquals(150.0, p.evaluate(listOf(0x62, 0x12, 0x34, 0x05, 0xDC))!!, 1e-9)
        assertNull(p.evaluate(listOf(0x62, 0x12, 0x35, 0x05, 0xDC)))   // different DID
        assertNull(p.evaluate(listOf(0x7F, 0x22, 0x31)))                // negative reply
        assertEquals(p, CustomPid.decode(p.encode()))
    }

    @Test fun torqueCsvImport() {
        val csv = """
            Name,ShortName,ModeAndPID,Equation,Min Value,Max Value,Units,Header
            000_ESC block 1,ESC1,0x2101,A*2,0,255,,7D1
            "Oil temp, ECM",EOT,0x221234,A-40,-40,150,°C,7E0
            Bad write,BW,0x2E1234,A,0,1,,7E0
            Short,S,0x22
        """.trimIndent()
        val (ok, rejected) = CustomPid.importTorqueCsv(csv, CustomPid.FIRST_ID)
        assertEquals(listOf("ESC block 1", "Oil temp, ECM"), ok.map { it.name })
        assertEquals(listOf("7D1", "7E0"), ok.map { it.header })
        assertEquals(listOf(CustomPid.FIRST_ID, CustomPid.FIRST_ID + 1), ok.map { it.id })
        assertEquals(2, rejected.size)
    }

    @Test fun customPidReadThroughTheAdapter() = runBlocking {
        val (session, obd, _) = connect(faults = false)
        // The demo ABS module answers KWP 21 xx with 61 xx 00 00 12 34.
        val p = CustomPid(CustomPid.FIRST_ID, "ESC block 1", "ESC1", "", "7D1", "2101", "C*256+D")
        val rpm = CustomPid(CustomPid.FIRST_ID + 1, "RPM via 01", "RPM", "rpm", "", "010C", "(A*256+B)/4")
        val v = obd.readCustom(listOf(p, rpm))
        // Order must not matter: a default-header PID after a module PID still goes to the engine.
        assertEquals(800.0, obd.readCustom(listOf(rpm, p, rpm.copy(id = rpm.id + 1)))[rpm.id + 1]!!, 1e-9)
        assertEquals(0x1234.toDouble(), v[p.id]!!, 1e-9)
        assertEquals(800.0, v[rpm.id]!!, 1e-9)
        // The default header is back: normal reads still reach the engine.
        assertEquals(800.0, obd.readLive(listOf(0x0C))[0x0C]!!.value, 1e-9)
        session.disconnect()
    }

    // ------------------------------------------------------------ triggered capture

    @Test fun captureKeepsPreAndPostAndRearms() {
        val c = TriggeredCapture(0x0C, above = true, threshold = 4000.0, preMs = 1000, postMs = 2000)
        val caps = mutableListOf<TriggeredCapture.Capture>()
        var t = 0L
        fun feed(rpm: Double) { c.feed(TriggeredCapture.Sample(t, 1_000_000 + t, mapOf(0x0C to rpm)))?.let { caps += it }; t += 100 }
        repeat(30) { feed(2000.0) }            // 3 s below
        repeat(5) { feed(4500.0 + it * 100) }  // trigger at t = 3000
        repeat(30) { feed(2500.0) }            // 3 s back below
        assertEquals(1, caps.size)
        val cap = caps[0]
        assertEquals(3000L, cap.triggerT)
        assertEquals(4900.0, cap.peak, 0.0)
        assertTrue(cap.samples.first().t >= 2000 && cap.samples.first().t <= 2100) // ~1 s before
        assertTrue(cap.samples.last().t >= 5000)                                   // ≥ 2 s after
        repeat(5) { feed(4200.0) }   // re-armed after it went back below: second capture
        repeat(25) { feed(2000.0) }
        assertEquals(2, caps.size)
    }

    @Test fun captureDoesNotFireWhenAlreadyPastTheThreshold() {
        val c = TriggeredCapture(0x0C, above = true, threshold = 4000.0, preMs = 500, postMs = 500)
        var fired = 0
        for (i in 0 until 50) if (c.feed(TriggeredCapture.Sample(i * 100L, 0, mapOf(0x0C to 5000.0))) != null) fired++
        assertEquals(0, fired)
        assertFalse(c.triggered)
    }

    @Test fun captureCsv() {
        val dir = Files.createTempDirectory("c").toFile()
        val cap = TriggeredCapture.Capture(
            0x0C, 1_700_000_000_000, 1000, 4100.0, 4100.0,
            listOf(TriggeredCapture.Sample(900, 0, mapOf(0x0C to 3900.0, 0x0B to 120.0)), TriggeredCapture.Sample(1000, 0, mapOf(0x0C to 4100.0))),
        )
        val f = TriggeredCapture.write(dir, "GenesisBK2", cap, { Virtual.name(it) }, { Virtual.unit(it) })
        val lines = f.readLines()
        assertTrue(f.name.startsWith("CAPTURE_GenesisBK2_"))
        assertEquals("t_ms_from_trigger,\"Engine speed (rpm)\",\"Intake manifold pressure (kPa)\"", lines[0])
        assertEquals("-100,3900.000,120.000", lines[1])
        assertEquals("0,4100.000,", lines[2])
    }

    // ------------------------------------------------------------ Wi-Fi

    @Test fun wifiAddress() {
        assertEquals("192.168.0.10" to 35000, WifiTransport.parse("192.168.0.10:35000"))
        assertEquals("192.168.0.10" to 35000, WifiTransport.parse(" 192.168.0.10 "))
        assertEquals("obd.local" to 23, WifiTransport.parse("obd.local:23"))
        assertNull(WifiTransport.parse("192.168.0.10:abc"))
        assertNull(WifiTransport.parse("192.168.0.10:70000"))
        assertNull(WifiTransport.parse("http://x"))
    }
}
