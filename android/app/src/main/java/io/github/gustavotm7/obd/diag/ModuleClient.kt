package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Talks to one diagnostic module on 11-bit CAN by its request/response IDs (e.g. 7D1/7D9), with
 * KWP2000 first and UDS as the fallback. Read-only apart from [clearCodes], which the caller
 * must confirm with the user. Each call takes the adapter exclusively, sets headers off, CAN
 * auto formatting on, the request header and a receive filter on the response ID, and
 * re-initialises the adapter afterwards.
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

    private suspend fun <T> withModule(
        req: String,
        resp: String,
        timeoutHex: String? = null,
        block: suspend ElmSession.AdapterLink.() -> T,
    ): T = session.exclusive {
        try {
            val setup = listOf("ATH0", "ATCAF1") + listOfNotNull(if (req.length == 8) switchTo29() else null) +
                addressing(req, resp) + listOfNotNull(timeoutHex?.let { "ATST$it" })
            for (c in setup) {
                val r = exec(c)
                if (!r.isOk) throw IOException("Setup failed: $c → ${r.text}")
            }
            block()
        } finally {
            // Back to the normal state (clears ATCRA, ATCP, ATST), even if the scan was stopped.
            withContext(NonCancellable) { for (c in restore()) exec(c) }
        }
    }

    /**
     * Identification, then codes, in one adapter setup (instead of one setup each), for scans.
     * Read-only.
     */
    suspend fun inspect(req: String, resp: String, readCodes: Boolean): Triple<String?, List<Ident>, DiagResult?> = withModule(req, resp) {
        val (protocol, ident) = identifyHere(req)
        val codes = if (readCodes) logged(req, "module_read") { readCodesHere() } else null
        Triple(protocol ?: codes?.protocol, ident, codes)
    }

    private suspend fun ElmSession.AdapterLink.message(cmd: String, timeoutMs: Long = 3000): Pair<List<Int>?, String> {
        var r = exec(cmd, timeoutMs)
        var msg = if (r.error != null) null else IsoTp.reassemble(r.lines)
        if (IsoTp.isPending(msg)) {
            // The module asked for more time than the adapter waits: ask again with the longest
            // timeout (about 1 s). Repeating a read or a code clear does no harm.
            exec("ATSTFF")
            r = exec(cmd, timeoutMs)
            msg = if (r.error != null) null else IsoTp.reassemble(r.lines)
        }
        return msg to r.text.ifEmpty { r.error?.text ?: "" }
    }

    /**
     * Sends read-only [requests] (services 21 and 22) one after the other. [onReply] gets the reply
     * to each, or null when there was none; it returns false to stop.
     */
    suspend fun readBlocks(req: String, resp: String, requests: List<String>, onReply: (String, List<Int>?) -> Boolean) {
        require(requests.all { it.take(2) in setOf("21", "22") && CommandGuard.check(it) is GuardDecision.Allowed }) { "Only reads (21, 22) are allowed" }
        withModule(req, resp) {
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
    suspend fun identify(req: String, resp: String): Pair<String?, List<Ident>> = withModule(req, resp) { identifyHere(req) }

    private suspend fun ElmSession.AdapterLink.identifyHere(req: String): Pair<String?, List<Ident>> {
        val out = mutableListOf<Ident>()
        var protocol: String? = null
        for ((cmd, label) in KWP_IDS) {
            val (m, _) = message(cmd)
            if (m != null && m.size > 2 && m[0] == 0x5A) {
                protocol = "KWP"
                out += Ident(label, cmd, text(m.drop(2)))
            }
        }
        if (out.isEmpty()) {
            for ((cmd, label) in UDS_IDS) {
                val (m, _) = message(cmd)
                if (m != null && m.size > 3 && m[0] == 0x62) {
                    protocol = "UDS"
                    out += Ident(label, cmd, text(m.drop(3)))
                }
            }
        }
        logger.log(Source.DIAG, id = req, name = "identify", rawHex = out.joinToString(" | ") { "${it.label}: ${it.text}" }, value = protocol ?: "")
        return protocol to out
    }

    suspend fun readCodes(req: String, resp: String, tag: String): DiagResult = logged(req, "${tag}_read") {
        withModule(req, resp) { readCodesHere() }
    }

    private suspend fun ElmSession.AdapterLink.readCodesHere(): DiagResult {
        val (kwpMsg, kwpText) = message("18 00 FF 00")
        Dtc.parseKwp(kwpMsg ?: emptyList())?.let {
            return DiagResult(true, it, "KWP", if (it.isEmpty()) "No codes stored" else "${it.size} code(s)", listOf(kwpText))
        }
        val (udsMsg, udsText) = message("19 02 FF")
        Dtc.parseUds(udsMsg ?: emptyList())?.let {
            return DiagResult(true, it, "UDS", if (it.isEmpty()) "No codes stored" else "${it.size} code(s)", listOf(kwpText, udsText))
        }
        return DiagResult(false, message = "No valid reply. KWP: ${describe(kwpMsg, kwpText)} · UDS: ${describe(udsMsg, udsText)}", raw = listOf(kwpText, udsText))
    }

    /** Erases the module's codes. The caller must have asked the user to confirm. */
    suspend fun clearCodes(req: String, resp: String, tag: String): DiagResult = logged(req, "${tag}_clear") {
        withModule(req, resp) {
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
