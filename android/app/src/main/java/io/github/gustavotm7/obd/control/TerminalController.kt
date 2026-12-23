package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.elm.ElmError
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision
import io.github.gustavotm7.obd.util.text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TermLine(val kind: Kind, val text: String) {
    enum class Kind { CMD, REPLY, ERROR, INFO }
}

/**
 * The raw terminal. Commands run strictly in order: a quick-button macro finishes before the next
 * typed command starts, and each reply is printed right under its command. Every command goes
 * through the [CommandGuard] when its turn comes.
 */
class TerminalController(private val g: AppGraph, scope: CoroutineScope) {
    private class Batch(val commands: List<String>, val confirmed: Boolean)

    private val queue = Channel<Batch>(Channel.UNLIMITED)

    private val _lines = MutableStateFlow(listOf(TermLine(TermLine.Kind.INFO, "Terminal ready. Commands are checked before they are sent.")))
    val lines: StateFlow<List<TermLine>> = _lines.asStateFlow()

    private val _history = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    /** A command waiting for the user to confirm. */
    private val _pending = MutableStateFlow<GuardDecision.NeedsConfirm?>(null)
    val pending: StateFlow<GuardDecision.NeedsConfirm?> = _pending.asStateFlow()

    init {
        scope.launch(Dispatchers.Default) { for (b in queue) run(b) }
    }

    fun submit(commands: List<String>) {
        queue.trySend(Batch(commands, confirmed = false))
    }

    fun confirm() {
        val d = _pending.value ?: return
        _pending.value = null
        g.logger.log(Source.TERM, name = "confirmed", rawHex = d.command, value = d.title)
        queue.trySend(Batch(listOf(d.command), confirmed = true))
    }

    fun cancel() {
        _pending.value?.let {
            add(TermLine.Kind.INFO, "Cancelled ${it.command}")
            g.logger.log(Source.TERM, name = "cancelled", rawHex = it.command)
        }
        _pending.value = null
    }

    fun clear() {
        _lines.value = emptyList()
    }

    private suspend fun run(b: Batch) {
        for (c in b.commands) {
            val ok = when (val d = CommandGuard.check(c)) {
                is GuardDecision.Allowed -> send(d.command)
                is GuardDecision.NeedsConfirm -> if (b.confirmed) send(d.command) else { _pending.value = d; false }
                is GuardDecision.Blocked -> {
                    add(TermLine.Kind.CMD, d.command.ifEmpty { "(empty)" })
                    add(TermLine.Kind.ERROR, "Blocked: ${d.reason}")
                    g.logger.log(Source.TERM, name = "blocked", rawHex = d.command, value = d.reason)
                    false
                }
            }
            if (!ok) return // stop a macro at the first problem
        }
    }

    /** Returns false if the command could not be sent or timed out. */
    private suspend fun send(cmd: String): Boolean {
        add(TermLine.Kind.CMD, cmd)
        _history.update { (listOf(cmd) + (it - cmd)).take(30) }
        if (g.session.state.value !is SessionState.Ready) {
            add(TermLine.Kind.ERROR, "Not connected. Connect to the adapter (or the demo) first.")
            return false
        }
        return try {
            val r = g.session.command(cmd)
            when {
                r.error == ElmError.TIMEOUT -> {
                    add(TermLine.Kind.ERROR, "No reply in time" + if (r.lines.isNotEmpty()) ": ${r.text}" else "")
                    false
                }
                r.lines.isEmpty() -> { add(TermLine.Kind.INFO, "(empty reply, ${r.elapsedMs} ms)"); true }
                else -> {
                    val kind = if (r.error != null) TermLine.Kind.ERROR else TermLine.Kind.REPLY
                    r.lines.forEach { add(kind, it) }
                    add(TermLine.Kind.INFO, "${r.elapsedMs} ms")
                    true
                }
            }
        } catch (e: Exception) {
            add(TermLine.Kind.ERROR, e.text)
            false
        }
    }

    private fun add(kind: TermLine.Kind, text: String) = _lines.update { (it + TermLine(kind, text)).takeLast(500) }
}
