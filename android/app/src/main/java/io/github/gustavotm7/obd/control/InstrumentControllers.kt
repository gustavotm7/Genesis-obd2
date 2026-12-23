package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.obd.LinkTuning
import io.github.gustavotm7.obd.obd.LiveReader
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.Pids
import io.github.gustavotm7.obd.obd.SpeedTrial
import io.github.gustavotm7.obd.obd.TriggeredCapture
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.util.RateMeter
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.vin.Nhtsa
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NOT_CONNECTED = "Connect to the adapter first"

/** Finds the fastest settings this adapter and car handle reliably. */
class LinkTestController(private val g: AppGraph, private val poller: Poller) {
    data class State(val running: Boolean = false, val trials: List<SpeedTrial> = emptyList(), val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val tuning: StateFlow<LinkTuning> get() = g.obd.tuning
    val ecuCount: Int? get() = g.obd.ecuCount

    fun run() {
        if (_state.value.running) return
        if (!poller.connected) return _state.update { it.copy(error = NOT_CONNECTED) }
        _state.value = State(running = true)
        poller.start(onEnd = { e -> _state.update { it.copy(running = false, error = e) } }) {
            g.obd.speedTest(Pids.DASH) { t -> _state.update { it.copy(trials = it.trials + t) } }
        }
    }

    fun reset() {
        g.obd.resetTuning()
        _state.value = State()
    }
}

/** The ECU's own test results (modes 05, 06 and 09). */
class MonitorsController(private val g: AppGraph, private val poller: Poller) {
    data class State(val busy: String? = null, val report: MonitorTests.Report? = null, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun read() {
        if (_state.value.busy != null) return
        if (!poller.connected) return _state.update { it.copy(error = NOT_CONNECTED) }
        _state.update { it.copy(busy = "Reading…", error = null) }
        poller.start(onEnd = { e -> _state.update { it.copy(busy = null, error = e) } }) {
            val r = g.obd.monitorReport { p -> _state.update { it.copy(busy = p) } }
            _state.update { it.copy(report = r) }
        }
    }

    fun newConnection() = _state.update { State(busy = it.busy) }
}

/** The user's own PIDs with formulas. */
class CustomPidController(private val g: AppGraph, private val poller: Poller) {
    data class State(
        val pids: List<CustomPid> = emptyList(),
        val testing: Int? = null,
        val tested: Map<Int, String> = emptyMap(),
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State(pids = g.customPids))
    val state: StateFlow<State> = _state.asStateFlow()

    private fun nextId() = maxOf(CustomPid.FIRST_ID, (g.customPids.maxOfOrNull { it.id } ?: 0) + 1)

    private fun store(pids: List<CustomPid>, message: String) {
        g.customPids = pids
        _state.update { it.copy(pids = pids, message = message) }
    }

    /** Adds or replaces (same [id]) a PID. Returns the problem, or null when saved. */
    fun save(id: Int?, name: String, short: String, unit: String, header: String, request: String, formula: String): String? {
        val req = request.uppercase().filterNot { it.isWhitespace() }.removePrefix("0X")
        val hdr = header.trim().uppercase()
        if (name.isBlank()) return "Give it a name"
        CustomPid.validate(hdr, req, formula)?.let { return it }
        if (hdr.isNotEmpty() && !g.obd.isCan) return "Headers are for CAN cars; leave it empty on this car"
        val p = CustomPid(id ?: nextId(), name.trim(), short.trim().ifEmpty { name.trim().take(10) }, unit.trim(), hdr, req, formula.trim())
        store(g.customPids.filter { it.id != p.id } + p, "Saved ${p.name}")
        return null
    }

    fun delete(p: CustomPid) = store(g.customPids.filter { it.id != p.id }, "Deleted ${p.name}")

    fun import(text: String) {
        val (ok, rejected) = CustomPid.importTorqueCsv(text, nextId())
        val skipped = if (rejected.isEmpty()) "" else ", skipped ${rejected.size}: " + rejected.take(5).joinToString("; ") + if (rejected.size > 5) " …" else ""
        store(g.customPids + ok, "Imported ${ok.size}$skipped")
    }

