package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.obd.CustomPids
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Obdb
import io.github.gustavotm7.obd.obd.Trust
import io.github.gustavotm7.obd.util.text
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** User-defined PIDs: edit, test, confirm, and import from a Torque CSV or an OBDb signal set. */
class CustomPidController(private val g: AppGraph, private val poller: Poller, private val diag: DiagnosticsController) {
    /** A value from an OBDb file that this car answered. */
    data class Found(val signal: Obdb.Signal, val value: Double, val ticked: Boolean = false)

    /** An OBDb file being tried on the car. */
    data class Candidates(
        val text: String,
        val year: Int?,
        val set: Obdb.SignalSet,
        val tried: Boolean = false,
        val answered: Int = 0,
        val found: List<Found> = emptyList(),
        /** Answered, but outside the range the file gives: not this car's layout. */
        val implausible: Int = 0,
    )

    data class State(
        val pids: List<CustomPid> = emptyList(),
        val testing: Int? = null,
        val tested: Map<Int, String> = emptyMap(),
        val message: String? = null,
        val candidates: Candidates? = null,
        val busy: String? = null,
    )

    private val _state = MutableStateFlow(State(pids = g.customPids))
    val state: StateFlow<State> = _state.asStateFlow()

    /** The connected car, for "confirmed on this car"; null when it is not known. */
    val car: String?
        get() = when {
            !poller.connected -> null
            else -> diag.engine.value.vin ?: diag.scan.value.vin
                // Cars that do not give their VIN (K-line) are known by their own profile.
                ?: if (g.profile.generic) null else "profile ${g.profile.id}"
        }

    /** What to add after the name of a value that is not confirmed on this car. */
    fun warning(id: Int): String = CustomPids.byId(id)?.let { if (it.confirmedOn(car)) "" else " · not confirmed" }.orEmpty()

    fun vehicleChanged() = _state.update { it.copy(pids = g.customPids, tested = emptyMap()) }

    fun newConnection() = _state.update { it.copy(tested = emptyMap(), candidates = it.candidates?.copy(tried = false, answered = 0, found = emptyList(), implausible = 0)) }

    private fun nextId() = maxOf(CustomPid.FIRST_ID, (g.customPids.maxOfOrNull { it.id } ?: 0) + 1)

    private fun store(pids: List<CustomPid>, message: String) {
        g.customPids = pids
        _state.update { it.copy(pids = pids, message = message) }
    }

    /**
     * Adds [p], or replaces the one with its ID (0 is a new one). [confirmed]: the user checked the
     * value on the connected car. Returns the problem, or null when saved.
     */
    fun save(p: CustomPid, confirmed: Boolean): String? {
        val req = p.request.uppercase().filterNot { it.isWhitespace() }.removePrefix("0X")
        val hdr = p.header.trim().uppercase()
        val formula = p.formula.trim()
        if (p.name.isBlank()) return "Give it a name"
        CustomPid.validate(hdr, req, formula)?.let { return it }
        if (hdr.isNotEmpty() && !g.obd.isCan) return "Headers are for CAN cars; leave it empty on this car"
        val old = g.customPids.firstOrNull { it.id == p.id }
        val sameValue = old != null && old.header == hdr && old.request == req && old.formula == formula
        val confirmedOn = when {
            confirmed && car == null -> return "Connect and read the VIN to confirm a value on this car"
            confirmed -> car.orEmpty()
            // Another formula or request is another value, and a tick taken off counts too.
            !sameValue || old.confirmedOn(car) -> ""
            else -> old.confirmedOn
        }
        val new = p.copy(
            id = if (p.id == 0) nextId() else p.id, name = p.name.trim(), short = p.short.trim().ifEmpty { p.name.trim().take(10) },
            unit = p.unit.trim(), header = hdr, request = req, formula = formula, confirmedOn = confirmedOn,
            trust = if (old != null && !sameValue) Trust.GUESS else p.trust,
        )
        store(g.customPids.filter { it.id != new.id } + new, "Saved ${new.name}")
        return null
    }

    fun delete(p: CustomPid) = store(g.customPids.filter { it.id != p.id }, "Deleted ${p.name}")

    /** A Torque CSV is added at once; an OBDb file is offered to be tried on the car first. */
    fun import(text: String) {
        if (Obdb.looksLike(text)) return openCandidates(text, diag.engine.value.vin?.let(ObdService::modelYear))
        val (ok, rejected) = CustomPid.importTorqueCsv(text, nextId())
        val skipped = if (rejected.isEmpty()) "" else ", skipped ${rejected.size}: " + rejected.take(5).joinToString("; ") + if (rejected.size > 5) " …" else ""
        store(g.customPids + ok, "Imported ${ok.size}$skipped")
    }

    // ---------------------------------------------------------------- OBDb file

    private fun openCandidates(text: String, year: Int?) = try {
        val set = Obdb.parse(text, year)
        _state.update { it.copy(candidates = Candidates(text, year, set), message = if (set.commands.isEmpty()) "This file has no values for this car" else null) }
    } catch (e: IllegalArgumentException) {
        _state.update { it.copy(message = e.text) }
    }

    fun setYear(year: Int?) {
        val c = _state.value.candidates ?: return
        if (year != c.year) openCandidates(c.text, year)
    }

    fun closeCandidates() = _state.update { it.copy(candidates = null, message = null) }

    fun tick(i: Int) = _state.update { st ->
        st.copy(candidates = st.candidates?.let { c -> c.copy(found = c.found.mapIndexed { n, f -> if (n == i) f.copy(ticked = !f.ticked) else f }) })
    }

    /** Sends each request of the file once and keeps the values that make sense. Read-only. */
    fun tryCandidates() {
        val c = _state.value.candidates ?: return
        if (_state.value.busy != null) return
        if (!poller.connected) return _state.update { it.copy(message = NOT_CONNECTED) }
        _state.update { it.copy(busy = "Asking the car…", message = null) }
        g.scope.launch {
            val found = mutableListOf<Found>()
            var answered = 0
            var implausible = 0
            try {
                // After a scan it is known which modules this car has; the rest would only cost time.
                val scan = diag.scan.value
                val present = if (scan.scanned) scan.modules.map { it.req }.toSet() else null
                val groups = c.set.commands.filter { present == null || it.header in present }.groupBy { it.header }
                val total = groups.values.sumOf { it.size }
                var done = 0
                for ((header, commands) in groups) for (part in commands.chunked(CHUNK)) {
                    g.readBlocksAtRest(Address.of(header), part.map { it.request }) { request, reply ->
                        done++
                        _state.update { it.copy(busy = "Asking the car… $done/$total") }
                        val command = part.first { it.request == request }
                        val values = reply?.let { r -> command.signals.mapNotNull { s -> s.pid.evaluate(r)?.let { v -> Found(s, v) } } }.orEmpty()
                        if (values.isNotEmpty()) answered++
                        val (good, bad) = values.partition { it.signal.plausible(it.value) }
                        found += good
                        implausible += bad.size
                        true
                    }
                }
                _state.update { it.copy(candidates = c.copy(tried = true, answered = answered, found = found, implausible = implausible)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.text) }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    fun saveTicked() {
        val c = _state.value.candidates ?: return
        var id = nextId()
        val new = c.found.filter { it.ticked }.map { it.signal.pid.copy(id = id++) }
        store(g.customPids + new, "Saved ${new.size}. Compare each with a known value, then confirm it.")
        _state.update { it.copy(candidates = null) }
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

    private companion object {
        const val CHUNK = 32
    }
}
