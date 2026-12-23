package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.diag.DiagResult
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.ModuleStore
import io.github.gustavotm7.obd.diag.ScanPlan
import io.github.gustavotm7.obd.diag.ScanProgress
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Everything read from the connected car: engine (OBD-II) codes and facts, and every module's codes. */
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
        val busy: String? = null,
        val message: String? = null,
        val confirmClear: Boolean = false,
    )

    data class Scan(
        val modules: List<ModuleInfo> = emptyList(),
        val scanned: Boolean = false,
        val busy: String? = null,
        val message: String? = null,
        val confirmClear: ModuleInfo? = null,
        val confirmClearAll: Boolean = false,
        val lastScanMs: Long? = null,
        /** Progress of a running scan (null when idle). */
        val progress: ScanProgress? = null,
        val summary: ScanSummary? = null,
        /** Modules saved for this car (by VIN), with the user's choice of which to read. */
        val car: ModuleStore.Car? = null,
        val vin: String? = null,
        /** Goes up when code descriptions change, so the lists are drawn again. */
        val descriptions: Int = 0,
    )

    data class Abs(val result: DiagResult? = null, val busy: String? = null, val confirmClear: Boolean = false)

    private val _engine = MutableStateFlow(Engine())
    val engine: StateFlow<Engine> = _engine.asStateFlow()
    private val _scan = MutableStateFlow(Scan())
    val scan: StateFlow<Scan> = _scan.asStateFlow()
    private val _abs = MutableStateFlow(Abs())
    val abs: StateFlow<Abs> = _abs.asStateFlow()
    private val _plateVin = MutableStateFlow<String?>(null)

    /** VIN scanned from the car's plate or sticker. */
    val plateVin: StateFlow<String?> = _plateVin.asStateFlow()

    /** Connections so far, and the one the plate VIN belongs to (the next one if scanned while offline). */
    private var connections = 0
    private var plateFor = 0

    private var scanJob: Job? = null

    /** Scan all systems as soon as an adapter is connected. */
    val autoScan = PrefToggle(g.prefs, "auto_scan", true)

    val absSupported: Boolean get() = g.abs.supported

    /** "ISO 15765-4 CAN (11-bit, 500 kbps)" once "any car" has found the protocol. */
    fun detectedProtocol(): String? = g.obd.protocolNumber?.let { ObdService.PROTOCOLS[it] }

    /**
     * A new connection may be another car: nothing read before may be shown as this car's. The
     * plate VIN stays if it was scanned since the last connection: it is for the car now connected.
     */
    suspend fun newConnection() {
        scanJob?.cancelAndJoin()
        connections++
        _engine.value = Engine()
        _scan.update { Scan(busy = it.busy, descriptions = it.descriptions) }
        _abs.value = Abs()
        if (plateFor != connections) _plateVin.value = null
        useCodeListFor(null)
    }

    fun setPlateVin(v: String) {
        _plateVin.value = v
        plateFor = if (g.session.state.value is SessionState.Ready) connections else connections + 1
        g.logger.log(Source.SYS, name = "vin_plate", rawHex = v, value = if (Vin.checkDigitValid(v)) "check digit ok" else "check digit not valid")
    }

    // ---------------------------------------------------------------- engine (standard OBD-II)

    private fun engineTask(label: String, block: suspend () -> Unit) {
        if (_engine.value.busy != null) return
        _engine.update { it.copy(busy = label, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                _engine.update { it.copy(message = e.text) }
            } finally {
                _engine.update { it.copy(busy = null) }
            }
        }
    }

    fun readEngine() = engineTask("Reading codes…") { readEngineSummary() }

    /**
     * Codes, readiness, VIN, freeze frames and vehicle facts. Each is shown as soon as it is read,
     * so a failure half-way keeps what came before it.
     */
    private suspend fun readEngineSummary() {
        val vin = g.obd.cachedVin()
        useCodeListFor(vin)
        _engine.update { it.copy(vin = vin) }
        val c = g.obd.codes()
        _engine.update { it.copy(codes = c, freezes = if (c.all.isEmpty()) emptyList() else it.freezes) }
        val r = g.obd.readiness()
        _engine.update { it.copy(readiness = r) }
        if (c.stored.isNotEmpty() || c.pending.isNotEmpty()) {
            val f = g.obd.freezeFrames()
            _engine.update { it.copy(freezes = f) }
        }
        val info = g.obd.vehicleInfo()
        _engine.update { it.copy(info = info) }
    }

    fun askClearEngine() = _engine.update { it.copy(confirmClear = true) }
    fun cancelClearEngine() = _engine.update { it.copy(confirmClear = false) }

    fun clearEngine() {
        cancelClearEngine()
        confirmed("04", "Clear engine codes")
        engineTask("Clearing engine codes…") {
            val ok = g.obd.clearCodes()
            readEngineSummary()
            val left = _engine.value.codes?.let { it.stored.size + it.pending.size } ?: 0
            _engine.update {
                it.copy(
                    message = when {
                        !ok -> "The engine did not confirm the clear"
                        left > 0 -> "Cleared, but $left code(s) came straight back: the fault is still there"
                        else -> "Engine codes cleared"
                    },
                )
            }
        }
    }

    /** The user said yes in a dialog to a command that changes something in the car. */
    private fun confirmed(command: String, what: String, id: String = "") =
        g.logger.log(Source.TERM, id = id, name = "confirmed", rawHex = command, value = what)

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

    // ---------------------------------------------------------------- all-module scan

    private fun scanTask(label: String, block: suspend () -> Unit) {
        if (_scan.value.busy != null) return
        _scan.update { it.copy(busy = label, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                _scan.update { it.copy(message = e.text) }
            } finally {
                _scan.update { it.copy(busy = null) }
            }
        }
    }

    /**
     * Reads the car's modules: the saved list for this VIN if there is one (fast), else a quick
     * scan of the maker's ranges. [full] probes every address and saves what it finds. Runs in
     * the background; modules appear as they are read, and [stopScan] ends it.
     */
    fun scan(full: Boolean = false, include29: Boolean? = null) {
        if (_scan.value.busy != null) return
        _scan.update { it.copy(busy = if (full) "Finding every module…" else "Scanning…", message = null, progress = null) }
        scanJob = g.scope.launch {
            val found = mutableListOf<ModuleInfo>()
            try {
                g.modules.scan(
                    broadcastIds = busIds() + g.profile.busIds, full = full, include29 = include29,
                    onProgress = { p -> _scan.update { it.copy(busy = p.text(), progress = p) } },
                    onModule = { m -> found += m; _scan.update { it.copy(modules = found.toList(), scanned = true) } },
                )
                _scan.update { it.copy(modules = found.toList(), scanned = true, lastScanMs = System.currentTimeMillis(), busy = "Reading engine (OBD-II)…", progress = null) }
                // The engine's OBD codes, readiness, freeze frame and VIN belong in the same picture.
                readEngineSummary()
            } catch (e: CancellationException) {
                _scan.update { it.copy(message = "Scan stopped · ${found.size} module(s) read") }
                throw e
            } catch (e: Exception) {
                _scan.update { it.copy(message = "The scan did not finish: ${e.text}") }
            } finally {
                val summary = g.modules.lastSummary
                val vin = summary?.vin ?: _engine.value.vin
                _scan.update { it.copy(busy = null, progress = null, summary = summary, vin = vin, car = g.moduleStore.load(vin)) }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
    }

    /** Include or leave out a module in routine scans of this car. */
    fun setModuleSelected(a: Address, selected: Boolean) = _scan.update { it.copy(car = g.moduleStore.setSelected(it.vin, a, selected)) }

    /** Forgets this car's saved module list; the next scan starts from scratch. */
    fun forgetModules() {
        g.moduleStore.forget(_scan.value.vin)
        _scan.update { it.copy(car = null) }
    }

    fun rereadModule(m: ModuleInfo) = scanTask("Reading ${m.name}…") { setCodes(m, g.modules.readCodes(m)) }

    private fun setCodes(m: ModuleInfo, r: DiagResult) =
        _scan.update { st -> st.copy(modules = st.modules.map { if (it.address == m.address) it.copy(codes = r) else it }) }

    fun askClearModule(m: ModuleInfo) = _scan.update { it.copy(confirmClear = m) }
    fun cancelClearModule() = _scan.update { it.copy(confirmClear = null) }

    fun clearModule() {
        val m = _scan.value.confirmClear ?: return
        cancelClearModule()
        confirmed("14 FF 00", "Clear codes: ${m.name}", m.req)
        scanTask("Clearing ${m.name}…") {
            val note = clear(m)
            _scan.update { it.copy(message = note ?: "${m.name}: codes cleared") }
        }
    }

    /** Clears one module and reads it again. Returns what went wrong, or null when it is clean. */
    private suspend fun clear(m: ModuleInfo): String? {
        val r = g.modules.clearCodes(m)
        if (r.ok && m.req == g.profile.absRequestId) g.wheels.codesCleared()
        val after = g.modules.readCodes(m)
        setCodes(m, after)
        return when {
            !r.ok -> "${m.name}: ${r.message}"
            !after.ok -> "${m.name}: cleared, but could not be read again"
            after.codes.isNotEmpty() -> "${m.name}: ${after.codes.size} code(s) came straight back"
            else -> null
        }
    }

    fun askClearAll() = _scan.update { it.copy(confirmClearAll = true) }
    fun cancelClearAll() = _scan.update { it.copy(confirmClearAll = false) }

    /** Clears the engine (mode 04) and every module that reported codes, then reads them again. */
    fun clearAll() {
        cancelClearAll()
        confirmed("04 + 14 FF 00", "Clear all codes")
        scanTask("Clearing all codes…") {
            val notes = mutableListOf<String>()
            if (_engine.value.codes?.all?.isNotEmpty() == true && !g.obd.clearCodes()) notes += "Engine: not confirmed"
            for (m in _scan.value.modules) if (m.codes?.codes?.isNotEmpty() == true) clear(m)?.let { notes += it }
            readEngineSummary()
            val left = _engine.value.codes?.let { it.stored.size + it.pending.size } ?: 0
            if (left > 0) notes += "Engine: $left code(s) came straight back"
            _scan.update { it.copy(message = if (notes.isEmpty()) "All codes cleared" else "Not everything cleared. " + notes.joinToString("; ")) }
        }
    }

    // ---------------------------------------------------------------- ABS module (wheel-sensor work)

    private fun absTask(label: String, block: suspend () -> DiagResult) {
        if (_abs.value.busy != null) return
        _abs.update { it.copy(busy = label) }
        g.scope.launch {
            val r = try {
                block()
            } catch (e: Exception) {
                DiagResult(false, message = e.text)
            }
            _abs.update { it.copy(result = r, busy = null) }
        }
    }

    fun readAbs() = absTask("Reading ABS codes…") { g.abs.readCodes() }
    fun askClearAbs() = _abs.update { it.copy(confirmClear = true) }
    fun cancelClearAbs() = _abs.update { it.copy(confirmClear = false) }

    fun clearAbs() {
        cancelClearAbs()
        confirmed("14 FF 00", "Clear ABS codes")
        absTask("Clearing ABS codes…") {
            val r = g.abs.clearCodes()
            if (!r.ok) return@absTask r
            g.wheels.codesCleared()
            g.abs.readCodes().let { it.copy(message = "Cleared. Now: ${it.message}") }
        }
    }
}