    fun test(p: CustomPid) {
        if (!poller.connected) return _state.update { it.copy(message = NOT_CONNECTED) }
        _state.update { it.copy(testing = p.id) }
        g.scope.launch {
            val result = try {
                g.obd.readCustom(listOf(p))[p.id]?.let { "%.3f %s".format(Locale.US, it, p.unit).trim() } ?: "no usable reply"
            } catch (e: Exception) {
                e.text
            }
            _state.update { it.copy(testing = null, tested = it.tested + (p.id to result)) }
        }
    }
}

/** Records the live values around a condition, with the seconds before it. */
class CaptureController(
    private val g: AppGraph,
    private val poller: Poller,
    private val reader: LiveReader,
    private val liveSelection: () -> List<Int>,
) {
    data class Saved(val file: File, val wall: Long, val channel: Int, val triggerValue: Double, val peak: Double)

    data class State(
        val armed: Boolean = false,
        val channel: Int = 0x0C,
        val above: Boolean = true,
        val threshold: String = "4000",
        val preS: Int = 5,
        val postS: Int = 10,
        val current: Double? = null,
        val triggered: Boolean = false,
        val hz: Double = 0.0,
        val saved: List<Saved> = emptyList(),
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun set(f: (State) -> State) = _state.update { if (it.armed) it else f(it) }

    fun arm() {
        val st = _state.value
        if (st.armed) return
        val threshold = st.threshold.replace(',', '.').toDoubleOrNull()
            ?: return _state.update { it.copy(error = "Threshold must be a number") }
        if (!poller.connected) return _state.update { it.copy(error = NOT_CONNECTED) }
        val trigger = TriggeredCapture(st.channel, st.above, threshold, st.preS * 1000L, st.postS * 1000L)
        g.logger.log(Source.CALC, name = "capture_armed", rawHex = "${Virtual.short(st.channel)} ${if (st.above) ">" else "<"} ${st.threshold}")
        _state.update { it.copy(armed = true, triggered = false, error = null) }
        poller.start(onEnd = { e -> _state.update { it.copy(armed = false, triggered = false, error = e) } }) {
            val ids = (listOf(st.channel) + liveSelection()).distinct()
            val rate = RateMeter()
            while (true) {
                val read = reader.read(ids)
                val sample = TriggeredCapture.Sample(System.nanoTime() / 1_000_000, System.currentTimeMillis(), read)
                val done = trigger.feed(sample)
                val hz = rate.tick()
                _state.update { it.copy(current = read[st.channel], triggered = trigger.triggered, hz = hz) }
                if (done != null) save(done)
            }
        }
    }

    private suspend fun save(cap: TriggeredCapture.Capture) {
        val f = withContext(Dispatchers.IO) { TriggeredCapture.write(g.logDir, g.profile.id, cap, { Virtual.name(it) }, { Virtual.unit(it) }) }
        g.logger.log(Source.CALC, name = "capture_saved", rawHex = f.name, value = "%.3f".format(Locale.US, cap.peak), unit = Virtual.unit(cap.channel))
        _state.update { it.copy(saved = listOf(Saved(f, cap.triggerWall, cap.channel, cap.triggerValue, cap.peak)) + it.saved) }
    }

    fun disarm() {
        if (_state.value.armed) poller.stop()
    }
}

/** Online VIN decode and recalls (NHTSA, USA). Runs only after the user agreed to send the VIN. */
class VinLookupController(private val g: AppGraph) {
    data class State(
        val vin: String? = null,
        val busy: Boolean = false,
        val decoded: Nhtsa.Decoded? = null,
        val recalls: List<Nhtsa.Recall>? = null,
        val recallNote: String? = null,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Recalls already looked up for this very VIN, or null. */
    fun recallsFor(vin: String?): List<Nhtsa.Recall>? = _state.value.takeIf { vin != null && it.vin == vin }?.recalls

    fun lookup(vin: String) {
        if (_state.value.busy) return
        _state.value = State(vin = vin, busy = true)
        g.logger.log(Source.SYS, name = "vin_lookup", rawHex = "vpic.nhtsa.dot.gov")
        g.scope.launch(Dispatchers.IO) {
            try {
                val d = Nhtsa.parseDecode(Nhtsa.get(Nhtsa.decodeUrl(vin)))
                _state.update { it.copy(decoded = d) }
                if (d.make != null && d.model != null && d.year != null) {
                    try {
                        val r = Nhtsa.parseRecalls(Nhtsa.get(Nhtsa.recallsUrl(d.make, d.model, d.year)))
                        _state.update { it.copy(recalls = r) }
                    } catch (e: IOException) {
                        // The recalls API answers 400 for a make/model/year it does not list.
                        _state.update { it.copy(recallNote = "Recalls: ${e.text}") }
                    }
                } else {
                    _state.update { it.copy(recallNote = "Recalls need make, model and year from the decode") }
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.text) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
