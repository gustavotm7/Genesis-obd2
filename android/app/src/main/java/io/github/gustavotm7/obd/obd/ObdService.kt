package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.IsoTp
import io.github.gustavotm7.obd.elm.ElmError
import io.github.gustavotm7.obd.elm.ElmResponse
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.workflows.MisfireAnalysis
import io.github.gustavotm7.obd.workflows.MisfireCount
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Codes from mode 03 (stored), 07 (pending) or 0A (permanent). */
data class EngineCodes(
    val stored: List<Dtc>,
    val pending: List<Dtc>,
    val permanent: List<Dtc>,
    /** Other OBD-II ECUs that answered (transmission, hybrid …), each with its own codes. */
    val others: List<EcuCodes> = emptyList(),
    /** What could not be read, or null: with a problem, an empty list does not mean "no codes". */
    val problem: String? = null,
) {
    val read: Boolean get() = problem == null

    /** Every code from every OBD-II ECU, engine first. */
    val all: List<Dtc> get() = (stored + pending + permanent + others.flatMap { it.all }).distinctBy { it.code }
}

/** Codes from one OBD-II ECU other than the engine. */
data class EcuCodes(
    val ecu: String, val name: String, val stored: List<Dtc>, val pending: List<Dtc>, val permanent: List<Dtc>,
    /** What could not be read, or null. */
    val problem: String? = null,
) {
    val all: List<Dtc> get() = (stored + pending + permanent).distinctBy { it.code }
}

/** Standard vehicle information any OBD-II car may give (PIDs 1C, 51, A6). */
data class VehicleInfo(val obdStandard: String?, val fuelType: String?, val odometerKm: Double?)

data class FreezeFrame(val cause: String?, val values: List<PidValue>, val frame: Int = 0)

/** How the ELM327's expected-response digit (e.g. `010C0D 1`) is used on Mode 01 requests. */
enum class DigitMode(val label: String) {
    UNTESTED("not tested yet"),
    MESSAGES("on (counts messages)"),
    FRAMES("on (counts frames)"),
    OFF("off"),
}

/**
 * Per-vehicle link settings learned on the car and saved by the app: whether the adapter accepts
 * the expected-response digit, and the ATST timeout (in 4 ms steps; null = adapter default).
 */
data class LinkTuning(val digit: DigitMode = DigitMode.UNTESTED, val st: Int? = null) {
    fun encode() = "${digit.name},${st?.let { "%02X".format(it) } ?: ""}"

    companion object {
        fun decode(s: String?): LinkTuning {
            if (s.isNullOrBlank()) return LinkTuning()
            val (d, st) = (s.split(",") + "").take(2)
            return LinkTuning(
                DigitMode.entries.firstOrNull { it.name == d } ?: DigitMode.UNTESTED,
                st.toIntOrNull(16),
            )
        }
    }
}

/** One configuration tried by [ObdService.speedTest]. */
data class SpeedTrial(val label: String, val tuning: LinkTuning, val hz: Double, val misses: Int, val rounds: Int)

/**
 * Standard OBD-II on the engine ECU (SAE J1979): live PIDs, codes, readiness, freeze frame, VIN.
 * Every call takes the adapter exclusively and first restores the profile's init (headers on,
 * auto formatting, default request header, no receive filter) if anything else, such as the
 * wheel monitor's ATCRA filter, has changed it.
 */
