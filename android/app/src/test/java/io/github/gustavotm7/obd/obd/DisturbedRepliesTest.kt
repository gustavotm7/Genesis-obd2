package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.IsoTp
import io.github.gustavotm7.obd.elm.AdapterRestartedException
import io.github.gustavotm7.obd.elm.AdapterSilentException
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.LinkState
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Single damaged replies, each with what the app must make of it. */
class DisturbedRepliesTest {
    /** Answers each command with the next of its replies; the last one again and again. */
    private class Script(private val replies: Map<String, List<String?>>) : Transport {
        override val label = "Script"
        override val details = ""
        override val state = MutableStateFlow(LinkState.CONNECTED)
        override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()

        /** Nothing is answered any more. */
        @Volatile var hung = false

        override suspend fun connect() = Unit
        override suspend fun close() { state.value = LinkState.DISCONNECTED }
        override suspend fun write(bytes: ByteArray) {
            val cmd = String(bytes).trim()
            if (cmd == "X" || hung) return
            val n = sent.count { it == cmd }
            sent += cmd
            val r = replies[cmd]?.let { it.getOrElse(n) { _ -> it.last() } } ?: if (cmd.startsWith("AT")) "OK" else "NO DATA"
            incoming.send("$r\r\r>".toByteArray())
        }
    }

    private val can = Vehicles.GenesisBK2
    private val kLine = Vehicles.S2000

