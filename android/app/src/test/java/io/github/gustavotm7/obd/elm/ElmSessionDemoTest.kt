package io.github.gustavotm7.obd.elm

import kotlinx.coroutines.launch
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ElmSessionDemoTest {
    private fun newSession(): Pair<ElmSession, SessionLogger> {
        val log = SessionLogger(Files.createTempDirectory("s").toFile(), "GenesisBK2")
        return ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log) to log
    }

    @Test fun stopsLeftoverMonitorThenInitialisesAndProbes() = runBlocking {
        val (s, log) = newSession()
        s.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2)
        val st = s.state.value
        assertTrue("state was $st", st is SessionState.Ready)
        val info = (st as SessionState.Ready).info
        assertEquals("ELM327 v1.5", info.version)
        assertEquals("12.4V", info.voltage)
        assertEquals("6", info.protocolNumber)
        assertTrue(info.vehicleResponds)
        assertTrue("init problems: ${info.initProblems}", info.initProblems.isEmpty())
        assertTrue("drain should hold monitor frames: ${info.drainedOnConnect}", info.drainedOnConnect.contains("4B1"))
        assertTrue(info.drainedOnConnect.contains("STOPPED"))

        log.flush()
        val text = log.file.readText()
        assertTrue(text.contains(",ELM,,ATI,ELM327 v1.5,"))
        s.disconnect()
        assertEquals(SessionState.Disconnected, s.state.value)
    }

    @Test fun idleAdapterAtConnectStillInitialises() = runBlocking {
        // The stop character then sits in the input buffer and the first ATD comes back "?".
        val (s, _) = newSession()
        s.connect(DemoTransport(responseDelayMs = 5, startMonitoring = false), Vehicles.GenesisBK2)
        val st = s.state.value as SessionState.Ready
        assertTrue("init problems: ${st.info.initProblems}", st.info.initProblems.isEmpty())
        s.disconnect()
    }

    @Test fun commandsAreSerialised() = runBlocking {
        val (s, _) = newSession()
        s.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2)
        val cmds = listOf("ATI", "ATRV", "0100", "010C", "ATDPN", "03")
        val replies = cmds.map { c -> async { s.command(c) } }.awaitAll()
        assertEquals("ELM327 v1.5", replies[0].text)
        assertEquals("12.4V", replies[1].text)
        assertEquals("7E8 06 41 00 BE 3F A8 13", replies[2].text)
        assertEquals("7E8 04 41 0C 0C 80", replies[3].text)
        assertEquals("6", replies[4].text)
        assertEquals("7E8 02 43 00", replies[5].text)
        s.disconnect()
    }

    @Test fun absModuleOverKwp() = runBlocking {
        val (s, _) = newSession()
        s.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2)
        listOf("ATH0", "ATCAF1", "ATSH7D1", "ATCRA7D9").forEach { assertTrue(it, s.command(it).isOk) }
        assertEquals("58 00", s.command("18 00 FF 00").text)
        assertEquals("7F 19 11", s.command("19 02 FF").text)
        s.disconnect()
    }

    @Test fun vinMultiFrame() = runBlocking {
        val (s, _) = newSession()
        s.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2)
        val r = s.command("0902")
        assertEquals(3, r.lines.size)
        assertTrue(r.lines[0].startsWith("7E8 10 14 49 02 01"))
        s.disconnect()
    }

    @Test fun commandWithoutConnectionThrows() = runBlocking {
        val (s, _) = newSession()
        val e = runCatching { s.command("ATI") }.exceptionOrNull()
        assertTrue(e is NotConnectedException)
    }

    /** Stop and Cancel buttons cancel the running job: the next command must still get its own reply. */
    @Test fun cancellingMidCommandDoesNotShiftReplies() = runBlocking {
        val log = SessionLogger(java.nio.file.Files.createTempDirectory("c").toFile(), "T")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ElmSession(scope, log)
        session.connect(DemoTransport(responseDelayMs = 60, startMonitoring = false), Vehicles.GenesisBK2)
        repeat(5) {
            val job = scope.launch { session.command("ATRV") }
            kotlinx.coroutines.delay(20)
            job.cancel()
            assertEquals("ELM327 v1.5", session.command("ATI").text)
        }
        session.disconnect()
    }

    /** Cancel while the Bluetooth link is still being opened. */
    @Test fun cancelWhileConnecting() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = ElmSession(scope, SessionLogger(java.nio.file.Files.createTempDirectory("c").toFile(), "T"))
        val demo = DemoTransport(responseDelayMs = 1, startMonitoring = false)
        val slow = object : io.github.gustavotm7.obd.transport.Transport by demo {
            override suspend fun connect() { kotlinx.coroutines.delay(300); demo.connect() }
        }
        val job = scope.launch { session.connect(slow, Vehicles.GenesisBK2) }
        kotlinx.coroutines.delay(100)
        session.disconnect()
        assertEquals(SessionState.Disconnected, session.state.value)
        job.join()
        assertEquals("the late link must not come back", SessionState.Disconnected, session.state.value)
    }
}
