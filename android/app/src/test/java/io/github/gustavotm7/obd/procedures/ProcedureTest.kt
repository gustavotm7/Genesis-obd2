package io.github.gustavotm7.obd.procedures

import io.github.gustavotm7.obd.can.CanMonitor
import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.diag.ModuleClient
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.procedures.ProcedurePlayer.Outcome
import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recording another scan tool and playing it back, against the simulated ESC only. */
class ProcedureTest {
    private val esc = Address("7D1", "7D9")
    private val start = Step(listOf(0x2F, 0xF0, 0xF0, 0x03), listOf(0x6F, 0xF0, 0xF0, 0x03), waitMs = 300)
    private val off = Step(listOf(0x2F, 0xF0, 0xF0, 0x00), listOf(0x6F, 0xF0, 0xF0, 0x00))
    private val session3 = Step(listOf(0x10, 0x03), listOf(0x50, 0x03))
    private val session1 = Step(listOf(0x10, 0x01), listOf(0x50, 0x01))
    private val good = Procedure(
        "Demo output", DemoCar.GENESIS.vin, esc, "58920-2M300", EngineState.RUNNING, 12.0, 10,
        keepAlive = listOf(0x3E, 0x00), steps = listOf(session3, start), stop = listOf(off, session1),
    )

    private class Rig(val demo: DemoTransport, val session: ElmSession, val obd: ObdService, val client: ModuleClient, val log: SessionLogger) {
        val player = ProcedurePlayer(session, log, obd, client)
        fun sent(): List<String> {
            log.flush()
            return log.file.readLines().filter { it.contains(",ELM,") }.map { it.split(",")[3] }
        }
    }

