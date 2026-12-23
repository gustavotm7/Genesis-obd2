package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.can.LineBuffer
import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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

    val address: Address get() = Address(req, resp)

    /** Engine and transmission: they answer OBD-II too, so their codes do not depend on this read. */
    val obdEcu: Boolean get() = req in setOf("7E0", "7E1", "18DA10F1", "18DA18F1")
}

/** Where a scan is, for the progress line. */
data class ScanProgress(val phase: Phase, val done: Int, val total: Int, val found: Int) {
    enum class Phase { LISTENING, PROBING, READING }

    fun text(): String = when (phase) {
        Phase.LISTENING -> "Listening to the bus so no address in use is probed…"
        Phase.PROBING -> "Probing address $done of $total · $found module(s) found"
        Phase.READING -> "Reading module $done of $total"
    }

    val fraction: Float get() = if (total == 0) 0f else done.toFloat() / total
}

/** How the last scan went, for the screen. */
data class ScanSummary(
    val mode: String,
    val probed: Int,
    val vin: String?,
    val brand: Brand,
    val notes: List<String>,
)

/**
 * Finds diagnostic modules and reads their identification and codes. Read-only.
 *
 * - With a saved module list for the car's VIN ([ModuleStore]), only the chosen modules are read:
 *   no probing, a few seconds.
 * - Otherwise a quick scan probes the ranges the car's maker uses; a full scan probes every
 *   11-bit pair (and 29-bit ones when asked or on a 29-bit car), about a minute, once per car.
 *
 * Probing sends tester present (3E 00), which changes nothing in a module; a reply from the
 * module's response ID means it is there. The adapter is taken in batches of [BATCH] addresses,
 * so the rest of the app keeps working during a long scan.
 */