class ObdService(
    private val session: ElmSession,
    private val logger: SessionLogger,
    profile: VehicleProfile,
    initialTuning: LinkTuning = LinkTuning(),
    private val saveTuning: (LinkTuning) -> Unit = {},
    /** Told the protocol of each car that answered. */
    private val foundProtocol: (String) -> Unit = {},
) {
    /** How to connect; the same as given to [ElmSession.connect]. */
    @Volatile var link: VehicleProfile = profile

    /** Of the car, if known: data for cylinders that it does not have is left out. */
    @Volatile var cylinders: Int? = profile.cylinders

    private var setupGeneration = -1L
    private var supported: Set<Int>? = null

    /** CAN or not, and 29-bit IDs: from the profile, or found on connect for "any car". */
    @Volatile var isCan: Boolean = profile.can
        private set
    @Volatile var is29: Boolean = false
        private set
    /** ELM327 protocol number found on connect (6 = CAN 11-bit 500k …), for "any car". */
    @Volatile var protocolNumber: String? = null
        private set
    private var detectedConn = -1L
    private var setupConn = -1L

    /** Several PIDs per request is a CAN feature; K-line ECUs answer one at a time. */
    private var multiPidWorks: Boolean? = if (profile.can) null else false

    private val _tuning = MutableStateFlow(initialTuning)
    val tuning: StateFlow<LinkTuning> = _tuning

    /** How many ECUs answered 0100. The response digit is only used when exactly one does. */
    @Volatile var ecuCount: Int? = null
        private set

    /** Requests where the digit gave no usable reply; after a few, the digit is switched off. */
    private var digitMisses = 0

    private fun setTuning(t: LinkTuning, save: Boolean = true) {
        _tuning.value = t
        if (save) saveTuning(t)
        logger.log(Source.SYS, name = "link_tuning", rawHex = t.encode(), value = t.digit.label)
    }

    /** The adapter may have restarted (a deep voltage drop while cranking does that): set it up before the next command. */
    fun setUpAgain() {
        setupGeneration = -1
    }

    /** Whether the car answers at all; looks for its protocol if that is not known yet. */
    suspend fun carAnswers(): Boolean = withAdapter { !link.generic || protocolNumber != null }

    /** What was learned about this very car before. */
    fun restoreTuning(t: LinkTuning) {
        if (t == _tuning.value) return
        _tuning.value = t
        digitMisses = 0
        setUpAgain()
    }

    /** Forgets what was learned; the digit is tested again on the next live read. */
    fun resetTuning() {
        setTuning(LinkTuning())
        digitMisses = 0
        setUpAgain() // so ATST goes back to the default
    }

    /** Back to asking every OBD-II ECU at once. */
    private val functionalHeader: String get() = if (is29) "ATSHDB33F1" else "ATSH7DF"

    /** Where replies to a request header come from: 7E0 → 7E8, 18DA10F1 → 18DAF110; "" is the engine. */
    private fun replyIdFor(header: String): String = when (header.length) {
        3 -> "%03X".format(header.toInt(16) + 8)
        8 -> header.take(4) + header.takeLast(2) + header.substring(4, 6)
        else -> ecu
    }

    /** The engine ECU's reply ID: 7E8 on 11-bit CAN, 18DAF110 on 29-bit. */
    private val ecu: String get() = if (is29) "18DAF110" else "7E8"

    /** What other users of the adapter run to put it back to normal (keeps the detected protocol). */
    fun restoreCommands(): List<String> = initCommands()

    private var vinConn = -1L
    private var vinCached: String? = null

    /** The VIN, read once per connection. */
    suspend fun cachedVin(): String? {
        if (vinConn == session.connectionId && vinCached != null) return vinCached
        return vin().also { vinCached = it; vinConn = session.connectionId }
    }

    /** The profile's init; for "any car" once detected, with the found protocol instead of a new search. */
    private fun initCommands(): List<String> {
        val p = protocolNumber
        if (!link.generic || p == null || detectedConn != session.connectionId) return link.initCommands
        return link.initCommands.map { if (it.startsWith("ATSP")) "ATSP$p" else it } + if (!isCan) listOf("ATH0") else emptyList()
    }

    /** How long the adapter waits for replies at most (ATST): its default, or what the link speed test found. */
    private fun replyWait() = "ATST%02X".format(_tuning.value.st ?: DEFAULT_ST)

    private suspend fun <T> withAdapter(block: suspend ElmSession.AdapterLink.() -> T): T = session.evenIfRestarted { session.exclusive { readied(block) } }

    private suspend fun <T> ElmSession.AdapterLink.readied(block: suspend ElmSession.AdapterLink.() -> T): T {
        val conn = session.connectionId
        if (setupConn != conn) {
            // Another car may be on the other end now (or a real one after the demo): forget what was
            // learned about the last one.
            supported = null
            heard = emptySet()
            ecuCount = null
            multiPidWorks = if (link.can) null else false
            protocolNumber = null
            isCan = link.can
            is29 = false
            if (link.generic && _tuning.value.digit != DigitMode.UNTESTED) _tuning.value = _tuning.value.copy(digit = DigitMode.UNTESTED)
        }
        if (setupGeneration != session.generation || setupConn != conn) {
            setUp()
            setupConn = conn
        }
        if (link.generic && detectedConn != conn) detect(this)
        // Remember the generation after this block's own commands too: otherwise every call
        // would see its own previous commands as "someone else used the adapter" and redo the
        // whole init (ATD and six more commands) before each live-data read.
        return block().also { setupGeneration = session.generation }
    }

    private suspend fun ElmSession.AdapterLink.setUp() {
        for (c in initCommands() + replyWait()) set(c)
    }

    /** A read that counts, unlike a live value that comes again a moment later. */
    private suspend fun ElmSession.AdapterLink.ask(cmd: String): ElmResponse = ask(
        // If it was no accident, the adapter may have lost its settings without a word.
        cmd, beforeLast = { setUp() },
    ) { r -> if (isCan) IsoTp.complete(r.lines) else r.lines.isNotEmpty() && r.lines.all { l -> kLine(l).let { it != null && it.size == (kLineLength(cmd) ?: it.size) } } }

    /**
     * Finds the protocol, then whether it is CAN and 29-bit. If the likely one gets no answer, ATSP0
     * searches all of them on the next request. On a non-CAN car headers are switched off, as the
     * K-line parsing expects.
     */
    private suspend fun detect(adapter: ElmSession.AdapterLink) {
        // A K-line search can take several seconds.
        suspend fun look() = adapter.ask("0100", 20_000) { r -> r.lines.any { "4100" in it.filterNot(Char::isWhitespace) } }
        var r = look()
        if (r.error != null && "ATSP0" !in link.initCommands) {
            log("protocol", "not the usual one (${r.error?.text})")
            adapter.set("ATSP0")
            r = look()
        }
        val told = adapter.ask("ATDPN") { PROTOCOL.matches(it.text.trim()) }.text.trim().uppercase().let { if (it.length == 2) it.drop(1) else it }
        val dpn = if (told in PROTOCOLS || r.error != null) told else tryLikeliest(adapter, r) { look() }
        if (dpn !in PROTOCOLS || r.error != null) {
            log("protocol", "not found yet (${r.error?.text ?: dpn})")
            return
        }
        protocolNumber = dpn
        isCan = dpn in setOf("6", "7", "8", "9")
        is29 = dpn == "7" || dpn == "9"
        multiPidWorks = if (isCan) null else false
        if (isCan) hear(r) else adapter.set("ATH0")
        detectedConn = session.connectionId
        foundProtocol(dpn)
        log("protocol", "ATSP$dpn ${PROTOCOLS[dpn] ?: ""}".trim() + if (is29) " (29-bit)" else "")
    }

    /**
     * For an adapter that does not know ATDPN. The car answered, and the look of its reply leaves only a
     * few protocols: the first with which it answers again is the one. Empty if none does.
     */
    private suspend fun tryLikeliest(adapter: ElmSession.AdapterLink, reply: ElmResponse, look: suspend () -> ElmResponse): String {
        val id = reply.lines.firstNotNullOfOrNull { IsoTp.frame(it)?.id }
        for (p in when (id?.length) { 3 -> listOf("6", "8"); 8 -> listOf("7", "9"); else -> listOf("3", "5", "4", "2", "1") }) {
            adapter.set("ATSP$p")
            if (look().error == null) return p
        }
        adapter.set("ATSP0")
        return ""
    }

    /** The IDs of the OBD-II ECUs that answered since the car was connected. CAN only. */
    @Volatile private var heard: Set<String> = emptySet()

    /** Remembers who answered a request to all OBD-II ECUs. */
    private fun hear(r: ElmResponse) {
        if (isCan && r.error == null) heard = heard + r.lines.mapNotNull { IsoTp.frame(it)?.id }
    }

    /** The message from the engine ECU (or [from]), complete, or null. */
    private fun message(r: ElmResponse, from: String = ecu): List<Int>? {
        if (r.error != null) return null
        if (!isCan) return r.lines.firstNotNullOfOrNull(::kLine)
        val ids = r.lines.mapNotNull { IsoTp.frame(it, from)?.id }.distinct()
        // Some cars' engine has another ID. But once it has answered with the usual one, another
        // ECU's reply says nothing about the engine.
        val id = from.takeIf { it in ids } ?: ids.firstOrNull().takeIf { from != ecu || ecu !in heard } ?: return null
        return IsoTp.reassemble(r.lines, id)
    }

    /**
     * The engine's reply to [cmd], or null if it has none to give. Silence counts the second time, since
     * the request can be damaged too; the third time if the car [promised] an answer. Throws when the reply stays unreadable: what is missing from a list
     * or a report must not look like "nothing there".
     */
    private suspend fun ElmSession.AdapterLink.tell(cmd: String, promised: Boolean = false): List<Int>? {
        var r = ask(cmd)
        repeat(if (promised) 2 else 1) { if (r.error == ElmError.NO_DATA) r = ask(cmd) }
        if (r.error == ElmError.NO_DATA) return null
        return message(r) ?: throw IOException("The replies are disturbed (${r.error?.text ?: "incomplete"})")
    }

    /** How long the K-line reply to a request for one value is, where that is known: nothing else tells a cut one. */
    private fun kLineLength(cmd: String): Int? {
        val pid = cmd.drop(2).take(2).toIntOrNull(16) ?: return null
        val data = if (pid % 0x20 == 0) 4 else Pids.ALL[pid]?.bytes ?: return null
        return when {
            cmd.length == 4 && cmd.startsWith("01") -> 2 + data
            cmd.length == 6 && cmd.startsWith("02") -> 3 + if (pid == 0x02) 2 else data
            cmd.length == 6 && cmd.startsWith("0500") || cmd == "0902" -> 7
            else -> null
        }
    }

    /** A K-line or J1850 message: one line, up to 7 bytes, without a length to check. */
    private fun kLine(line: String): List<Int>? = IsoTp.bytes(line)?.takeIf { it.size <= 7 }

    private fun log(name: String, value: String) = logger.log(Source.DIAG, id = ecu, name = name, value = value)

    suspend fun supportedPids(): Set<Int> = supported ?: withAdapter {
        val s = supportedFor(this, 0x01, maxBase = 0xC0) { r ->
            hear(r)
            ecuCount = countEcus(r)
        }
        if (s.isEmpty()) return@withAdapter s // the car did not answer: that is no answer to keep
        supported = s
        log("supported_pids", s.sorted().joinToString(" ") { "%02X".format(it) })
        s
    }

    /**
     * Reads [pids] (mode 01), six per request when the ECU accepts it, else one at a time.
     * With one ECU on the bus, each request carries the expected-response digit once it has
     * been checked against a plain request, so the adapter returns without waiting out its
     * timeout.
     */
    suspend fun readLive(pids: List<Int>): Map<Int, PidValue> = withAdapter {
        val out = LinkedHashMap<Int, PidValue>()
        for ((pid, data) in readRaw(this, pids.filter { Pids.ALL.containsKey(it) })) Pids.decode(pid, data)?.let { out[pid] = it }
        for (v in out.values) logger.log(Source.CALC, id = ecu, name = v.name, rawHex = v.raw.joinToString(" ") { "%02X".format(it) }, value = v.text(), unit = v.unit)
        out
    }

    /** Single facts, such as the distance since the codes were cleared: each is asked for until it is whole. */
    suspend fun readFacts(pids: List<Int>): Map<Int, PidValue> {
        val known = supportedPids()
        return withAdapter {
            pids.filter { it in known }.mapNotNull { pid -> tell(request(listOf(pid)), promised = true)?.let { Pids.split(it.drop(1))?.get(pid) }?.let { Pids.decode(pid, it) } }.associateBy { it.pid }
        }
    }

    /** Mode 01 data bytes per PID, for [pids] (which may include custom-formula PIDs' sources). */
    private suspend fun readRaw(link: ElmSession.AdapterLink, todo: List<Int>): Map<Int, List<Int>> {
        if (todo.isEmpty()) return emptyMap()
        if (ecuCount == null) ecuCount = countEcus(link.exec("0100").also(::hear))
        if (multiPidWorks == null) {
            multiPidWorks = if (todo.size > 1) !parse(link.exec(request(wellBegun(todo.take(6))))).isNullOrEmpty() else null
        }
        val chunks = if (multiPidWorks == true) todo.chunked(6).map(::wellBegun) else todo.map { listOf(it) }
        if (_tuning.value.digit == DigitMode.UNTESTED && ecuCount == 1) calibrateDigit(link, chunks.first())
        val out = LinkedHashMap<Int, List<Int>>()
        for (chunk in chunks) {
            val parts = readChunk(link, chunk) ?: continue
            for ((pid, data) in parts) if (pid in todo) out[pid] = data
        }
        return out
    }

    /**
     * Requests that begin with 01 4x need a check of the echo (see [ElmSession.oneSlipFromClearing]). In a
     * stream of values that takes too long, so another value comes first.
     */
    private fun wellBegun(chunk: List<Int>): List<Int> {
        val first = chunk.firstOrNull { it shr 4 != 4 }
        return if (first != null) listOf(first) + (chunk - first) else if (chunk.size < 6) listOf(0x0C) + chunk else chunk
    }

    private fun request(chunk: List<Int>) = "01" + chunk.joinToString("") { "%02X".format(it) }

    private fun parse(r: ElmResponse): Map<Int, List<Int>>? =
        message(r)?.takeIf { it.firstOrNull() == 0x41 }?.let { Pids.split(it.drop(1)) }

    /** The digit to append for [chunk], or null to send the request plain. */
    private fun digitFor(chunk: List<Int>): String? {
        if (ecuCount != 1) return null
        return when (_tuning.value.digit) {
            DigitMode.MESSAGES -> "1"
            DigitMode.FRAMES -> "%X".format(framesFor(chunk).coerceAtMost(15))
            else -> null
        }
    }

    private suspend fun readChunk(link: ElmSession.AdapterLink, chunk: List<Int>): Map<Int, List<Int>>? {
        val base = request(chunk)
        val digit = digitFor(chunk)
        if (digit != null) {
            val parts = parse(link.exec("$base $digit"))
            if (!parts.isNullOrEmpty()) return parts
            if (++digitMisses >= 3) {
                logger.log(Source.SYS, name = "response_digit", rawHex = "off", value = "no usable reply 3 times")
                setTuning(_tuning.value.copy(digit = DigitMode.OFF))
            }
        }
        return parse(link.exec(base))
    }

    /**
     * Compares the reply to a plain request with the replies to the same request with the digit,
     * counting messages and then frames. Uses whichever gives the same PIDs; else switches it off.
     */
    private suspend fun calibrateDigit(link: ElmSession.AdapterLink, chunk: List<Int>) {
        val base = request(chunk)
        val ref = parse(link.exec(base))?.keys?.takeIf { it.isNotEmpty() } ?: return // car not answering: try later
        val mode = when {
            parse(link.exec("$base 1"))?.keys == ref -> DigitMode.MESSAGES
            framesFor(chunk) > 1 && parse(link.exec("$base %X".format(framesFor(chunk).coerceAtMost(15))))?.keys == ref -> DigitMode.FRAMES
            else -> DigitMode.OFF
        }
        digitMisses = 0
        setTuning(_tuning.value.copy(digit = mode))
    }

    /**
     * Runs the live-data request [rounds] times in each configuration (plain, with the digit,
     * shorter ATST timeouts) and keeps the fastest one that never lost a PID. Read-only.
     */
    suspend fun speedTest(pids: List<Int>, rounds: Int = 12, onTrial: (SpeedTrial) -> Unit = {}): LinkTuning {
        val todo = pids.filter { Pids.ALL.containsKey(it) && it in supportedPids() }.ifEmpty { listOf(0x0C, 0x0D) }
        val start = _tuning.value
        val trials = mutableListOf<SpeedTrial>()
        val ref = withAdapter { readRaw(this, todo).keys }
        suspend fun trial(label: String, t: LinkTuning): SpeedTrial = withAdapter {
            _tuning.value = t
            exec(replyWait())
            var misses = 0
            val t0 = System.nanoTime()
            repeat(rounds) { if (readRaw(this, todo).keys != ref) misses++ }
            val hz = rounds / ((System.nanoTime() - t0) / 1e9)
            SpeedTrial(label, t, hz, misses, rounds).also { trials += it; onTrial(it) }
        }
        try {
            trial("Plain requests", LinkTuning(DigitMode.OFF))
            if (ecuCount == 1) {
                withAdapter { _tuning.value = LinkTuning(); calibrateDigit(this, todo.take(if (multiPidWorks == true) 6 else 1)) }
                val digit = _tuning.value.digit
                if (digit != DigitMode.OFF) trial("Expected-response digit", LinkTuning(digit))
            }
            val bestDigit = trials.filter { it.misses == 0 }.maxByOrNull { it.hz }?.tuning?.digit ?: DigitMode.OFF
            for (st in listOf(0x19, 0x10, 0x0A)) {
                trial("Timeout ATST %02X (%d ms)".format(st, st * 4), LinkTuning(bestDigit, st))
            }
        } catch (e: Exception) {
            setTuning(start, save = false)
            setupGeneration = -1
            throw e
        }
        // Fastest clean configuration; within 5 % of it, the longer timeout is kept for margin.
        val clean = trials.filter { it.misses == 0 }
        val fastest = clean.maxByOrNull { it.hz }
        val pick = fastest?.let { f -> clean.filter { it.hz >= f.hz * 0.95 }.maxByOrNull { it.tuning.st ?: DEFAULT_ST } } ?: SpeedTrial("", LinkTuning(DigitMode.OFF), 0.0, 0, 0)
        setTuning(pick.tuning)
        setupGeneration = -1
        log("speed_test", trials.joinToString(" · ") { "${it.label}: %.1f Hz, %d lost".format(Locale.US, it.hz, it.misses) })
        return pick.tuning
    }

    /**
     * Reads user-defined PIDs, grouped by request header (ATSH), and puts the default header
     * back afterwards. Each request was checked as read-only when the PID was saved.
     */
    suspend fun readCustom(pids: List<CustomPid>): Map<Int, Double> = if (pids.isEmpty()) emptyMap() else withAdapter {
        val out = LinkedHashMap<Int, Double>()
        var headerChanged = false
        try {
            // Default-header PIDs first, then one ATSH per module.
            for ((header, group) in pids.groupBy { it.header.uppercase() }.toSortedMap()) {
                val from = replyIdFor(header)
                if (header.isNotEmpty()) {
                    requestHeader(header).forEach { exec(it) }
                    headerChanged = true
                } else if (headerChanged) {
                    exec(functionalHeader)
                    headerChanged = false
                }
                for (p in group) {
                    val m = message(exec(p.request), from) ?: continue
                    val v = p.evaluate(m) ?: continue
                    out[p.id] = v
                    logger.log(Source.CALC, id = from, name = p.name, rawHex = m.joinToString(" ") { "%02X".format(it) }, value = "%.3f".format(Locale.US, v), unit = p.unit)
                }
            }
        } finally {
            if (headerChanged) exec(functionalHeader)
        }
        out
    }

    /** Adapter supply voltage at the OBD socket (ATRV), or null. Fast: one AT command. */
    suspend fun voltage(): Double? = withAdapter {
        // No adapter works below 5 V: a number like that has lost its first digit.
        fun volts(r: ElmResponse) = if (r.ok) VOLTS.matchEntire(r.text.trim())?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it >= 5 } else null
        volts(ask("ATRV", 1000) { volts(it) != null })
    }

    /**
     * Mode 06 misfire counters per cylinder (OBDMID A2… = cylinder 1…), or empty if the ECU
     * does not support them.
     */
    suspend fun misfireCounts(): List<MisfireCount> = withAdapter {
        val bitmap = tell("06A0")
        if (bitmap == null || bitmap.size < 6 || bitmap[0] != 0x46 || bitmap[1] != 0xA0) return@withAdapter emptyList()
        val mids = Pids.supported(0xA0, bitmap.subList(2, 6)).filter { it in 0xA2..0xAD }
        mids.flatMap { mid ->
            val m = tell("06%02X".format(mid), promised = true) ?: return@flatMap emptyList()
            MisfireAnalysis.parse(m)
        }
    }.also { c -> log("mode06_misfire", c.joinToString(" ") { "#${it.cylinder}:${it.current}/${it.average}" }) }

    /**
     * Supported IDs for a mode from its 00/20/40… bitmaps (e.g. `0600`, `0900`). Empty if the car does
     * not answer the first one. Throws if a reply cannot be read: half a list would make the app say
     * that the car lacks something.
     */
    private suspend fun supportedFor(link: ElmSession.AdapterLink, mode: Int, maxBase: Int = 0xE0, onFirst: (ElmResponse) -> Unit = {}): Set<Int> {
        val s = mutableSetOf<Int>()
        var base = 0
        while (base <= maxBase) {
            val request = "%02X%02X".format(mode, base)
            var r = link.ask(request)
            if (r.error == ElmError.NO_DATA) r = link.ask(request) // the request can be damaged too
            if (base == 0) onFirst(r)
            if (r.error?.passing == true || base > 0 && r.error != null && r.error != ElmError.NO_DATA) throw IOException("The replies are disturbed (${r.error?.text})")
            val m = message(r)
            if (m == null && r.error == null) throw IOException("The replies are disturbed")
            if (m == null || m.size < 6 || m[0] != mode + 0x40 || m[1] != base) break
            val bits = Pids.supported(base, m.subList(2, 6))
            s += bits
            if (base + 0x20 !in bits) break
            base += 0x20
        }
        return if (mode == 0x01) s else s - (0..0xE0 step 0x20).toSet()
    }

    /**
     * Every Mode 06 result (CAN) or Mode 05 O2 test (older protocols), plus Mode 09 calibration
     * IDs, CVNs, ECU name and in-use performance counts. Read-only.
     */
    suspend fun monitorReport(onProgress: (String) -> Unit = {}): MonitorTests.Report = withAdapter {
        val notes = mutableListOf<String>()
        val tests = mutableListOf<MonitorTests.Test>()
        val o2 = mutableListOf<MonitorTests.O2Test>()
        if (isCan) {
            onProgress("Mode 06: supported monitors")
            tests += readMonitors(this, { true }) { onProgress("Mode 06: ${MonitorTests.midName(it)}") }
            if (tests.isEmpty()) notes += "Mode 06: no monitors reported"
        } else {
            onProgress("Mode 05: O2 sensor tests")
            // Sensors present from PID 13 (bit 0 = B1S1 … bit 7 = B2S4).
            val present = message(ask("0113"))?.takeIf { it.size >= 3 && it[0] == 0x41 }?.get(2) ?: 0x03
            for (bit in 0 until 8) {
                if (present and (1 shl bit) == 0) continue
                val sensor = bit + 1
                // The car lists the tests it has for each sensor. If it does not, each is tried.
                val listed = tell("0500%02X".format(sensor))?.takeIf { it.size == 7 && it[0] == 0x45 && it[1] == 0 }?.let { Pids.supported(0, it.drop(3)) }
                for (tid in 0x01..0x0A) {
                    if (listed != null && tid !in listed) continue
                    tell("05%02X%02X".format(tid, sensor))?.let(MonitorTests::parse05)?.let { o2 += it }
                }
            }
            if (o2.isEmpty()) notes += "Mode 05: no O2 sensor results"
        }
        onProgress("Mode 09: vehicle information")
        val infos = supportedFor(this, 0x09, maxBase = 0)
        fun has(i: Int) = infos.isEmpty() || i in infos
        val calIds = if (has(0x04)) message(ask("0904"))?.let { MonitorTests.parseCalIds(it) } ?: emptyList() else emptyList()
        val cvns = if (has(0x06)) message(ask("0906"))?.let { MonitorTests.parseCvns(it) } ?: emptyList() else emptyList()
        val iupr = if (has(0x08)) message(ask("0908"))?.let { MonitorTests.parseIupr(it) } else null
        val name = if (has(0x0A)) message(ask("090A"))?.let { MonitorTests.parseEcuName(it) } else null
        if (calIds.isEmpty()) notes += "Mode 09: no calibration ID"
        MonitorTests.Report(tests, o2, calIds, cvns, name, iupr, notes)
    }.also { r ->
        log("mode06", r.tests.joinToString(" ") { "%02X/%02X:%s".format(it.mid, it.tid, it.outcome) })
        log("mode09", "cal ${r.calIds} cvn ${r.cvns} ecu ${r.ecuName ?: "-"} ign ${r.iupr?.ignitions ?: "-"}")
    }

    /** The ECU's own results for the monitors that [want] accepts. Empty on cars from before CAN. */
    suspend fun monitorTests(want: (Int) -> Boolean): List<MonitorTests.Test> = withAdapter { if (isCan) readMonitors(this, want) else emptyList() }
        .also { t -> log("mode06", t.joinToString(" ") { "%02X/%02X:%s".format(it.mid, it.tid, it.outcome) }) }

    private suspend fun readMonitors(link: ElmSession.AdapterLink, want: (Int) -> Boolean, onMonitor: (Int) -> Unit = {}): List<MonitorTests.Test> =
        supportedFor(link, 0x06).filter(want).sorted().flatMap { mid ->
            // Misfire monitors for cylinders the engine does not have are left out.
            if (mid in 0xA2..0xAD && mid - 0xA1 > (cylinders ?: 12)) return@flatMap emptyList()
            onMonitor(mid)
            link.tell("06%02X".format(mid), promised = true)?.let { m -> MonitorTests.parse06(m).filter { it.mid == mid } }.orEmpty()
        }

    /** The oxygen sensors this engine has. */
    suspend fun o2Sensors(): List<O2Sensors.Sensor> {
        val supported = supportedPids()
        suspend fun mask(pid: Int) = if (pid !in supported) null else withAdapter { message(ask("01%02X".format(pid)))?.takeIf { it.size >= 3 && it[0] == 0x41 }?.get(2) }
        return O2Sensors.of(supported, mask(0x13), mask(0x1D)).also { s -> log("o2_sensors", s.joinToString(" ") { "${it.name}:%02X".format(it.pid) }) }
    }

    suspend fun readiness(): Readiness? = withAdapter {
        message(ask("0101"))?.takeIf { it.size >= 6 && it[0] == 0x41 && it[1] == 0x01 }?.let { Readiness.decode(it.subList(2, 6)) }
    }.also { r -> log("readiness", r?.let { "MIL ${if (it.milOn) "on" else "off"}, ${it.dtcCount} codes, incomplete: ${it.incomplete}" } ?: "no reply") }

    suspend fun codes(): EngineCodes = withAdapter {
        val stored = readMode(this, "03", 0x43, heard)
        val pending = readMode(this, "07", 0x47, stored.codes.keys)
        val permanent = readMode(this, "0A", 0x4A, emptySet())
        val ids = heard + stored.codes.keys + pending.codes.keys + permanent.codes.keys
        // The engine is the primary ECU; without headers (K-line) everything is filed under it.
        val primary = if (ecu in ids) ecu else ids.firstOrNull() ?: ecu
        fun of(m: ModeRead, id: String) = m.codes[id].orEmpty()
        fun problem(id: String): String? = when {
            id !in stored.codes -> stored.problem ?: "no reply"
            // An ECU may lack the other two services. But a reply that could not be read is no "none".
            id !in pending.codes && pending.problem != null -> "pending codes: ${pending.problem}"
            id !in permanent.codes && permanent.problem != null -> "permanent codes: ${permanent.problem}"
            else -> null
        }
        EngineCodes(
            of(stored, primary), of(pending, primary), of(permanent, primary),
            others = (ids - primary).sorted().map { EcuCodes(it, ecuName(it), of(stored, it), of(pending, it), of(permanent, it), problem(it)) },
            // The engine itself must have answered: another ECU's reply says nothing about it.
            problem = if (!isCan || primary == ecu) problem(primary) else problem(ecu),
        )
    }.also { c ->
        log("codes", (c.problem?.let { "NOT READ ($it) " } ?: "") + "stored ${c.stored.map { it.code }} pending ${c.pending.map { it.code }} permanent ${c.permanent.map { it.code }}" +
            c.others.joinToString("") { o -> " · ${o.ecu}: ${o.problem?.let { "NOT READ ($it) " } ?: ""}${o.all.map { it.code }}" })
    }

    /** What one of the code services gave: codes by the ECU's ID ("" for all, when headers are off). */
    private class ModeRead {
        val codes = LinkedHashMap<String, List<Dtc>>()

        /** Why the last reply cannot be relied on, or null. */
        var problem: String? = null
    }

    /**
     * One service's codes from every ECU that answers. A disturbed reply is asked for again, and so is
     * one in which an ECU of [expected] is missing. On CAN an ECU without codes still answers "43 00",
     * so silence is no answer.
     */
    private suspend fun readMode(link: ElmSession.AdapterLink, mode: String, positive: Int, expected: Set<String>): ModeRead {
        val out = ModeRead()
        for (n in 1..3) {
            if (n == 3) link.setUp()
            val r = link.exec(mode)
            out.problem = if (isCan) addCan(out, r, positive) else addKLine(link, out, r, positive)
            if (out.problem == null && (n == 2 || out.codes.keys.containsAll(expected))) break
            if (r.error?.passing == false || r.error == ElmError.TIMEOUT && n == 2) break
        }
        return out
    }

    private fun addCan(out: ModeRead, r: ElmResponse, positive: Int): String? {
        if (r.error == ElmError.NO_DATA) return null
        if (r.error != null) return r.error.text
        hear(r)
        for (id in r.lines.mapNotNull { IsoTp.frame(it)?.id }.distinct()) {
            val m = IsoTp.reassemble(r.lines, id) ?: continue
            if (m[0] == positive) parseList(m.drop(1))?.let { out.codes[id] = it } // 7F: it does not have this service
        }
        return if (IsoTp.complete(r.lines)) null else "incomplete reply"
    }

    /**
     * K-line and J1850: lines of three codes, "43 A1 B1 A2 B2 A3 B3", from all ECUs together. Neither a
     * missing line nor silence (which can mean "no codes") shows by itself, so the number of stored
     * codes from 01 01 decides.
     */
    private suspend fun addKLine(link: ElmSession.AdapterLink, out: ModeRead, r: ElmResponse, positive: Int): String? {
        if (r.error != null && r.error != ElmError.NO_DATA) return r.error.text
        val lines = if (r.error != null) emptyList() else r.lines.map(::kLine)
        if (lines.any { it == null || it.size != 7 || it[0] != positive } || r.error == null && lines.isEmpty()) return "incomplete reply"
        val codes = lines.filterNotNull().flatMap { parseCodes(it.drop(1), can = false) }
        if (positive == 0x43) {
            val status = link.ask("0101")
            if (status.error?.passing == true) return "incomplete reply"
            val count = if (status.ok) status.lines.mapNotNull(::kLine).filter { it.size == 6 && it[0] == 0x41 && it[1] == 0x01 } else emptyList()
            if (count.isEmpty() && lines.isEmpty()) return "no reply"
            val expected = count.sumOf { it[2] and 0x7F }
            if (expected > codes.size) return "the car has $expected codes and sent ${codes.size}"
        }
        out.codes[""] = codes
        return null
    }

    /** Odometer (PID A6, newer cars), OBD standard (1C) and fuel type (51), where supported. */
    suspend fun vehicleInfo(): VehicleInfo {
        val sup = supportedPids()
        return withAdapter {
            suspend fun read(pid: Int): List<Int>? =
                if (pid !in sup) null else message(ask("01%02X".format(pid)))?.takeIf { it.size >= 3 && it[0] == 0x41 && it[1] == pid }?.drop(2)
            val std = read(0x1C)?.let { OBD_STANDARDS[it[0]] ?: "Code ${it[0]}" }
            val fuel = read(0x51)?.let { FUEL_TYPES[it[0]] ?: "Code ${it[0]}" }
            val odo = read(0xA6)?.takeIf { it.size >= 4 }?.let { (it[0].toLong() shl 24 or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0 }
            VehicleInfo(std, fuel, odo)
        }.also { log("vehicle_info", "standard ${it.obdStandard} · fuel ${it.fuelType} · odometer ${it.odometerKm}") }
    }

    /** Where the engine ECU listens: 7E0, or its 29-bit address. */
    val engineRequestId: String get() = if (is29) "18DA10F1" else "7E0"

    /**
     * Clears OBD-II codes (mode 04) in every ECU, or only in the one that listens on [request]. The
     * caller must have asked the user to confirm.
     */
    suspend fun clearCodes(request: String? = null): Boolean = withAdapter {
        try {
            if (request != null) requestHeader(request).forEach { exec(it) }
            // Erasing takes longer than reading: wait as long as the adapter can, about a second.
            for (c in listOf("ATAT0", "ATSTFF")) exec(c)
            message(exec("04", 5000), if (request != null) replyIdFor(request) else ecu)?.firstOrNull() == 0x44
        } finally {
            withContext(NonCancellable) {
                if (request != null) exec(functionalHeader)
                for (c in listOf("ATAT1", replyWait())) exec(c)
            }
        }
    }.also { log("clear_codes", (request ?: "all") + if (it) " cleared" else " not confirmed") }

    suspend fun freezeFrame(): FreezeFrame = freezeFrames().firstOrNull() ?: FreezeFrame(null, emptyList())

    /**
     * Every freeze frame the ECU keeps (frame 0, then 1, 2 … while a different code answers).
     * Most ECUs keep only frame 0.
     */
    suspend fun freezeFrames(maxFrames: Int = 4): List<FreezeFrame> = withAdapter {
        val out = mutableListOf<FreezeFrame>()
        for (frame in 0 until maxFrames) {
            val causeMsg = message(ask("0202%02X".format(frame)))
            val cause = causeMsg?.takeIf { it.size >= 5 && it[0] == 0x42 && it[1] == 0x02 && it[2] == frame }?.let {
                if (it[3] == 0 && it[4] == 0) null else Dtc.code(it[3], it[4])
            } ?: break
            if (out.any { it.cause == cause }) break // an ECU that ignores the frame number
            val values = mutableListOf<PidValue>()
            for (pid in Pids.LIVE) {
                val m = message(ask("02%02X%02X".format(pid, frame))) ?: continue
                if (m.size >= 4 && m[0] == 0x42 && m[1] == pid) Pids.decode(pid, m.drop(3))?.let { values += it }
            }
            out += FreezeFrame(cause, values, frame)
        }
        out
    }.also { fs ->
        log("freeze_frames", fs.joinToString(" | ") { f -> "#${f.frame} ${f.cause}: " + f.values.joinToString { v -> "${v.name} ${v.text()} ${v.unit}" } }.ifEmpty { "none" })
    }

    suspend fun vin(): String? = withAdapter {
        val r = ask("0902")
        val text = if (isCan) message(r)?.takeIf { it.size >= 3 && it[0] == 0x49 && it[1] == 0x02 }?.drop(3) else if (r.ok) kLineVin(r.lines) else null
        text?.map { it.toChar() }?.joinToString("")?.trim { it <= ' ' }?.takeIf(VIN::matches)
    }.also { log("vin", it ?: "no reply") }

    companion object {
        /** ATDPN: the number, after an A if it was found by searching. */
        private val PROTOCOL = Regex("A?[1-9A-C]", RegexOption.IGNORE_CASE)
        private val VOLTS = Regex("(\\d{1,2}\\.\\d{1,2})V?", RegexOption.IGNORE_CASE)
        private val VIN = Regex("[A-HJ-NPR-Z0-9]{17}")

        /** On K-line the VIN comes in five numbered lines of four characters, filled up with zeros in front. */
        internal fun kLineVin(lines: List<String>): List<Int>? {
            val parts = lines.mapNotNull(IsoTp::bytes).filter { it.size == 7 && it[0] == 0x49 && it[1] == 0x02 }.associate { it[2] to it.drop(3) }
            return if (parts.keys == (1..5).toSet()) (1..5).flatMap { parts.getValue(it) } else null
        }

        /**
         * Codes from a 43/47/4A reply body. On CAN the first byte is the count; older protocols
         * have no count and pad with 00 00.
         */
        fun parseCodes(body: List<Int>, can: Boolean = true): List<Dtc> {
            val pairs = if (can && body.isNotEmpty() && body.size % 2 == 1) body.drop(1) else body
            return pairs.chunked(2).filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }
                .map { Dtc(Dtc.code(it[0], it[1]), 0, Dtc.Protocol.OBD) }
        }

        /** The codes of a CAN reply, whose first byte is their number; null if that does not fit. */
        fun parseList(body: List<Int>): List<Dtc>? = parseCodes(body).takeIf { body.size % 2 == 1 && body[0] * 2 == body.size - 1 }

        /** Model year from VIN position 10 (2001–2030 cycle). */
        fun modelYear(vin: String): Int? {
            if (vin.length != 17) return null
            val codes = "123456789ABCDEFGHJKLMNPRSTVWXY"
            val i = codes.indexOf(vin[9])
            return if (i < 0) null else 2001 + i
        }

        fun maker(vin: String): String? = when (vin.take(3)) {
            "KMH" -> "Hyundai (Korea)"
            "JHM" -> "Honda (Japan)"
            "WBA" -> "BMW (Germany)"
            else -> null
        }

        fun fmt(v: Double) = "%.1f".format(Locale.US, v)


        /** Sets a request header: 29-bit IDs need the priority byte (ATCP) and the rest (ATSH) apart. */
        fun requestHeader(header: String): List<String> =
            if (header.length == 8) listOf("ATCP${header.take(2)}", "ATSH${header.drop(2)}") else listOf("ATSH$header")

        /** ELM327 protocol numbers (ATDPN). */
        val PROTOCOLS = mapOf(
            "1" to "SAE J1850 PWM", "2" to "SAE J1850 VPW", "3" to "ISO 9141-2", "4" to "ISO 14230-4 KWP (5-baud init)",
            "5" to "ISO 14230-4 KWP (fast init)", "6" to "ISO 15765-4 CAN (11-bit, 500 kbps)",
            "7" to "ISO 15765-4 CAN (29-bit, 500 kbps)", "8" to "ISO 15765-4 CAN (11-bit, 250 kbps)",
            "9" to "ISO 15765-4 CAN (29-bit, 250 kbps)", "A" to "SAE J1939 CAN", "B" to "User CAN 1", "C" to "User CAN 2",
        )

        /** Names for the OBD-II ECUs that answer functional requests. */
        fun ecuName(id: String): String = when (id.uppercase()) {
            "", "7E8", "18DAF110" -> "Engine (ECM)"
            "7E9", "18DAF118" -> "Transmission (TCM)"
            else -> "OBD-II ECU $id"
        }

        /** PID 1C: which OBD standard the car was built to. */
        val OBD_STANDARDS = mapOf(
            1 to "OBD-II (CARB)", 2 to "OBD (EPA)", 3 to "OBD and OBD-II", 4 to "OBD-I", 5 to "Not OBD compliant",
            6 to "EOBD (Europe)", 7 to "EOBD and OBD-II", 8 to "EOBD and OBD", 9 to "EOBD, OBD and OBD-II",
            10 to "JOBD (Japan)", 11 to "JOBD and OBD-II", 12 to "JOBD and EOBD", 13 to "JOBD, EOBD and OBD-II",
            17 to "EMD", 18 to "EMD+", 19 to "HD OBD-C", 20 to "HD OBD", 21 to "WWH OBD", 23 to "HD EOBD-I",
            24 to "HD EOBD-I N", 25 to "HD EOBD-II", 26 to "HD EOBD-II N", 28 to "OBDBr-1", 29 to "OBDBr-2",
            30 to "KOBD (Korea)", 31 to "IOBD I", 32 to "IOBD II", 33 to "HD EOBD-IV",
        )

        /** PID 51: fuel type. */
        val FUEL_TYPES = mapOf(
            0 to "Not available", 1 to "Petrol", 2 to "Methanol", 3 to "Ethanol", 4 to "Diesel", 5 to "LPG", 6 to "CNG",
            7 to "Propane", 8 to "Electric", 9 to "Bi-fuel petrol", 10 to "Bi-fuel methanol", 11 to "Bi-fuel ethanol",
            12 to "Bi-fuel LPG", 13 to "Bi-fuel CNG", 14 to "Bi-fuel propane", 15 to "Bi-fuel electric",
            16 to "Bi-fuel electric and combustion", 17 to "Hybrid petrol", 18 to "Hybrid ethanol", 19 to "Hybrid diesel",
            20 to "Hybrid electric", 21 to "Hybrid electric and combustion", 22 to "Hybrid regenerative", 23 to "Bi-fuel diesel",
        )

        /** The ELM327's default ATST (0x32 × 4 ms = 200 ms). */
        const val DEFAULT_ST = 0x32

        /**
         * ECUs that answered a 0100 request: distinct CAN IDs with headers on, otherwise one
         * "41 00" line per ECU. Null if nothing answered.
         */
        fun countEcus(r: ElmResponse): Int? {
            if (r.error != null) return null
            val ids = r.lines.mapNotNull { IsoTp.frame(it)?.id }.toSet()
            if (ids.isNotEmpty()) return ids.size
            return r.lines.count { it.replace(" ", "").uppercase().contains("4100") }.takeIf { it > 0 }
        }

        /** ISO-TP frames a Mode 01 reply for [chunk] takes: 7 bytes in a single frame, then 6 + 7 per frame. */
        fun framesFor(chunk: List<Int>): Int {
            val payload = 1 + chunk.sumOf { 1 + (if (it % 0x20 == 0) 4 else Pids.ALL[it]?.bytes ?: 4) }
            return if (payload <= 7) 1 else 1 + Math.ceil((payload - 6) / 7.0).toInt()
        }
    }
}
