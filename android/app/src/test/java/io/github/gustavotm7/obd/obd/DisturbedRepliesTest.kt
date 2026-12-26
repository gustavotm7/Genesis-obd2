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
        /** Repeats what it gets, as it gets it, if it was told to (ATE1). */
        @Volatile var canEcho = true
        private var echo = false
        private var line = ""

        /** Changes what arrives at the adapter, once. */
        @Volatile var damage: ((String) -> String)? = null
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
            var text = String(bytes)
            if (text == "X" || hung) return
            damage?.let { d -> d(text).takeIf { it != text }?.let { text = it; damage = null } }
            if (echo) incoming.send(text.toByteArray())
            line += text
            if ('\r' !in line) return
            val cmd = line.trim()
            line = ""
            if (cmd == "ATE0") echo = false
            if (cmd == "ATE1") echo = canEcho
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

    private val supported = arrayOf("0100" to listOf("7E8 06 41 00 80 00 00 01"), "0120" to listOf("7E8 06 41 20 80 00 00 01"), "0140" to listOf("7E8 06 41 40 40 00 00 00"))

    /** "0140" without its 1 is "040", which an ELM327 takes for mode 04: it would erase the codes. */
    @Test fun aLostCharacterNeverClearsTheCodes() {
        for (i in 0..3) with(can, *supported) { obd, t, _ ->
            t.damage = { text -> if (text.startsWith("0140")) text.removeRange(i, i + 1) else text }
            assertTrue("a value of the last list", 0x42 in obd.supportedPids())
            assertNull("the damage happened", t.damage)
            // "040ZZ" is the damaged one, spoiled so that the adapter answers "?".
            assertTrue(t.sent.toString(), t.sent.none { Regex("04[0-9A-F]*").matches(it) })
            assertEquals(1, t.sent.count { it == "0140" })
        }
    }

    /** An adapter that does not echo in time still works; it only cannot be checked. */
    @Test fun withoutEcho() = with(can, *supported, "0142" to listOf("7E8 04 41 42 30 70")) { obd, t, s ->
        t.canEcho = false
        assertTrue(0x42 in obd.supportedPids())
        val tries = t.sent.count { it == "ATE1" }
        assertTrue(s.command("0142").ok)
        assertEquals("not tried again", tries, t.sent.count { it == "ATE1" })
    }

    @Test fun commandsNextToClearing() {
        for (c in listOf("0140", "0142", "0142440C", "0641", "014D1", "024200", "0940")) assertTrue(c, ElmSession.oneSlipFromClearing(c))
        for (c in listOf("04", "0100", "0104", "010C42", "0904", "03", "ATST04", "3E00", "22F190", "0A")) assertFalse(c, ElmSession.oneSlipFromClearing(c))
        // Whatever the app reads: no single lost character may leave "04" without a check of the echo.
        for (mode in listOf("01", "02", "05", "06", "09")) for (pid in 0..255) for (end in listOf("", "00", "1", "0C0D")) {
            val c = mode + "%02X".format(pid) + end
            if (c.indices.any { Regex("04[0-9A-F]?").matches(c.removeRange(it, it + 1)) }) assertTrue(c, ElmSession.oneSlipFromClearing(c))
        }
    }

    /** A stream of values does not wait for echoes: such a value is not asked for first. */
    @Test fun liveValuesNeedNoCheck() = with(can, "0100" to listOf("7E8 06 41 00 80 00 00 00"), "010C42" to listOf("7E8 07 41 0C 0C 80 42 30 70"), "010C421" to listOf("7E8 07 41 0C 0C 80 42 30 70")) { obd, t, _ ->
        assertEquals(setOf(0x42, 0x0C), obd.readLive(listOf(0x42, 0x0C)).keys)
        assertFalse("ATE1" in t.sent)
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
