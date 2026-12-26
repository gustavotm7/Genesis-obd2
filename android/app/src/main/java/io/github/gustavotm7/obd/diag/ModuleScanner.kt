package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.can.LineBuffer
import io.github.gustavotm7.obd.elm.ElmError
import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
import kotlinx.coroutines.CancellationException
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
    /** The module was asked who it is (part number, VIN …), even if it did not say. */
    val identified: Boolean = ident.isNotEmpty(),
    /** When the codes were read. */
    val readAt: Long = 0,
) {
    val partNumber: String? get() = ident.firstOrNull { it.label == "Part number" }?.text

    val address: Address get() = Address(req, resp)
}

/** Where a scan is. [fraction] covers the whole scan. */
data class ScanProgress(val phase: Phase, val done: Int, val total: Int, val fraction: Float) {
    enum class Phase { LISTENING, PROBING, READING, NAMING }

    fun text(): String = when (phase) {
        Phase.LISTENING -> "Listening to the bus"
        Phase.PROBING -> "Looking for ECUs, $done of $total"
        Phase.READING -> "Reading codes, $done of $total"
        Phase.NAMING -> "Reading part numbers"
    }
}

/** How the last scan went, for the screen. */
data class ScanSummary(
    /** "saved" (the known list), "quick" or "full" (searched), "picked" (only the chosen ECUs), "none" (no CAN). */
    val mode: String,
    val probed: Int,
    val vin: String?,
    val brand: Brand,
    val notes: List<String> = emptyList(),
    /** Chosen kinds of ECU that did not answer at their usual places. */
    val absent: Set<EcuKind> = emptySet(),
)

/**
 * Finds diagnostic modules and reads their codes. Read-only.
 *
 * - Chosen ECUs only ([Pick]): straight to them, whether or not the car was ever searched.
 * - With a saved module list for the car's VIN ([ModuleStore]), only those modules are read:
 *   no probing, a few seconds.
 * - Otherwise a quick scan probes the ranges the car's maker uses, starting with the usual places
 *   of ABS, airbag and so on; a full scan probes every 11-bit pair (and 29-bit ones when asked or
 *   on a 29-bit car), about a minute, once per car.
 *
 * Probing sends tester present (3E 00), which changes nothing in a module; a reply from the
 * module's response ID means it is there. The adapter is taken for a few modules at a time, so
 * the rest of the app keeps working during a long scan.
 */