    private fun rig(demo: DemoTransport = parked(), transport: Transport = demo): Rig = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("proc").toFile(), "GenesisBK2")
        val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        session.connect(transport, Vehicles.GenesisBK2)
        val obd = ObdService(session, log, Vehicles.GenesisBK2)
        Rig(demo, session, obd, ModuleClient(session, log, Vehicles.GenesisBK2, restore = { obd.restoreCommands() }), log)
    }

    private fun parked(unanswered: Set<String> = emptySet()) = DemoTransport(speedKmh = 0.0, responseDelayMs = 1, startMonitoring = false, unanswered = unanswered)

    @Test fun recordsAnotherToolAndPlaysIt() = runBlocking {
        val r = rig()
        val rec = ProcedureRecorder(esc)
        val end = CanMonitor(r.session, r.log).window("7DX", 20_000, stop = { rec.exchanges.lastOrNull()?.let { it.request == session1.request && it.reply != null } == true }) { f, t ->
            rec.feed(f.id, f.data.toList(), t)
        }
        assertFalse(end.endedByAdapter)
        assertEquals(0, rec.lost)
        assertEquals("5A 87 35 38 39 32 30 2D 32 4D 33 30 30", rec.exchanges.first().toString().substringAfter("→ ")) // put together from two frames
        val p = rec.build("Demo output", DemoCar.GENESIS.vin, "58920-2M300", EngineState.RUNNING).getOrThrow()
        assertEquals(listOf(session3.request, start.request), p.steps.map { it.request })
        assertEquals(start.expect, p.steps[1].expect)
        assertEquals(listOf(off, session1), p.stop)
        assertEquals(listOf(0x3E, 0x00), p.keepAlive)
        assertTrue("the output stayed on for about 1 s: ${p.steps[1].waitMs}", p.steps[1].waitMs in 500..3000)
        assertEquals(p, Procedure.decode(p.encode()))

        var wasOn = false
        r.session.exclusive { exec("ATD") }
        val outcome = r.player.play(p) { if (r.demo.demoOutputOn) wasOn = true }
        assertEquals(Outcome.Done(stopped = true), outcome)
        assertTrue(wasOn)
        assertFalse(r.demo.demoOutputOn)
        assertEquals(800.0, r.obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0) // and the adapter is back to normal
        r.session.disconnect()
    }

    @Test fun aRealCarIsRefused() = runBlocking {
        val demo = parked()
        val r = rig(demo, object : Transport by demo { override val simulated = false })
        assertEquals(Outcome.Refused("Procedures run on the demo car only"), r.player.play(good))
        assertTrue(r.sent().none { it.startsWith("2F") || it.startsWith("10") })
        r.session.disconnect()
    }

    @Test fun conditionsAreCheckedBeforeAnythingIsSent() = runBlocking {
        val r = rig()
        suspend fun refused(p: Procedure) = (r.player.play(p) as Outcome.Refused).reason
        assertTrue(refused(good.copy(vin = "KMHHT6KD4EU200000")).contains("another car"))
        assertTrue(refused(good.copy(partNumber = "58920-2M301")).contains("another one"))
        assertTrue(refused(good.copy(engine = EngineState.OFF)).contains("engine off"))
        assertTrue(refused(good.copy(minVolts = 12.6)).contains("Battery"))
        r.demo.demoSpeed = 5.0
        assertEquals("The car is moving", refused(good))
        assertTrue(r.sent().none { it.startsWith("2F") || it.startsWith("10") })
        r.session.disconnect()
        val blind = rig(parked(unanswered = setOf("010D", "010C0D", "010D0C")))
        assertEquals("Speed not read", (blind.player.play(good) as Outcome.Refused).reason)
        blind.session.disconnect()
    }

    @Test fun aMissingReplyStopsIt() = runBlocking {
        val r = rig(parked(unanswered = setOf("2FF0F003")))
        assertEquals(Outcome.Aborted("2F F0 F0 03: no reply", stopped = true), r.player.play(good))
        assertEquals(1, r.sent().count { it == "2FF0F003" }) // an active message is never repeated
        assertTrue(r.sent().containsAll(listOf("2FF0F000", "1001")))
        r.session.disconnect()
    }

    @Test fun aWrongReplyStopsIt() = runBlocking {
        val r = rig()
        val out = r.player.play(good.copy(steps = listOf(start))) as Outcome.Aborted // not in the extended session
        assertTrue(out.reason, out.reason.contains("unexpected reply 7F 2F 7F"))
        assertFalse(out.stopped) // and "off" is refused too, so the stop is not confirmed
        r.session.disconnect()
    }

    @Test fun stopAndMovingEndIt() = runBlocking {
        val r = rig()
        val long = good.copy(steps = listOf(session3, start.copy(waitMs = 9000)))
        val stopped = async(Dispatchers.Default) { r.player.play(long) }
        while (!r.demo.demoOutputOn) delay(5)
        r.player.stop()
        assertEquals(Outcome.Aborted("Stopped", stopped = true), stopped.await())
        assertFalse(r.demo.demoOutputOn)

        val moved = async(Dispatchers.Default) { r.player.play(long) }
        while (!r.demo.demoOutputOn) delay(5)
        r.demo.demoSpeed = 3.0
        assertTrue((moved.await() as Outcome.Aborted).let { it.reason.contains("moved") && it.stopped })
        assertFalse(r.demo.demoOutputOn)
        r.session.disconnect()
    }

    @Test fun aLostLinkIsReportedAndTheModuleLetsGo() = runBlocking {
        val r = rig()
        r.demo.cutLinkOn = "3E00"
        val out = r.player.play(good.copy(steps = listOf(session3, start.copy(waitMs = 5000)))) as Outcome.Aborted
        assertTrue(out.reason, out.reason.startsWith("Link lost"))
        assertFalse("nothing confirmed the stop", out.stopped)
        assertTrue(r.demo.demoOutputOn)
        delay(5200)
        assertFalse("without tester present the module ends the session by itself", r.demo.demoOutputOn)
    }

    @Test fun whatMayNotBePlayed() {
        fun problem(vararg request: Int) = good.copy(steps = listOf(Step(request.toList(), listOf(request[0] + 0x40)))).problem()
        assertNull(good.problem())
        assertTrue(problem(0x27, 0x01)!!.contains("unlocks"))
        listOf(0x11, 0x28, 0x2E, 0x3B, 0x3D, 0x34, 0x35, 0x36, 0x37, 0x85, 0x14, 0x04).forEach { assertNotNull("%02X".format(it), problem(it, 0x01)) }
        assertNotNull(problem(0x10, 0x02)) // programming session
        assertNotNull(problem(0x10, 0x85))
        assertNotNull(good.copy(stop = emptyList()).problem())
        assertNotNull(good.copy(stop = listOf(start)).problem())
        assertNotNull(good.copy(vin = "").problem())
        assertNotNull(good.copy(maxSeconds = 600).problem())
        assertNotNull(good.copy(steps = listOf(start.copy(waitMs = 20_000))).problem())
        // The rest of the app still refuses all of it.
        assertTrue(CommandGuard.check("2F F0 F0 03") is GuardDecision.Blocked)
        assertTrue(CommandGuard.check("31 01 02 03") is GuardDecision.Blocked)
    }

    @Test fun badRecordingsAreNotUsed() {
        fun build(vararg frames: String): Result<Procedure> {
            val rec = ProcedureRecorder(esc)
            frames.forEachIndexed { i, f -> rec.feed(f.take(3), f.drop(4).split(" ").map { it.toInt(16) }, i * 10L) }
            return rec.build("x", DemoCar.GENESIS.vin, "58920-2M300", EngineState.OFF)
        }
        fun why(vararg frames: String) = build(*frames).exceptionOrNull()!!.message!!
        val on = arrayOf("7D1 04 2F F0 F0 03", "7D9 04 6F F0 F0 03")
        val stop = arrayOf("7D1 04 2F F0 F0 00", "7D9 04 6F F0 F0 00")
        assertTrue(build(*on, *stop).isSuccess)
        assertTrue(why(*on).contains("stops it"))
        assertTrue(why("7D1 02 27 01", "7D9 06 67 01 AA BB CC DD", *on, *stop).contains("unlocks"))
        assertTrue(why(on[0], *stop).contains("no reply"))
        assertTrue(why("7D9 10 0D 5A 87 35 38 39 32", "7D9 22 30 2D 32 4D 33 30 30", *on, *stop).contains("lost")) // frame 21 is missing
        assertTrue(why("7D1 02 1A 87", "7D9 03 7F 1A 11").contains("Only reads"))
        assertTrue(why("7D1 02 10 03", "7D9 03 7F 10 22", *on, *stop).contains("refused"))
    }
}
