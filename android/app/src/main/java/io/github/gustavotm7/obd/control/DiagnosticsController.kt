package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.diag.ClearedCodes
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.diag.EcuKind
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.diag.ModuleStore
import io.github.gustavotm7.obd.diag.NameSource
import io.github.gustavotm7.obd.diag.ScanPlan
import io.github.gustavotm7.obd.diag.ScanSummary
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.FreezeFrame
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.obd.VehicleInfo
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
import io.github.gustavotm7.obd.vin.Vin
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** Everything read from the connected car: the engine's OBD-II codes and facts, and every module's codes. */
class DiagnosticsController(
    private val g: AppGraph,
    /** CAN IDs already seen on the bus: broadcasts, so not worth probing for modules. */
    private val busIds: () -> Set<String>,
) {
    data class Engine(
        val codes: EngineCodes? = null,
        val readiness: Readiness? = null,
        /** Every freeze frame the ECU keeps; usually just frame 0. */
        val freezes: List<FreezeFrame> = emptyList(),
        val vin: String? = null,
        /** OBD standard, fuel type, odometer (where the car reports them). */
        val info: VehicleInfo? = null,
        val readAt: Long? = null,
    )

    data class Scan(
        val modules: List<ModuleInfo> = emptyList(),
        /** What is being done now, or null; [fraction] of it, and the ECU being read ([Ecu.key]). */
        val busy: String? = null,
        val fraction: Float? = null,
        val reading: String? = null,
        val message: String? = null,
        val lastScanMs: Long? = null,
        val summary: ScanSummary? = null,
        /** The whole car was searched since it was connected. */
        val searched: Boolean = false,
        /** Modules saved for this car (by VIN), with the user's choice of which to read automatically. */
        val car: ModuleStore.Car? = null,
        val vin: String? = null,
        /** ECUs the user chose ([Ecu.key]): the page, Scan and Clear are about these. Empty: all. */
        val picked: Set<String> = emptySet(),
        /** The ECUs a running scan was asked for; null for the whole car. */
        val asked: Set<String>? = null,
        /** Kinds that were looked for and did not answer. */
        val absent: Set<EcuKind> = emptySet(),
        /** ECUs whose codes are about to be cleared, waiting for a yes. */
        val confirm: Set<String>? = null,
        val cleared: ClearedCodes? = null,
        /** Goes up when code descriptions change, so the lists are drawn again. */
        val descriptions: Int = 0,
    ) {
        val scanned: Boolean get() = lastScanMs != null
    }

    private val _engine = MutableStateFlow(Engine())
    val engine: StateFlow<Engine> = _engine.asStateFlow()
    private val _scan = MutableStateFlow(Scan())
    val scan: StateFlow<Scan> = _scan.asStateFlow()
    private val _plateVin = MutableStateFlow<String?>(null)

    /** VIN scanned from the car's plate or sticker. */
    val plateVin: StateFlow<String?> = _plateVin.asStateFlow()

    /** Connections so far, and the one the plate VIN belongs to (the next one if scanned while offline). */
    private var connections = 0
    private var plateFor = 0

    /** Scan all systems as soon as an adapter is connected. */
    val autoScan = PrefToggle(g.prefs, "auto_scan", true)

    /** "ISO 15765-4 CAN (11-bit, 500 kbps)" once the car has answered. */
    fun detectedProtocol(): String? = g.obd.protocolNumber?.let { ObdService.PROTOCOLS[it] }

    /** The ABS module's address, where the vehicle profile knows it. */
    val absKey: String? get() = g.profile.absRequestId

    /** The car's ECUs, with what is known about each. */
    fun ecus(e: Engine = engine.value, s: Scan = scan.value): List<Ecu> = Ecus.of(
        e.codes, e.readAt, s.modules, s.car, complete = s.searched || s.car?.complete == true, absent = s.absent,
        brand = brandOf(s.vin ?: e.vin), can = g.obd.isCan,
        abs = g.profile.absRequestId?.let { Address(it, g.profile.absResponseId ?: Address.of(it).resp) },
    )

    // ---------------------------------------------------------------- one task at a time

    /** A task that runs or waits for its turn. One that [clears] codes is never cut short. */
    private class Task(val job: Job, val clears: Boolean)

    /** Oldest first: the first one runs, the others wait. */
    private val tasks = mutableListOf<Task>()

    /**
     * Runs [block] with its progress in [scan]. A new task takes the place of a running scan, or
     * waits for its turn ([after]). [asked]: the ECUs it is about, if not the whole car.
     */
    @Synchronized
    private fun work(
        label: String, after: Boolean = false, clears: Boolean = false, asked: Set<String>? = null, keepMessage: Boolean = false, block: suspend () -> Unit,
    ): Job {
        fun begin() = _scan.update { it.copy(busy = label, fraction = null, reading = null, asked = asked, message = if (keepMessage) it.message else null) }
        if (!after) stopScan()
        val before = tasks.map { it.job }
        if (!after || before.isEmpty()) begin()
        val job = g.scope.launch(start = CoroutineStart.LAZY) {
            try {
                before.joinAll()
                begin() // again: the last task's progress is over
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _scan.update { it.copy(message = "Not finished: ${e.text}") }
            }
        }
        tasks += Task(job, clears)
        // Not in a "finally": a task that is stopped before it started never gets there.
        job.invokeOnCompletion { ended(job) }
        job.start()
        return job
    }

    @Synchronized
    private fun ended(job: Job) {
        tasks.removeAll { it.job === job }
        // What still runs shows its own progress.
        if (tasks.isEmpty()) _scan.update { it.copy(busy = null, fraction = null, reading = null) }
    }

    /** Stops a scan after the current command, and whatever waits behind it. What was read stays. */
    @Synchronized
    fun stopScan() = tasks.filter { !it.clears }.forEach { it.job.cancel() }

    // ---------------------------------------------------------------- the car

    /**
     * A new connection may be another car: nothing read before may be shown as this car's. The
     * plate VIN stays if it was scanned since the last connection: it is for the car now connected.
     */
    suspend fun newConnection() {
        synchronized(this) { tasks.map { it.job } }.onEach { it.cancel() }.joinAll()
        connections++
        _engine.value = Engine()
        _scan.update { Scan(descriptions = it.descriptions) }
        if (plateFor != connections) _plateVin.value = null
        useCodeListFor(null)
    }

    fun setPlateVin(v: String) {
        _plateVin.value = v
        plateFor = if (g.session.state.value is SessionState.Ready) connections else connections + 1
        g.logger.log(Source.SYS, name = "vin_plate", rawHex = v, value = if (Vin.checkDigitValid(v)) "check digit ok" else "check digit not valid")
    }

    /** Only finds out which car this is, so that its ECUs can be chosen. */
    fun meet() = work("Reading the VIN") { meetCar() }

    private suspend fun meetCar() {
        // Once, before anything else: every further question to a silent car would search all protocols again.
        // And a car with the ignition off says nothing about which one it is.
        if (!g.obd.carAnswers()) throw IOException("the car does not answer. Is the ignition on?")
        val vin = g.obd.cachedVin()
        g.meet(vin)
        useCodeListFor(vin)
        _engine.update { it.copy(vin = vin) }
        _scan.update { it.copy(vin = vin, car = g.moduleStore.load(vin), cleared = g.clearedCodes(vin)) }
    }

    // ---------------------------------------------------------------- code descriptions

    /** The make the code list applies to: from the VIN, else the profile (the BK2 is a Hyundai). */
    fun codeListBrand(): Brand = brandOf(_engine.value.vin)

    private fun brandOf(vin: String?) = ScanPlan.brandFor(Makes.brand(vin), g.profile)

    private fun useCodeListFor(vin: String?) {
        val brand = brandOf(vin)
        DtcDescriptions.useFor(brand, g.codeList(brand))
    }

    /** Adds a CSV code list (code, description) for the car's make; later imports add to it. */
    fun importCodeList(text: String) {
        val brand = codeListBrand()
        val (read, skipped) = DtcDescriptions.parseList(text)
        val merged = g.codeList(brand) + read
        g.saveCodeList(brand, merged)
        DtcDescriptions.useFor(brand, merged)
        _scan.update {
            it.copy(
                message = "${read.size} code description(s) added for ${brand.label} (${merged.size} in total)" +
                    if (skipped > 0) ", $skipped line(s) skipped" else "",
                descriptions = it.descriptions + 1,
            )
        }
    }

    // ---------------------------------------------------------------- reading

    /**
     * Reads the whole car: the engine first (a second or two), then the saved modules for this VIN,
     * or a search of the maker's ranges. [full] probes every address and saves what it finds. An
     * [automatic] scan leaves out the modules the user unticked. Runs in the background; ECUs
     * appear as they are read, and [stopScan] ends it.
     */
    fun scan(full: Boolean = false, include29: Boolean? = null, automatic: Boolean = false) = work("Reading codes") {
        readEngine()
        readModules(full = full, include29 = include29, everyKnownModule = !automatic)
        readEngineDetails()
        done()
    }

    /** Reads only these ECUs, whether or not the car was ever scanned. Takes the place of a running scan. */
    fun scanOnly(keys: Set<String>) = scanOnly(keys, resumed = false)

    /** [resumed]: goes on after codes were cleared, whose message must stay. */
    private fun scanOnly(keys: Set<String>, resumed: Boolean) = work("Reading codes", after = resumed, asked = keys, keepMessage = resumed) {
        meetCar()
        // Now that the car is known, a chosen kind may turn out to have a known address.
        val kinds = keys.mapNotNull(Ecus::kindOf).toSet()
        fun chosen() = ecus().filter { it.key in keys || it.kind in kinds }
        val now = chosen()
        // The gearbox answers the same OBD-II requests as the engine.
        if (now.any { it.obd || it.kind == EcuKind.GEARBOX }) readEngine()
        val pick = ModuleScanner.Pick(
            modules = now.mapNotNull { it.address },
            kinds = now.filter { it.address == null && it.kind != EcuKind.ENGINE }.map { it.kind }.toSet(),
        )
        if (g.obd.isCan && (pick.modules.isNotEmpty() || pick.kinds.isNotEmpty())) readModules(pick = pick)
        if (Ecus.ENGINE in keys) readEngineDetails()
        // A chosen kind is now the module that answered.
        val found = chosen().map { it.key }.toSet()
        _scan.update { it.copy(picked = if (it.picked == keys) found else it.picked, lastScanMs = System.currentTimeMillis()) }
    }

    fun pick(key: String) = _scan.update { it.copy(picked = if (key in it.picked) it.picked - key else it.picked + key) }
    fun pickNone() = _scan.update { it.copy(picked = emptySet()) }

    /** Reads one ECU right away, and shows only this one. */
    fun readNow(key: String) {
        _scan.update { it.copy(picked = setOf(key)) }
        scanOnly(setOf(key))
    }

    /**
     * Reads what an inspection still needs: ECUs not read in the last [FRESH_MS], also those left out
     * of automatic scans, and who each module says it is. Waits for a running scan first.
     */
    suspend fun readRest() = readRest(resumed = false).join()

    private fun readRest(resumed: Boolean) = work("Reading codes", after = true, keepMessage = resumed) {
        val since = System.currentTimeMillis() - FRESH_MS
        val e = _engine.value
        if ((e.readAt ?: 0) < since || e.codes?.storedRead != true || e.readiness == null) readEngine()
        val fresh = _scan.value.modules.filter { it.readAt >= since && it.codes?.ok == true }.map { it.address }.toSet()
        readModules(everyKnownModule = true, skip = { it in fresh })
        val unknown = _scan.value.modules.filter { !it.identified }
        if (unknown.isNotEmpty()) {
            _scan.update { it.copy(busy = "Reading part numbers") }
            g.modules.identify(unknown, ::put)
        }
        if (_engine.value.info == null) readEngineDetails()
        done()
    }

    private fun done() = _scan.update { it.copy(lastScanMs = System.currentTimeMillis()) }

    /** VIN, codes and readiness of the OBD-II ECUs: the quickest answer the car gives. */
    private suspend fun readEngine() {
        _scan.update { it.copy(reading = Ecus.ENGINE) }
        meetCar()
        val c = g.obd.codes()
        _engine.update { it.copy(codes = c, freezes = if (c.all.isEmpty()) emptyList() else it.freezes, readAt = System.currentTimeMillis()) }
        val r = g.obd.readiness()
        _engine.update { it.copy(readiness = r) }
    }

    /** Freeze frames and standard facts: slower to read, and nobody waits for them. */
    private suspend fun readEngineDetails() {
        val c = _engine.value.codes
        if (c != null && (c.stored.isNotEmpty() || c.pending.isNotEmpty())) {
            _scan.update { it.copy(busy = "Reading freeze frame", reading = Ecus.ENGINE) }
            val f = g.obd.freezeFrames()
            _engine.update { it.copy(freezes = f) }
        }
        val info = g.obd.vehicleInfo()
        _engine.update { it.copy(info = info) }
    }

    private suspend fun readModules(
        full: Boolean = false,
        include29: Boolean? = null,
        pick: ModuleScanner.Pick? = null,
        everyKnownModule: Boolean = false,
        skip: (Address) -> Boolean = { false },
    ) {
        g.modules.scan(
            broadcastIds = busIds() + g.profile.busIds, full = full, include29 = include29, pick = pick, everyKnownModule = everyKnownModule, skip = skip,
            onProgress = { p -> _scan.update { it.copy(busy = p.text(), fraction = p.fraction) } },
            onReading = { a -> _scan.update { it.copy(reading = Ecus.keyOf(a)) } },
            onModule = ::put,
        )
        val sum = g.modules.lastSummary
        _scan.update { st ->
            st.copy(
                summary = sum, reading = null, car = g.moduleStore.load(st.vin),
                searched = st.searched || sum?.mode == "quick" || sum?.mode == "full",
                absent = st.absent - pick?.kinds.orEmpty() + sum?.absent.orEmpty(),
            )
        }
    }

    /** Adds or replaces a module. Who it is stays known when only its codes were read again. */
    private fun put(m: ModuleInfo) = _scan.update { st ->
        val old = st.modules.firstOrNull { it.address == m.address }
        val now = if (old?.identified == true && !m.identified) m.copy(name = old.name, nameSource = old.nameSource, ident = old.ident, identified = true) else m
        st.copy(modules = st.modules.filter { it.address != m.address } + now)
    }

    /** Module [m] with its part number and VIN, asking for them if nobody has yet. */
    suspend fun identified(m: ModuleInfo): ModuleInfo {
        if (!m.identified) g.modules.identify(listOf(m), ::put)
        return _scan.value.modules.firstOrNull { it.address == m.address } ?: m
    }

    /** Include or leave out a module in automatic scans of this car. */
    fun setModuleSelected(a: Address, selected: Boolean) = _scan.update { it.copy(car = g.moduleStore.setSelected(it.vin, a, selected)) }

    /** Forgets this car's saved module list; the next scan starts from scratch. */
    fun forgetModules() {
        g.moduleStore.forget(_scan.value.vin)
        _scan.update { it.copy(car = null, searched = false, modules = emptyList(), picked = emptySet(), absent = emptySet(), summary = null) }
    }

    // ---------------------------------------------------------------- clearing

    /** Asks before clearing the codes of these ECUs. */
    fun askClear(keys: Set<String>) = _scan.update { it.copy(confirm = keys) }
    fun cancelClear() = _scan.update { it.copy(confirm = null) }

    /** The user said yes. A running scan makes way, and then goes on with what it had not read yet. */
    fun clear() {
        val st = _scan.value
        val keys = st.confirm ?: return
        cancelClear()
        val cut = synchronized(this) { tasks.any { !it.clears } }
        work("Clearing codes", clears = true) {
            clearCodes(keys)
            if (cut) { if (st.asked != null) scanOnly(st.asked, resumed = true) else readRest(resumed = true) }
        }
    }

    /**
     * For a guided test whose own button says that it clears codes. True when every one of these
     * ECUs confirmed.
     */
    suspend fun clearNow(keys: Set<String>): Boolean {
        var ok = false
        work("Clearing codes", clears = true) { ok = clearCodes(keys) }.join()
        return ok
    }

    /** Forgets what was cleared, and with it the comparison. */
    fun forgetCleared() {
        g.saveClearedCodes(_scan.value.vin, null)
        _scan.update { it.copy(cleared = null) }
    }

    /**
     * Saves the codes and the freeze frame, clears, and reads the same ECUs again. OBD-II codes go
     * with mode 04, a module's own with KWP2000 or UDS 14.
     */
    private suspend fun clearCodes(keys: Set<String>): Boolean {
        val targets = ecus().filter { it.key in keys }
        val engine = targets.any { it.key == Ecus.ENGINE }
        if (engine && _engine.value.freezes.isEmpty() && _engine.value.codes?.all?.isNotEmpty() == true) {
            val f = g.obd.freezeFrames()
            _engine.update { it.copy(freezes = f) }
        }
        keepEvidence(targets, engine)

        val failed = LinkedHashMap<String, String>()
        val obd = targets.filter { it.obd }
        if (obd.isNotEmpty()) {
            val others = ecus().any { it.obd && it.key !in keys && it.codes.isNotEmpty() }
            // Mode 04 to everyone clears every OBD-II ECU, so with codes in another one it goes to the chosen ECU only.
            val ok = if (!others) g.obd.clearCodes() else obd.map { g.obd.clearCodes(it.address?.req ?: g.obd.engineRequestId) }.all { it }
            if (!ok) obd.forEach { failed[it.key] = "did not confirm" }
        }
        for (e in targets) {
            val m = e.module ?: e.address?.let { ModuleInfo(it.req, it.resp, e.name, NameSource.LIKELY, null, emptyList(), null) } ?: continue
            if (e.obd && m.codes?.codes.isNullOrEmpty()) continue // mode 04 was enough
            _scan.update { it.copy(busy = "Clearing ${e.name}", reading = e.key) }
            val r = g.modules.clearCodes(m)
            if (r.ok && m.req == g.profile.absRequestId) g.wheels.codesCleared()
            if (r.ok) failed.remove(e.key) else failed[e.key] = r.message
        }
        remember(targets.filter { it.key !in failed })

        if (obd.isNotEmpty()) readEngine()
        val again = targets.mapNotNull { it.address }
        if (again.isNotEmpty()) readModules(pick = ModuleScanner.Pick(again))
        done()
        if (failed.isNotEmpty()) {
            val names = targets.associate { it.key to it.name }
            _scan.update { it.copy(message = "Not cleared. " + failed.entries.joinToString(" ") { (k, why) -> "${names[k]}: $why." }) }
        }
        return failed.isEmpty()
    }

    /** The codes and freeze frame go into the session log before they are gone from the car. */
    private fun keepEvidence(targets: List<Ecu>, engine: Boolean) {
        g.logger.log(Source.TERM, id = targets.joinToString(" ") { it.key }, name = "confirmed", rawHex = "04 / 14 FF 00", value = "Clear codes: ${targets.joinToString { it.name }}")
        for (e in targets) {
            g.logger.log(Source.REPORT, id = e.key, name = "codes before clearing", rawHex = e.codes.joinToString(" ") { it.dtc.code }, value = e.name + ": " + e.codes.joinToString { "${it.dtc.code} (${it.tags.joinToString()})" }.ifEmpty { "none read" })
        }
        if (engine) for (f in _engine.value.freezes) {
            g.logger.log(Source.REPORT, id = Ecus.ENGINE, name = "freeze frame before clearing", rawHex = f.cause.orEmpty(), value = f.values.joinToString { "${it.name} ${it.text()} ${it.unit}".trim() })
        }
        g.logger.flush()
    }

    /** For the comparison after the next reads. An ECU without codes has nothing to compare. */
    private fun remember(cleared: List<Ecu>) {
        val now = System.currentTimeMillis()
        val entries = cleared.map { e -> ClearedCodes.Entry(e.key, e.label, now, e.codes.filterNot { it.onlyPermanent }.map { it.dtc.code }.toSet()) }.filter { it.codes.isNotEmpty() }
        if (entries.isEmpty()) return
        val all = (_scan.value.cleared ?: ClearedCodes(emptyList())) + entries
        g.saveClearedCodes(_scan.value.vin, all)
        _scan.update { it.copy(cleared = all) }
    }

    companion object {
        /** What was read within this time needs no second look for a report. */
        const val FRESH_MS = 10 * 60_000L
    }
}
