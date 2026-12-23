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
import kotlinx.coroutines.flow.first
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

    /** Reconnect to the last adapter when the app starts (on by default). */
    var autoConnect: Boolean
        get() = g.prefs.getBoolean("auto_connect", true)
        set(v) { g.prefs.edit().putBoolean("auto_connect", v).apply(); _autoConnectFlow.value = v }
    private val _autoConnectFlow = MutableStateFlow(g.prefs.getBoolean("auto_connect", true))
    val autoConnectFlow: StateFlow<Boolean> = _autoConnectFlow.asStateFlow()

    /** Scan all systems as soon as an adapter is connected (on by default). */
    var autoScan: Boolean
        get() = g.prefs.getBoolean("auto_scan", true)
        set(v) { g.prefs.edit().putBoolean("auto_scan", v).apply(); _autoScanFlow.value = v }
    private val _autoScanFlow = MutableStateFlow(g.prefs.getBoolean("auto_scan", true))
    val autoScanFlow: StateFlow<Boolean> = _autoScanFlow.asStateFlow()

    private val _tool = MutableStateFlow<ToolId?>(null)
    val tool: StateFlow<ToolId?> = _tool.asStateFlow()
    fun openTool(t: ToolId?) { _tool.value = t }

    /** Called once the UI has checked permissions; connects at most once per app start. */
    fun maybeAutoConnect() {
        if (g.autoConnectTried) return
        g.autoConnectTried = true
        val last = _lastDevice.value
        if (!autoConnect || last == null) return
        if (last.kind != FoundDevice.Kind.WIFI && (!io.github.gustavotm7.obd.bt.BtPermissions.granted(getApplication()) || !scanner.isEnabled)) return
        if (session.state.value != SessionState.Disconnected) return
        connectLast()
    }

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
        if (d.kind == FoundDevice.Kind.WIFI) {
            val (host, port) = io.github.gustavotm7.obd.transport.WifiTransport.parse(d.address) ?: return
            stopScan()
            saveLast(LastDevice(d.address, d.name, d.kind))
            start(io.github.gustavotm7.obd.transport.WifiTransport(getApplication(), host, port))
            return
        }
        val adapter = scanner.adapter ?: return
        val dev = scanner.remoteDevice(d.address) ?: return
        stopScan()
        saveLast(LastDevice(d.address, d.name, d.kind))
        val t: Transport = when (d.kind) {
            FoundDevice.Kind.BLE -> BleTransport(getApplication(), dev)
            else -> ClassicTransport(adapter, dev)
        }
        start(t)
    }

    /** Connects to a Wi-Fi adapter at "host:port" (default 192.168.0.10:35000). */
    fun connectWifi(address: String): Boolean {
        val (host, port) = io.github.gustavotm7.obd.transport.WifiTransport.parse(address) ?: return false
        connect(FoundDevice("$host:$port", "Wi-Fi $host:$port", null, FoundDevice.Kind.WIFI))
        return true
    }

    fun connectLast() {
        val l = _lastDevice.value ?: return
        connect(FoundDevice(l.address, l.name, null, l.kind))
    }

    fun connectDemo(car: io.github.gustavotm7.obd.transport.DemoCar = io.github.gustavotm7.obd.transport.DemoCar.GENESIS) {
        stopScan()
        start(DemoTransport(scripted = true, faults = true, car = car))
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
    private fun compressGaps(f: List<io.github.gustavotm7.obd.log.RecordedFrame>) = io.github.gustavotm7.obd.log.LogReader.compressGaps(f)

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
    /** "ISO 15765-4 CAN (11-bit, 500 kbps)" once "any car" has found the protocol. */
    fun detectedProtocol(): String? = g.obd.protocolNumber?.let { io.github.gustavotm7.obd.obd.ObdService.PROTOCOLS[it] }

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
        /** Every freeze frame the ECU keeps; usually just frame 0 (= [freeze]). */
        val freezes: List<io.github.gustavotm7.obd.obd.FreezeFrame> = emptyList(),
        val vin: String? = null,
        val busy: String? = null,
        val message: String? = null,
        val confirmClear: Boolean = false,
        val dash: Boolean = false,
        val power: io.github.gustavotm7.obd.obd.Power.Estimate? = null,
        val peakBoostBar: Double? = null,
        val peakCv: Double? = null,
        val minTiming: Double? = null,
        /** Live reads per second, over the last few seconds. */
        val hz: Double = 0.0,
        /** OBD standard, fuel type, odometer (where the car reports them). */
        val info: io.github.gustavotm7.obd.obd.VehicleInfo? = null,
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
        _live.update { it.copy(running = false) }
        pro.disarm()
        _engine.update { it.copy(live = true, dash = dash, message = null) }
        liveJob = g.scope.launch {
            session.holdFastLink(true)
            try {
                val sup = g.obd.supportedPids()
                _engine.update { it.copy(supported = sup) }
                val list = if (dash) io.github.gustavotm7.obd.obd.Pids.DASH else io.github.gustavotm7.obd.obd.Pids.LIVE
                val pids = list.filter { it in sup }
                var rounds = 0
                var t0 = System.nanoTime()
                while (_engine.value.live) {
                    val v = g.obd.readLive(pids)
                    rounds++
                    val dt = (System.nanoTime() - t0) / 1e9
                    val hz = if (dt > 0) rounds / dt else 0.0
                    if (dt > 5) { rounds = 0; t0 = System.nanoTime() }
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
                            hz = hz,
                        )
                    }
                    if (power()) logPower()
                    delay(if (dash) 50 else 150)
                }
            } catch (e: Exception) {
                _engine.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                session.holdFastLink(false)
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
        val fs = g.obd.freezeFrames()
        _engine.update { it.copy(freeze = fs.firstOrNull(), freezes = fs) }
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

    // ---------------------------------------------------------------- live data

    data class LiveState(
        val running: Boolean = false,
        val selected: List<Int> = emptyList(),
        val graphed: List<Int> = emptyList(),
        val supported: Set<Int>? = null,
        val values: Map<Int, Double> = emptyMap(),
        val min: Map<Int, Double> = emptyMap(),
        val max: Map<Int, Double> = emptyMap(),
        val series: Map<Int, List<Pair<Long, Double>>> = emptyMap(),
        val nowMs: Long = 0,
        val hz: Double = 0.0,
        val message: String? = null,
    )

    private val defaultLive = listOf(0x0C, 0x0D, 0x05, 0x0F, 0x0B, io.github.gustavotm7.obd.obd.Virtual.BOOST, 0x0E, 0x11, 0x06, 0x07, 0x24, 0x42)

    private fun loadLiveSelection(): List<Int> =
        g.prefs.getString("live_${profile.id}", null)?.split(",")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.isNotEmpty() } ?: defaultLive

    private val _live = MutableStateFlow(LiveState(selected = loadLiveSelection(), graphed = listOf(0x0C)))
    val live: StateFlow<LiveState> = _live.asStateFlow()
    private var livePoll: Job? = null
    private val liveSeries = HashMap<Int, io.github.gustavotm7.obd.obd.LiveSeries>()

    val livePresets: List<Pair<String, List<Int>>> = listOf(
        "Essentials" to listOf(0x0C, 0x0D, 0x05, 0x0F, 0x04, 0x11, 0x42),
        "Fuel" to listOf(0x0C, 0x06, 0x07, 0x24, 0x34, 0x44, 0x10, 0x04),
        "Turbo" to listOf(0x0C, 0x0B, 0x33, io.github.gustavotm7.obd.obd.Virtual.BOOST, 0x0F, 0x0E, 0x11, io.github.gustavotm7.obd.obd.Virtual.POWER),
    )

    /** Everything that can be selected: the PIDs the app decodes, plus calculated values. */
    val livePickable: List<Int> get() = io.github.gustavotm7.obd.obd.Pids.ALL.keys.sorted() +
        listOf(io.github.gustavotm7.obd.obd.Virtual.BOOST, io.github.gustavotm7.obd.obd.Virtual.POWER) +
        io.github.gustavotm7.obd.obd.CustomPids.all.map { it.id }

    fun setLiveSelection(ids: List<Int>) {
        g.prefs.edit().putString("live_${profile.id}", ids.joinToString(",")).apply()
        _live.update { st -> st.copy(selected = ids, graphed = st.graphed.filter { it in ids }) }
    }

    fun toggleGraph(id: Int) = _live.update { st ->
        val g2 = if (id in st.graphed) st.graphed - id else (st.graphed + id).takeLast(4)
        st.copy(graphed = g2)
    }

    fun resetLiveStats() {
        liveSeries.values.forEach { it.reset() }
        _live.update { it.copy(min = emptyMap(), max = emptyMap(), series = emptyMap()) }
    }

    fun startLiveData() {
        if (livePoll?.isActive == true) return
        stopLive() // the performance gauges use the same requests
        pro.disarm()
        _live.update { it.copy(running = true, message = null) }
        livePoll = g.scope.launch {
            session.holdFastLink(true)
            try {
                val sup = g.obd.supportedPids()
                _live.update { it.copy(supported = sup) }
                var frames = 0
                var t0 = System.nanoTime()
                while (_live.value.running) {
                    val sel = _live.value.selected
                    val pids = sel.flatMap { io.github.gustavotm7.obd.obd.Virtual.needs(it) }.distinct().filter { it in sup }
                    val customs = sel.mapNotNull { io.github.gustavotm7.obd.obd.CustomPids.byId(it) }
                    val read = g.obd.readLive(pids).mapValues { it.value.value } + g.obd.readCustom(customs)
                    val now = System.nanoTime() / 1_000_000
                    val values = HashMap(read)
                    val map = read[0x0B]; val baro = read[0x33]
                    if (map != null && baro != null) values[io.github.gustavotm7.obd.obd.Virtual.BOOST] = (map - baro) / 100
                    io.github.gustavotm7.obd.obd.Power.estimate(read, profile.displacementL)?.let { values[io.github.gustavotm7.obd.obd.Virtual.POWER] = it.cv }
                    for ((id, v) in values) liveSeries.getOrPut(id) { io.github.gustavotm7.obd.obd.LiveSeries() }.add(now, v)
                    frames++
                    val dt = (System.nanoTime() - t0) / 1e9
                    val hz = if (dt > 0) frames / dt else 0.0
                    if (dt > 5) { frames = 0; t0 = System.nanoTime() }
                    _live.update { st ->
                        st.copy(
                            values = st.values + values,
                            min = liveSeries.mapValues { it.value.min },
                            max = liveSeries.mapValues { it.value.max },
                            series = st.graphed.associateWith { liveSeries[it]?.points() ?: emptyList() },
                            nowMs = now,
                            hz = hz,
                        )
                    }
                }
            } catch (e: Exception) {
                _live.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                session.holdFastLink(false)
                _live.update { it.copy(running = false) }
            }
        }
    }

    fun stopLiveData() = _live.update { it.copy(running = false) }

    // ---------------------------------------------------------------- VIN plate

    private val _plateVin = MutableStateFlow<String?>(null)
    /** VIN scanned from the car's plate or sticker this session. */
    val plateVin: StateFlow<String?> = _plateVin.asStateFlow()

    fun setPlateVin(v: String) {
        _plateVin.value = v
        logger.log(Source.SYS, name = "vin_plate", rawHex = v, value = if (io.github.gustavotm7.obd.vin.Vin.checkDigitValid(v)) "check digit ok" else "check digit not valid")
    }

    // ---------------------------------------------------------------- guided workflows

    private val _workflow = MutableStateFlow<Pair<WorkflowId, io.github.gustavotm7.obd.workflows.Workflow>?>(null)
    val workflow: StateFlow<Pair<WorkflowId, io.github.gustavotm7.obd.workflows.Workflow>?> = _workflow.asStateFlow()
    private var workflowLog: Job? = null

    fun startWorkflow(id: WorkflowId) {
        closeWorkflow()
        stopLiveData()
        stopLive()
        val wf = when (id) {
            WorkflowId.PRE_PURCHASE -> io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow(g.obd, g.modules, profile)
            WorkflowId.BATTERY -> io.github.gustavotm7.obd.workflows.BatteryWorkflow(g.obd)
            WorkflowId.FUEL_TRIMS -> io.github.gustavotm7.obd.workflows.FuelTrimWorkflow(g.obd)
            WorkflowId.MISFIRE -> io.github.gustavotm7.obd.workflows.MisfireWorkflow(g.obd, profile.cylinders)
            WorkflowId.SENSORS -> io.github.gustavotm7.obd.workflows.SensorSanityWorkflow(g.obd)
            WorkflowId.WARM_UP -> io.github.gustavotm7.obd.workflows.WarmUpWorkflow(g.obd)
            WorkflowId.TURBO_PULL -> io.github.gustavotm7.obd.workflows.TurboPullWorkflow(g.obd, profile)
            WorkflowId.READINESS -> io.github.gustavotm7.obd.workflows.ReadinessDriveWorkflow(g.obd)
            WorkflowId.AFTER_REPAIR -> io.github.gustavotm7.obd.workflows.AfterRepairWorkflow(g.obd, g.modules, profile) { wheels.codesCleared() }
            WorkflowId.WHEEL_SENSOR -> io.github.gustavotm7.obd.workflows.WheelSensorWorkflow(wheels, g.abs)
        }
        logger.log(Source.SYS, name = "workflow_start", rawHex = wf.title)
        wf.start(g.scope)
        _workflow.value = id to wf
        workflowLog = g.scope.launch {
            val done = wf.state.first { it.done }
            done.findings?.forEach { logger.log(Source.REPORT, name = "workflow ${wf.title}", rawHex = it.severity.name, value = it.title + if (it.detail.isNotEmpty()) " — ${it.detail}" else "") }
            done.error?.let { logger.log(Source.SYS, name = "workflow_error", rawHex = wf.title, value = it) }
        }
    }

    /** Workflows that need something this vehicle has (a turbo, a wheel-counter mapping). */
    fun workflowAvailable(id: WorkflowId): Boolean = when (id) {
        WorkflowId.TURBO_PULL -> profile.turbo
        WorkflowId.WHEEL_SENSOR -> wheels.supported && g.abs.supported
        else -> true
    }

    fun closeWorkflow() {
        _workflow.value?.second?.cancel()
        workflowLog?.cancel()
        _workflow.value = null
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
        val confirmClearAll: Boolean = false,
        val lastScanMs: Long? = null,
        /** Progress of a running scan (null when idle). */
        val progress: io.github.gustavotm7.obd.diag.ScanProgress? = null,
        val summary: io.github.gustavotm7.obd.diag.ScanSummary? = null,
        /** Modules saved for this car (by VIN), with the user's choice of which to read. */
        val car: io.github.gustavotm7.obd.diag.ModuleStore.Car? = null,
        val vin: String? = null,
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

    private var scanJob: Job? = null

    /**
     * Reads the car's modules: the saved list for this VIN if there is one (fast), else a quick
     * scan of the maker's ranges. [full] probes every address and saves what it finds. Runs in
     * the background; modules appear as they are read, and [stopModuleScan] ends it.
     */
    fun scanModules(full: Boolean = false, include29: Boolean? = null) {
        if (_scan.value.busy != null) return
        _scan.update { it.copy(busy = if (full) "Finding every module…" else "Scanning…", message = null, progress = null) }
        scanJob = g.scope.launch {
            val found = mutableListOf<io.github.gustavotm7.obd.diag.ModuleInfo>()
            try {
                val broadcast = _explorer.value.seen.map { it.id }.toSet() + profile.busIds
                g.modules.scan(
                    broadcastIds = broadcast, full = full, include29 = include29,
                    onProgress = { p -> _scan.update { it.copy(busy = p.text(), progress = p) } },
                    onModule = { m -> found += m; _scan.update { it.copy(modules = found.toList(), scanned = true) } },
                )
                _scan.update { it.copy(modules = found.toList(), scanned = true, lastScanMs = System.currentTimeMillis(), busy = "Reading engine (OBD-II)…", progress = null) }
                // The engine's OBD codes, readiness, freeze frame and VIN belong in the same picture.
                readEngineSummary()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _scan.update { it.copy(modules = found.toList(), message = "Scan stopped · ${found.size} module(s) read") }
            } catch (e: Exception) {
                _scan.update { it.copy(message = e.message ?: e.javaClass.simpleName) }
            } finally {
                val vin = g.modules.lastSummary?.vin ?: _engine.value.vin
                _scan.update { it.copy(busy = null, progress = null, summary = g.modules.lastSummary, vin = vin, car = g.moduleStore.load(vin)) }
            }
        }
    }

    fun stopModuleScan() { scanJob?.cancel() }

    /** The make the code list applies to: from the VIN, else the profile (the BK2 is a Hyundai). */
    fun codeListBrand(): io.github.gustavotm7.obd.vin.Brand = io.github.gustavotm7.obd.diag.ScanPlan.brandFor(
        io.github.gustavotm7.obd.vin.Makes.brand(_engine.value.vin), profile,
    )

    private fun useCodeListFor(vin: String?) {
        val brand = io.github.gustavotm7.obd.diag.ScanPlan.brandFor(io.github.gustavotm7.obd.vin.Makes.brand(vin), profile)
        io.github.gustavotm7.obd.diag.DtcDescriptions.useFor(brand, g.codeList(brand))
    }

    /** Adds a CSV code list (code, description) for the car's make; later imports add to it. */
    fun importCodeList(text: String) {
        val brand = codeListBrand()
        val (read, skipped) = io.github.gustavotm7.obd.diag.DtcDescriptions.parseList(text)
        val merged = g.codeList(brand) + read
        g.saveCodeList(brand, merged)
        io.github.gustavotm7.obd.diag.DtcDescriptions.useFor(brand, merged)
        _scan.update {
            it.copy(
                message = "${read.size} code description(s) added for ${brand.label} (${merged.size} in total)" +
                    if (skipped > 0) ", $skipped line(s) skipped" else "",
                // Refresh the lists so the new descriptions show.
                modules = it.modules.toList(),
            )
        }
        _engine.update { it.copy(codes = it.codes) }
    }

    /** Include or leave out a module in routine scans of this car. */
    fun setModuleSelected(a: io.github.gustavotm7.obd.diag.Address, selected: Boolean) {
        val car = g.moduleStore.setSelected(_scan.value.vin, a, selected)
        _scan.update { it.copy(car = car) }
    }

    /** Forgets this car's saved module list; the next scan starts from scratch. */
    fun forgetModules() {
        g.moduleStore.forget(_scan.value.vin)
        _scan.update { it.copy(car = null) }
    }

    private suspend fun readEngineSummary() {
        runCatching {
            val c = g.obd.codes()
            val r = g.obd.readiness()
            val vin = _engine.value.vin ?: g.obd.vin()
            val ffs = if (c.stored.isNotEmpty() || c.pending.isNotEmpty()) g.obd.freezeFrames() else emptyList()
            val info = runCatching { g.obd.vehicleInfo() }.getOrNull()
            useCodeListFor(vin)
            _engine.update { it.copy(codes = c, readiness = r, vin = vin, freeze = ffs.firstOrNull(), freezes = ffs, info = info) }
        }
    }

    fun askClearAll() = _scan.update { it.copy(confirmClearAll = true) }
    fun cancelClearAll() = _scan.update { it.copy(confirmClearAll = false) }

    /** Clears the engine (mode 04) and every module that reported codes, then reads them again. */
    fun clearAll() {
        _scan.update { it.copy(confirmClearAll = false) }
        logger.log(Source.TERM, name = "confirmed", rawHex = "04 + 14 FF 00", value = "Clear all codes")
        scanTask("Clearing all codes…") {
            val notes = mutableListOf<String>()
            val e = _engine.value.codes
            if (e != null && e.all.isNotEmpty()) {
                if (!g.obd.clearCodes()) notes += "engine: not confirmed"
            }
            val updated = _scan.value.modules.map { m ->
                if ((m.codes?.codes?.size ?: 0) == 0) return@map m
                val r = g.modules.clearCodes(m)
                if (r.ok && m.req == profile.absRequestId) wheels.codesCleared()
                if (!r.ok) notes += "${m.name}: ${r.message}"
                m.copy(codes = g.modules.readCodes(m))
            }
            _scan.update { it.copy(modules = updated, message = if (notes.isEmpty()) "All codes cleared" else "Cleared, except " + notes.joinToString("; ")) }
            readEngineSummary()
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

    // ---------------------------------------------------------------- reports

    private fun adapterText(): String? = (session.state.value as? SessionState.Ready)?.info?.let { "${it.version} · ${it.transport}" }

    private fun protocolText(): String? = detectedProtocol() ?: (session.state.value as? SessionState.Ready)?.info?.protocol

    private fun recallsFor(vin: String?): List<io.github.gustavotm7.obd.vin.Nhtsa.Recall>? =
        pro.vinLookup.value.takeIf { vin != null && it.vin == vin }?.recalls

    /** The report for what has been read so far (Codes screen). */
    fun reportFromState(): io.github.gustavotm7.obd.report.ReportInput {
        val e = _engine.value
        return io.github.gustavotm7.obd.report.ReportInput(
            title = "Vehicle health report",
            createdMs = System.currentTimeMillis(),
            profileName = profile.displayName,
            appVersion = io.github.gustavotm7.obd.BuildConfig.VERSION_NAME,
            vinEcu = e.vin, vinPlate = _plateVin.value, info = e.info,
            protocol = protocolText(), adapter = adapterText(),
            readiness = e.readiness, engine = e.codes, modules = _scan.value.modules,
            recalls = recallsFor(e.vin),
        )
    }

    /** The report for a finished pre-purchase check. */
    fun reportFromPrePurchase(
        wf: io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow,
        findings: List<io.github.gustavotm7.obd.workflows.Finding>,
    ): io.github.gustavotm7.obd.report.ReportInput {
        val d = wf.data
        return io.github.gustavotm7.obd.report.ReportInput(
            title = "Pre-purchase inspection",
            createdMs = System.currentTimeMillis(),
            profileName = profile.displayName,
            appVersion = io.github.gustavotm7.obd.BuildConfig.VERSION_NAME,
            vinEcu = d?.vinEcu, vinPlate = d?.vinExpected?.takeIf { it.isNotBlank() } ?: _plateVin.value,
            dashKm = d?.dashKm, info = d?.info, protocol = protocolText(), adapter = adapterText(),
            batteryV = d?.batteryV, readiness = wf.readinessRead, distanceSinceClearKm = d?.distanceSinceClearKm,
            engine = wf.engineCodes, modules = wf.modulesRead, monitors = d?.monitors,
            findings = findings, recalls = recallsFor(d?.vinEcu),
        )
    }

    /** Writes the report as a PDF in the app's cache (shared through the file provider). */
    suspend fun writePdf(r: io.github.gustavotm7.obd.report.ReportInput): java.io.File = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date(r.createdMs))
        val name = "OBDBench_" + (r.vinEcu ?: profile.id).filter { it.isLetterOrDigit() } + "_$stamp.pdf"
        io.github.gustavotm7.obd.report.PdfReport.write(app, r, java.io.File(java.io.File(app.cacheDir, "reports"), name))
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
        track.stopGps()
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

    /** Track mode: GPS logging, lap timer, lap analysis. */
    val track = TrackController(g, io.github.gustavotm7.obd.gps.GpsLogger(app, g.logger))

    /** Link speed test, monitor tests, custom PIDs, triggered capture, online VIN lookup. */
    val pro = ProControllers(g, stopOtherPolling = { stopLive(); stopLiveData() }, liveSelection = { _live.value.selected })

    /** Adapter associated through the system picker (Android companion device), if any. */
    private val _companion = MutableStateFlow(io.github.gustavotm7.obd.bt.CompanionPairing.associated(app).firstOrNull())
    val companion: StateFlow<String?> = _companion.asStateFlow()

    private val _connectInRange = MutableStateFlow(g.prefs.getBoolean("connect_in_range", true))
    val connectInRange: StateFlow<Boolean> = _connectInRange.asStateFlow()
    fun setConnectInRange(on: Boolean) {
        g.prefs.edit().putBoolean("connect_in_range", on).apply()
        _connectInRange.value = on
    }

    /** The system picker returned an adapter: remember it, watch for it, connect. */
    fun pairedWithSystem(address: String, name: String) {
        _companion.value = address
        val watching = io.github.gustavotm7.obd.bt.CompanionPairing.observe(getApplication(), address)
        logger.log(Source.SYS, name = "companion_paired", rawHex = address, value = if (watching) "presence observed" else "no presence events")
        connect(FoundDevice(address, name, null, FoundDevice.Kind.BLE))
    }

    // Declared last: it uses state defined above.
    init {
        // On every new connection: scan all systems if enabled. Replays and the demo too, so the
        // workflow can be tried without a car.
        viewModelScope.launch {
            var wasReady = session.state.value is SessionState.Ready
            session.state.collect { st ->
                val ready = st is SessionState.Ready
                if (ready && !wasReady && autoScan) scanModules()
                if (!ready && wasReady) _live.update { it.copy(running = false) }
                wasReady = ready
            }
        }
    }

    companion object {
        const val MAX_LINES = 500
    }
}
