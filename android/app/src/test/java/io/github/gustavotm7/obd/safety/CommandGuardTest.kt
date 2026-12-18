package io.github.gustavotm7.obd.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandGuardTest {
    private fun allowed(c: String) = assertTrue("$c should be allowed", CommandGuard.check(c) is GuardDecision.Allowed)
    private fun confirm(c: String) = assertTrue("$c should need confirm", CommandGuard.check(c) is GuardDecision.NeedsConfirm)
    private fun blocked(c: String) = assertTrue("$c should be blocked", CommandGuard.check(c) is GuardDecision.Blocked)

    @Test fun atCommands() {
        listOf("ATI", "ATD", "ate0", "AT L0", "ATS1", "ATH1", "ATSP6", "ATAT1", "ATCAF0", "ATCAF1",
            "ATSH7D1", "ATCRA7D9", "ATRV", "ATDP", "ATDPN", "AT@1").forEach(::allowed)
    }

    @Test fun lockupAndMonitorCommandsBlocked() {
        listOf("ATCM7FF", "ATCM", "ATCF4B1", "at cf 7d9", "ATMA", "ATMR 4B", "ATMT 10", "ATCRA",
            "ATBRD 23").forEach(::blocked)
    }

    @Test fun emptyBlocked() {
        blocked("")
        blocked("   ")
    }

    @Test fun obdModes() {
        listOf("0100", "01 0C", "020C00", "03", "07", "0902", "0A").forEach(::allowed)
        confirm("04")
        blocked("04 00")
        blocked("08")
        blocked("05")
    }

    @Test fun diagnosticReads() {
        listOf("18 00 FF 00", "1A 87", "21 01", "19 02 FF", "22 F1 90", "3E 00", "10 01", "10 03").forEach(::allowed)
    }

    @Test fun clears() {
        confirm("14 FF 00")
        confirm("14FFFFFF")
        blocked("14 00 00")
        blocked("14")
    }

    @Test fun writesBlocked() {
        listOf("11 01", "27 01", "28 00", "2E F1 90 00", "2F 01", "31 01 00", "34", "35", "36", "37",
            "3B 01", "3D 00", "85 02", "10 02", "10 85").forEach(::blocked)
    }

    @Test fun malformedBlocked() {
        blocked("010")
        blocked("hello")
        blocked("STDI")
    }

    @Test fun hexIsSpacedForDisplay() {
        assertEquals("18 00 FF 00", CommandGuard.check("1800ff00").command)
        assertEquals("ATSH7D1", CommandGuard.check("at sh 7d1").command)
    }
}