class ModuleScanner(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val profile: VehicleProfile,
    /** Commands that put the adapter back to normal (the detected protocol for "any car"). */
    private val restore: () -> List<String> = { profile.initCommands },
    /** (CAN, 29-bit) for the connected car. */
    private val bus: () -> Pair<Boolean, Boolean> = { profile.can to false },
    /** The ELM327 protocol number in use (6 = CAN 11-bit 500k …), to reach 29-bit modules on an 11-bit car. */
    private val protocol: () -> String? = { profile.initCommands.firstOrNull { it.startsWith("ATSP") }?.removePrefix("ATSP") },
    /** The car's VIN, to pick the maker's ranges and the saved module list. */
    private val vinSource: suspend () -> String? = { null },
    val store: ModuleStore? = null,
) {
    /** ATSP7 / ATSP9 to send 29-bit frames on an 11-bit car (same bit rate), or null. */
    private fun switchTo29(): String? {
        if (bus().second) return null
        return when (protocol()) { "6" -> "ATSP7"; "8" -> "ATSP9"; else -> null }
    }

    internal val client = ModuleClient(session, logger, profile, restore, ::switchTo29)

    @Volatile var lastSummary: ScanSummary? = null
        private set

    /** The Hyundai ranges (kept for the BK2 tests): 11-bit request IDs, never a broadcast ID. */
    fun candidates(broadcastIds: Set<String> = emptySet()): List<String> =
        ScanPlan.quick(Brand.HYUNDAI_KIA, broadcastIds, include29 = false).map { it.req }

    /**
     * Scans and returns the modules found, as [onModule] reports them one by one.
     * [full] probes every address (and records the list for the car); [include29] adds the
     * 29-bit range (null = only on a 29-bit car). [everyKnownModule] also reads the modules the user
     * unticked for routine scans, for an inspection that must not leave anything out.
     */
    suspend fun scan(
        broadcastIds: Set<String> = emptySet(),
        readCodes: Boolean = true,
        full: Boolean = false,
        include29: Boolean? = null,
        everyKnownModule: Boolean = false,
        onProgress: (ScanProgress) -> Unit = {},
        onModule: (ModuleInfo) -> Unit = {},
    ): List<ModuleInfo> {
        lastSummary = null
        // The VIN read comes first: on "any car" it is also what detects the protocol.
        val vin = runCatching { vinSource() }.getOrNull()
        val (can, is29) = bus()
        val brand = ScanPlan.brandFor(Makes.brand(vin), profile)
        if (!can) {
            lastSummary = ScanSummary("none", 0, vin, brand, listOf(
                "This car does not use CAN for OBD-II (K-line / J1850): the app reads its OBD-II codes; other modules use " +
                    "maker-specific protocols this adapter cannot reach.",
            ))
            return emptyList()
        }
        val saved = store?.load(vin)
        val chosen = saved?.modules?.filter { it.selected || everyKnownModule }
        val notes = mutableListOf<String>()
        val with29 = include29 ?: is29
        val busy = broadcastIds.toMutableSet()

        val targets: List<Address>
        val mode: String
        if (!full && chosen != null && saved.modules.isNotEmpty()) {
            targets = chosen.map { it.address }
            mode = "saved"
            if (chosen.size < saved.modules.size) notes += "${saved.modules.size - chosen.size} module(s) left out by your choice"
        } else {
            if (full) {
                onProgress(ScanProgress(ScanProgress.Phase.LISTENING, 0, 0, 0))
                busy += runCatching { listen() }.getOrDefault(emptySet())
            }
            val plan = (if (full) ScanPlan.full(brand, busy, with29) else ScanPlan.quick(brand, busy, with29))
                // A 29-bit car's modules use 29-bit IDs; 29-bit probes on an 11-bit car need the protocol switch.
                .filter { if (is29) it.is29 else !it.is29 || switchTo29() != null }
            mode = if (full) "full" else "quick"
            logger.log(Source.SYS, name = "module_scan_start", rawHex = "$mode ${brand.name}", value = plan.size.toString(), unit = "addresses")
            targets = sweep(plan) { d, t, n -> onProgress(ScanProgress(ScanProgress.Phase.PROBING, d, t, n)) }
        }

        val found = mutableListOf<ModuleInfo>()
        targets.forEachIndexed { i, a ->
            currentCoroutineContext().ensureActive()
            onProgress(ScanProgress(ScanProgress.Phase.READING, i + 1, targets.size, found.size))
            val (protocol, ident, codes) = runCatching { client.inspect(a.req, a.resp, readCodes) }
                .getOrElse { Triple(null, emptyList(), DiagResult(false, message = it.message ?: "no reply")) }
            if (mode == "saved" && ident.isEmpty() && codes?.ok != true) notes += "${saved?.modules?.firstOrNull { it.address == a }?.name ?: a.req}: no answer this time"
            val (name, src) = nameFor(a, ident, brand)
            val m = ModuleInfo(a.req, a.resp, name, src, protocol ?: codes?.protocol, ident, codes)
            found += m
            onModule(m)
        }
        if (mode != "saved") store?.merge(vin, found, full)
        lastSummary = ScanSummary(mode, if (mode == "saved") 0 else targets.size, vin, brand, notes)
        logger.log(Source.SYS, name = "module_scan_done", rawHex = found.joinToString(" ") { "${it.req}:${it.name}" }, value = found.size.toString(), unit = "modules")
        return found
    }

    /**
     * Probes [plan] with tester present and returns the addresses that answered. Takes the
     * adapter [BATCH] addresses at a time and checks for cancellation between them.
     */
    private suspend fun sweep(plan: List<Address>, onProgress: (Int, Int, Int) -> Unit): List<Address> {
        val found = mutableListOf<Address>()
        var done = 0
        for (batch in plan.chunked(BATCH)) {
            currentCoroutineContext().ensureActive()
            session.exclusive {
                try {
                    // Headers off, auto formatting on, a 100 ms answer window (UDS/KWP modules answer within 50 ms).
                    for (c in listOf("ATH0", "ATCAF1", "ATST19")) exec(c)
                    var cp: String? = null
                    var on29 = false
                    for (a in batch) {
                        val sw = switchTo29()
                        if (sw != null && a.is29 != on29) {
                            // Switch between 11-bit and 29-bit frames on the same bus.
                            exec(if (a.is29) sw else "ATSP" + protocol())
                            on29 = a.is29
                            cp = null
                        }
                        for (c in ModuleClient.addressing(a.req, a.resp)) {
                            if (c.startsWith("ATCP")) {
                                if (c == cp) continue // priority byte already set
                                cp = c
                            }
                            exec(c)
                        }
                        val r = exec("3E00", 1000)
                        val m = if (r.error == null) IsoTp.reassemble(r.lines) else null
                        if (m?.firstOrNull() == 0x7E || m?.firstOrNull() == 0x7F) found += a
                        done++
                        onProgress(done, plan.size, found.size)
                    }
                } finally {
                    withContext(NonCancellable) { for (c in restore()) exec(c) }
                }
            }
        }
        return found
    }

    /**
     * Listens to the bus briefly (unfiltered ATMA bursts) and returns the 11-bit IDs in normal
     * use, so the full scan never sends a probe with an ID that carries real traffic.
     */
    private suspend fun listen(bursts: Int = 6, burstMs: Long = 400): Set<String> {
        val seen = mutableSetOf<String>()
        repeat(bursts) {
            session.exclusive {
                var monitoring = false
                try {
                    for (c in restore() + listOf("ATH1", "ATCAF0")) exec(c)
                    val lines = LineBuffer { line ->
                        ElmParser.parseFrame(line)?.let { seen += it.id.uppercase() }
                    }
                    monitoring = true
                    writeRaw("ATMA\r")
                    if (readUntilPrompt(burstMs, lines::feed) == null) {
                        writeRaw("X") // one character, no CR, stops monitoring
                        if (readUntilPrompt(2500, lines::feed) == null) {
                            writeRaw("X")
                            readUntilPrompt(2500, lines::feed)
                        }
                    }
                    monitoring = false
                    lines.flush()
                } finally {
                    withContext(NonCancellable) {
                        if (monitoring) {
                            // Stopped mid-window: end the monitor before anything else is sent.
                            writeRaw("X")
                            readUntilPrompt(2500)
                        }
                        for (c in restore()) exec(c)
                    }
                }
            }
        }
        logger.log(Source.SYS, name = "scan_listen", rawHex = seen.sorted().joinToString(" "), value = seen.size.toString(), unit = "ids")
        return seen
    }

    suspend fun readCodes(m: ModuleInfo) = client.readCodes(m.req, m.resp, "module")

    /** Erases one module's codes. The caller must have asked the user to confirm. */
    suspend fun clearCodes(m: ModuleInfo) = client.clearCodes(m.req, m.resp, "module")

    /** Name from the profile, the standard addresses, the module's own name (F197), the maker table, the part number. */
    fun nameFor(a: Address, ident: List<ModuleClient.Ident>, brand: Brand): Pair<String, NameSource> {
        val part = ident.firstOrNull { it.label == "Part number" }?.text
        val (n, src) = nameFor(a.req, part)
        if (src == NameSource.CONFIRMED || src == NameSource.STANDARD) return n to src
        ident.firstOrNull { it.label == "System name" }?.text?.takeIf { it.isNotBlank() && it.any(Char::isLetter) }?.let { return it to NameSource.STANDARD }
        if (src == NameSource.LIKELY) return n to src
        ScanPlan.likelyName(brand, a)?.let { return it to NameSource.LIKELY }
        return "Module ${a.req}" to NameSource.UNKNOWN
    }

    fun nameFor(req: String, partNumber: String?): Pair<String, NameSource> {
        if (req == profile.absRequestId) return "ABS / ESC" to NameSource.CONFIRMED
        when (req) {
            "7E0", "18DA10F1" -> return "Engine (ECM)" to NameSource.STANDARD
            "7E1", "18DA18F1" -> return "Transmission (TCM)" to NameSource.STANDARD
        }
        partGroup(partNumber)?.let { return it to NameSource.LIKELY }
        return "Unknown module" to NameSource.UNKNOWN
    }

    companion object {
        /** Addresses per adapter turn during probing; the rest of the app gets the adapter in between. */
        const val BATCH = 12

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
