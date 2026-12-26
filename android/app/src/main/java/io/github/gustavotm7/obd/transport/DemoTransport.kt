package io.github.gustavotm7.obd.transport

import io.github.gustavotm7.obd.log.RecordedFrame
import io.github.gustavotm7.obd.support.CarRecord
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A scripted ELM327 v1.5 clone that behaves like the Veepeak on the Genesis Coupe:
 * - it is still monitoring 4B1 from a "previous session" when you connect;
 * - any character stops ATMA (a lone CR repeats the last command);
 * - unfiltered ATMA hits BUFFER FULL after a few frames;
 * - ATCM/ATCF lock it up until you reconnect;
 * - 4B1 carries wheel pulse counters (2 per tooth: 92/94 per rev) at about [speedKmh];
 * - the ABS module at 7D1/7D9 answers KWP2000 and rejects UDS 19;
 * - in the scripted lap, RL faults at 105 km/h and the ABS module latches its counter, storing
 *   C1207 (status E8), until the codes are cleared with 14 FF 00.
 * Output is split into 20-byte chunks like BLE notifications.
 */
class DemoTransport(
    private val speedKmh: Double = 36.0,
    private val responseDelayMs: Long = 25,
    private val startMonitoring: Boolean = true,
    /** Drive [DemoDrive]'s 2-minute lap instead of a constant [speedKmh]. */
    private val scripted: Boolean = false,
    /** Play these recorded 4B1 frames instead, at their recorded timing (looping). */
    private val replay: List<RecordedFrame>? = null,
    private val replayName: String = "log",
    private val replaySpeed: Double = 1.0,
    /** Start with fault codes stored (engine P0301 + pending P0171, ESC C1513), for trying the workflows. */
    private val faults: Boolean = false,
    /** Which simulated car: the Genesis, or other layouts for trying "any car" without one. */
    private val car: DemoCar = DemoCar.GENESIS,
    /** Requests the car never answers (e.g. "03"), to check that a failed read is never shown as "no codes". */
    private val unanswered: Set<String> = emptySet(),
    /** UDS modules answer "response pending" (7F xx 78) first, and the result only within a long timeout. */
    private val slowModules: Boolean = false,
    /** Modules answer code requests only after 150 ms, later than they may: a short wait gets NO DATA. */
    private val lateModules: Boolean = false,
    /** Answer exactly what a real car answered (see [CarRecord]), instead of [car]. */
    private val record: CarRecord? = null,
) : Transport {
    override val simulated = true
    override val label = if (record != null) "Record of ${record.name}" else if (replay != null) "Replay $replayName" else if (car == DemoCar.GENESIS) "Demo adapter" else "Demo adapter (${car.label})"
    override val details = if (record != null) {
        "Simulated ELM327 v1.5 with ${record.replies.size} recorded replies"
    } else if (replay != null) {
        "Simulated ELM327 v1.5 replaying ${replay.size} recorded 4B1 frames" + if (replaySpeed != 1.0) " at ×$replaySpeed" else ""
    } else {
        "Simulated ELM327 v1.5, 2014 Genesis Coupe traffic"
    }

    private val _state = MutableStateFlow(LinkState.IDLE)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    // Adapter settings (ATD defaults)
    private var echo = true
    private var linefeeds = false
    private var spaces = true
    private var headers = false
    private var caf = true
    private var protocol = "0"
    private var searched = false
    private var txHeader = "7DF"
    private var filter: String? = null
    /** ATST in 4 ms steps, and adaptive timing (ATAT0/1/2): together they set the end-of-reply wait. */
    private var st = 0x32
    private var adaptive = 1
    /** ATCP: the top byte of 29-bit IDs. */
    private var priority = "18"
    /** The protocol was found by an automatic search (ATDPN then reads "A6"). */
    private var auto = false

    private val input = StringBuilder()
    private var lastLine = ""
    private var monitorJob: Job? = null
    private var lockedUp = false

    // Wheel pulse simulation (front 46 teeth, rear 47, 2.00 m circumference). The counters run
    // on real time, also between monitor windows, like a car that keeps driving.
    private val counters = doubleArrayOf(0xF0.toDouble(), 0x09.toDouble(), 0x33.toDouble(), 0xCD.toDouble())
    private val t0 = System.nanoTime()
    private var lastWheelNs = 0L
    private var owedRl = 0.0 // RL pulses held back to simulate a one-frame stall
    private var rlLatched = false // ABS module froze the RL counter after a fault
    private var c1207Stored = false
    private var p0715Stored = true // the separate gearbox ECU of the other demo cars
    private var c1513Stored = faults
    private val engineStored = if (faults) mutableListOf(0x0301) else mutableListOf()
    private val enginePending = if (faults) mutableListOf(0x0171) else mutableListOf()
    /** The faulted demo car: cylinder 1 keeps misfiring (a bad plug: it stays after a coil swap). */
    private val misfireCyl1 = faults
    /** Distance since codes were cleared: the faulted demo car was "cleared" recently. */
    private var clearedKm = if (faults) 42 else 8650
    private var lastFaultLap = -1L

    private var escSession = 0x01
    private var escOutput = false
    private var escHeardNs = System.nanoTime()

    /** The made-up output of the demo ESC, for tests of the procedure player. */
    val demoOutputOn: Boolean get() = synchronized(lock) { escTimeout(); escOutput }

    /** How often the codes of an OBD-II ECU were cleared. */
    @Volatile var clears = 0
        private set

    /** Tests: the link drops as soon as this command arrives. */
    @Volatile var cutLinkOn: String? = null

    /** Tests: the car is moving after all. Null: [speedKmh] or the scripted lap. */
    @Volatile var demoSpeed: Double? = null

    /** What the person in the demo car does to it: engine off, revs held … Live values as raw bytes, by PID; and the battery. */
    @Volatile var demoPids: Map<Int, List<Int>> = emptyMap()
    @Volatile var demoVolts: Double? = null

    /** The demo ESC's brake switch and steering angle in degrees, for tests of the value finder. */
    @Volatile var demoBrake = false
    @Volatile var demoSteering = 0.0
    private var lastStallSecond = -1L

    override suspend fun connect() {
        _state.value = LinkState.CONNECTING
        delay(300)
        _state.value = LinkState.CONNECTED
        if (startMonitoring && record == null) synchronized(lock) {
            headers = true
            echo = false
            protocol = "6"
            filter = "4B1"
            startMonitor()
        }
        if (startMonitoring && record == null) delay(150) // frames are already streaming when the app starts talking
    }

    override suspend fun write(bytes: ByteArray) {
        if (_state.value != LinkState.CONNECTED) throw IOException("Demo adapter is not connected")
        synchronized(lock) {
            for (b in bytes) onChar((b.toInt() and 0xFF).toChar())
        }
    }

    override suspend fun close() {
        scope.cancel()
        _state.value = LinkState.DISCONNECTED
        incoming.close()
    }

    /** Tests: the supply drops for a moment. The adapter forgets its settings and what it was sent, and says its name. */
    fun restart() = synchronized(lock) {
        monitorJob?.let { stopMonitor() }
        input.setLength(0)
        lastLine = ""
        defaults()
        emit("${eol()}${eol()}ELM327 v1.5${eol()}${eol()}>")
    }

    // ------------------------------------------------------------------ input handling

    private fun onChar(c: Char) {
        if (lockedUp) return
        if (monitorJob != null) {
            // Any received character stops monitoring; it is not kept as input.
            stopMonitor()
            emit("${eol()}STOPPED${eol()}${eol()}>")
            return
        }
        when (c) {
            '\r' -> {
                val line = input.toString()
                input.setLength(0)
                if (echo) emit("\r")
                val cmd = (if (line.isBlank()) lastLine else line).filterNot { it.isWhitespace() }.uppercase()
                lastLine = cmd
                if (cmd == cutLinkOn) {
                    _state.value = LinkState.DISCONNECTED
                    incoming.close()
                    return
                }
                respondLater(cmd)
            }
            '\n', ' ' -> Unit
            else -> {
                input.append(c)
                if (echo) emit(c.toString()) // as it comes in, not only after the CR
            }
        }
    }

    private fun respondLater(cmd: String) {
        // An OBD request ending in one extra hex digit carries the expected-response count: the
        // adapter returns as soon as that many replies are in. Without it, it waits out its
        // timeout in case another ECU answers, which is what makes plain requests slower.
        val obd = !cmd.startsWith("AT")
        val digit = obd && cmd.length >= 3 && cmd.length % 2 == 1 && cmd.all { it in "0123456789ABCDEF" }
        val wait = if (obd && !digit) endWaitMs() else 0L
        scope.launch {
            delay(responseDelayMs + wait)
            synchronized(lock) {
                val reply = handle(if (digit) cmd.dropLast(1) else cmd) ?: return@synchronized
                emit(reply)
            }
        }
    }

    /**
     * How long the simulated adapter listens for more replies after the last one. With a smaller
     * [responseDelayMs] than the real one (tests), the whole adapter runs faster by the same factor.
     */
    private fun endWaitMs(): Long = ((if (adaptive == 0) st * 4L else minOf(st * 4L, 45L)) * minOf(1.0, responseDelayMs / 25.0)).toLong()

    /** Returns the full output including the prompt, or null if the adapter stays silent. */
    private fun handle(cmd: String): String? {
        if (cmd.startsWith("AT")) return handleAt(cmd.substring(2))
        if (cmd.isEmpty() || cmd.any { it !in "0123456789ABCDEF" } || cmd.length % 2 != 0) return reply("?")
        if (record != null) return recorded(record, cmd)
        if (protocol !in listOf("6", "7", "3", "0")) return reply("NO DATA")
        val searching = when {
            protocol == "0" && !searched -> { searched = true; protocol = car.protocol; auto = true; "SEARCHING...${eol()}" }
            protocol == "3" && !searched -> { searched = true; "BUS INIT: ...OK${eol()}" }
            else -> ""
        }
        // A 29-bit car does not hear 11-bit requests.
        if (cmd in unanswered || protocol == "6" && car.protocol == "7") return searching + reply("NO DATA")
        val bytes = cmd.chunked(2).map { it.toInt(16) }
        if (protocol == "3") {
            // K-line (ISO 9141-2): one PID per request, no headers/PCI, codes 3 per line.
            val r = when {
                bytes.size == 2 && bytes[0] == 0x01 -> pid(bytes[1])?.let { listOf(0x41, bytes[1]) + it }
                bytes.size == 3 && bytes[0] == 0x05 -> mode05(bytes[1], bytes[2])
                bytes == listOf(0x03) -> listOf(0x43) + kLineCodes(engineStored)
                bytes == listOf(0x07) -> listOf(0x47) + kLineCodes(enginePending)
                bytes == listOf(0x04) -> engineReply(bytes)
                else -> null
            } ?: return searching + reply("NO DATA")
            return searching + reply(r.joinToString(if (spaces) " " else "") { "%02X".format(it) })
        }
        val replies = ecuReplies(bytes)
        if (replies.isEmpty()) return searching + reply("NO DATA")
        val module = replies.none { (id, _) -> id == "7E8" || id == "7E9" } && bytes[0] in listOf(0x14, 0x18, 0x19)
        if (lateModules && module && st * 4 < 150) return searching + reply("NO DATA")
        val pending = slowModules && module && bytes[0] != 0x18
        val lines = replies.flatMap { (rxId, payload) ->
            val wait = if (pending) formatIsoTp(rxId, listOf(0x7F, bytes[0], 0x78)) else emptyList()
            wait + if (pending && st < 0x80) emptyList() else formatIsoTp(rxId, payload)
        }
        return searching + reply(*lines.toTypedArray())
    }

    /** Replies as the recorded car gave them; anything it was not asked at the time gets NO DATA. */
    private fun recorded(r: CarRecord, cmd: String): String {
        val on29 = protocol == "7" || protocol == "9"
        val searching = if (protocol == "0") { protocol = r.protocol.ifEmpty { "6" }; auto = true; "SEARCHING...${eol()}" } else ""
        // Some cars have 29-bit modules on an 11-bit bus, so both ID sizes are possible there.
        if (protocol != r.protocol && !(on29 && r.protocol in setOf("6", "8"))) return searching + reply("NO DATA")
        val answers = if (cmd in unanswered) emptyList() else r.answer(txHeader, cmd).ifEmpty { recordedPids(r, cmd) }
        if (answers.isEmpty()) return searching + reply("NO DATA")
        val lines = answers.flatMap { a ->
            if (a.from.isNotEmpty()) {
                formatIsoTp(a.from, a.payload)
            } else {
                // K-line: a three-byte header and a checksum when headers are on.
                val frame = if (headers) (listOf(0x48, 0x6B, 0x10) + a.payload).let { it + (it.sum() and 0xFF) } else a.payload
                listOf(frame.joinToString(if (spaces) " " else "") { "%02X".format(it) })
            }
        }
        return searching + reply(*lines.toTypedArray())
    }

    /** Several live values in one request, put together from the single reads in the record. */
    private fun recordedPids(r: CarRecord, cmd: String): List<CarRecord.Reply> {
        if (!cmd.startsWith("01") || cmd.length !in 6..14) return emptyList()
        val single = cmd.drop(2).chunked(2).mapNotNull { r.answer(txHeader, "01$it").firstOrNull() }
        val from = single.firstOrNull()?.from?.takeIf { it.isNotEmpty() } ?: return emptyList()
        return listOf(CarRecord.Reply(txHeader, cmd, from, listOf(0x41) + single.flatMap { it.payload.drop(1) }))
    }

    private fun handleAt(a: String): String? {
        fun ok(): String = reply("OK")
        return when {
            a == "D" -> { defaults(); ok() }
            a == "Z" || a == "WS" -> { defaults(); "${eol()}${eol()}ELM327 v1.5${eol()}${eol()}>" }
            a == "I" -> reply("ELM327 v1.5")
            a == "@1" -> reply("OBDII to RS232 Interpreter")
            a == "RV" -> reply("%.1fV".format(java.util.Locale.US, demoVolts ?: 12.4))
            a == "DP" -> reply((if (auto) "AUTO, " else "") + when (protocol) { "1" -> "SAE J1850 PWM"; "2" -> "SAE J1850 VPW"; "4", "5" -> "ISO 14230-4 (KWP)"; "8" -> "ISO 15765-4 (CAN 11/250)"; "9" -> "ISO 15765-4 (CAN 29/250)"; "6" -> "ISO 15765-4 (CAN 11/500)"; "7" -> "ISO 15765-4 (CAN 29/500)"; "3" -> "ISO 9141-2"; else -> "AUTO" })
            a == "DPN" -> reply(when (protocol) { "0" -> "A0"; else -> (if (auto) "A" else "") + protocol })
            a.startsWith("CP") && a.length == 4 -> { priority = a.substring(2); ok() }
            a.startsWith("SH") && a.length == 8 -> { txHeader = priority + a.substring(2); ok() }
            a.startsWith("CRA") && a.length == 11 -> { filter = a.substring(3); ok() }
            a == "E0" -> { echo = false; ok() }
            a == "E1" -> { echo = true; ok() }
            a == "L0" -> { linefeeds = false; ok() }
            a == "L1" -> { linefeeds = true; ok() }
            a == "S0" -> { spaces = false; ok() }
            a == "S1" -> { spaces = true; ok() }
            a == "H0" -> { headers = false; ok() }
            a == "H1" -> { headers = true; ok() }
            a == "CAF0" -> { caf = false; ok() }
            a == "CAF1" -> { caf = true; ok() }
            a.startsWith("SP") && a.length == 3 -> { protocol = a.substring(2); searched = false; auto = false; ok() }
            a.startsWith("AT") && a.length == 3 -> { adaptive = a[2].digitToIntOrNull() ?: 1; ok() }
            a.startsWith("ST") && a.length == 4 && a.substring(2).all { it in "0123456789ABCDEF" } -> { st = a.substring(2).toInt(16); ok() }
            a.startsWith("SH") && a.length == 5 -> { txHeader = a.substring(2); ok() }
            a.startsWith("CRA") && a.length == 6 -> { filter = a.substring(3); ok() }
            a == "CRA" -> reply("?")
            a.startsWith("CM") || a.startsWith("CF") -> { lockedUp = true; null }
            a == "MA" -> { startMonitor(); null }
            else -> reply("?")
        }
    }

    private fun defaults() {
        echo = true; linefeeds = false; spaces = true; headers = false; caf = true
        protocol = "0"; searched = false; txHeader = "7DF"; filter = null; st = 0x32; adaptive = 1; priority = "18"; auto = false
    }

    // ------------------------------------------------------------------ simulated ECUs

    /** One simulated ECU: where it listens, where it answers, whether it is an OBD-II ECU, and its replies. */
    private class Ecu(val req: String, val resp: String, val obd: Boolean, val reply: (List<Int>) -> List<Int>?)

    private val ecus: List<Ecu> by lazy {
        when (car) {
            DemoCar.GENESIS -> listOf(
                Ecu("7E0", "7E8", true) { engineReply(it) },
                Ecu("7D1", "7D9", false) { absReply(it) },
                Ecu("7D2", "7DA", false) { kwpModule(it, "95910-2M100") }, // airbag
                Ecu("7C6", "7CE", false) { udsModule(it, "94011-2M000") }, // cluster, UDS only
            )
            // VW-style 11-bit car: a separate transmission ECU, modules answering on request + 0x6A.
            DemoCar.VW_11BIT -> listOf(
                Ecu("7E0", "7E8", true) { engineReply(it) },
                Ecu("7E1", "7E9", true) { tcmReply(it) },
                Ecu("713", "77D", false) {
                    // C1012 failed; C1013 only says "not tested since the last clear" (status 50).
                    udsModule(it, "5Q0907379", name = "ABS", dtcs = listOf(0x50, 0x12, 0x00, 0x2F, 0x50, 0x13, 0x00, 0x50))
                },
                Ecu("710", "77A", false) { udsModule(it, "5Q0907530", name = "Gateway") },
                Ecu("712", "77C", false) { udsModule(it, "5Q1909144", name = "Steering") },
                Ecu("715", "77F", false) { udsModule(it, "5Q0959655", name = "Airbag") },
                Ecu("714", "77E", false) { udsModule(it, "5G1920740", name = "Instrument cluster") },
            )
            // Honda-style 29-bit car: everything on 18DAxxF1 / 18DAF1xx.
            DemoCar.HONDA_29BIT -> listOf(
                Ecu("18DA10F1", "18DAF110", true) { engineReply(it) },
                Ecu("18DA18F1", "18DAF118", true) { tcmReply(it) },
                Ecu("18DA28F1", "18DAF128", false) { udsModule(it, "57111-TA0-A01", name = "VSA", dtcs = listOf(0x48, 0x01, 0x00, 0x08)) },
                Ecu("18DA53F1", "18DAF153", false) { udsModule(it, "77960-TA0-A11", name = "SRS") },
            )
        }
    }

    /** Replies to the current request header: every OBD-II ECU for the functional ID, else the one addressed. */
    private fun ecuReplies(req: List<Int>): List<Pair<String, List<Int>>> {
        val functional = txHeader == "7DF" || txHeader == "18DB33F1"
        val is29 = protocol == "7"
        return ecus.filter { e -> (e.req.length == 8) == is29 }
            .filter { e -> if (functional) e.obd else e.req == txHeader }
            .mapNotNull { e -> e.reply(req)?.let { e.resp to it } }
            .filter { (id, _) -> passes(id) }
    }

    /** The receive filter (ATCRA), where X stands for any digit. */
    private fun passes(id: String): Boolean {
        val f = filter ?: return true
        return f.length == id.length && f.indices.all { f[it] == 'X' || f[it] == id[it] }
    }

    /** A separate transmission ECU: supports PID 00 only, one stored code (P0715). */
    private fun tcmReply(req: List<Int>): List<Int>? = when {
        req == listOf(0x01, 0x00) -> listOf(0x41, 0x00, 0x80, 0x00, 0x00, 0x00)
        req == listOf(0x03) -> if (p0715Stored) listOf(0x43, 0x01, 0x07, 0x15) else listOf(0x43, 0x00)
        req == listOf(0x07) -> listOf(0x47, 0x00)
        req == listOf(0x0A) -> listOf(0x4A, 0x00)
        req == listOf(0x04) -> { p0715Stored = false; listOf(0x44) }
        req[0] == 0x3E -> listOf(0x7E) + req.drop(1)
        else -> null // silent for everything else, like a real TCM on a functional request
    }

    private fun ascii(s: String) = s.map { it.code }

    /** A plain KWP2000 module with no codes stored. */
    private fun kwpModule(req: List<Int>, part: String): List<Int> = when {
        req[0] == 0x3E -> listOf(0x7E) + req.drop(1)
        req == listOf(0x1A, 0x87) -> listOf(0x5A, 0x87) + ascii(part)
        req == listOf(0x18, 0x00, 0xFF, 0x00) -> listOf(0x58, 0x00)
        req == listOf(0x14, 0xFF, 0x00) -> listOf(0x54, 0xFF, 0x00)
        else -> listOf(0x7F, req[0], 0x11)
    }

    /** A UDS-only module with no codes stored. */
    private fun udsModule(req: List<Int>, part: String, name: String? = null, dtcs: List<Int> = emptyList()): List<Int> = when {
        req[0] == 0x3E -> listOf(0x7E) + req.drop(1)
        req == listOf(0x22, 0xF1, 0x87) -> listOf(0x62, 0xF1, 0x87) + ascii(part)
        name != null && req == listOf(0x22, 0xF1, 0x97) -> listOf(0x62, 0xF1, 0x97) + ascii(name)
        req == listOf(0x19, 0x02, 0xFF) -> listOf(0x59, 0x02, 0xFF) + dtcs
        req == listOf(0x14, 0xFF, 0xFF, 0xFF) -> listOf(0x54)
        else -> listOf(0x7F, req[0], 0x11)
    }

    private fun absReply(req: List<Int>): List<Int> {
        escTimeout()
        escHeardNs = System.nanoTime()
        return escReply(req)
    }

    /** Like a real module: with nothing heard for 5 s it goes back to normal and lets the output go. */
    private fun escTimeout() {
        if (System.nanoTime() - escHeardNs < ESC_SESSION_NS) return
        escSession = 0x01
        escOutput = false
    }

    private fun escReply(req: List<Int>): List<Int> = when {
        req == listOf(0x18, 0x00, 0xFF, 0x00) -> {
            val codes = (if (c1207Stored) listOf(0x52, 0x07, 0xE8) else emptyList()) +
                (if (c1513Stored) listOf(0x55, 0x13, 0x60) else emptyList())
            listOf(0x58, codes.size / 3) + codes
        }
        req == listOf(0x14, 0xFF, 0x00) -> {
            c1207Stored = false
            c1513Stored = false
            rlLatched = false // the module releases the counter
            listOf(0x54, 0xFF, 0x00)
        }
        // Block 01: two fixed values, road speed in km/h, brake switch (bit 0), steering angle × 10.
        req == listOf(0x21, 0x01) -> {
            val angle = (demoSteering * 10).toInt() and 0xFFFF
            listOf(0x61, 0x01, 0x00, 0x00, 0x12, 0x34, currentKmh().toInt().coerceIn(0, 255), if (demoBrake) 0x81 else 0x80, angle shr 8, angle and 0xFF)
        }
        req == listOf(0x21, 0x02) -> listOf(0x61, 0x02, 0x64, 0x64, 0x00)
        req[0] == 0x21 && req.size == 2 -> listOf(0x7F, 0x21, 0x12) // no such block
        req[0] == 0x3E -> listOf(0x7E) + req.drop(1)
        req == listOf(0x1A, 0x87) -> listOf(0x5A, 0x87) + ascii("58920-2M300")
        req[0] == 0x10 && req.size == 2 -> { escSession = req[1]; escOutput = false; listOf(0x50, req[1]) }
        // A made-up output (F0F0), only in the extended session: 03 switches it on, 00 gives it back.
        req.size == 4 && req.take(3) == listOf(0x2F, 0xF0, 0xF0) -> when {
            escSession != 0x03 -> listOf(0x7F, 0x2F, 0x7F)
            req[3] == 0x03 || req[3] == 0x00 -> { escOutput = req[3] == 0x03; listOf(0x6F, 0xF0, 0xF0, req[3]) }
            else -> listOf(0x7F, 0x2F, 0x31)
        }
        else -> listOf(0x7F, req[0], 0x11) // service not supported (UDS 19 lands here)
    }

    private fun engineReply(req: List<Int>): List<Int>? {
        val vin = car.vin
        return when {
            req.size == 2 && req[0] == 0x01 -> pid(req[1])?.let { listOf(0x41, req[1]) + it }
            // Several PIDs in one request: the reply lists each PID followed by its data.
            req.size in 3..7 && req[0] == 0x01 -> req.drop(1).flatMap { p -> pid(p)?.let { listOf(p) + it } ?: emptyList() }
                .takeIf { it.isNotEmpty() }?.let { listOf(0x41) + it }
            // Mode 06: supported-monitor bitmaps, then results per monitor.
            req.size == 2 && req[0] == 0x06 && req[1] % 0x20 == 0 -> listOf(0x46, req[1]) + bitmap(MODE06_MIDS, req[1])
            req.size == 2 && req[0] == 0x06 && req[1] in MODE06_RESULTS -> listOf(0x46) + mode06(req[1])
            // Misfire counters for 4 cylinders (A2–A5); cylinder 1 misfires while P0301 is stored.
            req.size == 2 && req[0] == 0x06 && req[1] in 0xA2..0xA5 -> {
                val cyl = req[1] - 0xA1
                val cur = if (cyl == 1 && misfireCyl1) 45 else if (cyl == 3 && faults) 1 else 0
                listOf(0x46) + listOf(req[1], 0x0B, 0x24, 0, cur / 2, 0, 0, 0, 0xFF) +
                    listOf(req[1], 0x0C, 0x24, 0, cur, 0, 0, 0, 0xFF)
            }
            req == listOf(0x06, 0xA6) -> listOf(0x46, 0xA6, 0x0C, 0x24, 0, 0, 0, 0, 0, 0xFF) // cyl 5: unused
            req == listOf(0x03) -> listOf(0x43, engineStored.size) + engineStored.flatMap { listOf(it shr 8, it and 0xFF) }
            req == listOf(0x07) -> listOf(0x47, enginePending.size) + enginePending.flatMap { listOf(it shr 8, it and 0xFF) }
            req == listOf(0x0A) -> listOf(0x4A, 0x00)
            req == listOf(0x04) -> { clears++; engineStored.clear(); enginePending.clear(); clearedKm = 0; listOf(0x44) }
            // Freeze frame: stored by the first stored code, values as at idle.
            req.size == 3 && req[0] == 0x02 && req[2] != 0 -> null // only frame 0 is kept
            req.size == 3 && req[0] == 0x02 && req[1] == 0x02 ->
                listOf(0x42, 0x02, req[2]) + (engineStored.firstOrNull()?.let { listOf(it shr 8, it and 0xFF) } ?: listOf(0, 0))
            req.size == 3 && req[0] == 0x02 && engineStored.isNotEmpty() -> pid(req[1])?.let { listOf(0x42, req[1], req[2]) + it }
            req == listOf(0x09, 0x02) -> listOf(0x49, 0x02, 0x01) + vin.map { it.code }
            req == listOf(0x09, 0x00) -> listOf(0x49, 0x00) + bitmap(setOf(0x02, 0x04, 0x06, 0x08, 0x0A), 0)
            req == listOf(0x09, 0x04) -> listOf(0x49, 0x04, 0x01) + padAscii("2C0SG14HD1", 16)
            req == listOf(0x09, 0x06) -> listOf(0x49, 0x06, 0x01, 0x5E, 0x1A, 0x22, 0xC7)
            req == listOf(0x09, 0x0A) -> listOf(0x49, 0x0A, 0x01) + padAscii("ECM\u0000-EngineControl", 20)
            req == listOf(0x09, 0x08) -> listOf(0x49, 0x08, 0x14) + iupr().flatMap { listOf(it shr 8, it and 0xFF) }
            req[0] == 0x3E -> listOf(0x7E) + req.drop(1)
            req == listOf(0x1A, 0x87) -> listOf(0x5A, 0x87) + ascii("39110-2C000")
            req == listOf(0x1A, 0x90) -> listOf(0x5A, 0x90) + vin.map { it.code }
            req == listOf(0x18, 0x00, 0xFF, 0x00) -> listOf(0x58, 0x00)
            req.size >= 2 && (req[0] == 0x1A || req[0] == 0x22) -> listOf(0x7F, req[0], 0x31)
            else -> null
        }
    }

    /** Three codes in a line, filled up with zeros. */
    private fun kLineCodes(codes: List<Int>) = (codes.take(3).flatMap { listOf(it shr 8, it and 0xFF) } + List(6) { 0 }).take(6)

    private fun padAscii(t: String, n: Int) = t.map { it.code }.take(n) + List(maxOf(0, n - t.length)) { 0 }

    /** A supported-ID bitmap for IDs base+1 … base+0x20, with the next-base bit if more follow. */
    private fun bitmap(ids: Set<Int>, base: Int): List<Int> {
        val b = IntArray(4)
        for (id in ids) {
            val o = id - base
            if (o in 1..32) b[(o - 1) / 8] = b[(o - 1) / 8] or (0x80 shr ((o - 1) % 8))
        }
        if (ids.any { it > base + 0x20 }) b[3] = b[3] or 0x01
        return b.toList()
    }

    /** One 9-byte Mode 06 record. */
    private fun rec(mid: Int, tid: Int, uas: Int, v: Int, lo: Int, hi: Int) =
        listOf(mid, tid, uas, v shr 8, v and 0xFF, lo shr 8, lo and 0xFF, hi shr 8, hi and 0xFF)

    /**
     * Monitor results. On the faulted car the catalyst sits just inside its limit and the
     * downstream O2 heater fails.
     */
    private fun mode06(mid: Int): List<Int> = when (mid) {
        0x01 -> rec(0x01, 0x05, 0x10, 85, 0, 400) + rec(0x01, 0x81, 0x0B, 700, 400, 900)
        0x02 -> rec(0x02, 0x07, 0x0B, 100, 0, 500) + rec(0x02, 0x82, 0x0B, 640, 550, 1100)
        0x21 -> rec(0x21, 0x80, 0x06, if (faults) 0x0B00 else 0x0500, 0, 0x0C00)
        0x3B -> rec(0x3B, 0x80, 0xFE, 0xFFC0, 0xFE00, 0x0000)
        0x3D -> rec(0x3D, 0x81, 0x01, 1, 1, 1)
        0x41 -> rec(0x41, 0x81, 0x14, 5, 2, 12)
        0x42 -> rec(0x42, 0x81, 0x14, if (faults) 40 else 6, 2, 12)
        else -> emptyList()
    }

    /** Mode 05 (K-line O2 sensor tests): TID 01–0A for sensors 1 and 2. */
    private fun mode05(tid: Int, sensor: Int): List<Int>? {
        if (sensor !in 1..2) return null
        return when (tid) {
            0x00 -> listOf(0x45, 0x00, sensor, 0xFF, 0xC0, 0x00, 0x00)
            0x01 -> listOf(0x45, tid, sensor, 0x5A) // 0.45 V threshold, no limits
            0x02 -> listOf(0x45, tid, sensor, 0x5A)
            0x05 -> listOf(0x45, tid, sensor, 0x19, 0x00, 0x4B) // 0.10 s, limit 0.30 s
            0x06 -> listOf(0x45, tid, sensor, 0x16, 0x00, 0x4B)
            0x07 -> listOf(0x45, tid, sensor, 0x14, 0x00, 0x28) // 0.10 V, max 0.20
            0x08 -> listOf(0x45, tid, sensor, 0xAA, 0x8C, 0xFF) // 0.85 V, min 0.70
            else -> null
        }
    }

    /** In-use performance counters (09 08): recently cleared on the faulted car. */
    private fun iupr(): List<Int> = if (faults) {
        listOf(6, 11, 1, 6, 0, 0, 2, 6, 0, 0, 1, 6, 0, 0, 0, 5, 1, 6, 0, 0)
    } else {
        listOf(1240, 2950, 310, 1240, 0, 0, 402, 1240, 0, 0, 288, 1240, 0, 0, 150, 1180, 395, 1240, 0, 0)
    }

    /**
     * Engine values for the scripted lap: rpm follows road speed, with periodic throttle/boost
     * events while moving (MAP up to ~135 kPa, timing pulled, lambda rich), so graphs move.
     */
    private fun scriptedPid(p: Int): List<Int>? {
        val t = (System.nanoTime() - t0) / 1e9
        val kmh = currentKmh()
        val moving = kmh > 1
        val pedal = if (moving) Math.pow(Math.sin(t / 6.0), 2.0) else 0.0 // 0..1
        val jitter = Math.sin(t * 7.3) * 0.5 + Math.sin(t * 3.1) * 0.5      // -1..1
        val rpm = if (moving) (1300 + kmh * 28 + pedal * 900).coerceAtMost(6500.0) else 800 + jitter * 15
        val map = if (moving) 45 + pedal * 90 else 38 + jitter
        val tps = if (moving) 12 + pedal * 70 else 14.9
        val timing = if (moving) 28 - pedal * 22 else 10.0
        val lambda = if (pedal > 0.6) 0.80 else 1.0 + jitter * 0.01
        val maf = map * 1000 / (287.05 * 298) * 1.998 * 0.9 * rpm / 120
        fun b2(v: Double) = v.toInt().coerceIn(0, 65535).let { listOf(it shr 8, it and 0xFF) }
        return when (p) {
            0x04 -> listOf((tps * 1.2 * 255 / 100).toInt().coerceIn(0, 255))
            0x06 -> listOf((128 + jitter * 4).toInt())
            0x0B -> listOf(map.toInt().coerceIn(0, 255))
            0x0C -> b2(rpm * 4)
            0x0D -> listOf(kmh.toInt().coerceIn(0, 255))
            0x0E -> listOf(((timing + 64) * 2).toInt().coerceIn(0, 255))
            0x10 -> b2(maf * 100)
            0x11 -> listOf((tps * 255 / 100).toInt().coerceIn(0, 255))
            0x24 -> b2(lambda * 32768) + listOf(0x66, 0x66)
            0x44 -> b2(lambda * 32768)
            else -> null
        }
    }

    private fun pid(p: Int): List<Int>? = demoPids[p] ?: (if (scripted) scriptedPid(p) else null) ?: when (p) {
        0x00 -> listOf(0xBE, 0x3F, 0xA8, 0x13)
        0x13 -> listOf(0x03)                 // O2 sensors present: B1S1, B1S2
        // MIL and code count from the stored codes; evap monitor not complete.
        0x01 -> listOf((if (engineStored.isNotEmpty()) 0x80 else 0x00) or engineStored.size, 0x07, 0x65, 0x04)
        0x20 -> listOf(0x90, 0x01, 0xA0, 0x11) // 21, 24 · 30 · 31, 33 · 3C, 40
        0x40 -> listOf(0x54, 0x0C, 0x00, 0x10) // 42, 44, 46 · 4D, 4E · 5C
        0x06 -> listOf(0x80)                 // STFT 0 %
        0x07 -> listOf(0x82)                 // LTFT +1.6 %
        0x03 -> listOf(0x02, 0x00)           // closed loop
        0x15 -> listOf(0x8C, 0xFF)           // rear O2 sensor 0.70 V
        0x24 -> listOf(0x80, 0x00, 0x66, 0x66) // lambda 1.000
        0x3C -> listOf(0x15, 0x18)           // catalyst 500 °C
        0x44 -> listOf(0x80, 0x00)           // commanded lambda 1.000
        0x46 -> listOf(0x41)                 // ambient 25 °C
        0x5C -> listOf(0x82)                 // oil 90 °C
        0x21 -> listOf(0x00, if (engineStored.isNotEmpty()) 0x0C else 0x00) // km with MIL on
        0x30 -> listOf(if (clearedKm < 100) 3 else 0xFF)                     // warm-ups since clear
        0x31 -> listOf(clearedKm shr 8, clearedKm and 0xFF)
        0x4D -> listOf(0x00, if (engineStored.isNotEmpty()) 0x14 else 0x00)
        0x4E -> listOf(0x00, if (clearedKm < 100) 0x5A else 0xFF)
        0x04 -> listOf(0x40)                 // load 25 %
        0x05 -> listOf(0x5A)                 // coolant 50 °C
        0x0B -> listOf(0x28)                 // MAP 40 kPa (idle vacuum)
        0x0C -> listOf(0x0C, 0x80)           // 800 rpm
        0x0D -> listOf(currentKmh().toInt()) // speed
        0x0E -> listOf(0x94)                 // timing 10°
        0x0F -> listOf(0x41)                 // IAT 25 °C
        0x10 -> listOf(0x01, 0x36)           // air flow 3.1 g/s
        0x11 -> listOf(0x26)                 // throttle 15 %
        0x33 -> listOf(0x65)                 // baro 101 kPa
        0x42 -> listOf(0x30, 0x70)           // 12.4 V
        else -> null
    }

    /** Formats a reply the way an ELM327 prints it with the current H/S/CAF settings. */
    private fun formatIsoTp(rxId: String, payload: List<Int>): List<String> {
        fun hex(bs: List<Int>) = bs.joinToString(if (spaces) " " else "") { "%02X".format(it) }
        val sp = if (spaces) " " else ""
        // A real ELM327 prints 29-bit IDs as four bytes: "18 DA F1 10".
        @Suppress("NAME_SHADOWING")
        val rxId = if (rxId.length == 8 && spaces) rxId.chunked(2).joinToString(" ") else rxId
        if (payload.size <= 7) {
            val frame = listOf(payload.size) + payload
            return listOf(if (headers) rxId + sp + hex(frame) else hex(if (caf) payload else frame))
        }
        val frames = mutableListOf<List<Int>>()
        frames += listOf(0x10 or (payload.size shr 8), payload.size and 0xFF) + payload.take(6)
        var seq = 1
        payload.drop(6).chunked(7).forEach { frames += listOf(0x20 or (seq and 0x0F)) + it; seq++ }
        return if (headers || !caf) {
            frames.map { (if (headers) rxId + sp else "") + hex(it) }
        } else {
            listOf("%03X".format(payload.size)) +
                payload.take(6).let { listOf("0:$sp" + hex(it)) } +
                payload.drop(6).chunked(7).mapIndexed { i, c -> "${(i + 1) % 16}:$sp" + hex(c) }
        }
    }

    // ------------------------------------------------------------------ ATMA

    // Replay: the recorded drive runs on its own clock from connect, also between monitor
    // windows, like a real car; frames are emitted only while monitoring.
    private var replayIndex = 0
    private var replayLoopOffset = 0L

    /** Frames due by now; with [skip], just moves past them (they were "driven" unmonitored). */
    private fun replayDue(skip: Boolean = false): List<String> {
        val r = replay ?: return emptyList()
        if (r.isEmpty()) return emptyList()
        val first = r.first().tMs
        val span = r.last().tMs - first + 1000 // 1 s pause before looping
        val clock = ((System.nanoTime() - t0) / 1e6 * replaySpeed).toLong()
        val out = ArrayList<String>()
        while (true) {
            if (replayIndex >= r.size) { replayIndex = 0; replayLoopOffset += span }
            val f = r[replayIndex]
            if (f.tMs - first + replayLoopOffset > clock) break
            if (!skip) out += frameText("4B1", f.data.toList())
            replayIndex++
            if (out.size > 200) break // the rest goes out on the next tick
        }
        return out
    }

    private fun startMonitor() {
        val f = filter
        if (record != null) { // a record holds no bus traffic
            monitorJob = scope.launch { while (isActive) delay(1000) }
            return
        }
        if (replay != null && f == "4B1") {
            replayDue(skip = true)
            monitorJob = scope.launch {
                while (isActive) {
                    delay(10)
                    synchronized(lock) {
                        if (monitorJob == null) return@synchronized
                        replayDue().forEach { emit(it + eol()) }
                    }
                }
            }
            return
        }
        monitorJob = scope.launch {
            var n = 0
            var t = 0L
            while (isActive) {
                delay(20)
                t += 20
                synchronized(lock) {
                    if (monitorJob == null) return@synchronized
                    val line = when (f) {
                        null -> {
                            if (++n > 12) { // the clone's buffer overflows quickly without a filter
                                stopMonitor()
                                emit("BUFFER FULL${eol()}${eol()}>")
                                return@synchronized
                            }
                            broadcastFrame(n)
                        }
                        "4B1" -> wheelFrame(t)
                        "7DX" -> toolFrame()
                        in BUS_IDS -> genericFrame(f, t)
                        else -> null // ID not on this bus: monitor stays silent
                    }
                    if (line != null) emit(line + eol())
                }
            }
        }
    }

    private fun stopMonitor() {
        monitorJob?.cancel()
        monitorJob = null
    }

    private fun frameText(id: String, data: List<Int>): String {
        val sp = if (spaces) " " else ""
        val hexd = data.joinToString(sp) { "%02X".format(it) }
        return if (headers) id + sp + hexd else hexd
    }

    private fun currentKmh(): Double =
        demoSpeed ?: if (scripted) DemoDrive.at((System.nanoTime() - t0) / 1e9).kmh else speedKmh

    @Suppress("UNUSED_PARAMETER")
    private fun wheelFrame(tMs: Long): String {
        val now = System.nanoTime()
        val dt = if (lastWheelNs == 0L) 0.020 else ((now - lastWheelNs) / 1e9).coerceAtMost(1.0)
        lastWheelNs = now
        val p = if (scripted && demoSpeed == null) DemoDrive.at((now - t0) / 1e9) else DemoDrive.Point(demoSpeed ?: speedKmh, 0.0, 0.999, false)
        val rev = p.kmh / 3.6 / 2.0 * dt
        // Inner wheels turn slower: a left turn (turn < 0) slows FL and RL.
        val k = p.turn * 0.04
        counters[0] += rev * 92 * (1 + k)
        counters[1] += rev * 92 * (1 - k)
        val rl = rev * 94 * (1 + k) * p.rlFactor
        val second = (now - t0) / 1_000_000_000
        val lap = second / 120
        if (p.fault && lastFaultLap != lap) {
            // Sensor fault: the ESC module freezes the RL counter and stores C1207.
            lastFaultLap = lap
            rlLatched = true
            c1207Stored = true
        }
        if (rlLatched) {
            owedRl = 0.0 // frozen: nothing to catch up
        } else if (p.stall && lastStallSecond != second) {
            // Hold RL for exactly one frame, then catch up: a one-frame stall.
            lastStallSecond = second
            owedRl += rl
        } else {
            counters[2] += rl + owedRl
            owedRl = 0.0
        }
        counters[3] += rev * 94 * (1 - k)
        val c = counters.map { it.toLong().toInt() and 0xFF }
        return frameText("4B1", c + listOf(0, 0, 0, c.sum() and 0xFF))
    }

    private var aliveCounter = 0

    /**
     * Other broadcast IDs, with a few signals to find with the CAN explorer:
     * 1F1 bytes 2–3 = speed × 100 (0 when parked), 2B0 bytes 1–2 = steering angle × 10, signed
     * little-endian, 316 bytes 3–4 = rpm × 4. Every ID has an alive counter in byte 8.
     */
    private fun genericFrame(id: String, @Suppress("UNUSED_PARAMETER") tMs: Long): String {
        aliveCounter = (aliveCounter + 1) and 0xFF
        val kmh = currentKmh()
        val turn = if (scripted) DemoDrive.at((System.nanoTime() - t0) / 1e9).turn else 0.0
        val data = when (id) {
            "1F1" -> {
                val v = (kmh * 100).toInt().coerceIn(0, 65535)
                listOf(0x00, v shr 8, v and 0xFF, 0x00, if (kmh > 0) 0x30 else 0x00, 0x00, 0x00, aliveCounter)
            }
            "2B0" -> {
                val a = (turn * 900).toInt() and 0xFFFF
                listOf(a and 0xFF, a shr 8, 0x00, 0x07, 0x00, 0x00, 0x00, aliveCounter)
            }
            "316" -> {
                val rpm = (if (kmh > 0) 1500 + kmh * 20 else 800.0).toInt() * 4
                listOf(0x05, 0x10, rpm shr 8, rpm and 0xFF, 0x2A, 0x00, 0x00, aliveCounter)
            }
            else -> listOf(id.hashCode() and 0xFF, 0x00, 0x00, 0x10, 0x20, 0x00, 0x00, aliveCounter)
        }
        return frameText(id, data)
    }

    private var toolIndex = 0

    /** Another scan tool talking to the demo ESC: the made-up output on, tester present, off. */
    private fun toolFrame(): String? = TOOL_TRAFFIC.getOrNull(toolIndex++)?.takeIf { it.isNotEmpty() }?.let { f ->
        frameText(f.take(3), f.drop(3).trim().split(" ").map { it.toInt(16) })
    }

    private var busIndex = 0

    /** Unfiltered traffic: the IDs in turn, continuing across bursts like a real bus. */
    private fun broadcastFrame(@Suppress("UNUSED_PARAMETER") n: Int): String {
        busIndex = (busIndex + 1) % BUS_IDS.size
        return genericFrame(BUS_IDS[busIndex], 0)
    }

    // ------------------------------------------------------------------ output

    private fun eol() = if (linefeeds) "\r\n" else "\r"

    private fun reply(vararg lines: String) = lines.joinToString("") { it + eol() } + eol() + ">"

    private fun emit(text: String) {
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        var i = 0
        while (i < bytes.size) {
            val end = minOf(i + 20, bytes.size)
            incoming.trySend(bytes.copyOfRange(i, end))
            i = end
        }
    }

    companion object {
        private const val ESC_SESSION_NS = 5_000_000_000L

        /** One entry every 20 ms; empty ones are silence. */
        private val TOOL_TRAFFIC = listOf(
            "7D1 02 1A 87 00 00 00 00 00", "7D9 10 0D 5A 87 35 38 39 32", "7D1 30 00 00 00 00 00 00 00", "7D9 21 30 2D 32 4D 33 30 30",
            "7D1 02 10 03 00 00 00 00 00", "7D9 02 50 03 00 00 00 00 00", "", "",
            "7D1 04 2F F0 F0 03 00 00 00", "7D9 03 7F 2F 78 00 00 00 00", "7D9 04 6F F0 F0 03 00 00 00",
        ) + List(20) { "" } + listOf("7D1 02 3E 00 00 00 00 00 00", "7D9 02 7E 00 00 00 00 00 00") + List(20) { "" } + listOf(
            "7D1 04 2F F0 F0 00 00 00 00", "7D9 04 6F F0 F0 00 00 00 00", "7D1 02 10 01 00 00 00 00 00", "7D9 02 50 01 00 00 00 00 00",
        )

        /** Monitors with Mode 06 results on the demo car. */
        val MODE06_RESULTS = setOf(0x01, 0x02, 0x21, 0x3B, 0x3D, 0x41, 0x42)
        val MODE06_MIDS = MODE06_RESULTS + (0xA2..0xA6)

        val BUS_IDS = listOf(
            "153", "18F", "1F1", "220", "260", "2A0", "2B0", "2C0",
            "316", "329", "350", "382", "430", "4B1", "4F0", "545",
        )
    }
}

