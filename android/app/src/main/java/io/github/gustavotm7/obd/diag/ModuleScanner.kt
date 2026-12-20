package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile

/** How sure the app is about a module's name. */
enum class NameSource { CONFIRMED, STANDARD, LIKELY, UNKNOWN }

data class ModuleInfo(
    val req: String,
    val resp: String,
    val name: String,
    val nameSource: NameSource,
    val protocol: String?,
    val ident: List<ModuleClient.Ident>,
    val codes: DiagResult?,
) {
    val partNumber: String? get() = ident.firstOrNull { it.label == "Part number" }?.text
}

/**
 * Finds every diagnostic module on 11-bit CAN and reads its identification and codes. Read-only.
 *
 * Each candidate request ID gets tester present (3E 00), which changes nothing in a module; any
 * reply on request + 8 means a module is there. Candidates are the 7xx diagnostic ranges Hyundai
 * uses. IDs heard as normal broadcast traffic (passed in [broadcastIds]) are never sent to, so a
 * probe can never look like a real message on the bus.
 */
class ModuleScanner(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val profile: VehicleProfile,
) {
    private val client = ModuleClient(session, logger, profile)

    fun candidates(broadcastIds: Set<String> = emptySet()): List<String> {
        val bases = listOf(0x7A0, 0x7B0, 0x7C0, 0x7D0, 0x7E0, 0x770)
        val all = bases.flatMap { b -> (0 until 8).map { "%03X".format(b + it) } }
        val busy = broadcastIds.map { it.uppercase() }.toSet()
        // Skip a candidate if either its request or its response ID is broadcast traffic.
        return all.filter { it !in busy && "%03X".format(it.toInt(16) + 8) !in busy }
    }

    suspend fun scan(
        broadcastIds: Set<String> = emptySet(),
        readCodes: Boolean = true,
        onProgress: (done: Int, total: Int, found: Int) -> Unit = { _, _, _ -> },
    ): List<ModuleInfo> {
        val cands = candidates(broadcastIds)
        val found = mutableListOf<ModuleInfo>()
        logger.log(Source.SYS, name = "module_scan_start", value = cands.size.toString(), unit = "addresses")
        cands.forEachIndexed { i, req ->
            val resp = "%03X".format(req.toInt(16) + 8)
            val reply = runCatching { client.probe(req, resp) }.getOrNull()
            if (reply != null) {
                val (protocol, ident) = runCatching { client.identify(req, resp) }.getOrDefault(null to emptyList())
                val codes = if (readCodes) client.readCodes(req, resp, "module") else null
                val (name, src) = nameFor(req, ident.firstOrNull { it.label == "Part number" }?.text)
                found += ModuleInfo(req, resp, name, src, protocol ?: codes?.protocol, ident, codes)
            }
            onProgress(i + 1, cands.size, found.size)
        }
        logger.log(Source.SYS, name = "module_scan_done", rawHex = found.joinToString(" ") { "${it.req}:${it.name}" }, value = found.size.toString(), unit = "modules")
        return found
    }

    suspend fun readCodes(m: ModuleInfo) = client.readCodes(m.req, m.resp, "module")

    /** Erases one module's codes. The caller must have asked the user to confirm. */
    suspend fun clearCodes(m: ModuleInfo) = client.clearCodes(m.req, m.resp, "module")

    fun nameFor(req: String, partNumber: String?): Pair<String, NameSource> {
        if (req == profile.absRequestId) return "ABS / ESC" to NameSource.CONFIRMED
        when (req) {
            "7E0" -> return "Engine (ECM)" to NameSource.STANDARD
            "7E1" -> return "Transmission (TCM)" to NameSource.STANDARD
        }
        partGroup(partNumber)?.let { return it to NameSource.LIKELY }
        return "Unknown module" to NameSource.UNKNOWN
    }

    companion object {
        /**
         * Hyundai/Kia part numbers start with a 5-digit group that names the part family. Only
         * well-known groups are listed; the result is shown as "likely".
         */
        private val GROUPS = listOf(
            "391" to "Engine (ECM)",
            "95440" to "Transmission (TCM)",
            "95400" to "Body control (BCM)",
            "58920" to "ABS / ESC",
            "95910" to "Airbag (SRS)",
            "940" to "Instrument cluster",
            "563" to "Power steering",
            "97250" to "Climate control",
        )

        fun partGroup(partNumber: String?): String? {
            val p = partNumber?.filter { it.isLetterOrDigit() } ?: return null
            return GROUPS.firstOrNull { p.startsWith(it.first) }?.second
        }
    }
}
