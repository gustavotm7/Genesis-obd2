package io.github.gustavotm7.obd.elm

import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.transport.LinkState
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.getOrElse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the adapter told us during the capability probe. */
data class AdapterInfo(
    val transport: String,
    val transportDetails: String,
    val version: String,
    val description: String,
    val voltage: String,
    val protocol: String,
    val protocolNumber: String,
    /** Reply to 0100, or the error, e.g. "UNABLE TO CONNECT" with the ignition off. */
    val vehicleReply: String,
    val vehicleResponds: Boolean,
    /** Init commands that did not answer OK. */
    val initProblems: List<String>,
    val drainedOnConnect: String,
    /** STN chip (OBDLink and others) identification from STI, or null on an ELM327 / clone. */
    val stn: String? = null,
    /** The demo or a replay, not a real car. */
    val simulated: Boolean = false,
)

sealed interface SessionState {
    data object Disconnected : SessionState
    data class Connecting(val label: String) : SessionState
    data class Initialising(val label: String, val step: String) : SessionState
    data class Ready(val info: AdapterInfo) : SessionState
    data class Failed(val message: String) : SessionState
}

class NotConnectedException : IOException("Not connected to an adapter")
open class LinkLostException(message: String = "The adapter link was lost") : IOException(message)

/** Still connected, but it says nothing at all any more: only the plug helps. */
class AdapterSilentException : LinkLostException("The adapter does not answer any more. Unplug it, plug it in again and connect")

/** The adapter lost its supply for a moment (cranking, a loose plug) and with it every setting. */
class AdapterRestartedException : IOException("The adapter has started again. Is the plug fully in?")

/**
 * Owns the adapter. Every byte to and from the adapter goes through here, and a single lock
 * makes sure only one command (or monitor window) is on the wire at a time.
 */
