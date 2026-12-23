package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.CustomPids
import io.github.gustavotm7.obd.obd.LiveReader
import io.github.gustavotm7.obd.obd.LiveSeries
import io.github.gustavotm7.obd.obd.Pids
import io.github.gustavotm7.obd.obd.Power
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.util.RateMeter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The Live tab: the values the user picked, with min/max and graphs. */
class LiveController(private val g: AppGraph, private val poller: Poller, private val reader: LiveReader) {
    data class State(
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

    private val selectionKey = "live_${g.profile.id}"
    private val _state = MutableStateFlow(State(selected = loadSelection(), graphed = listOf(0x0C)))
    val state: StateFlow<State> = _state.asStateFlow()
    private val series = HashMap<Int, LiveSeries>()

    val presets: List<Pair<String, List<Int>>> = listOf(
        "Essentials" to listOf(0x0C, 0x0D, 0x05, 0x0F, 0x04, 0x11, 0x42),
        "Fuel" to listOf(0x0C, 0x06, 0x07, 0x24, 0x34, 0x44, 0x10, 0x04),
        "Turbo" to listOf(0x0C, 0x0B, 0x33, Virtual.BOOST, 0x0F, 0x0E, 0x11, Virtual.POWER),
    )

    /** Everything that can be selected: the PIDs the app decodes, calculated values, the user's own PIDs. */
    val pickable: List<Int> get() = Pids.ALL.keys.sorted() + listOf(Virtual.BOOST, Virtual.POWER) + CustomPids.all.map { it.id }

    private fun loadSelection(): List<Int> =
        g.prefs.getString(selectionKey, null)?.split(",")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.isNotEmpty() } ?: DEFAULT

    fun select(ids: List<Int>) {
        g.prefs.edit().putString(selectionKey, ids.joinToString(",")).apply()
        _state.update { st -> st.copy(selected = ids, graphed = st.graphed.filter { it in ids }) }
    }

    fun toggleGraph(id: Int) = _state.update { st ->
        st.copy(graphed = if (id in st.graphed) st.graphed - id else (st.graphed + id).takeLast(MAX_GRAPHS))
    }

    @Synchronized
    fun resetStats() {
        series.values.forEach { it.reset() }
        _state.update { it.copy(min = emptyMap(), max = emptyMap(), series = emptyMap()) }
    }

    fun start() {
        if (_state.value.running) return
        poller.start(onEnd = { e -> _state.update { it.copy(running = false, message = e) } }) {
            _state.update { it.copy(running = true, message = null, supported = g.obd.supportedPids()) }
            val rate = RateMeter()
            while (true) show(reader.read(_state.value.selected), rate.tick())
        }
    }

    @Synchronized
    private fun show(values: Map<Int, Double>, hz: Double) {
        val now = System.nanoTime() / 1_000_000
        for ((id, v) in values) series.getOrPut(id) { LiveSeries() }.add(now, v)
        _state.update { st ->
            st.copy(
                values = st.values + values,
                min = series.mapValues { it.value.min },
                max = series.mapValues { it.value.max },
                series = st.graphed.associateWith { series[it]?.points().orEmpty() },
                nowMs = now,
                hz = hz,
            )
        }
    }

    fun stop() {
        if (_state.value.running) poller.stop()
    }

    fun newConnection() {
        resetStats()
        _state.update { it.copy(values = emptyMap(), supported = null, message = null) }
    }

    private companion object {
        const val MAX_GRAPHS = 4
        val DEFAULT = listOf(0x0C, 0x0D, 0x05, 0x0F, 0x0B, Virtual.BOOST, 0x0E, 0x11, 0x06, 0x07, 0x24, 0x42)
    }
}

/** The performance gauges: a fixed small set, polled as fast as it goes, with peaks. */
class GaugesController(private val g: AppGraph, private val poller: Poller, private val reader: LiveReader) {
    data class State(
        val running: Boolean = false,
        val values: Map<Int, Double> = emptyMap(),
        val power: Power.Estimate? = null,
        val peakBoostBar: Double? = null,
        val peakCv: Double? = null,
        val minTiming: Double? = null,
        val hz: Double = 0.0,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var lastPowerLog = 0L

    fun start() {
        if (_state.value.running) return
        poller.start(onEnd = { e -> _state.update { it.copy(running = false, message = e) } }) {
            _state.update { it.copy(running = true, message = null) }
            val rate = RateMeter()
            while (true) {
                val read = reader.read(Pids.DASH)
                val hz = rate.tick()
                _state.update { st ->
                    val all = st.values + read
                    val power = Power.estimate(all, g.profile.displacementL)
                    st.copy(
                        values = all,
                        power = power,
                        peakBoostBar = listOfNotNull(st.peakBoostBar, all[Virtual.BOOST]).maxOrNull(),
                        peakCv = listOfNotNull(st.peakCv, power?.cv).maxOrNull(),
                        minTiming = listOfNotNull(st.minTiming, all[0x0E]).minOrNull(),
                        hz = hz,
                    )
                }
                logPower()
                delay(50)
            }
        }
    }

    fun stop() {
        if (_state.value.running) poller.stop()
    }

    fun newConnection() = _state.update { State(running = it.running) }

    fun resetPeaks() = _state.update { it.copy(peakBoostBar = null, peakCv = null, minTiming = null) }

    private fun logPower() {
        val p = _state.value.power ?: return
        val now = System.currentTimeMillis()
        if (now - lastPowerLog < 500) return
        lastPowerLog = now
        g.logger.log(Source.CALC, name = "power_estimate", rawHex = p.method, value = "%.0f".format(Locale.US, p.cv), unit = "CV")
    }
}
