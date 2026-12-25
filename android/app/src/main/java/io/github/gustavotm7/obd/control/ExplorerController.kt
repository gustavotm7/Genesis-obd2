package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.can.ByteDiff
import io.github.gustavotm7.obd.can.Capture
import io.github.gustavotm7.obd.can.DiffRank
import io.github.gustavotm7.obd.can.SeenId
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.hex
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.vehicles.SignalMapping
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The CAN explorer: find IDs, compare two captures, save and watch signal mappings. */
class ExplorerController(private val g: AppGraph) {
    data class State(
        val seen: List<SeenId> = emptyList(),
        val selected: Set<String> = emptySet(),
        val a: Capture? = null,
        val b: Capture? = null,
        val ranking: List<DiffRank> = emptyList(),
        val busy: String? = null,
        val message: String? = null,
        val mappings: List<SignalMapping> = emptyList(),
        val watching: SignalMapping? = null,
        val watchValue: Double? = null,
        val watchRaw: String? = null,
    )

    private val _state = MutableStateFlow(State(mappings = g.mappings))
    val state: StateFlow<State> = _state.asStateFlow()

    fun vehicleChanged() {
        stopWatch()
        _state.update { it.copy(mappings = g.mappings) }
    }

    /** The wheel monitor also uses the adapter's monitor mode, so only one of them can run. */
    private fun busFree(): Boolean {
        if (!g.wheels.isRunning) return true
        _state.update { it.copy(message = "Stop the wheel monitor first: both listen to the bus.") }
        return false
    }

    private fun task(label: String, block: suspend () -> Unit) {
        if (_state.value.busy != null || !busFree()) return
        stopWatch()
        _state.update { it.copy(busy = label, message = null) }
        g.scope.launch {
            try {
                block()
            } catch (e: Exception) {
                _state.update { it.copy(message = e.text) }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    fun discover() = task("Listening to the bus…") {
        val n = 25
        val seen = g.explorer.discover(bursts = n) { k -> _state.update { it.copy(busy = "Listening to the bus… $k/$n") } }
        _state.update { st -> st.copy(seen = seen, selected = seen.map { it.id }.toSet(), a = null, b = null, ranking = emptyList()) }
    }

    fun toggle(id: String) = _state.update { st -> st.copy(selected = if (id in st.selected) st.selected - id else st.selected + id) }

    fun capture(which: Char) {
        val ids = _state.value.selected.sorted()
        if (ids.isEmpty()) return _state.update { it.copy(message = "Find IDs first, then pick at least one.") }
        task("Capturing $which…") {
            val c = g.explorer.capture(which.toString(), ids, perIdMs = 1000) { k ->
                _state.update { it.copy(busy = "Capturing $which… ${ids[k - 1]} ($k/${ids.size})") }
            }
            _state.update { st ->
                val a = if (which == 'A') c else st.a
                val b = if (which == 'B') c else st.b
                st.copy(a = a, b = b, ranking = if (a != null && b != null) ByteDiff.rank(a.frames, b.frames) else emptyList())
            }
        }
    }

    fun save(m: SignalMapping) {
        g.mappings = g.mappings.filter { it.name != m.name } + m
        g.logger.log(Source.SYS, name = "mapping_saved", id = m.id, rawHex = m.name, value = m.describe())
        _state.update { it.copy(mappings = g.mappings, message = "Saved \"${m.name}\" to ${g.profile.displayName}") }
    }

    fun delete(m: SignalMapping) {
        if (_state.value.watching == m) stopWatch()
        g.mappings = g.mappings - m
        _state.update { it.copy(mappings = g.mappings) }
    }

    fun watch(m: SignalMapping) {
        if (!busFree()) return
        stopWatch()
        _state.update { it.copy(watching = m, watchValue = null, watchRaw = null) }
        g.scope.launch {
            try {
                while (_state.value.watching == m) {
                    g.explorer.watch(m.id, 1000) { data ->
                        _state.update { it.copy(watchValue = m.decode(data), watchRaw = data.asIterable().hex()) }
                    }
                }
                g.explorer.restore()
            } catch (e: Exception) {
                _state.update { it.copy(message = e.text, watching = null) }
            }
        }
    }

    /** IDs and captures belong to the car they came from; saved mappings stay. */
    fun newConnection() {
        stopWatch()
        _state.update { State(mappings = it.mappings, busy = it.busy) }
    }

    fun stopWatch() = _state.update { it.copy(watching = null) }
}