/**
 * A 2-minute demo lap that exercises every part of the wheel monitor: a stop, straights with
 * RL/RR at 0.999, a left and a right turn, a crawl below 10 km/h, two one-frame RL stalls, and
 * an RL fault at 105 km/h after which the ABS module latches the counter until codes are
 * cleared. It repeats; each lap can fault again once cleared.
 */
object DemoDrive {
    /** [turn]: −1 full left … +1 full right. [rlFactor] scales the RL pulses. */
    data class Point(val kmh: Double, val turn: Double, val rlFactor: Double, val stall: Boolean, val fault: Boolean = false)

    fun at(seconds: Double): Point {
        val t = seconds % 120.0
        fun ramp(a: Double, b: Double, t0: Double, t1: Double) = a + (b - a) * ((t - t0) / (t1 - t0))
        val kmh = when {
            t < 8 -> 0.0
            t < 22 -> ramp(0.0, 60.0, 8.0, 22.0)
            t < 55 -> 60.0
            t < 65 -> ramp(60.0, 8.0, 55.0, 65.0)
            t < 75 -> 8.0
            t < 90 -> ramp(8.0, 105.0, 75.0, 90.0)
            t < 108 -> 105.0
            t < 115 -> ramp(105.0, 0.0, 108.0, 115.0)
            else -> 0.0
        }
        val turn = when {
            t in 32.0..38.0 -> -1.0
            t in 44.0..50.0 -> 1.0
            else -> 0.0
        }
        val stall = t in 94.0..94.1 || t in 96.0..96.1
        val fault = t in 100.0..100.2
        return Point(kmh, turn, 0.999, stall, fault)
    }
}

/** Simulated cars for the demo adapter. */
enum class DemoCar(val label: String, val protocol: String, val vin: String) {
    GENESIS("Genesis Coupe", "6", "KMHHT6KD4EU100000"),
    VW_11BIT("VW-style, 11-bit", "6", "WVWZZZAUZHW000001"),
    HONDA_29BIT("Honda-style, 29-bit", "7", "SHHFK7H50KU000001"),
}