class ModuleScanner(
    private val session: ElmSession,
    private val logger: SessionLogger,
    /** The car, as far as it is known; changes when its VIN is read. */
    @Volatile var profile: VehicleProfile,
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
    /** Only these: modules whose address is known, and kinds of ECU to look for at their usual places. */
    data class Pick(val modules: List<Address> = emptyList(), val kinds: Set<EcuKind> = emptySet())

    /** ATSP7 / ATSP9 to send 29-bit frames on an 11-bit car (same bit rate), or null. */
    private fun switchTo29(): String? {
        if (bus().second) return null
        return when (protocol()) { "6" -> "ATSP7"; "8" -> "ATSP9"; else -> null }
    }

    internal val client = ModuleClient(session, logger, profile, restore, ::switchTo29)

    @Volatile var lastSummary: ScanSummary? = null
        private set

    /** An addressing command that this adapter does not know, met in the running scan. */
    private var unknown: String? = null

    /** The Hyundai ranges: 11-bit request IDs, never a broadcast ID. */
    fun candidates(broadcastIds: Set<String> = emptySet()): List<String> =
        ScanPlan.quick(Brand.HYUNDAI_KIA, broadcastIds, include29 = false).map { it.req }

    /**
     * Reads the modules' codes and returns the modules, which [onModule] also gets one by one (again
     * when a name becomes known). [full] probes every address and records the list for the car;
     * [include29] adds the 29-bit range (null = only on a 29-bit car). [everyKnownModule] also reads
     * the modules the user unticked for routine scans, for an inspection that must not leave
     * anything out; [skip] leaves out what was read a moment ago.
     */
    suspend fun scan(
        broadcastIds: Set<String> = emptySet(),
        full: Boolean = false,
        include29: Boolean? = null,
        pick: Pick? = null,
        everyKnownModule: Boolean = false,
        skip: (Address) -> Boolean = { false },
        onProgress: (ScanProgress) -> Unit = {},
        onReading: (Address) -> Unit = {},
        onModule: (ModuleInfo) -> Unit = {},
    ): List<ModuleInfo> {
        lastSummary = null
        unknown = null
        // The VIN read comes first: on "any car" it is also what detects the protocol.
        val vin = readVin()
        val (can, is29) = bus()
        val brand = ScanPlan.brandFor(Makes.brand(vin), profile)
        if (!can) {
            lastSummary = ScanSummary("none", 0, vin, brand, listOf("No CAN diagnosis on this car: only the engine can be read."))
            return emptyList()
        }
        val saved = store?.load(vin)
        val known = saved?.modules.orEmpty().associateBy { it.address }
        val places = if (pick == null) emptyList() else ScanPlan.usual(brand, broadcastIds, is29, pick.kinds).filter { it.second !in pick.modules }
        val run = Run(brand, known, places.associate { it.second to it.first }, onProgress, onReading, onModule)
        try {
            when {
                pick != null -> {
                    run.plan(places.size, pick.modules.size)
                    run.read(pick.modules)
                    val hits = run.probe(places.map { it.second })
                    run.read(hits)
                    lastSummary = ScanSummary("picked", places.size, vin, brand, absent = pick.kinds - places.filter { it.second in hits }.map { it.first }.toSet())
                }
                !full && saved?.complete == true && saved.modules.isNotEmpty() -> {
                    val chosen = saved.modules.filter { it.selected || everyKnownModule }.map { it.address }.filterNot(skip)
                    run.plan(0, chosen.size)
                    run.read(chosen)
                    lastSummary = ScanSummary("saved", 0, vin, brand)
                }
                else -> lastSummary = ScanSummary(if (full) "full" else "quick", search(run, broadcastIds, full, include29 ?: is29, skip), vin, brand)
            }
            run.name()
        } catch (e: Exception) {
            // Stopped or cut off: what was found is still worth keeping, but it is not the whole car.
            store?.merge(vin, run.modules, full = false, complete = false)
            throw e
        }
        // Not found, because the adapter cannot ask: that says nothing about the car.
        val deaf = unknown?.takeIf { run.modules.none { it.codes?.ok == true && !isObd(it.address) } }
        if (deaf != null) lastSummary = lastSummary?.copy(mode = "none", absent = emptySet(), notes = listOf(CANNOT_REACH.format(deaf.take(5))))
        store?.merge(vin, run.modules, full, complete = pick == null && deaf == null)
        val found = run.modules.sortedBy { it.req }
        logger.log(Source.SYS, name = "module_scan_done", rawHex = found.joinToString(" ") { "${it.req}:${it.name}" }, value = found.size.toString(), unit = "modules")
        return found
    }

    /** Looks for modules in the maker's ranges, or everywhere ([full]), and reads what answers. Returns how many addresses were tried. */
    private suspend fun search(run: Run, broadcastIds: Set<String>, full: Boolean, with29: Boolean, skip: (Address) -> Boolean): Int {
        val busy = broadcastIds.toMutableSet()
        if (full) {
            run.listening()
            busy += listen()
        }
        val is29 = bus().second
        val list = (if (full) ScanPlan.full(run.brand, busy, with29) else ScanPlan.quick(run.brand, busy, with29))
            // A 29-bit car's modules use 29-bit IDs; 29-bit probes on an 11-bit car need the protocol switch.
            .filter { if (is29) it.is29 else !it.is29 || switchTo29() != null }
        logger.log(Source.SYS, name = "module_scan_start", rawHex = "${if (full) "full" else "quick"} ${run.brand.name}", value = list.size.toString(), unit = "addresses")
        run.plan(list.size, 0)
        // The usual places first, read at once: ABS and airbag do not wait for the whole search.
        val usual = ScanPlan.usual(run.brand, busy, is29).map { it.second }.toSet()
        val (first, rest) = list.filterNot(skip).partition { it in usual }
        run.read(run.probe(first))
        // The adapter cannot ask, and nothing came through: the other addresses would only cost time.
        if (unknown != null && run.modules.none { !isObd(it.address) }) return first.size
        run.read(run.probe(rest))
        // Once more where ABS, airbag and so on usually are: an ECU may have slept through the first question,
        // and what is missing now would be missing from every later scan of this car.
        run.read(run.probe(first.filter { a -> run.modules.none { it.address == a } }))
        return list.size
    }

    /** Answers like the engine does, so every adapter hears it. */
    private fun isObd(a: Address) = a.resp.startsWith("7E") || a.resp == "18DAF110" || a.resp == "18DAF118"

    private suspend fun readVin(): String? = try {
        vinSource()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Asks modules who they are: part number, VIN, name. The codes in [modules] are kept. */
    suspend fun identify(modules: List<ModuleInfo>, onModule: (ModuleInfo) -> Unit) =
        identify(modules, ScanPlan.brandFor(Makes.brand(readVin()), profile), onModule)

    private suspend fun identify(modules: List<ModuleInfo>, brand: Brand, onModule: (ModuleInfo) -> Unit) {
        val byAddress = modules.associateBy { it.address }
        for (batch in modules.map { ModuleClient.Target(it.address, it.protocol) }.chunked(READ_BATCH)) {
            client.identify(batch) { a, protocol, ident ->
                val old = byAddress.getValue(a)
                val (name, source) = nameFor(a, ident, brand)
                // A name found earlier is kept when the module says nothing new about itself.
                val better = source != NameSource.UNKNOWN
                onModule(
                    old.copy(
                        name = if (better) name else old.name, nameSource = if (better) source else old.nameSource,
                        protocol = old.protocol ?: protocol, ident = ident, identified = true,
                    ),
                )
            }
        }
    }

    /** One scan: what was read so far, and how far it is. */
    private inner class Run(
        val brand: Brand,
        private val known: Map<Address, ModuleStore.Saved>,
        /** What was looked for at an address: its name until the module says something better. */
        private val expected: Map<Address, EcuKind>,
        private val onProgress: (ScanProgress) -> Unit,
        private val onReading: (Address) -> Unit,
        private val onModule: (ModuleInfo) -> Unit,
    ) {
        private val byAddress = LinkedHashMap<Address, ModuleInfo>()
        private var toProbe = 0
        private var probed = 0
        private var toRead = 0
        private var shown = 0f
        val modules: List<ModuleInfo> get() = byAddress.values.toList()

        fun plan(probes: Int, reads: Int) {
            toProbe = probes
            toRead = reads
        }

        fun listening() = onProgress(ScanProgress(ScanProgress.Phase.LISTENING, 0, 0, 0f))

        private fun progress(phase: ScanProgress.Phase, done: Int, total: Int) {
            val all = toProbe + toRead * READ_COST
            // Finding a module adds work, but the bar never goes back.
            shown = maxOf(shown, if (all == 0) 0f else (probed + byAddress.size * READ_COST).toFloat() / all)
            onProgress(ScanProgress(phase, done, total, shown))
        }

        suspend fun probe(plan: List<Address>): List<Address> {
            val start = probed
            toProbe = maxOf(toProbe, start + plan.size)
            val hits = sweep(plan) { n -> probed = start + n; progress(ScanProgress.Phase.PROBING, probed, toProbe) }
            return hits.filter { it !in byAddress }.also { toRead += it.size }
        }

        suspend fun read(targets: List<Address>) {
            for (batch in targets.map { ModuleClient.Target(it, known[it]?.protocol) }.chunked(READ_BATCH)) {
                currentCoroutineContext().ensureActive()
                client.readCodes(batch, onStart = { a ->
                    onReading(a)
                    progress(ScanProgress.Phase.READING, byAddress.size + 1, toRead)
                }) { a, codes ->
                    val old = known[a]
                    var (name, source) = if (old != null) old.name to (old.source ?: NameSource.LIKELY) else nameFor(a, emptyList(), brand)
                    if (source == NameSource.UNKNOWN) expected[a]?.let { name = it.label; source = NameSource.LIKELY }
                    val m = ModuleInfo(a.req, a.resp, name, source, codes.protocol ?: old?.protocol, emptyList(), codes, readAt = System.currentTimeMillis())
                    byAddress[a] = m
                    onModule(m)
                }
            }
        }

        /** Modules met for the first time are asked for their name and part number, after all codes are in. */
        suspend fun name() {
            val fresh = modules.filter { known[it.address]?.source == null }
            if (fresh.isEmpty()) return
            progress(ScanProgress.Phase.NAMING, 0, fresh.size)
            identify(fresh, brand) { m -> byAddress[m.address] = m; onModule(m) }
        }
    }

    /**
     * Probes [plan] with tester present and returns the addresses that answered. Takes the
     * adapter [BATCH] addresses at a time and checks for cancellation between them.
     */
    private suspend fun sweep(plan: List<Address>, onProgress: (Int) -> Unit): List<Address> {
        val found = mutableListOf<Address>()
        for ((n, batch) in plan.chunked(BATCH).withIndex()) {
            currentCoroutineContext().ensureActive()
            found += session.evenIfRestarted { probe(batch) { onProgress(n * BATCH + it) } }
        }
        return found
    }

    /** One turn of the adapter. */
    private suspend fun probe(batch: List<Address>, onProgress: (Int) -> Unit): List<Address> {
        val found = mutableListOf<Address>()
        var done = 0
        session.exclusive {
            try {
                // Headers on, to know who answered; auto formatting on; a 100 ms answer window (UDS/KWP modules
                // answer within 50 ms). A fixed one: adaptive timing (ATAT1) learns from the quickest module and
                // would miss a slower one, which would then be left out of every later scan too.
                for (c in listOf("ATH1", "ATCAF1", "ATAT0", "ATST19")) set(c)
                var cp: String? = null
                var on29 = false
                for (a in batch) {
                    val sw = switchTo29()
                    if (sw != null && a.is29 != on29) {
                        // Switch between 11-bit and 29-bit frames on the same bus.
                        set(if (a.is29) sw else "ATSP" + protocol())
                        on29 = a.is29
                        cp = null
                    }
                    for (c in ModuleClient.addressing(a.req, a.resp)) {
                        if (c.startsWith("ATCP")) {
                            if (c == cp) continue // priority byte already set
                            cp = c
                        }
                        if (set(c).error == ElmError.UNKNOWN_COMMAND) unknown = c
                    }
                    val r = ask("3E00", 1000) { IsoTp.reassemble(it.lines, a.resp) != null }
                    val m = if (r.error == null) IsoTp.reassemble(r.lines, a.resp) else null
                    if (m?.firstOrNull() == 0x7E || m?.firstOrNull() == 0x7F) found += a
                    done++
                    onProgress(done)
                }
            } finally {
                withContext(NonCancellable) { for (c in restore()) set(c) }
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
                try {
                    for (c in restore() + listOf("ATH1", "ATCAF0")) exec(c)
                    val lines = LineBuffer { line ->
                        ElmParser.parseFrame(line)?.let { seen += it.id.uppercase() }
                    }
                    monitor(burstMs, onText = lines::feed)
                    lines.flush()
                } finally {
                    withContext(NonCancellable) { for (c in restore()) exec(c) }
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
        UsualAddresses.kindAt(brand, a)?.let { return it.label to NameSource.LIKELY }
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
        const val CANNOT_REACH = "This adapter cannot reach ABS, airbag and the other ECUs (it has no %s). Try another one."

        /** Addresses per adapter turn during probing; the rest of the app gets the adapter in between. */
        const val BATCH = 12

        /** Modules read per adapter turn, for the same reason. */
        private const val READ_BATCH = 4

        /** Reading one module takes about as long as probing this many addresses. */
        private const val READ_COST = 6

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
