package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.vehicles.VehicleProfile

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
 * Reads and clears codes on the ABS/ESC module (Genesis: request 7D1, response 7D9), KWP2000
 * first (confirmed on the car), UDS as the fallback. See [ModuleClient].
 */
class AbsDiagnostics(
    session: ElmSession,
    logger: SessionLogger,
    private val profile: VehicleProfile,
) {
    private val client = ModuleClient(session, logger, profile)
    private val req = profile.absRequestId ?: "7D1"
    private val resp = profile.absResponseId ?: "7D9"

    val supported = profile.absRequestId != null

    suspend fun readCodes(): DiagResult =
        if (!supported) DiagResult(false, message = "No ABS module address for ${profile.displayName} yet")
        else client.readCodes(req, resp, "abs")

    /** Erases the module's codes. The caller must have asked the user to confirm. */
    suspend fun clearCodes(): DiagResult =
        if (!supported) DiagResult(false, message = "No ABS module address for ${profile.displayName} yet")
        else client.clearCodes(req, resp, "abs")
}
