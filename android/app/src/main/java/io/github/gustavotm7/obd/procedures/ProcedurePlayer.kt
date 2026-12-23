package io.github.gustavotm7.obd.procedures

import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.diag.IsoTp
import io.github.gustavotm7.obd.diag.ModuleClient
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.util.hex
import io.github.gustavotm7.obd.util.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Plays a recorded [Procedure]. **On the simulated car only**: it refuses a real one, and there is
 * no setting for that. Playing on a car needs its own review, after a recording from that car.
 *
 * Whatever happens after the first step (a wrong or missing reply, Stop, the time limit, the car
 * moving, the link lost), the stop steps are sent, and the result says if the module confirmed them.
 */
class ProcedurePlayer(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val obd: ObdService,
    private val client: ModuleClient,
) {
    sealed interface Outcome {
        /** Nothing was sent. */
        data class Refused(val reason: String) : Outcome
        /** All steps ran. */
        data class Done(val stopped: Boolean) : Outcome
        /** Ended early. [stopped]: the module confirmed every stop step. */
        data class Aborted(val reason: String, val stopped: Boolean) : Outcome
    }

    private class Abort(message: String) : Exception(message)

    @Volatile private var stopAsked = false

    fun stop() { stopAsked = true }

    suspend fun play(p: Procedure, onStep: (String) -> Unit = {}): Outcome {
        stopAsked = false
        val refusal = check(p)
        val outcome = if (refusal != null) Outcome.Refused(refusal) else run(p, onStep)
        logger.log(Source.DIAG, id = p.module.req, name = "procedure", rawHex = p.name, value = outcome.toString())
        return outcome
    }

    /** Why this procedure cannot start here and now, or null. What cannot be read counts as not met. */
    private suspend fun check(p: Procedure): String? {
        val info = (session.state.value as? SessionState.Ready)?.info ?: return "Not connected"
        if (!info.simulated) return "Procedures run on the demo car only"
        p.problem()?.let { return it }
        if (obd.vin() != p.vin) return "This procedure was recorded on another car"
        val part = client.identify(p.module.req, p.module.resp).second.firstOrNull { it.label == "Part number" }?.text
        if (part != p.partNumber) return "The module is another one (${part ?: "part number not read"})"
        val live = obd.readLive(listOf(0x0D, 0x0C))
        val kmh = live[0x0D]?.value ?: return "Speed not read"
        if (kmh > 0) return "The car is moving"
        val rpm = live[0x0C]?.value ?: return "Engine speed not read"
        if (p.engine == EngineState.OFF && rpm > 0) return "Switch the engine off (ignition on)"
        if (p.engine == EngineState.RUNNING && rpm < 400) return "Start the engine"
        val volts = obd.voltage() ?: return "Battery voltage not read"
        if (volts < p.minVolts) return "Battery too low (%.1f V, needs %.1f V)".format(volts, p.minVolts)
        return null
    }

    private suspend fun run(p: Procedure, onStep: (String) -> Unit): Outcome = session.exclusive {
        val started = System.nanoTime()
        fun elapsedMs() = (System.nanoTime() - started) / 1_000_000
        var reason: String? = null
        var stopped = false
        try {
            for (c in listOf("ATH0", "ATCAF1", "ATSTFF") + ModuleClient.addressing(p.module.req, p.module.resp)) {
                if (!exec(c).isOk) throw Abort("Adapter setup failed: $c")
            }
            for ((i, s) in p.steps.withIndex()) {
                if (stopAsked) throw Abort("Stopped")
                if (elapsedMs() > p.maxSeconds * 1000L) throw Abort("Time limit reached")
                onStep("${i + 1}/${p.steps.size}  ${s.request.hex()}")
                send(s)?.let { throw Abort(it) }
                val until = elapsedMs() + s.waitMs
                var nextCheck = elapsedMs() + CHECK_MS
                while (elapsedMs() < until) {
                    if (stopAsked) throw Abort("Stopped")
                    if (elapsedMs() > p.maxSeconds * 1000L) throw Abort("Time limit reached")
                    if (elapsedMs() >= nextCheck) {
                        p.keepAlive?.let { exec(it.hex("")) }
                        if (speed(p.module) != 0) throw Abort("The car moved, or its speed could not be read")
                        nextCheck = elapsedMs() + CHECK_MS
                    }
                    delay(minOf(50L, maxOf(1L, until - elapsedMs())))
                }
            }
        } catch (e: Abort) {
            reason = e.message
        } catch (e: CancellationException) {
            reason = "Stopped"
        } catch (e: Exception) {
            reason = "Link lost: ${e.text}"
        } finally {
            withContext(NonCancellable) {
                onStep("Stopping…")
                // Every stop step is sent, even when one before it failed.
                val results = p.stop.map { s -> runCatching { send(s) }.getOrElse { it.text } }
                stopped = results.all { it == null }
                runCatching { for (c in obd.restoreCommands()) exec(c) }
            }
        }
        reason?.let { Outcome.Aborted(it, stopped) } ?: Outcome.Done(stopped)
    }

    /** Sends one step once (an active message is never repeated). Null when the reply is as recorded. */
    private suspend fun ElmSession.AdapterLink.send(s: Step): String? {
        val r = exec(s.request.hex(""), 5000)
        val m = if (r.ok) IsoTp.reassemble(r.lines) else null
        return when {
            m == null -> "${s.request.hex()}: no reply"
            m.take(s.expect.size) != s.expect -> "${s.request.hex()}: unexpected reply ${m.hex()}"
            else -> null
        }
    }

    /** Road speed from the engine ECU, then back to the module. Null when it cannot be read. */
    private suspend fun ElmSession.AdapterLink.speed(module: Address): Int? {
        val engine = if (obd.is29) Address.ext29(0x10) else Address.plus8(0x7E0)
        for (c in ModuleClient.addressing(engine.req, engine.resp)) if (!exec(c).isOk) return null
        val r = exec("010D")
        for (c in ModuleClient.addressing(module.req, module.resp)) if (!exec(c).isOk) return null
        val m = if (r.ok) IsoTp.reassemble(r.lines) else null
        return m?.takeIf { it.size == 3 && it[0] == 0x41 && it[1] == 0x0D }?.get(2)
    }

    private companion object {
        /** Tester present and the speed check: well inside the 5 s after which modules give up. */
        const val CHECK_MS = 1500L
    }
}