class ElmSession(
    private val scope: CoroutineScope,
    private val logger: SessionLogger,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val lock = Mutex()

    @Volatile
    private var transport: Transport? = null

    /** The transport being opened, so that it can be cancelled before the link is up. */
    @Volatile
    private var opening: Transport? = null
    private var watchJob: Job? = null

    /**
     * Counts commands sent. Code that configures the adapter (for example the CAN monitor's
     * filters) remembers this and redoes its setup when anything else has run since.
     */
    @Volatile var generation: Long = 0
        private set

    /** Counts connections, so code can redo per-connection work (e.g. protocol detection). */
    @Volatile var connectionId: Long = 0
        private set

    /** Text received after the last prompt; only touched while holding [lock]. */
    private val carry = StringBuilder()

    /** The last command got no prompt in time: its reply may still come, and must not be taken for the next one's. */
    private var outOfStep = false

    /** The last command, without spaces: its late reply is no news from the adapter. */
    private var lastCommand = ""

    /** The adapter repeats what it gets (ATE1), and whether it does so at all before the CR. */
    private var echoOn = false
    private var echoes = true

    /** While connecting, a start-up message is normal. */
    private var initialising = false

    // ---------------------------------------------------------------- connect / disconnect

    suspend fun connect(t: Transport, profile: VehicleProfile) {
        disconnect()
        opening = t
        _state.value = SessionState.Connecting(t.label)
        logger.log(Source.SYS, name = "connect", rawHex = t.label)
        try {
            t.connect()
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            logger.log(Source.SYS, name = "connect_failed", rawHex = msg)
            runCatching { t.close() }
            if (opening === t) {
                opening = null
                _state.value = SessionState.Failed(msg)
            }
            return
        }
        if (opening !== t) { // cancelled, or another connection was started meanwhile
            runCatching { t.close() }
            return
        }
        opening = null
        transport = t
        connectionId++
        logger.log(Source.SYS, name = "link_up", rawHex = t.details)
        if (fastHolds > 0) t.setHighThroughput(true)
        watchJob = scope.launch {
            t.state.first { it == LinkState.DISCONNECTED }
            if (transport === t) onLinkLost(t)
        }
        try {
            val info = locked {
                outOfStep = false
                echoes = true
                initialising = true
                try { initialise(t, profile) } finally { initialising = false }
            }
            _state.value = SessionState.Ready(info)
            logger.log(Source.SYS, name = "ready", rawHex = info.version, value = info.voltage)
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            logger.log(Source.SYS, name = "init_failed", rawHex = msg)
            // If disconnect() or a lost link already took the transport, they set the state.
            if (transport === t) {
                transport = null
                watchJob?.cancel()
                runCatching { t.close() }
                _state.value = SessionState.Failed("Init failed: $msg")
            }
        }
    }

    /** Closes the link without waiting for a running command; that command fails at once. */
    suspend fun disconnect() {
        opening?.let { t ->
            opening = null
            runCatching { t.close() }
            logger.log(Source.SYS, name = "connect_cancelled", rawHex = t.label)
            _state.value = SessionState.Disconnected
        }
        val t = transport ?: return
        transport = null
        watchJob?.cancel()
        runCatching { t.close() }
        logger.log(Source.SYS, name = "disconnect", rawHex = t.label)
        _state.value = SessionState.Disconnected
    }

    private fun onLinkLost(t: Transport) {
        transport = null
        logger.log(Source.SYS, name = "link_lost", rawHex = t.label)
        _state.value = SessionState.Failed("Connection to ${t.label} lost")
    }

    // ---------------------------------------------------------------- link speed

    private var fastHolds = 0

    /**
     * Streaming code (live data, dashboard, wheel monitor) holds a fast link while it runs.
     * The link goes back to the power-saving setting when the last holder releases it.
     */
    @Synchronized
    fun holdFastLink(on: Boolean) {
        val before = fastHolds > 0
        fastHolds = (fastHolds + if (on) 1 else -1).coerceAtLeast(0)
        val after = fastHolds > 0
        if (before != after) {
            transport?.setHighThroughput(after)
            logger.log(Source.SYS, name = "link_priority", rawHex = if (after) "high" else "balanced")
        }
    }

    // ---------------------------------------------------------------- commands

    /** Sends one command through the queue and returns the parsed reply. */
    suspend fun command(cmd: String, timeoutMs: Long = defaultTimeout(cmd)): ElmResponse = locked {
        val t = transport ?: throw NotConnectedException()
        exec(t, cmd, timeoutMs)
    }

    /** Runs [block] with exclusive use of the adapter, for several commands that belong together. */
    suspend fun <T> exclusive(block: suspend AdapterLink.() -> T): T = locked {
        val t = transport ?: throw NotConnectedException()
        AdapterLink(t).block()
    }

    /**
     * Runs [block] once more if the adapter started again meanwhile: what it asked after that was sent
     * without its settings. [block] must set the adapter up itself.
     */
    suspend fun <T> evenIfRestarted(block: suspend () -> T): T = try {
        block()
    } catch (_: AdapterRestartedException) {
        block()
    }

    inner class AdapterLink internal constructor(private val t: Transport) {
        suspend fun exec(cmd: String, timeoutMs: Long = defaultTimeout(cmd)) = this@ElmSession.exec(t, cmd, timeoutMs)

        /**
         * For a read that counts: a reply that was disturbed or is not [complete] is asked for again, up
         * to twice. One that never came, once.
         */
        suspend fun ask(cmd: String, timeoutMs: Long = defaultTimeout(cmd), beforeLast: suspend () -> Unit = {}, complete: (ElmResponse) -> Boolean): ElmResponse {
            var r = exec(cmd, timeoutMs)
            for (n in 1..2) {
                if (if (r.error == null) complete(r) else !r.error.passing) break
                if (r.error == ElmError.TIMEOUT && n == 2) break
                if (n == 2) beforeLast()
                r = exec(cmd, timeoutMs)
            }
            return r
        }

        /** Sends a setting, again if it was not confirmed. */
        suspend fun set(cmd: String): ElmResponse = exec(cmd).let { if (it.isOk) it else exec(cmd) }

        /**
         * Listens to the bus (ATMA) for [windowMs], or until [stop]. [onText] gets everything the
         * adapter prints. The monitoring is ended in every case, also when the job is cancelled, so
         * that the next command gets its own reply. True if the adapter ended it by itself, for
         * example with BUFFER FULL. Throws if it cannot be stopped.
         */
        suspend fun monitor(windowMs: Long, stop: () -> Boolean = { false }, onText: (String) -> Unit): Boolean {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                backInStep(t)
                if (echoOn) execNow(t, "ATE0", 1000)
                writeRaw(t, "ATMA\r")
            }
            var running = true
            var last = ""
            var restarted = false
            @Suppress("NAME_SHADOWING")
            val onText: (String) -> Unit = { s ->
                last = (last + s).takeLast(80)
                restarted = restarted || BANNER.containsMatchIn(last)
                onText(s)
            }
            try {
                val end = System.nanoTime() + windowMs * 1_000_000
                while (running && !stop()) {
                    val left = (end - System.nanoTime()) / 1_000_000
                    if (left <= 0) break
                    if (readUntilPrompt(t, minOf(left, 250L), onText) != null) running = false
                }
                return !running
            } catch (e: IOException) {
                running = false // the link is gone, and the monitor with it
                throw e
            } finally {
                if (running) withContext(NonCancellable) { stopMonitor(onText) }
                if (restarted) generation++ // so that the filters are set again
            }
        }

        /** One character and no CR: a bare CR would start the monitoring again. */
        private suspend fun stopMonitor(onText: (String) -> Unit) {
            repeat(2) {
                writeRaw(t, "X")
                val text = readUntilPrompt(t, 2500, onText) ?: return@repeat
                // If it had ended by itself just before, the character is still in its input and would
                // spoil the next command. Any command takes it away ("?").
                if (ENDED_BY_ITSELF.containsMatchIn(text)) exec("ATE0")
                return
            }
            throw IOException("Adapter did not stop monitoring")
        }
    }

    private suspend fun <T> locked(block: suspend () -> T): T = lock.withLock {
        _busy.value = true
        try {
            block()
        } finally {
            _busy.value = false
        }
    }

    // ---------------------------------------------------------------- init and probe

    private suspend fun initialise(t: Transport, profile: VehicleProfile): AdapterInfo {
        // 1. The adapter may still be monitoring from an earlier session. One character with no
        //    carriage return stops ATMA; a bare CR would repeat the last command instead.
        step(t, "Stopping any running monitor")
        writeRaw(t, "X")
        val drained = drain(t, quietMs = 300, maxMs = 2500)
        logger.log(Source.RX, name = "connect_drain", rawHex = drained)

        // 2. Init. If the adapter was idle, the stop character is still in its input buffer,
        //    so the first command can come back "?"; resend it once.
        step(t, "Initialising adapter")
        val problems = mutableListOf<String>()
        profile.initCommands.forEachIndexed { i, cmd ->
            var r = exec(t, cmd)
            if (i == 0 && !r.isOk) r = exec(t, cmd)
            if (!r.isOk) problems += "$cmd → ${r.text.ifEmpty { r.error?.text ?: "no reply" }}"
        }

        // 3. Capability probe.
        step(t, "Reading adapter information")
        val version = exec(t, "ATI")
        // STN chips (OBDLink) answer STI; ELM327 clones answer "?". Read-only identification.
        val sti = exec(t, "STI", 1000)
        val stn = sti.takeIf { it.ok }?.text?.takeIf { it.contains("STN", ignoreCase = true) }
        val description = exec(t, "AT@1")
        val voltage = exec(t, "ATRV")
        val protocol = exec(t, "ATDP")
        val protocolNumber = exec(t, "ATDPN")
        step(t, "Checking the car (0100)")
        val vehicle = exec(t, "0100", 6000)

        return AdapterInfo(
            transport = t.label,
            transportDetails = t.details,
            version = version.answer(),
            description = description.answer(),
            voltage = voltage.answer(),
            protocol = protocol.answer(),
            protocolNumber = protocolNumber.answer(),
            vehicleReply = vehicle.answer(),
            vehicleResponds = vehicle.ok && vehicle.lines.any { it.replace(" ", "").contains("4100") },
            initProblems = problems,
            drainedOnConnect = drained.trim(),
            stn = stn,
            simulated = t.simulated,
        )
    }

    private fun step(t: Transport, s: String) {
        _state.value = SessionState.Initialising(t.label, s)
    }

    private fun ElmResponse.answer(): String =
        if (error == ElmError.TIMEOUT) "no reply" else text.ifEmpty { error?.text ?: "" }

    // ---------------------------------------------------------------- wire level (lock held)

    /**
     * Sends one command and reads its reply. Not cancellable: if a Stop button cut this short, the
     * reply would still arrive and be taken for the answer to the next command. The timeout, or a
     * lost link, always ends it. A cancelled job stops here, before its next command.
     */
    private suspend fun exec(t: Transport, cmd: String, timeoutMs: Long = defaultTimeout(cmd)): ElmResponse {
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) { execNow(t, cmd, timeoutMs) }
    }

    private suspend fun execNow(t: Transport, cmd: String, timeoutMs: Long): ElmResponse {
        generation++
        val start = clock()
        val stray = discardPending(t)
        if (ElmParser.PROMPT in stray) outOfStep = false // the late reply, complete
        if (!initialising && lastCommand !in SAYS_ITS_NAME && BANNER.containsMatchIn(stray)) { lastCommand = ""; throw AdapterRestartedException() }
        backInStep(t)
        lastCommand = ElmParser.normalise(cmd)
        if (lastCommand in ECHO_OFF) echoOn = false
        val typed = if (oneSlipFromClearing(lastCommand)) type(t, cmd) else false
        writeRaw(t, if (typed) "\r" else cmd + "\r")
        val raw = readUntilPrompt(t, timeoutMs)
        val elapsed = clock() - start
        val resp = if (raw == null) {
            val partial = ElmParser.parse(cmd, carry.toString(), elapsed)
            carry.setLength(0)
            outOfStep = true
            partial.copy(error = ElmError.TIMEOUT)
        } else {
            ElmParser.parse(cmd, raw, elapsed)
        }
        logger.log(
            Source.ELM,
            name = cmd,
            rawHex = if (resp.error == ElmError.TIMEOUT) "TIMEOUT ${resp.text}".trim() else resp.text,
            value = elapsed.toString(),
            unit = "ms",
        )
        if (!initialising && lastCommand !in SAYS_ITS_NAME && BANNER.containsMatchIn(resp.raw)) throw AdapterRestartedException()
        return resp
    }

    /**
     * Sends [cmd] without the CR that starts it, and looks at the adapter's echo first. Without its 1,
     * "0140" (which values are there?) is "040": clear the codes, and wait for no reply. False if this
     * adapter does not echo before the CR; then the command is still to be sent.
     */
    private suspend fun type(t: Transport, cmd: String): Boolean {
        val want = ElmParser.normalise(cmd)
        for (n in 1..3) {
            if (!echoes) return false
            if (!echoOn) echoOn = execNow(t, "ATE1", 1000).isOk
            if (!echoOn) continue
            writeRaw(t, cmd)
            val echo = StringBuilder()
            val end = System.nanoTime() + 500 * 1_000_000L
            while (ElmParser.normalise(echo.toString()).length < want.length) echo.append(receive(t, (end - System.nanoTime()) / 1_000_000) ?: break)
            if (ElmParser.normalise(echo.toString()) == want) {
                lastCommand = want
                return true
            }
            echo.append(drain(t, quietMs = 200, maxMs = 1000))
            logger.log(Source.RX, name = "wrong_echo", id = cmd, rawHex = echo.toString().trim())
            if (BANNER.containsMatchIn(echo)) throw AdapterRestartedException()
            // With this it is no command any more: the adapter answers "?" and forgets it.
            execNow(t, "ZZ", 2000)
            if (echo.isEmpty() && n == 3) echoes = false
        }
        if (!echoes) return false
        throw IOException("Commands arrive damaged at the adapter")
    }

    /**
     * After a reply that did not come in time. A harmless setting ends whatever the adapter is still
     * doing; then everything it prints is thrown away until it is quiet. If it says nothing at all,
     * the connection is given up: every further command would only wait for its timeout too.
     */
    private suspend fun backInStep(t: Transport) {
        if (!outOfStep) return
        writeRaw(t, "ATE0\r")
        val answered = readUntilPrompt(t, 5000) != null
        if (answered) while (readUntilPrompt(t, 300) != null) Unit
        carry.setLength(0)
        logger.log(Source.SYS, name = "back_in_step", rawHex = if (answered) "yes" else "no reply")
        if (!answered) {
            val e = AdapterSilentException()
            if (transport === t) {
                transport = null
                watchJob?.cancel()
                runCatching { t.close() }
                _state.value = SessionState.Failed(e.message!!)
            }
            throw e
        }
        outOfStep = false
    }

    private suspend fun writeRaw(t: Transport, text: String) {
        if (text.length == 1 && text != "\r") logger.log(Source.TX, name = "stop_char", rawHex = text)
        t.write(text.toByteArray(Charsets.ISO_8859_1))
    }

    /**
     * Reads until the '>' prompt. Returns the text before it, or null on timeout (the partial
     * text stays in [carry]). [onText] sees every chunk as it arrives, for streaming use.
     */
    private suspend fun readUntilPrompt(t: Transport, timeoutMs: Long, onText: ((String) -> Unit)? = null): String? {
        promptIn(carry)?.let { return it }
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val s = receive(t, (end - System.nanoTime()) / 1_000_000) ?: return null
            onText?.invoke(s)
            carry.append(s)
            promptIn(carry)?.let { return it }
        }
    }

    /**
     * The next piece of text, or null if none came in [timeoutMs]. On purpose not withTimeoutOrNull
     * around receive(): if a piece arrives in the moment of the timeout, that can drop it, and with
     * it the prompt that everything waits for. A select takes either the piece or the timeout.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun receive(t: Transport, timeoutMs: Long): String? = select {
        t.incoming.onReceiveCatching { r -> String(r.getOrElse { throw it ?: LinkLostException() }, Charsets.ISO_8859_1) }
        onTimeout(timeoutMs) { null }
    }

    /** If [buf] holds a prompt, removes everything up to it and returns the text before it. */
    private fun promptIn(buf: StringBuilder): String? {
        val i = buf.indexOf(ElmParser.PROMPT.toString())
        if (i < 0) return null
        val before = buf.substring(0, i)
        buf.delete(0, i + 1)
        return before
    }

    /** Throws away anything that arrived between commands (logged, never silently lost), and returns it. */
    private fun discardPending(t: Transport): String {
        val sb = StringBuilder(carry)
        carry.setLength(0)
        while (true) {
            val r = t.incoming.tryReceive()
            if (r.isClosed) throw LinkLostException()
            val chunk = r.getOrNull() ?: break
            sb.append(String(chunk, Charsets.ISO_8859_1))
        }
        val stray = sb.toString().trim()
        if (stray.isNotEmpty() && stray != ">") logger.log(Source.RX, name = "stray", rawHex = stray)
        return stray
    }

    /** Collects input until nothing has arrived for [quietMs], or [maxMs] has passed. */
    private suspend fun drain(t: Transport, quietMs: Long, maxMs: Long): String {
        val sb = StringBuilder(carry)
        carry.setLength(0)
        val end = clock() + maxMs
        while (clock() < end) {
            sb.append(receive(t, quietMs) ?: break)
        }
        return sb.toString()
    }

    companion object {
        /** After these the echo is as it was set last: off. */
        private val ECHO_OFF = setOf("ATE0")

        /** One lost character makes [cmd] (without spaces) mode 04, which erases the codes. */
        fun oneSlipFromClearing(cmd: String): Boolean =
            !cmd.startsWith("04") && cmd.all { it in "0123456789ABCDEF" } && cmd.indices.any { cmd.removeRange(it, it + 1).startsWith("04") }

        private val ENDED_BY_ITSELF = Regex("FULL|ERROR", RegexOption.IGNORE_CASE)

        /** What an adapter prints when it starts, and the commands that may have it in their reply. */
        private val BANNER = Regex("ELM32\\d|LV RESET", RegexOption.IGNORE_CASE)
        private val SAYS_ITS_NAME = setOf("ATI", "ATZ", "ATWS", "AT@1", "STI")

        fun defaultTimeout(cmd: String): Long {
            val n = ElmParser.normalise(cmd)
            return when {
                n == "ATD" || n == "ATZ" || n == "ATWS" -> 3000
                n.startsWith("AT") -> 2000
                else -> 5000
            }
        }
    }
}
