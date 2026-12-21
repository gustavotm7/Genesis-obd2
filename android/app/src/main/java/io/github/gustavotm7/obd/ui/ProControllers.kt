package io.github.gustavotm7.obd.ui

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.obd.CustomPids
import io.github.gustavotm7.obd.obd.LinkTuning
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.Pids
import io.github.gustavotm7.obd.obd.Power
import io.github.gustavotm7.obd.obd.SpeedTrial
import io.github.gustavotm7.obd.obd.TriggeredCapture
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.vin.Nhtsa
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * State and actions for the newer instruments: link speed test, monitor tests, custom PIDs,
 * triggered capture and the online VIN lookup. Owned by [MainViewModel] as `vm.pro`.
 * [stopOtherPolling] stops the live-data screens so only one loop polls the adapter.
 */
class ProControllers(private val g: AppGraph, private val stopOtherPolling: () -> Unit, private val liveSelection: () -> List<Int>) {
    private val connected get() = g.session.state.value is SessionState.Ready
    private fun err(e: Exception) = e.message ?: e.javaClass.simpleName

    // ---------------------------------------------------------------- link speed

    data class LinkState(
        val running: Boolean = false,
        val trials: List<SpeedTrial> = emptyList(),
        val error: String? = null,
    )

    private val _link = MutableStateFlow(LinkState())
    val link: StateFlow<LinkState> = _link.asStateFlow()
    val tuning: StateFlow<LinkTuning> get() = g.obd.tuning
    val ecuCount: Int? get() = g.obd.ecuCount

    fun runLinkTest() {
        if (_link.value.running) return
        if (!connected) { _link.update { it.copy(error = "Connect to the adapter first") }; return }
        stopOtherPolling()
        _link.value = LinkState(running = true)
        g.scope.launch {
            g.session.holdFastLink(true)
            try {
                g.obd.speedTest(Pids.DASH) { t -> _link.update { it.copy(trials = it.trials + t) } }
            } catch (e: Exception) {
                _link.update { it.copy(error = err(e)) }
            } finally {
                g.session.holdFastLink(false)
                _link.update { it.copy(running = false) }
            }
        }
    }

    fun resetLink() {
        g.obd.resetTuning()
        _link.value = LinkState()
    }

    // ---------------------------------------------------------------- monitor tests

    data class MonitorState(val busy: String? = null, val report: MonitorTests.Report? = null, val error: String? = null)

    private val _monitors = MutableStateFlow(MonitorState())
    val monitors: StateFlow<MonitorState> = _monitors.asStateFlow()

    fun readMonitors() {
        if (_monitors.value.busy != null) return
        if (!connected) { _monitors.update { it.copy(error = "Connect to the adapter first") }; return }
        stopOtherPolling()
        _monitors.update { it.copy(busy = "Reading…", error = null) }
        g.scope.launch {
            try {
                val r = g.obd.monitorReport { p -> _monitors.update { it.copy(busy = p) } }
                _monitors.update { it.copy(report = r) }
            } catch (e: Exception) {
                _monitors.update { it.copy(error = err(e)) }
            } finally {
                _monitors.update { it.copy(busy = null) }
            }
        }
    }

    // ---------------------------------------------------------------- custom PIDs

    data class CustomState(
        val pids: List<CustomPid> = CustomPids.all,
        val testing: Int? = null,
        val tested: Map<Int, String> = emptyMap(),
        val message: String? = null,
    )

    private val _custom = MutableStateFlow(CustomState())
    val custom: StateFlow<CustomState> = _custom.asStateFlow()

    private fun nextId() = maxOf(CustomPid.FIRST_ID, (g.customPids.maxOfOrNull { it.id } ?: 0) + 1)

    /** Adds or replaces (same [id]) a PID. Returns the problem, or null when saved. */
    fun saveCustom(id: Int?, name: String, short: String, unit: String, header: String, request: String, formula: String): String? {
        val req = request.uppercase().filterNot { it.isWhitespace() }.removePrefix("0X")
        val hdr = header.trim().uppercase()
        if (name.isBlank()) return "Give it a name"
        CustomPid.validate(hdr, req, formula)?.let { return it }
        if (hdr.isNotEmpty() && !g.profile.can) return "Headers are for CAN cars; leave it empty on this car"
        val p = CustomPid(id ?: nextId(), name.trim(), short.trim().ifEmpty { name.trim().take(10) }, unit.trim(), hdr, req, formula.trim())
        g.customPids = g.customPids.filter { it.id != p.id } + p
        _custom.update { it.copy(pids = g.customPids, message = "Saved ${p.name}") }
        return null
    }

    fun deleteCustom(p: CustomPid) {
        g.customPids = g.customPids.filter { it.id != p.id }
        _custom.update { it.copy(pids = g.customPids, message = "Deleted ${p.name}") }
    }

    fun importCustom(text: String) {
        val (ok, rejected) = CustomPid.importTorqueCsv(text, nextId())
        g.customPids = g.customPids + ok
        _custom.update {
            it.copy(
                pids = g.customPids,
                message = "Imported ${ok.size}" + if (rejected.isEmpty()) "" else ", skipped ${rejected.size}: " + rejected.take(5).joinToString("; ") +
                    if (rejected.size > 5) " …" else "",
            )
        }
    }

    fun testCustom(p: CustomPid) {
        if (!connected) { _custom.update { it.copy(message = "Connect to the adapter first") }; return }
        _custom.update { it.copy(testing = p.id) }
        g.scope.launch {
            val text = try {
                g.obd.readCustom(listOf(p))[p.id]?.let { "%.3f %s".format(java.util.Locale.US, it, p.unit).trim() } ?: "no usable reply"
            } catch (e: Exception) {
                err(e)
            }
            _custom.update { it.copy(testing = null, tested = it.tested + (p.id to text)) }
        }
    }

