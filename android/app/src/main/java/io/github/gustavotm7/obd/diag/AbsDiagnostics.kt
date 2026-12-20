package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile

/** Result of reading or clearing codes on the ABS/ESC module. */
data class DiagResult(
    val ok: Boolean,
    val codes: List<Dtc> = emptyList(),
    /** "KWP" or "UDS": which service answered. */
    val protocol: String? = null,
    val message: String,
    val raw: List<String> = emptyList(),
)

/**
 * Reads and clears codes on the ABS/ESC module (Genesis: request 7D1, response 7D9).
 * KWP2000 first (confirmed on the car), UDS as the fallback.
 * Runs with exclusive use of the adapter, so it can be called between wheel-monitor windows;
 * afterwards the adapter is re-initialised, and the monitor redoes its own filter setup.
 */
class AbsDiagnostics(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val profile: VehicleProfile,
) {
    private val req = profile.absRequestId ?: "7D1"
    private val resp = profile.absResponseId ?: "7D9"

    suspend fun readCodes(): DiagResult = run("read") {
        val kwp = request("18 00 FF 00")
        val kwpMsg = IsoTp.reassemble(kwp.first)
        Dtc.parseKwp(kwpMsg ?: emptyList())?.let {
            return@run DiagResult(true, it, "KWP", if (it.isEmpty()) "No codes stored" else "${it.size} code(s)", kwp.first)
        }
        val uds = request("19 02 FF")
        val udsMsg = IsoTp.reassemble(uds.first)
        Dtc.parseUds(udsMsg ?: emptyList())?.let {
            return@run DiagResult(true, it, "UDS", if (it.isEmpty()) "No codes stored" else "${it.size} code(s)", kwp.first + uds.first)
        }
        DiagResult(false, message = "No valid reply. KWP: ${describe(kwp)} · UDS: ${describe(uds)}", raw = kwp.first + uds.first)
    }

    /** Erases the module's codes. The caller must have asked the user to confirm. */
    suspend fun clearCodes(): DiagResult = run("clear") {
        val kwp = request("14 FF 00")
        if (IsoTp.reassemble(kwp.first)?.firstOrNull() == 0x54) {
            return@run DiagResult(true, protocol = "KWP", message = "Codes cleared", raw = kwp.first)
        }
        val uds = request("14 FF FF FF")
        if (IsoTp.reassemble(uds.first)?.firstOrNull() == 0x54) {
            return@run DiagResult(true, protocol = "UDS", message = "Codes cleared", raw = kwp.first + uds.first)
        }
        DiagResult(false, message = "Clear not confirmed. KWP: ${describe(kwp)} · UDS: ${describe(uds)}", raw = kwp.first + uds.first)
    }

    private var link: ElmSession.AdapterLink? = null

    private suspend fun request(cmd: String): Pair<List<String>, String?> {
        val r = link!!.exec(cmd, 3000)
        return r.lines to r.error?.text
    }

    private fun describe(r: Pair<List<String>, String?>): String {
        val msg = IsoTp.reassemble(r.first)
        return when {
            msg != null && msg.firstOrNull() == 0x7F && msg.size >= 3 -> "negative reply %02X".format(msg[2])
            r.second != null -> r.second!!
            else -> r.first.joinToString(" | ").ifEmpty { "no reply" }
        }
    }

    val supported = profile.absRequestId != null

    private suspend fun run(what: String, block: suspend () -> DiagResult): DiagResult {
        if (!supported) return DiagResult(false, message = "No ABS module address for ${profile.displayName} yet")
        val result = try {
            session.exclusive {
                link = this
                try {
                    for (c in listOf("ATH0", "ATCAF1", "ATSH$req", "ATCRA$resp")) {
                        val r = exec(c)
                        if (!r.isOk) return@exclusive DiagResult(false, message = "Setup failed: $c → ${r.text}")
                    }
                    val out = block()
                    for (c in profile.initCommands) exec(c) // back to the normal state
                    out
                } finally {
                    link = null
                }
            }
        } catch (e: Exception) {
            DiagResult(false, message = e.message ?: e.javaClass.simpleName)
        }
        logger.log(
            Source.DIAG, id = req, name = "abs_$what",
            rawHex = result.raw.joinToString(" | "),
            value = (if (result.ok) "" else "FAILED ") + result.message +
                result.codes.joinToString("") { " ${it.code}/${it.statusHex}" },
        )
        return result
    }
}
