package io.github.gustavotm7.obd.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.gustavotm7.obd.bt.FoundDevice
import io.github.gustavotm7.obd.elm.ElmError
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision
import io.github.gustavotm7.obd.transport.BleTransport
import io.github.gustavotm7.obd.transport.ClassicTransport
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TermLine(val kind: Kind, val text: String) {
    enum class Kind { CMD, REPLY, ERROR, INFO }
}

/** A saved adapter for one-tap reconnect. */
data class LastDevice(val address: String, val name: String, val kind: FoundDevice.Kind)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    val session = g.session
    val scanner = g.scanner
    val logger = g.logger
    val logDir = g.logDir
    val profile = g.profile
    val wheels = g.wheels
    val absSupported get() = g.abs.supported
    val gps = io.github.gustavotm7.obd.gps.GpsSpeed(app)

    private val _term = MutableStateFlow(listOf(TermLine(TermLine.Kind.INFO, "Terminal ready. Commands are checked before they are sent.")))
    val term: StateFlow<List<TermLine>> = _term.asStateFlow()

    private val _history = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    /** A command waiting for the user to confirm. */
    private val _pendingConfirm = MutableStateFlow<GuardDecision.NeedsConfirm?>(null)
    val pendingConfirm: StateFlow<GuardDecision.NeedsConfirm?> = _pendingConfirm.asStateFlow()

    private val _lastDevice = MutableStateFlow(loadLast())
    val lastDevice: StateFlow<LastDevice?> = _lastDevice.asStateFlow()

    private var scanTimeout: Job? = null

    /**
     * Terminal work runs strictly in order: a quick-button macro finishes before the next
     * typed command starts, and each reply is printed right under its command.
     */
    private class Batch(val commands: List<String>, val confirmed: Boolean)

    private val queue = Channel<Batch>(Channel.UNLIMITED)

    init {
        viewModelScope.launch(Dispatchers.Default) {
            for (b in queue) runBatch(b)
        }
    }

    // ---------------------------------------------------------------- connection

    fun startScan() {
        scanner.startScan()
        scanTimeout?.cancel()
        scanTimeout = viewModelScope.launch { delay(15_000); scanner.stopScan() }
    }

    fun stopScan() {
        scanTimeout?.cancel()
        scanner.stopScan()
    }

    fun connect(d: FoundDevice) {
        val adapter = scanner.adapter ?: return
        val dev = scanner.remoteDevice(d.address) ?: return
        stopScan()
        saveLast(LastDevice(d.address, d.name, d.kind))
        val t: Transport = when (d.kind) {
            FoundDevice.Kind.BLE -> BleTransport(getApplication(), dev)
            FoundDevice.Kind.CLASSIC -> ClassicTransport(adapter, dev)
        }
        start(t)
    }

    fun connectLast() {
        val l = _lastDevice.value ?: return
        connect(FoundDevice(l.address, l.name, null, l.kind))
    }

    fun connectDemo() {
        stopScan()
        start(DemoTransport(scripted = true))
    }

    /** Connects to the demo adapter replaying a recorded log picked by the user. */
    fun connectReplay(uri: android.net.Uri, speed: Double = 1.0) {
        stopScan()
        g.scope.launch {
            val (name, frames) = readLog(uri)
            if (frames.isEmpty()) {
                _replayError.value = "No ${profile.wheels?.canId ?: "4B1"} frames found in $name"
                return@launch
            }
            _replayError.value = null
            logger.log(Source.SYS, name = "replay", rawHex = name, value = frames.size.toString(), unit = "frames")
            session.connect(DemoTransport(replay = frames, replayName = name, replaySpeed = speed), profile)
        }
    }

    /** Replays a fixture bundled from /testdata, with long gaps between its segments shortened. */
    fun connectBundled(asset: String, label: String) {
        stopScan()
        g.scope.launch {
            val text = runCatching { getApplication<Application>().assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            val frames = compressGaps(io.github.gustavotm7.obd.log.LogReader.readFrames(text ?: ""))
            if (frames.isEmpty()) {
                _replayError.value = "Could not read $asset"
                return@launch
            }
            _replayError.value = null
            logger.log(Source.SYS, name = "replay", rawHex = asset, value = frames.size.toString(), unit = "frames")
            session.connect(DemoTransport(replay = frames, replayName = label), profile)
        }
    }

    /** Gaps longer than 2 s (joined log segments) become 2 s, so a replay does not sit idle. */
    private fun compressGaps(f: List<io.github.gustavotm7.obd.log.RecordedFrame>): List<io.github.gustavotm7.obd.log.RecordedFrame> {
        var shift = 0L
        return f.mapIndexed { i, x ->
            if (i > 0) {
                val gap = x.tMs - f[i - 1].tMs
                if (gap > 2000) shift += gap - 2000
            }
            io.github.gustavotm7.obd.log.RecordedFrame(x.tMs - shift, x.data, x.raw)
        }
    }

    private val _replayError = MutableStateFlow<String?>(null)
    val replayError: StateFlow<String?> = _replayError.asStateFlow()

    private fun readLog(uri: android.net.Uri): Pair<String, List<io.github.gustavotm7.obd.log.RecordedFrame>> {
        val app = getApplication<Application>()
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "log"
        val text = runCatching { app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() ?: ""
        return name to io.github.gustavotm7.obd.log.LogReader.readFrames(text, profile.wheels?.canId ?: "4B1")
    }

    // ---------------------------------------------------------------- offline log analysis

    data class Analysis(val name: String, val frames: Int, val result: io.github.gustavotm7.obd.wheels.LogAnalysisResult?, val error: String?)

    private val _analysis = MutableStateFlow<Analysis?>(null)
    val analysis: StateFlow<Analysis?> = _analysis.asStateFlow()

    private val _analysing = MutableStateFlow(false)
    val analysing: StateFlow<Boolean> = _analysing.asStateFlow()

    fun analyseLog(uri: android.net.Uri) = analyse { readLog(uri) }

    fun analyseFile(f: java.io.File) = analyse {
        logger.flush()
        f.name to io.github.gustavotm7.obd.log.LogReader.readFrames(f.readText(), profile.wheels?.canId ?: "4B1")
    }

    fun replayFile(f: java.io.File) {
        stopScan()
        g.scope.launch {
            logger.flush()
            val frames = io.github.gustavotm7.obd.log.LogReader.readFrames(f.readText(), profile.wheels?.canId ?: "4B1")
            if (frames.isEmpty()) {
                _replayError.value = "No ${profile.wheels?.canId ?: "4B1"} frames in ${f.name}"
                return@launch
            }
            _replayError.value = null
            session.connect(DemoTransport(replay = compressGaps(frames), replayName = f.name), profile)
        }
    }

    private fun analyse(read: () -> Pair<String, List<io.github.gustavotm7.obd.log.RecordedFrame>>) {
        val cfg = profile.wheels ?: run {
            _analysis.value = Analysis("", 0, null, "${profile.displayName} has no wheel mapping")
            return
        }
        _analysing.value = true
        g.scope.launch {
            val (name, frames) = read()
            _analysis.value = if (frames.isEmpty()) {
                Analysis(name, 0, null, "No ${cfg.canId} frames found")
            } else {
                Analysis(name, frames.size, io.github.gustavotm7.obd.wheels.LogAnalysis.analyse(frames, cfg, g.circumferenceM), null)
            }
            _analysis.value?.result?.let { r ->
                logger.log(Source.REPORT, name = "analysed_log", rawHex = name, value = r.report.verdict())
            }
            _analysing.value = false
        }
    }

    private fun start(t: Transport) {
        g.scope.launch { session.connect(t, profile) }
    }

    fun disconnect() {
        g.scope.launch { session.disconnect() }
    }

    // ---------------------------------------------------------------- vehicle

    /**
     * Switches vehicle. The session CSV is named after the vehicle and created at app start, so a
     * new vehicle means a new session: the choice is saved and the app restarts.
     */
    @android.annotation.SuppressLint("ApplySharedPref") // commit: the process exits right after
    fun selectVehicle(id: String, restart: () -> Unit) {
        if (id == profile.id) return
        logger.log(Source.SYS, name = "vehicle_change", rawHex = "${profile.id} -> $id")
        g.prefs.edit().putString("vehicle", id).commit()
        g.scope.launch {
            runCatching { session.disconnect() }
            logger.close()
            restart()
        }
    }

    // ---------------------------------------------------------------- wheels

    fun startWheels() {
        wheels.start()
        if (wheels.isRunning) io.github.gustavotm7.obd.service.WheelService.start(getApplication())
    }

    fun stopWheels() = wheels.stop()

    // ---------------------------------------------------------------- engine (standard OBD-II)

    data class EngineState(
        val live: Boolean = false,
        val values: Map<Int, io.github.gustavotm7.obd.obd.PidValue> = emptyMap(),
        val supported: Set<Int>? = null,
        val codes: io.github.gustavotm7.obd.obd.EngineCodes? = null,
        val readiness: io.github.gustavotm7.obd.obd.Readiness? = null,
        val freeze: io.github.gustavotm7.obd.obd.FreezeFrame? = null,
        val vin: String? = null,
        val busy: String? = null,
        val message: String? = null,
        val confirmClear: Boolean = false,
        val dash: Boolean = false,
        val power: io.github.gustavotm7.obd.obd.Power.Estimate? = null,
        val peakBoostBar: Double? = null,
        val peakCv: Double? = null,
        val minTiming: Double? = null,
    )

    private var lastPowerLog = 0L
    private fun power() = _engine.value.power != null && System.currentTimeMillis() - lastPowerLog > 500
    private fun logPower() {
        lastPowerLog = System.currentTimeMillis()
        _engine.value.power?.let {
            logger.log(Source.CALC, name = "power_estimate", rawHex = it.method, value = "%.0f".format(java.util.Locale.US, it.cv), unit = "CV")
        }
    }

    fun resetPeaks() = _engine.update { it.copy(peakBoostBar = null, peakCv = null, minTiming = null) }

    private val _engine = MutableStateFlow(EngineState())
    val engine: StateFlow<EngineState> = _engine.asStateFlow()
    private var liveJob: Job? = null

    private fun engineTask(label: String, block: suspend () -> Unit) {
        if (_engine.value.busy != null) return
        _engine.update { it.copy(busy = label, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                _engine.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                _engine.update { it.copy(busy = null) }
            }
        }
    }

    /** Polls the full list, or with [dash] the dashboard's smaller, faster set. */
    fun startLive(dash: Boolean = false) {
        if (liveJob?.isActive == true) return
        _engine.update { it.copy(live = true, dash = dash, message = null) }
        liveJob = g.scope.launch {
            try {
                val sup = g.obd.supportedPids()
                _engine.update { it.copy(supported = sup) }
                val list = if (dash) io.github.gustavotm7.obd.obd.Pids.DASH else io.github.gustavotm7.obd.obd.Pids.LIVE
                val pids = list.filter { it in sup }
                while (_engine.value.live) {
                    val v = g.obd.readLive(pids)
                    _engine.update { st ->
                        val all = st.values + v
                        val raw = all.mapValues { it.value.value }
                        val boost = raw[0x0B]?.let { m -> raw[0x33]?.let { b -> (m - b) / 100 } }
                        val power = io.github.gustavotm7.obd.obd.Power.estimate(raw, profile.displacementL)
                        st.copy(
                            values = all,
                            power = power,
                            peakBoostBar = maxOf(st.peakBoostBar ?: -9.0, boost ?: -9.0).takeIf { it > -9 },
                            peakCv = maxOf(st.peakCv ?: 0.0, power?.cv ?: 0.0).takeIf { it > 0 },
                            minTiming = raw[0x0E]?.let { t -> minOf(st.minTiming ?: t, t) } ?: st.minTiming,
                        )
                    }
                    if (power()) logPower()
                    delay(if (dash) 50 else 150)
                }
            } catch (e: Exception) {
                _engine.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                _engine.update { it.copy(live = false) }
            }
        }
    }

    fun stopLive() = _engine.update { it.copy(live = false) }

    fun readEngineCodes() = engineTask("Reading codes…") {
        val c = g.obd.codes()
        val r = g.obd.readiness()
        _engine.update { it.copy(codes = c, readiness = r) }
    }

    fun readFreezeFrame() = engineTask("Reading freeze frame…") {
        val f = g.obd.freezeFrame()
        _engine.update { it.copy(freeze = f) }
    }

    fun readVin() = engineTask("Reading VIN…") {
        val v = g.obd.vin()
        _engine.update { it.copy(vin = v, message = if (v == null) "No VIN reply" else null) }
    }

    fun askClearEngine() = _engine.update { it.copy(confirmClear = true) }
    fun cancelClearEngine() = _engine.update { it.copy(confirmClear = false) }

    fun clearEngine() {
        _engine.update { it.copy(confirmClear = false) }
        logger.log(Source.TERM, name = "confirmed", rawHex = "04", value = "Clear engine codes")
        engineTask("Clearing engine codes…") {
            val ok = g.obd.clearCodes()
            val c = g.obd.codes()
            val r = g.obd.readiness()
            _engine.update { it.copy(codes = c, readiness = r, message = if (ok) "Engine codes cleared" else "Clear not confirmed by the ECU") }
        }
    }

    // ---------------------------------------------------------------- CAN explorer

    data class ExplorerState(
        val seen: List<io.github.gustavotm7.obd.can.SeenId> = emptyList(),
        val selected: Set<String> = emptySet(),
        val a: io.github.gustavotm7.obd.can.Capture? = null,
        val b: io.github.gustavotm7.obd.can.Capture? = null,
        val ranking: List<io.github.gustavotm7.obd.can.DiffRank> = emptyList(),
        val busy: String? = null,
        val message: String? = null,
        val mappings: List<io.github.gustavotm7.obd.vehicles.SignalMapping> = emptyList(),
        val watching: io.github.gustavotm7.obd.vehicles.SignalMapping? = null,
        val watchValue: Double? = null,
        val watchRaw: String? = null,
    )

    private val _explorer = MutableStateFlow(ExplorerState(mappings = g.mappings))
    val explorer: StateFlow<ExplorerState> = _explorer.asStateFlow()
    private var watchJob: Job? = null

    private fun explorerTask(label: String, block: suspend () -> Unit) {
        if (_explorer.value.busy != null || wheels.isRunning) {
            if (wheels.isRunning) _explorer.update { it.copy(message = "Stop the wheel monitor first: both use ATMA.") }
            return
        }
        stopWatch()
        _explorer.update { it.copy(busy = label, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                _explorer.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                _explorer.update { it.copy(busy = null) }
            }
        }
    }

    fun discoverIds() = explorerTask("Listening to the bus…") {
        val n = 25
        val seen = g.explorer.discover(bursts = n) { k -> _explorer.update { it.copy(busy = "Listening to the bus… $k/$n") } }
        _explorer.update { st -> st.copy(seen = seen, selected = seen.map { it.id }.toSet(), a = null, b = null, ranking = emptyList()) }
    }

    fun toggleId(id: String) = _explorer.update { st ->
        st.copy(selected = if (id in st.selected) st.selected - id else st.selected + id)
    }

    fun capture(which: Char) {
        val ids = _explorer.value.selected.sorted()
        if (ids.isEmpty()) {
            _explorer.update { it.copy(message = "Find IDs first, then pick at least one.") }
            return
        }
        explorerTask("Capturing $which…") {
            val c = g.explorer.capture(which.toString(), ids, perIdMs = 1000) { k ->
                _explorer.update { it.copy(busy = "Capturing $which… ${ids[k - 1]} ($k/${ids.size})") }
            }
            _explorer.update { st ->
                val a = if (which == 'A') c else st.a
                val b = if (which == 'B') c else st.b
                st.copy(a = a, b = b, ranking = if (a != null && b != null) io.github.gustavotm7.obd.can.ByteDiff.rank(a.frames, b.frames) else emptyList())
            }
        }
    }

    fun saveMapping(m: io.github.gustavotm7.obd.vehicles.SignalMapping) {
        val list = g.mappings.filter { it.name != m.name } + m
        g.mappings = list
        logger.log(Source.SYS, name = "mapping_saved", id = m.id, rawHex = m.name, value = m.describe())
        _explorer.update { it.copy(mappings = list, message = "Saved \"${m.name}\" to ${profile.displayName}") }
    }

    fun deleteMapping(m: io.github.gustavotm7.obd.vehicles.SignalMapping) {
        val list = g.mappings.filter { it != m }
        g.mappings = list
        if (_explorer.value.watching == m) stopWatch()
        _explorer.update { it.copy(mappings = list) }
    }

    fun watch(m: io.github.gustavotm7.obd.vehicles.SignalMapping) {
        if (wheels.isRunning) {
            _explorer.update { it.copy(message = "Stop the wheel monitor first: both use ATMA.") }
            return
        }
        stopWatch()
        _explorer.update { it.copy(watching = m, watchValue = null, watchRaw = null) }
        watchJob = g.scope.launch {
            try {
                while (_explorer.value.watching == m) {
                    g.explorer.watch(m.id, 1000) { data ->
                        _explorer.update { it.copy(watchValue = m.decode(data), watchRaw = data.joinToString(" ") { b -> "%02X".format(b) }) }
                    }
                }
                g.explorer.restore()
            } catch (e: Exception) {
                _explorer.update { it.copy(message = e.message, watching = null) }
            }
        }
    }

    fun stopWatch() = _explorer.update { it.copy(watching = null) }

    // ---------------------------------------------------------------- all-module scan

    data class ScanState(
        val modules: List<io.github.gustavotm7.obd.diag.ModuleInfo> = emptyList(),
        val scanned: Boolean = false,
        val busy: String? = null,
        val message: String? = null,
        val confirmClear: io.github.gustavotm7.obd.diag.ModuleInfo? = null,
    )

    private val _scan = MutableStateFlow(ScanState())
    val scan: StateFlow<ScanState> = _scan.asStateFlow()

    private fun scanTask(label: String, block: suspend () -> Unit) {
        if (_scan.value.busy != null) return
        _scan.update { it.copy(busy = label, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                _scan.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                _scan.update { it.copy(busy = null) }
            }
        }
    }

    /** Probes every likely diagnostic address, then reads identification and codes. Read-only. */
    fun scanModules() = scanTask("Scanning…") {
        val broadcast = _explorer.value.seen.map { it.id }.toSet() + profile.busIds
        val found = g.modules.scan(broadcastIds = broadcast) { done, total, n ->
            _scan.update { it.copy(busy = "Scanning address $done of $total · $n module(s) found") }
        }
        _scan.update { it.copy(modules = found, scanned = true) }
        // The engine's OBD codes and readiness belong in the same picture.
        runCatching {
            val c = g.obd.codes()
            val r = g.obd.readiness()
            val vin = _engine.value.vin ?: g.obd.vin()
            _engine.update { it.copy(codes = c, readiness = r, vin = vin) }
        }
    }

    fun rereadModule(m: io.github.gustavotm7.obd.diag.ModuleInfo) = scanTask("Reading ${m.name}…") {
        val r = g.modules.readCodes(m)
        _scan.update { st -> st.copy(modules = st.modules.map { if (it.req == m.req) it.copy(codes = r) else it }) }
    }

    fun askClearModule(m: io.github.gustavotm7.obd.diag.ModuleInfo) = _scan.update { it.copy(confirmClear = m) }
    fun cancelClearModule() = _scan.update { it.copy(confirmClear = null) }

    fun clearModule() {
        val m = _scan.value.confirmClear ?: return
        _scan.update { it.copy(confirmClear = null) }
        logger.log(Source.TERM, name = "confirmed", id = m.req, rawHex = "14 FF 00", value = "Clear codes: ${m.name}")
        scanTask("Clearing ${m.name}…") {
            val r = g.modules.clearCodes(m)
            if (r.ok && m.req == profile.absRequestId) wheels.codesCleared()
            val after = g.modules.readCodes(m)
            _scan.update { st ->
                st.copy(
                    modules = st.modules.map { if (it.req == m.req) it.copy(codes = after) else it },
                    message = if (r.ok) "${m.name}: codes cleared" else "${m.name}: ${r.message}",
                )
            }
        }
    }

    fun healthReport(): String = io.github.gustavotm7.obd.diag.HealthReport.build(
        profile = profile,
        nowMs = System.currentTimeMillis(),
        adapter = (session.state.value as? io.github.gustavotm7.obd.elm.SessionState.Ready)?.info,
        vin = _engine.value.vin,
        modules = _scan.value.modules,
        engineCodes = _engine.value.codes,
        readiness = _engine.value.readiness,
        wheels = wheels.state.value.report,
    ).also { text ->
        text.lines().forEach { if (it.isNotBlank()) logger.log(Source.REPORT, name = "health", value = it.trim()) }
    }

    // ---------------------------------------------------------------- ABS module

    private val _absResult = MutableStateFlow<io.github.gustavotm7.obd.diag.DiagResult?>(null)
    val absResult: StateFlow<io.github.gustavotm7.obd.diag.DiagResult?> = _absResult.asStateFlow()

    private val _absBusy = MutableStateFlow<String?>(null)
    val absBusy: StateFlow<String?> = _absBusy.asStateFlow()

    private val _absConfirm = MutableStateFlow(false)
    /** True while the "clear ABS codes?" dialog is shown. */
    val absConfirm: StateFlow<Boolean> = _absConfirm.asStateFlow()

    fun readAbs() {
        if (_absBusy.value != null) return
        _absBusy.value = "Reading ABS codes…"
        g.scope.launch {
            _absResult.value = g.abs.readCodes()
            _absBusy.value = null
        }
    }

    fun askClearAbs() { _absConfirm.value = true }
    fun cancelClearAbs() { _absConfirm.value = false }

    fun clearAbs() {
        _absConfirm.value = false
        if (_absBusy.value != null) return
        _absBusy.value = "Clearing ABS codes…"
        logger.log(Source.TERM, name = "confirmed", rawHex = "14 FF 00", value = "Clear ABS codes")
        g.scope.launch {
            val r = g.abs.clearCodes()
            if (r.ok) wheels.codesCleared()
            _absResult.value = if (r.ok) g.abs.readCodes().let { it.copy(message = "Cleared. Now: ${it.message}") } else r
            _absBusy.value = null
        }
    }

    fun setCircumference(m: Double) {
        g.circumferenceM = m
    }

    val defaultCircumferenceM: Double get() = profile.wheels?.defaultCircumferenceM ?: 2.0

    override fun onCleared() {
        gps.stop()
        super.onCleared()
    }

    // ---------------------------------------------------------------- terminal

    fun submit(input: String) = submitAll(listOf(input))

    /** Queues one command or a quick-button macro; each command is checked when its turn comes. */
    fun submitAll(commands: List<String>) {
        queue.trySend(Batch(commands, confirmed = false))
    }

    fun confirmPending() {
        val d = _pendingConfirm.value ?: return
        _pendingConfirm.value = null
        logger.log(Source.TERM, name = "confirmed", rawHex = d.command, value = d.title)
        queue.trySend(Batch(listOf(d.command), confirmed = true))
    }

    private suspend fun runBatch(b: Batch) {
        for (c in b.commands) {
            val d = CommandGuard.check(c)
            val ok = when {
                d is GuardDecision.Allowed -> sendNow(d.command)
                d is GuardDecision.NeedsConfirm && b.confirmed -> sendNow(d.command)
                d is GuardDecision.NeedsConfirm -> { _pendingConfirm.value = d; false }
                d is GuardDecision.Blocked -> {
                    add(TermLine.Kind.CMD, d.command.ifEmpty { "(empty)" })
                    add(TermLine.Kind.ERROR, "Blocked: ${d.reason}")
                    logger.log(Source.TERM, name = "blocked", rawHex = d.command, value = d.reason)
                    false
                }
                else -> false
            }
            if (!ok) return // stop a macro at the first problem
        }
    }

    fun cancelPending() {
        _pendingConfirm.value?.let {
            add(TermLine.Kind.INFO, "Cancelled ${it.command}")
            logger.log(Source.TERM, name = "cancelled", rawHex = it.command)
        }
        _pendingConfirm.value = null
    }

    fun clearTerminal() {
        _term.value = emptyList()
    }

    /** Returns false if the command could not be sent or timed out. */
    private suspend fun sendNow(cmd: String): Boolean {
        add(TermLine.Kind.CMD, cmd)
        remember(cmd)
        if (session.state.value !is SessionState.Ready) {
            add(TermLine.Kind.ERROR, "Not connected. Connect to the adapter (or the demo) first.")
            return false
        }
        return try {
            val r = session.command(cmd)
            when {
                r.error == ElmError.TIMEOUT -> {
                    add(TermLine.Kind.ERROR, "No reply in time${if (r.lines.isNotEmpty()) ": " + r.text else ""}")
                    false
                }
                r.lines.isEmpty() -> { add(TermLine.Kind.INFO, "(empty reply, ${r.elapsedMs} ms)"); true }
                else -> {
                    val kind = if (r.error != null) TermLine.Kind.ERROR else TermLine.Kind.REPLY
                    r.lines.forEach { add(kind, it) }
                    add(TermLine.Kind.INFO, "${r.elapsedMs} ms")
                    true
                }
            }
        } catch (e: Exception) {
            add(TermLine.Kind.ERROR, e.message ?: e.javaClass.simpleName)
            false
        }
    }

    private fun add(kind: TermLine.Kind, text: String) {
        _term.update { (it + TermLine(kind, text)).takeLast(MAX_LINES) }
    }

    private fun remember(cmd: String) {
        _history.update { (listOf(cmd) + it.filter { h -> h != cmd }).take(30) }
    }

    // ---------------------------------------------------------------- persistence

    private fun loadLast(): LastDevice? {
        val a = g.prefs.getString("last_addr", null) ?: return null
        val kind = runCatching { FoundDevice.Kind.valueOf(g.prefs.getString("last_kind", "BLE")!!) }
            .getOrDefault(FoundDevice.Kind.BLE)
        return LastDevice(a, g.prefs.getString("last_name", a) ?: a, kind)
    }

    private fun saveLast(d: LastDevice) {
        g.prefs.edit().putString("last_addr", d.address).putString("last_name", d.name)
            .putString("last_kind", d.kind.name).apply()
        _lastDevice.value = d
    }

    companion object {
        const val MAX_LINES = 500
    }
}