    // ---------------------------------------------------------------- triggered capture

    data class CaptureSaved(val file: File, val wall: Long, val channel: Int, val triggerValue: Double, val peak: Double)

    data class CaptureState(
        val armed: Boolean = false,
        val channel: Int = 0x0C,
        val above: Boolean = true,
        val threshold: String = "4000",
        val preS: Int = 5,
        val postS: Int = 10,
        val current: Double? = null,
        val triggered: Boolean = false,
        val hz: Double = 0.0,
        val saved: List<CaptureSaved> = emptyList(),
        val error: String? = null,
    )

    private val _capture = MutableStateFlow(CaptureState())
    val capture: StateFlow<CaptureState> = _capture.asStateFlow()
    private var captureJob: Job? = null

    fun setCapture(f: (CaptureState) -> CaptureState) = _capture.update { if (it.armed) it else f(it) }

    fun arm() {
        val st = _capture.value
        if (st.armed) return
        val threshold = st.threshold.replace(',', '.').toDoubleOrNull()
            ?: return _capture.update { it.copy(error = "Threshold must be a number") }
        if (!connected) return _capture.update { it.copy(error = "Connect to the adapter first") }
        stopOtherPolling()
        val trig = TriggeredCapture(st.channel, st.above, threshold, st.preS * 1000L, st.postS * 1000L)
        _capture.update { it.copy(armed = true, triggered = false, error = null) }
        g.logger.log(Source.CALC, name = "capture_armed", rawHex = "%s %s %s".format(Virtual.short(st.channel), if (st.above) ">" else "<", st.threshold))
        captureJob = g.scope.launch {
            g.session.holdFastLink(true)
            try {
                val ids = (listOf(st.channel) + liveSelection()).distinct()
                val customs = ids.mapNotNull { CustomPids.byId(it) }
                val sup = g.obd.supportedPids()
                val std = ids.flatMap { Virtual.needs(it) }.distinct().filter { it in sup }
                var rounds = 0
                val t0 = System.nanoTime()
                while (_capture.value.armed) {
                    val read = HashMap<Int, Double>()
                    g.obd.readLive(std).forEach { (k, v) -> read[k] = v.value }
                    read += g.obd.readCustom(customs)
                    val map = read[0x0B]; val baro = read[0x33]
                    if (map != null && baro != null) read[Virtual.BOOST] = (map - baro) / 100
                    Power.estimate(read, g.profile.displacementL)?.let { read[Virtual.POWER] = it.cv }
                    val now = System.nanoTime() / 1_000_000
                    rounds++
                    val cap = trig.feed(TriggeredCapture.Sample(now, System.currentTimeMillis(), read.filterKeys { it in ids || it in std }))
                    _capture.update {
                        it.copy(current = read[st.channel], triggered = trig.triggered, hz = rounds / ((System.nanoTime() - t0) / 1e9))
                    }
                    if (cap != null) {
                        val f = withContext(Dispatchers.IO) {
                            TriggeredCapture.write(g.logDir, g.profile.id, cap, { Virtual.name(it) }, { Virtual.unit(it) })
                        }
                        g.logger.log(Source.CALC, name = "capture_saved", rawHex = f.name, value = "%.3f".format(java.util.Locale.US, cap.peak), unit = Virtual.unit(st.channel))
                        _capture.update { it.copy(saved = listOf(CaptureSaved(f, cap.triggerWall, cap.channel, cap.triggerValue, cap.peak)) + it.saved) }
                    }
                }
            } catch (e: Exception) {
                _capture.update { it.copy(error = err(e)) }
            } finally {
                g.session.holdFastLink(false)
                _capture.update { it.copy(armed = false, triggered = false) }
            }
        }
    }

    fun disarm() = _capture.update { it.copy(armed = false) }

    // ---------------------------------------------------------------- online VIN (NHTSA)

    data class VinLookupState(
        val vin: String? = null,
        val busy: Boolean = false,
        val decoded: Nhtsa.Decoded? = null,
        val recalls: List<Nhtsa.Recall>? = null,
        val recallNote: String? = null,
        val error: String? = null,
    )

    private val _vinLookup = MutableStateFlow(VinLookupState())
    val vinLookup: StateFlow<VinLookupState> = _vinLookup.asStateFlow()

    /** Sends the VIN to NHTSA; only called after the user confirmed. */
    fun lookupVin(vin: String) {
        if (_vinLookup.value.busy) return
        _vinLookup.value = VinLookupState(vin = vin, busy = true)
        g.logger.log(Source.SYS, name = "vin_lookup", rawHex = "vpic.nhtsa.dot.gov")
        g.scope.launch(Dispatchers.IO) {
            try {
                val d = Nhtsa.parseDecode(Nhtsa.get(Nhtsa.decodeUrl(vin)))
                _vinLookup.update { it.copy(decoded = d) }
                if (d.make != null && d.model != null && d.year != null) {
                    try {
                        val r = Nhtsa.parseRecalls(Nhtsa.get(Nhtsa.recallsUrl(d.make, d.model, d.year)))
                        _vinLookup.update { it.copy(recalls = r) }
                    } catch (e: IOException) {
                        // The recalls API answers 400 for a make/model/year it does not list.
                        _vinLookup.update { it.copy(recallNote = "Recalls: ${err(e)}") }
                    }
                } else {
                    _vinLookup.update { it.copy(recallNote = "Recalls need make, model and year from the decode") }
                }
            } catch (e: Exception) {
                _vinLookup.update { it.copy(error = err(e)) }
            } finally {
                _vinLookup.update { it.copy(busy = false) }
            }
        }
    }

    fun clearVinLookup() { _vinLookup.value = VinLookupState() }
}
