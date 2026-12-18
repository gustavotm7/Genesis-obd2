package io.github.gustavotm7.obd.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.gustavotm7.obd.bt.FoundDevice
import io.github.gustavotm7.obd.elm.ElmError
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision
import io.github.gustavotm7.obd.transport.BleTransport
import io.github.gustavotm7.obd.transport.ClassicTransport
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TermLine(val kind: Kind, val text: String) {
    enum class Kind { CMD, REPLY, ERROR, INFO }
}

/** A saved adapter for one-tap reconnect. */
data class LastDevice(val address: String, val name: String, val kind: FoundDevice.Kind)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    val session = g.session
    val scanner = g.scanner
    val logger = g.logger
    val logDir = g.logDir
    val profile = g.profile

    private val _term = MutableStateFlow(listOf(TermLine(TermLine.Kind.INFO, "Terminal ready. Commands are checked before they are sent.")))
    val term: StateFlow<List<TermLine>> = _term.asStateFlow()

    private val _history = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    /** A command waiting for the user to confirm. */
    private val _pendingConfirm = MutableStateFlow<GuardDecision.NeedsConfirm?>(null)
    val pendingConfirm: StateFlow<GuardDecision.NeedsConfirm?> = _pendingConfirm.asStateFlow()

    private val _lastDevice = MutableStateFlow(loadLast())
    val lastDevice: StateFlow<LastDevice?> = _lastDevice.asStateFlow()

    private var scanTimeout: Job? = null

    /**
     * Terminal work runs strictly in order: a quick-button macro finishes before the next
     * typed command starts, and each reply is printed right under its command.
     */
    private class Batch(val commands: List<String>, val confirmed: Boolean)

    private val queue = Channel<Batch>(Channel.UNLIMITED)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            for (b in queue) runBatch(b)
        }
    }

    // ---------------------------------------------------------------- connection

    fun startScan() {
        scanner.startScan()
        scanTimeout?.cancel()
        scanTimeout = viewModelScope.launch { delay(15_000); scanner.stopScan() }
    }

    fun stopScan() {
        scanTimeout?.cancel()
        scanner.stopScan()
    }

    fun connect(d: FoundDevice) {
        val adapter = scanner.adapter ?: return
        val dev = scanner.remoteDevice(d.address) ?: return
        stopScan()
        saveLast(LastDevice(d.address, d.name, d.kind))
        val t: Transport = when (d.kind) {
            FoundDevice.Kind.BLE -> BleTransport(getApplication(), dev)
            FoundDevice.Kind.CLASSIC -> ClassicTransport(adapter, dev)
        }
        start(t)
    }

    fun connectLast() {
        val l = _lastDevice.value ?: return
        connect(FoundDevice(l.address, l.name, null, l.kind))
    }

    fun connectDemo() {
        stopScan()
        start(DemoTransport())
    }

    private fun start(t: Transport) {
        g.scope.launch { session.connect(t, profile) }
    }

    fun disconnect() {
        g.scope.launch { session.disconnect() }
    }

    // ---------------------------------------------------------------- terminal

    fun submit(input: String) = submitAll(listOf(input))

    /** Queues one command or a quick-button macro; each command is checked when its turn comes. */
    fun submitAll(commands: List<String>) {
        queue.trySend(Batch(commands, confirmed = false))
    }

    fun confirmPending() {
        val d = _pendingConfirm.value ?: return
        _pendingConfirm.value = null
        logger.log(Source.TERM, name = "confirmed", rawHex = d.command, value = d.title)
        queue.trySend(Batch(listOf(d.command), confirmed = true))
    }

    private suspend fun runBatch(b: Batch) {
        for (c in b.commands) {
            val d = CommandGuard.check(c)
            val ok = when {
                d is GuardDecision.Allowed -> sendNow(d.command)
                d is GuardDecision.NeedsConfirm && b.confirmed -> sendNow(d.command)
                d is GuardDecision.NeedsConfirm -> { _pendingConfirm.value = d; false }
                d is GuardDecision.Blocked -> {
                    add(TermLine.Kind.CMD, d.command.ifEmpty { "(empty)" })
                    add(TermLine.Kind.ERROR, "Blocked: ${d.reason}")
                    logger.log(Source.TERM, name = "blocked", rawHex = d.command, value = d.reason)
                    false
                }
                else -> false
            }
            if (!ok) return // stop a macro at the first problem
        }
    }

    fun cancelPending() {
        _pendingConfirm.value?.let {
            add(TermLine.Kind.INFO, "Cancelled ${it.command}")
            logger.log(Source.TERM, name = "cancelled", rawHex = it.command)
        }
        _pendingConfirm.value = null
    }

    fun clearTerminal() {
        _term.value = emptyList()
    }

    /** Returns false if the command could not be sent or timed out. */
    private suspend fun sendNow(cmd: String): Boolean {
        add(TermLine.Kind.CMD, cmd)
        remember(cmd)
        if (session.state.value !is SessionState.Ready) {
            add(TermLine.Kind.ERROR, "Not connected. Connect to the adapter (or the demo) first.")
            return false
        }
        return try {
            val r = session.command(cmd)
            when {
                r.error == ElmError.TIMEOUT -> {
                    add(TermLine.Kind.ERROR, "No reply in time${if (r.lines.isNotEmpty()) ": " + r.text else ""}")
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
            add(TermLine.Kind.ERROR, e.message ?: e.javaClass.simpleName)
            false
        }
    }

    private fun add(kind: TermLine.Kind, text: String) {
        _term.update { (it + TermLine(kind, text)).takeLast(MAX_LINES) }
    }

    private fun remember(cmd: String) {
        _history.update { (listOf(cmd) + it.filter { h -> h != cmd }).take(30) }
    }

    // ---------------------------------------------------------------- persistence

    private fun loadLast(): LastDevice? {
        val a = g.prefs.getString("last_addr", null) ?: return null
        val kind = runCatching { FoundDevice.Kind.valueOf(g.prefs.getString("last_kind", "BLE")!!) }
            .getOrDefault(FoundDevice.Kind.BLE)
        return LastDevice(a, g.prefs.getString("last_name", a) ?: a, kind)
    }

    private fun saveLast(d: LastDevice) {
        g.prefs.edit().putString("last_addr", d.address).putString("last_name", d.name)
            .putString("last_kind", d.kind.name).apply()
        _lastDevice.value = d
    }

    companion object {
        const val MAX_LINES = 500
    }
}
