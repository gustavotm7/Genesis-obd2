package io.github.gustavotm7.obd.control

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.bt.BtPermissions
import io.github.gustavotm7.obd.bt.CompanionPairing
import io.github.gustavotm7.obd.bt.FoundDevice
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.support.CarRecord
import io.github.gustavotm7.obd.log.RecordedFrame
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.transport.BleTransport
import io.github.gustavotm7.obd.transport.ClassicTransport
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.transport.WifiTransport
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A saved adapter for one-tap reconnect. */
data class LastDevice(val address: String, val name: String, val kind: FoundDevice.Kind)

/** Finding, connecting and remembering adapters, plus the demo cars and log replays. */
class ConnectionController(private val g: AppGraph, private val app: Application) {
    private val _last = MutableStateFlow(loadLast())
    val last: StateFlow<LastDevice?> = _last.asStateFlow()

    val autoConnect = PrefToggle(g.prefs, "auto_connect", true)

    /** Connect when the paired adapter comes into range, also with the app closed. */
    val connectInRange = PrefToggle(g.prefs, "connect_in_range", true)

    /** Adapter associated through the system picker (Android companion device), if any. */
    private val _companion = MutableStateFlow(CompanionPairing.associated(app).firstOrNull())
    val companion: StateFlow<String?> = _companion.asStateFlow()

    private val _replayError = MutableStateFlow<String?>(null)
    val replayError: StateFlow<String?> = _replayError.asStateFlow()

    private var scanTimeout: Job? = null
    private var autoConnectTried = false

    /** Called once the UI has checked permissions; connects at most once per app start. */
    fun maybeAutoConnect() {
        if (autoConnectTried) return
        autoConnectTried = true
        val l = _last.value ?: return
        if (!autoConnect.on.value || g.session.state.value != SessionState.Disconnected) return
        if (l.kind != FoundDevice.Kind.WIFI && (!BtPermissions.granted(app) || !g.scanner.isEnabled)) return
        connectLast()
    }

    fun startScan() {
        g.scanner.startScan()
        scanTimeout?.cancel()
        scanTimeout = g.scope.launch {
            delay(SCAN_MS)
            g.scanner.stopScan()
        }
    }

    fun stopScan() {
        scanTimeout?.cancel()
        g.scanner.stopScan()
    }

    fun connect(d: FoundDevice) {
        val t: Transport = when (d.kind) {
            FoundDevice.Kind.WIFI -> WifiTransport.parse(d.address)?.let { (host, port) -> WifiTransport(app, host, port) }
            FoundDevice.Kind.BLE -> g.scanner.remoteDevice(d.address)?.let { BleTransport(app, it) }
            else -> g.scanner.adapter?.let { a -> g.scanner.remoteDevice(d.address)?.let { ClassicTransport(a, it) } }
        } ?: return
        saveLast(LastDevice(d.address, d.name, d.kind))
        open(t)
    }

    /** Connects to a Wi-Fi adapter at "host:port" (default 192.168.0.10:35000). False: not an address. */
    fun connectWifi(address: String): Boolean {
        val (host, port) = WifiTransport.parse(address) ?: return false
        connect(FoundDevice("$host:$port", "Wi-Fi $host:$port", null, FoundDevice.Kind.WIFI))
        return true
    }

    fun connectLast() {
        val l = _last.value ?: return
        connect(FoundDevice(l.address, l.name, null, l.kind))
    }

    /** The system picker returned an adapter: remember it, watch for it, connect. */
    fun pairedWithSystem(address: String, name: String) {
        _companion.value = address
        val watching = CompanionPairing.observe(app, address)
        g.logger.log(Source.SYS, name = "companion_paired", rawHex = address, value = if (watching) "presence observed" else "no presence events")
        connect(FoundDevice(address, name, null, FoundDevice.Kind.BLE))
    }

    /** The demo car now connected, whose driver plays along with the guided tests. Null for a real car, a replay or a record. */
    @Volatile var demo: DemoTransport? = null
        private set

    /** How quickly the demo adapter answers: like a real one, or faster in tests. */
    var demoDelayMs: Long = 25

    fun connectDemo(car: DemoCar = DemoCar.GENESIS) = DemoTransport(responseDelayMs = demoDelayMs, scripted = true, faults = true, car = car).let { open(it, it) }

    /** A demo car standing still with the engine running, for what must not run while moving. */
    fun connectParkedDemo() = DemoTransport(speedKmh = 0.0, responseDelayMs = demoDelayMs).let { open(it, it) }

    fun disconnect() {
        g.scope.launch { g.session.disconnect() }
    }

    private fun open(t: Transport, demo: DemoTransport? = null) {
        stopScan()
        this.demo = demo
        g.scope.launch {
            if (demo == null) g.scanner.awaitQuiet()
            g.session.connect(t, g.profile)
        }
    }

    // ---------------------------------------------------------------- replays

    /** Opens a car record (see [CarRecord]) as a simulated car. */
    fun openRecord(uri: Uri) {
        stopScan()
        g.scope.launch {
            val record = runCatching { CarRecord.decode(readText(uri)) }.getOrElse {
                _replayError.value = it.message
                return@launch
            }
            _replayError.value = null
            open(DemoTransport(record = record))
        }
    }

    private fun readText(uri: Uri): String =
        runCatching { app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty()

    /** Replays a log the user picked. */
    fun replay(uri: Uri) = replay { readLog(uri) }

    /** Replays one of this phone's own session logs. */
    fun replay(f: File) = replay { readLog(f) }

    /** Replays a recording bundled from /testdata. */
    fun replayBundled(asset: String, label: String) = replay {
        label to frames(runCatching { app.assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault(""))
    }

    private fun replay(read: () -> Pair<String, List<RecordedFrame>>) {
        stopScan()
        g.scope.launch {
            val (name, raw) = read()
            if (raw.isEmpty()) {
                _replayError.value = "No $frameId frames found in $name"
                return@launch
            }
            _replayError.value = null
            g.logger.log(Source.SYS, name = "replay", rawHex = name, value = raw.size.toString(), unit = "frames")
            // Joined log segments leave long gaps; shorten them so a replay does not sit idle.
            open(DemoTransport(replay = LogReader.compressGaps(raw), replayName = name))
        }
    }

    private val frameId get() = g.profile.wheels?.canId ?: "4B1"
    private fun frames(text: String) = LogReader.readFrames(text, frameId)

    private fun sessionText(f: File): String {
        g.logger.flush()
        return f.readText()
    }

    fun readLog(f: File): Pair<String, List<RecordedFrame>> = f.name to frames(sessionText(f))

    /** File name and wheel frames of a log picked in the system file picker. */
    fun readLog(uri: Uri): Pair<String, List<RecordedFrame>> {
        val name = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "log"
        return name to frames(readText(uri))
    }

    // ---------------------------------------------------------------- last adapter

    private fun loadLast(): LastDevice? {
        val a = g.prefs.getString("last_addr", null) ?: return null
        val kind = FoundDevice.Kind.entries.firstOrNull { it.name == g.prefs.getString("last_kind", null) } ?: FoundDevice.Kind.BLE
        return LastDevice(a, g.prefs.getString("last_name", a) ?: a, kind)
    }

    private fun saveLast(d: LastDevice) {
        g.prefs.edit().putString("last_addr", d.address).putString("last_name", d.name).putString("last_kind", d.kind.name).apply()
        _last.value = d
    }

    private companion object {
        const val SCAN_MS = 15_000L
    }
}
