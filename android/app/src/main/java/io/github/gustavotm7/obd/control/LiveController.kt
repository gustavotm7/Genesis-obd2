package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.CustomPids
import io.github.gustavotm7.obd.obd.LiveReader
import io.github.gustavotm7.obd.obd.LiveSeries
import io.github.gustavotm7.obd.obd.Pids
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.util.RateMeter
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The Live tab: the values the user picked, with min and max, as a list with graphs or in large numbers. */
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

    private val selectionKey get() = "live_${g.profile.id}"
    private val _state = MutableStateFlow(State(selected = loadSelection(), graphed = listOf(0x0C)))
    val state: StateFlow<State> = _state.asStateFlow()
    private val series = HashMap<Int, LiveSeries>()

    /** Large numbers instead of the list, for reading at a glance. */
    val large = PrefToggle(g.prefs, "live_large", false)

    /** Ready-made choices, with what this car has of them. */
    val presets: List<Pair<String, List<Int>>> get() = PRESETS.map { (name, ids) -> name to ids.filter(::onThisCar) }

    /** What can be selected: values the app decodes and calculates, as far as this car has them, and the user's own PIDs. */
    fun pickable(): List<Int> = (Pids.ALL.values.filter { it.live }.map { it.pid }.sorted() + Virtual.ALL).filter(::onThisCar) + CustomPids.all.map { it.id }

    /** False once the car was asked and does not have it. */
    fun onThisCar(id: Int): Boolean {
        val s = _state.value.supported ?: return true
        return CustomPids.byId(id) != null || Virtual.possible(id, s, g.profile.displacementL)
    }

    private fun loadSelection(): List<Int> =
        g.prefs.getString(selectionKey, null)?.split(",")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.isNotEmpty() } ?: DEFAULT

    fun vehicleChanged() = _state.update { st -> loadSelection().let { ids -> st.copy(selected = ids, graphed = st.graphed.filter { it in ids }) } }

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
        poller.start(this, onEnd = { e -> _state.update { it.copy(running = false, message = e) } }) {
            _state.update { it.copy(running = true, message = null, supported = g.obd.supportedPids()) }
            val rate = RateMeter()
            while (true) show(reader.read(_state.value.selected), rate.tick()).also { logPower() }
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

    fun stop() = poller.stop(this)

    private var lastPowerLog = 0L

    /** The estimate is calculated here, so the log would not have it otherwise. */
    private fun logPower() {
        val st = _state.value
        val cv = st.values[Virtual.POWER]?.takeIf { Virtual.POWER in st.selected } ?: return
        val now = System.currentTimeMillis()
        if (now - lastPowerLog < 500) return
        lastPowerLog = now
        g.logger.log(Source.CALC, name = "power_estimate", value = "%.0f".format(Locale.US, cv), unit = "CV")
    }

    fun newConnection() {
        resetStats()
        _state.update { it.copy(values = emptyMap(), supported = null, message = null) }
    }

    private companion object {
        const val MAX_GRAPHS = 4
        val PRESETS = listOf(
            "Essentials" to listOf(0x0C, 0x0D, 0x05, 0x0F, 0x04, 0x11, 0x42),
            "Fuel" to listOf(0x0C, 0x06, 0x07, 0x24, 0x34, 0x14, 0x15, 0x44, 0x10, 0x04),
            "Turbo" to listOf(0x0C, Virtual.BOOST, 0x0B, 0x33, 0x0F, 0x0E, 0x11, 0x24, Virtual.POWER, Virtual.TORQUE),
        )
        val DEFAULT = listOf(0x0C, 0x0D, 0x05, 0x0F, 0x0B, Virtual.BOOST, 0x0E, 0x11, 0x06, 0x07, 0x24, 0x42)
    }
}
