package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.AdapterRestartedException
import io.github.gustavotm7.obd.elm.ElmError
import io.github.gustavotm7.obd.elm.ElmResponse
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.LinkLostException
import io.github.gustavotm7.obd.elm.NotConnectedException
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Result of reading or clearing codes on a module. */
data class DiagResult(
    val ok: Boolean,
    val codes: List<Dtc> = emptyList(),
    /** "KWP" or "UDS": which service answered. */
    val protocol: String? = null,
    val message: String,
    val raw: List<String> = emptyList(),
)

/**
 * Talks to diagnostic modules on CAN by their request/response IDs (e.g. 7D1/7D9), with KWP2000
 * first and UDS as the fallback, or the other way round for a module known to use UDS. Read-only
 * apart from [clearCodes], which the caller must confirm with the user. Each call takes the
 * adapter exclusively, sets the request header and a receive
 * filter on the response ID, and re-initialises the adapter afterwards. That setting up takes
 * longer than reading codes, so several modules can share one turn.
 */
class ModuleClient(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val profile: VehicleProfile,
    /** Commands that put the adapter back to normal afterwards (the detected protocol for "any car"). */
    private val restore: () -> List<String> = { profile.initCommands },
    /** On an 11-bit car, the command that switches to 29-bit frames (e.g. ATSP7); null on a 29-bit car. */
    private val switchTo29: () -> String? = { null },
) {
    /** What one identification read returned. */
    data class Ident(val label: String, val request: String, val text: String)

    /** A module to read, and the service it answered before ("KWP" or "UDS"): that one is tried first. */
    data class Target(val address: Address, val protocol: String? = null)

    /**
     * The adapter, set up for modules. [address] points it at one of them.
     *
     * It waits [timeoutHex] (ATST, 4 ms steps) for a reply, and as long after it in case more comes.
     * The wait is fixed unless [adaptive]: the adapter's own adaptive timing learns from the last
     * module, and would give up too early on a slower one that comes after it.
     */
    private inner class Turn(private val link: ElmSession.AdapterLink, private val timeoutHex: String, private val adaptive: Boolean) {
        private val normal = restore()
        private var on29 = false
        private var slow = false
        private var from = ""

        /** A command that this adapter does not know, and that is needed to reach the module. */
        var unknown: String? = null
            private set

        suspend fun setUp(c: String) {
            val r = link.set(c)
            if (!r.isOk) throw IOException("Setup failed: $c → ${r.text}")
        }

        suspend fun waitNormally() {
            link.exec(if (adaptive) "ATAT1" else "ATAT0")
            link.exec("ATST$timeoutHex")
            slow = false
        }

        /** For the rest of this module only: [address] goes back to the normal wait. */
        suspend fun waitLonger(hex: String) {
            link.exec("ATAT0")
            link.exec("ATST$hex")
            slow = true
        }

        suspend fun address(a: Address) {
            if (slow) waitNormally()
            val sw = if (a.is29 != on29) switchTo29() else null
            if (sw != null) {
                // The same bus with the other frame size: ATSP7 / ATSP9, and back to the car's own protocol.
                setUp(if (a.is29) sw else normal.last { it.startsWith("ATSP") })
                on29 = a.is29
            }
            unknown = null
            for (c in addressing(a.req, a.resp)) {
                // Without the filter some adapters hear the module all the same, and its reply says who sent it.
                if (c.startsWith("ATCRA")) { if (link.set(c).error == ElmError.UNKNOWN_COMMAND) unknown = c } else setUp(c)
            }
            from = a.resp
        }

        private fun read(r: ElmResponse) = if (r.error != null) null else IsoTp.reassemble(r.lines, from)

        /**
         * The reply's bytes (null when there was none), and its text for messages. Headers are on: each
         * line says who sent it and how long it is, so neither another ECU's reply nor half of one counts.
         */
        suspend fun message(cmd: String, timeoutMs: Long = 3000): Pair<List<Int>?, String> {
            var r = link.ask(cmd, timeoutMs) { read(it) != null }
            var msg = read(r)
            if (IsoTp.isPending(msg)) {
                // The module asked for more time than the adapter waits: ask again with the longest
                // timeout (about 1 s). Repeating a read or a code clear does no harm.
                waitLonger("FF")
                r = link.ask(cmd, timeoutMs) { read(it) != null }
                msg = read(r)
            }
            return msg to r.text.ifEmpty { r.error?.text ?: "" }
        }
    }

    private suspend fun <T> turn(timeoutHex: String = WAIT, adaptive: Boolean = false, block: suspend Turn.() -> T): T = session.evenIfRestarted {
        session.exclusive {
            try {
                Turn(this, timeoutHex, adaptive).run {
                    for (c in listOf("ATH1", "ATCAF1")) setUp(c)
                    waitNormally()
                    block()
                }
            } finally {
                // Back to the normal state (ATD clears ATCRA, ATCP, ATST and ATAT), even if the scan was stopped.
                withContext(NonCancellable) { for (c in restore()) set(c) }
            }
        }
    }

    private suspend fun <T> withModule(req: String, resp: String, timeoutHex: String = WAIT, adaptive: Boolean = false, block: suspend Turn.() -> T): T =
        turn(timeoutHex, adaptive) { address(Address(req, resp)); block() }

    /**
     * Reads the codes of several modules in one turn of the adapter. [onStart] and [onResult] are
     * called for each. A module that fails does not stop the others; a lost link does.
     */
    suspend fun readCodes(targets: List<Target>, onStart: (Address) -> Unit = {}, onResult: (Address, DiagResult) -> Unit) {
        turn {
            for (t in targets) {
                onStart(t.address)
                onResult(t.address, logged(t.address.req, "module_read") { address(t.address); readCodesHere(t.protocol) })
            }
        }
    }

    /** Part number, software version, name and VIN of several modules, in one turn of the adapter. */
    suspend fun identify(targets: List<Target>, onResult: (Address, String?, List<Ident>) -> Unit) {
        turn {
            for (t in targets) {
                val (protocol, ident) = try {
                    address(t.address)
                    identifyHere(t.address.req, t.protocol)
                } catch (e: IOException) {
                    if (fatal(e)) throw e
                    null to emptyList()
                }
                onResult(t.address, protocol, ident)
            }
        }
    }

    /** The link or the adapter's settings are gone: nothing else can be read either. */
    private fun fatal(e: Throwable) = e is LinkLostException || e is NotConnectedException || e is AdapterRestartedException || e is CancellationException

    /**
     * Sends read-only [requests] (services 21 and 22) one after the other. [onReply] gets the reply
     * to each, or null when there was none; it returns false to stop.
     */
    suspend fun readBlocks(req: String, resp: String, requests: List<String>, onReply: (String, List<Int>?) -> Boolean) {
        require(requests.all { it.take(2) in setOf("21", "22") && CommandGuard.check(it) is GuardDecision.Allowed }) { "Only reads (21, 22) are allowed" }
        // Hundreds of requests to one module: here the adapter may learn how quick it is.
        withModule(req, resp, timeoutHex = "32", adaptive = true) {
            for (r in requests) if (!onReply(r, message(r).first)) break
        }
    }

    /**
     * Sends tester present (3E 00), which changes nothing in a module. Returns the reply bytes if
     * anything answered on [resp] (positive 7E or a negative 7F 3E …), or null.
     */
    suspend fun probe(req: String, resp: String): List<Int>? = withModule(req, resp, timeoutHex = "32") {
        message("3E 00", 1500).first?.takeIf { it.firstOrNull() == 0x7E || it.firstOrNull() == 0x7F }
    }

    /** Part number, software version, VIN… whatever the module answers, KWP then UDS. */
    suspend fun identify(req: String, resp: String): Pair<String?, List<Ident>> = withModule(req, resp) { identifyHere(req, null) }

    private suspend fun Turn.identifyHere(req: String, known: String?): Pair<String?, List<Ident>> {
        val out = mutableListOf<Ident>()
        var protocol: String? = null
        suspend fun ask(service: String, ids: List<Pair<String, String>>, positive: Int, echo: Int) {
            for ((cmd, label) in ids) {
                val m = message(cmd).first ?: continue
                if (m.size > echo && m[0] == positive) {
                    protocol = service
                    out += Ident(label, cmd, text(m.drop(echo)))
                }
            }
        }
        if (known != "UDS") ask("KWP", KWP_IDS, 0x5A, 2)
        if (out.isEmpty()) ask("UDS", UDS_IDS, 0x62, 3)
        if (out.isEmpty() && known == "UDS") ask("KWP", KWP_IDS, 0x5A, 2)
        logger.log(Source.DIAG, id = req, name = "identify", rawHex = out.joinToString(" | ") { "${it.label}: ${it.text}" }, value = protocol ?: "")
        return protocol to out
    }

    suspend fun readCodes(req: String, resp: String, tag: String): DiagResult = logged(req, "${tag}_read") {
        withModule(req, resp) { readCodesHere(null) }
    }

    /**
     * KWP2000 18, then UDS 19 02; the other way round for a module that answered UDS before. A module
     * that said nothing is asked once more with a longer wait, before it counts as not read.
     */
    private suspend fun Turn.readCodesHere(known: String?): DiagResult {
        val raw = mutableListOf<String>()
        val refusals = LinkedHashMap<String, String>()
        for (patient in listOf(false, true)) {
            if (patient) waitLonger(LONG_WAIT)
            var refused = false
            for (service in if (known == "UDS") listOf("UDS", "KWP") else listOf("KWP", "UDS")) {
                val (msg, text) = message(if (service == "KWP") "18 00 FF 00" else "19 02 FF")
                raw += text
                val codes = if (service == "KWP") Dtc.parseKwp(msg ?: emptyList()) else Dtc.parseUds(msg ?: emptyList())
                if (codes != null) return DiagResult(true, codes, service, if (codes.isEmpty()) "No codes stored" else "${codes.size} code(s)", raw)
                refusals[service] = describe(msg, text)
                refused = refused || msg?.firstOrNull() == 0x7F
            }
            if (refused) break
        }
        unknown?.let { return DiagResult(false, message = "this adapter cannot reach it (it has no ${it.take(5)})", raw = raw) }
        return DiagResult(false, message = "No valid reply. " + refusals.entries.joinToString(" · ") { (service, why) -> "$service: $why" }, raw = raw)
    }

    /** Erases the module's codes. The caller must have asked the user to confirm. */
    suspend fun clearCodes(req: String, resp: String, tag: String): DiagResult = logged(req, "${tag}_clear") {
        withModule(req, resp, LONG_WAIT) {
            val (kwpMsg, kwpText) = message("14 FF 00")
            if (kwpMsg?.firstOrNull() == 0x54) return@withModule DiagResult(true, protocol = "KWP", message = "Codes cleared", raw = listOf(kwpText))
            val (udsMsg, udsText) = message("14 FF FF FF")
            if (udsMsg?.firstOrNull() == 0x54) return@withModule DiagResult(true, protocol = "UDS", message = "Codes cleared", raw = listOf(kwpText, udsText))
            DiagResult(false, message = "Clear not confirmed. KWP: ${describe(kwpMsg, kwpText)} · UDS: ${describe(udsMsg, udsText)}", raw = listOf(kwpText, udsText))
        }
    }

    private suspend fun logged(req: String, name: String, block: suspend () -> DiagResult): DiagResult {
        val result = try {
            block()
        } catch (e: Exception) {
            if (fatal(e)) throw e
            DiagResult(false, message = e.message ?: e.javaClass.simpleName)
        }
        logger.log(
            Source.DIAG, id = req, name = name,
            rawHex = result.raw.joinToString(" | "),
            value = (if (result.ok) "" else "FAILED ") + result.message + result.codes.joinToString("") { " ${it.code}/${it.statusHex}" },
        )
        return result
    }

    private fun describe(msg: List<Int>?, text: String): String = when {
        msg != null && msg.firstOrNull() == 0x7F && msg.size >= 3 -> when (msg[2]) {
            // A security gateway (many 2018+ cars) or a module that needs unlocking says no.
            0x33 -> "refused: security access denied (gateway or locked module)"
            0x22 -> "refused: conditions not correct (engine running? gateway?)"
            0x7F, 0x11 -> "service not supported"
            else -> "negative reply %02X".format(msg[2])
        }
        else -> text.ifEmpty { "no reply" }
    }

    companion object {
        /** 100 ms. A module has 50 ms to answer, or to ask for more time (ISO 15765, ISO 14229). */
        private const val WAIT = "19"

        /** 400 ms: for a module that is slower than it may be, and for clearing. */
        private const val LONG_WAIT = "64"

        /**
         * Adapter commands that address one module: 11-bit IDs directly; 29-bit IDs
         * (18DAxxF1 / 18DAF1xx) with the priority byte set separately (ATCP), as the ELM327 needs.
         */
        fun addressing(req: String, resp: String): List<String> =
            ObdService.requestHeader(req) + "ATCRA$resp"

        /** KWP2000 readEcuIdentification options (Hyundai answers a subset). */
        val KWP_IDS = listOf(
            "1A 87" to "Part number",
            "1A 88" to "Software / calibration",
            "1A 89" to "Software version",
            "1A 90" to "VIN",
        )

        /** UDS readDataByIdentifier, standard ISO 14229 identifiers. */
        val UDS_IDS = listOf(
            "22 F1 87" to "Part number",
            "22 F1 89" to "Software version",
            "22 F1 90" to "VIN",
            "22 F1 97" to "System name",
        )

        /** Printable ASCII as text, anything else as hex. */
        fun text(bytes: List<Int>): String {
            val printable = bytes.filter { it != 0x00 && it != 0xFF }
            return if (printable.isNotEmpty() && printable.all { it in 0x20..0x7E }) {
                printable.map { it.toChar() }.joinToString("").trim()
            } else {
                bytes.joinToString(" ") { "%02X".format(it) }
            }
        }
    }
}