    private fun <T> with(profile: VehicleProfile, vararg replies: Pair<String, List<String?>>, block: suspend (ObdService, Script, ElmSession) -> T): T = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("d").toFile(), "x")
        val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        val t = Script(mapOf(*replies))
        session.connect(t, profile)
        t.sent.clear()
        block(ObdService(session, log, profile), t, session)
    }

    private fun codes(c: EngineCodes) = c.stored.map { it.code }

    @Test fun aCutReplyIsNotFewerCodes() {
        val whole = "7E8 06 43 02 03 01 01 71"
        with(can, "03" to listOf("7E8 06 43 02 03 01", whole), "07" to listOf("7E8 02 47 00")) { obd, _, _ ->
            assertEquals("asked again", listOf("P0301", "P0171"), codes(obd.codes()))
        }
        with(can, "03" to listOf("7E8 06 43 02 03 01")) { obd, t, _ ->
            val c = obd.codes()
            assertFalse(c.read)
            assertEquals("incomplete reply", c.problem)
            assertEquals(3, t.sent.count { it == "03" })
        }
    }

    @Test fun anUnreadableListOfPendingCodesIsSaid() = with(can, "03" to listOf("7E8 02 43 00"), "07" to listOf("CAN ERROR")) { obd, _, _ ->
        assertEquals("pending codes: CAN ERROR", obd.codes().problem)
    }

    /** Many cars do not have modes 07 and 0A: silence is no fault there. */
    @Test fun missingServicesAreNoFault() = with(can, "03" to listOf("7E8 02 43 00")) { obd, t, _ ->
        assertTrue(obd.codes().read)
        assertEquals(1, t.sent.count { it == "0A" })
    }

    /** An ECU that answered before and is now missing was not read; it does not just vanish. */
    @Test fun aSecondEcuDoesNotVanish() = with(
        can, "0100" to listOf("7E8 06 41 00 80 00 00 00\r7E9 06 41 00 80 00 00 00"), "03" to listOf("7E8 02 43 00"),
    ) { obd, _, _ ->
        obd.supportedPids()
        val c = obd.codes()
        assertTrue(c.read)
        assertEquals("no reply", c.others.single { it.ecu == "7E9" }.problem)
    }

    @Test fun kLineGarbageIsNotNoCodes() {
        val ready = "0101" to listOf("41 01 00 07 65 04")
        with(kLine, "03" to listOf("ERR94", "43 00 0 00 00 00 00"), ready) { obd, _, _ -> assertFalse(obd.codes().read) }
        with(kLine, "03" to listOf("NO DATA"), ready) { obd, _, _ -> assertTrue("silence, and no codes by 01 01", obd.codes().read) }
        with(kLine, "03" to listOf("NO DATA")) { obd, _, _ -> assertFalse("silence to everything", obd.codes().read) }
        with(kLine, "03" to listOf("43 03 01 00 00 00 00")) { obd, _, _ -> assertEquals("a list needs no proof", listOf("P0301"), obd.codes().let { assertTrue(it.read); codes(it) }) }
        val four = "0101" to listOf("41 01 84 07 65 04")
        with(kLine, "03" to listOf("43 03 01 03 02 03 03"), four) { obd, _, _ -> assertEquals("the car has 4 codes and sent 3", obd.codes().problem) }
        with(kLine, "03" to listOf("43 03 01 03 02 03 03\r43 03 04 00 00 00 00"), four) { obd, _, _ ->
            assertEquals(listOf("P0301", "P0302", "P0303", "P0304"), obd.codes().let { assertTrue(it.read); codes(it) })
        }
    }

    @Test fun kLineVin() {
        val lines = "49 02 01 00 00 00 57\r49 02 02 42 41 45 56\r49 02 03 35 33 34 35\r49 02 04 32 4B 4D 30\r49 02 05 30 30 30 31"
        with(kLine, "0902" to listOf(lines)) { obd, _, _ -> assertEquals("WBAEV53452KM00001", obd.vin()) }
        with(kLine, "0902" to listOf(lines.substringBeforeLast('\r'))) { obd, _, _ -> assertNull(obd.vin()) }
    }

    /** The gearbox's "lamp off" says nothing about the engine's. */
    @Test fun anotherEcuDoesNotSpeakForTheEngine() = with(
        can, "0100" to listOf("7E8 06 41 00 80 00 00 00\r7E9 06 41 00 80 00 00 00"), "0101" to listOf("7E9 06 41 01 00 07 65 04"),
    ) { obd, _, _ ->
        obd.supportedPids()
        assertNull(obd.readiness())
    }

    @Test fun aRestartedAdapterIsSetUpAgain() = with(can, "010C" to listOf("7E8 04 41 0C 0C 80"), "0101" to listOf("ELM327 v1.5", "7E8 06 41 01 00 07 65 04")) { obd, t, s ->
        assertEquals(false, obd.readiness()!!.milOn)
        val again = t.sent.subList(t.sent.indexOf("0101") + 1, t.sent.lastIndexOf("0101"))
        assertTrue(again.toString(), again.containsAll(can.initCommands))
        t.incoming.send("\r\rELM327 v1.5\r\r>".toByteArray()) // between two commands
        try { s.command("010C"); fail() } catch (_: AdapterRestartedException) { }
        assertTrue(s.command("010C").ok)
    }

    /** A late reply is thrown away; the next command gets its own, and the adapter's name in it is no restart. */
    @Test fun aLateReplyBelongsToNobody() = with(can, "010C" to listOf("7E8 04 41 0C 0C 80")) { _, t, s ->
        t.hung = true
        assertFalse(s.command("ATI", 50).ok)
        t.hung = false
        t.incoming.send("ELM327 v1.5\r\r>".toByteArray())
        assertEquals("7E8 04 41 0C 0C 80", s.command("010C").text)
        assertFalse("ATE0" in t.sent)
    }

    /** A hung adapter ends the connection instead of a timeout for every further command. */
    @Test fun aHungAdapterIsNoticed() = with(can) { _, t, s ->
        t.hung = true
        s.command("ATRV", 100)
        try { s.command("ATRV", 100); fail() } catch (_: AdapterSilentException) { }
        assertTrue((s.state.value as SessionState.Failed).message.contains("Unplug it"))
    }

    @Test fun framesMustBeWhole() {
        fun read(vararg l: String) = IsoTp.reassemble(l.toList(), "7D9")
        val first = "7D9 10 0B 58 03 52 07 E8 55"
        assertEquals(11, read(first, "7D9 21 13 F8 52 06 E8 00 00")!!.size)
        assertNull("a line is missing", read(first))
        assertNull("the wrong line", read(first, "7D9 22 13 F8 52 06 E8 00 00"))
        assertNull("shorter than it says", read("7D9 05 58 01 52"))
        assertNull("a lost space", read("7D9 05 5801 52 07 E8"))
        assertNull("another ECU", read("7E8 02 58 00"))
        assertNull("no sender", read("58 00"))
        assertNull("too long for a frame", read("7D9 02 58 00 00 00 00 00 00 00"))
        // The 8 of 7E8 is lost: not "7E", the reply to tester present, and not a 29-bit ID.
        assertNull(IsoTp.frame("7E 06 43 02 03 01 01 71"))
        assertFalse(IsoTp.complete(listOf("7E8 02 43 00", "7E 04 43 01 07 15")))
        assertEquals(listOf(0x59, 0x02, 0xFF), IsoTp.reassemble(listOf("18 DA F1 28 03 59 02 FF"), "18DAF128"))
    }

    @Test fun listsMustFitTheirNumber() {
        assertNull(Dtc.parseKwp(listOf(0x58, 0x02, 0x52, 0x07, 0xE8)))
        assertNull(Dtc.parseUds(listOf(0x59, 0x02, 0xFF, 0x52, 0x07, 0x00)))
        assertNull(ObdService.parseList(listOf(2, 3, 1)))
        assertEquals(1, ObdService.parseList(listOf(1, 3, 1))!!.size)
    }
}
