package io.github.gustavotm7.obd.control

import android.content.Context
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.can.CanMonitor
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.procedures.EngineState
import io.github.gustavotm7.obd.procedures.Exchange
import io.github.gustavotm7.obd.procedures.Procedure
import io.github.gustavotm7.obd.procedures.ProcedurePlayer
import io.github.gustavotm7.obd.procedures.ProcedureRecorder
import io.github.gustavotm7.obd.util.text
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Listens to another scan tool working on one module, saves what it did, plays it on the demo car. */
class ProcedureController(private val g: AppGraph, context: Context, private val diag: DiagnosticsController) {
    data class State(
        val module: ModuleInfo? = null,
        val recording: Boolean = false,
        val heard: List<Exchange> = emptyList(),
        val draft: Procedure? = null,
        val saved: List<Procedure> = emptyList(),
        val running: String? = null,
        val busy: Boolean = false,
        val message: String? = null,
    )

    private val dir = File(context.filesDir, "procedures")
    private val monitor = CanMonitor(g.session, g.logger)
    private val player = ProcedurePlayer(g.session, g.logger, g.obd, g.modules.client)
    @Volatile private var stopRecording = false

    private val _state = MutableStateFlow(State(saved = load()))
    val state: StateFlow<State> = _state.asStateFlow()

    /** Playing is for the simulated car; the player checks this again itself. */
    val canPlay: Boolean get() = (g.session.state.value as? SessionState.Ready)?.info?.simulated == true

    private fun load() = dir.listFiles().orEmpty().sorted().mapNotNull { f -> runCatching { Procedure.decode(f.readText()) }.getOrNull() }

    fun newConnection() = _state.update { State(saved = it.saved, busy = it.busy) }

    fun choose(m: ModuleInfo) = _state.update { it.copy(module = m, heard = emptyList(), draft = null, message = null) }

    private fun task(block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.text) }
            } finally {
                _state.update { it.copy(busy = false, recording = false, running = null) }
            }
        }
    }

    /** Listens until [stopRecording] or two minutes. Nothing is sent to the car. */
    fun record(engine: EngineState) = task {
        val m = diag.identified(_state.value.module ?: return@task)
        val vin = diag.engine.value.vin ?: diag.scan.value.vin
        require(!g.wheels.isRunning) { "Stop the wheel monitor first: both listen to the bus." }
        require(m.req.length == 3 && m.req.take(2) == m.resp.take(2)) { "Recording works on 11-bit modules with neighbouring IDs only" }
        val recorder = ProcedureRecorder(m.address)
        stopRecording = false
        _state.update { it.copy(recording = true, heard = emptyList(), draft = null) }
        val end = try {
            monitor.window(m.req.take(2) + "X", MAX_RECORD_MS, stop = { stopRecording }) { f, t ->
                recorder.feed(f.id, f.data.toList(), t)
                _state.update { it.copy(heard = recorder.exchanges.toList()) }
            }
        } finally {
            g.session.exclusive { for (c in g.obd.restoreCommands()) exec(c) }
            monitor.invalidate()
        }
        require(!end.endedByAdapter) { "The adapter could not keep up. Record it again." }
        require(recorder.exchanges.isNotEmpty()) { "Nothing heard from ${m.name}" }
        val p = recorder.build("New procedure", vin.orEmpty(), m.partNumber.orEmpty(), engine).getOrThrow()
        _state.update { it.copy(draft = p) }
    }

    fun stopRecording() { stopRecording = true }

    fun save(name: String) {
        val p = _state.value.draft?.copy(name = name.trim().ifEmpty { "Procedure" }) ?: return
        dir.mkdirs()
        File(dir, "${System.currentTimeMillis()}.txt").writeText(p.encode())
        _state.update { it.copy(saved = load(), draft = null, heard = emptyList(), message = "Saved ${p.name}") }
    }

    fun delete(p: Procedure) {
        dir.listFiles().orEmpty().firstOrNull { it.readText() == p.encode() }?.delete()
        _state.update { it.copy(saved = load()) }
    }

    fun play(p: Procedure) = task {
        _state.update { it.copy(running = "Checking the car…") }
        val text = when (val r = player.play(p) { s -> _state.update { it.copy(running = s) } }) {
            is ProcedurePlayer.Outcome.Refused -> "Not started: ${r.reason}"
            is ProcedurePlayer.Outcome.Done -> if (r.stopped) "Finished and stopped" else NOT_STOPPED
            is ProcedurePlayer.Outcome.Aborted -> "${r.reason}. " + if (r.stopped) "The module confirmed the stop." else NOT_STOPPED
        }
        _state.update { it.copy(message = text) }
    }

    fun stopPlaying() = player.stop()

    private companion object {
        const val MAX_RECORD_MS = 120_000L
        const val NOT_STOPPED = "Stop NOT confirmed: switch the ignition off."
    }
}
