package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.can.ByteDiff
import io.github.gustavotm7.obd.can.DiffRank
import io.github.gustavotm7.obd.can.ScaleHint
import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.obd.Formula
import io.github.gustavotm7.obd.obd.LiveReader
import io.github.gustavotm7.obd.obd.Pids
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.text
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Reads data blocks of [module], after checking that the car stands still: requests that nobody
 * tried on this car yet must not be sent while driving. An unread speed is not a standstill.
 */
internal suspend fun AppGraph.readBlocksAtRest(module: Address, requests: List<String>, onReply: (String, List<Int>?) -> Boolean) {
    val simulated = (session.state.value as? SessionState.Ready)?.info?.simulated == true
    if (!simulated) {
        val kmh = obd.readLive(listOf(0x0D))[0x0D]?.value ?: throw IOException("Speed not read: cannot tell if the car stands still")
        if (kmh > 0) throw IOException("Stop the car first (${shown(kmh, "km/h")})")
    }
    modules.client.readBlocks(module.req, module.resp, requests, onReply)
}

/**
 * Finds a value nobody documented: reads every data block a module gives, compares two states of
 * the car, and saves the byte that changed as a custom PID. Read-only (services 21 and 22).
 */
class ValueFinderController(
    private val g: AppGraph,
    private val poller: Poller,
    private val reader: LiveReader,
    private val diag: DiagnosticsController,
) {
    /** The blocks to try: every KWP local ID, or the 256 UDS IDs that start with [prefix]. */
    data class Range(val prefix: String) {
        val requests: List<String> get() = (0..0xFF).map { "%s%02X".format(prefix, it) }
        val label: String get() = if (prefix == "21") "21 00–FF (KWP)" else "22 ${prefix.drop(2)}00–FF (UDS)"
    }

    /** One state of the car: the samples of each block, and the standard values at the time. */
    class Sample(val blocks: Map<String, List<IntArray>>, val refs: Map<Int, Double>)

    data class Row(val diff: DiffRank, val hint: ScaleHint.Hint?)

    data class State(
        val module: ModuleInfo? = null,
        val range: Range = RANGES.first(),
        /** Requests that gave data, with the first reply's bytes after the echo. */
        val blocks: Map<String, List<Int>> = emptyMap(),
        val swept: Boolean = false,
        val a: Sample? = null,
        val b: Sample? = null,
        val rows: List<Row> = emptyList(),
        val busy: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    fun newConnection() {
        job?.cancel()
        _state.value = State(range = _state.value.range)
    }

    fun choose(m: ModuleInfo) = _state.update {
        State(module = m, range = if (m.protocol == "UDS" && it.range.prefix == "21") RANGES[1] else if (m.protocol == "KWP") RANGES[0] else it.range)
    }

    fun choose(r: Range) = _state.update { State(module = it.module, range = r) }

    fun stop() { job?.cancel() }

    private fun task(label: String, block: suspend (ModuleInfo) -> Unit) {
        val m = _state.value.module ?: return
        if (_state.value.busy != null) return
        if (!poller.connected) return _state.update { it.copy(message = NOT_CONNECTED) }
        _state.update { it.copy(busy = label, message = null) }
        job = g.scope.launch {
            try {
                block(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = e.text) }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun data(request: String, reply: List<Int>?): List<Int>? {
        val n = request.length / 2
        if (reply == null || reply.size <= n || reply[0] != request.take(2).toInt(16) + 0x40) return null
        return reply.drop(n)
    }

    /** Step 1: which blocks does this module have? */
    fun sweep() = task("Reading blocks…") { m ->
        val found = LinkedHashMap<String, List<Int>>()
        var unsupported = false
        var silent = 0
        var done = 0
        val all = _state.value.range.requests
        for (part in all.chunked(CHUNK)) {
            g.readBlocksAtRest(m.address, part) { request, reply ->
                done++
                data(request, reply)?.let { found[request] = it }
                silent = if (reply == null) silent + 1 else 0
                // 7F 21 11: the module does not have this service at all.
                unsupported = reply != null && reply.size >= 3 && reply[0] == 0x7F && reply[2] in setOf(0x11, 0x7F)
                _state.update { it.copy(busy = "Reading blocks… $done/${all.size}, ${found.size} found", blocks = found.toMap()) }
                !unsupported && silent < MAX_SILENT
            }
            if (unsupported || silent >= MAX_SILENT) break
        }
        _state.update {
            it.copy(
                swept = true, a = null, b = null, rows = emptyList(),
                message = when {
                    silent >= MAX_SILENT -> "Stopped after $done of ${all.size}: no answer to $MAX_SILENT requests in a row"
                    found.isNotEmpty() -> null
                    unsupported -> "This module does not have service ${all.first().take(2)}. Try another range."
                    else -> "No blocks in this range"
                },
            )
        }
    }

    /** Step 2: reads every block a few times in the current state of the car. */
    fun capture(first: Boolean) = task("Reading state ${if (first) "A" else "B"}…") { m ->
        val requests = _state.value.blocks.keys.toList()
        if (requests.isEmpty()) return@task
        val samples = LinkedHashMap<String, MutableList<IntArray>>()
        val before = reader.read(REFERENCES)
        repeat(SAMPLES) { n ->
            _state.update { it.copy(busy = "Reading state ${if (first) "A" else "B"}… ${n + 1}/$SAMPLES") }
            requests.chunked(CHUNK).forEach { part ->
                g.readBlocksAtRest(m.address, part) { request, reply ->
                    data(request, reply)?.let { samples.getOrPut(request) { mutableListOf() } += it.toIntArray() }
                    true
                }
            }
        }
        val after = reader.read(REFERENCES)
        val refs = before.filterKeys { it in after }.mapValues { (k, v) -> (v + after.getValue(k)) / 2 }
        val s = Sample(samples, refs)
        _state.update { st ->
            val a = if (first) s else st.a
            val b = if (first) st.b else s
            st.copy(a = a, b = b, rows = if (a != null && b != null) compare(a, b) else emptyList(), message = if (samples.isEmpty()) "No replies" else null)
        }
    }

    /** The custom PID a row would become; the user gives it a name. */
    fun pid(r: Row): CustomPid {
        val d = r.diff
        val raw = if (d.length == 1) Formula.name(d.start) else "(${Formula.name(d.start)}*256+${Formula.name(d.start + 1)})"
        return CustomPid(0, "", "", r.hint?.ref?.unit.orEmpty(), _state.value.module?.req.orEmpty(), d.id, r.hint?.apply(raw) ?: raw)
    }

    companion object {
        /** KWP, then the UDS ranges makers use most for live data. Reading F1xx only gives identification. */
        val RANGES = listOf("21", "2201", "22B0", "22C0", "22C1", "22F0", "2220", "2200").map(::Range)
        private val REFERENCES = listOf(0x0D, 0x0C, 0x05, 0x0F, 0x11, 0x0B, 0x42)
        private const val CHUNK = 32
        private const val SAMPLES = 5
        /** A module that says nothing this many times in a row is not going to. */
        private const val MAX_SILENT = 12

        fun compare(a: Sample, b: Sample): List<Row> {
            val refs = a.refs.keys.intersect(b.refs.keys).mapNotNull { id ->
                Pids.ALL[id]?.let { ScaleHint.Reference(it.name, it.unit, a.refs.getValue(id), b.refs.getValue(id)) }
            }
            return ByteDiff.rank(a.blocks, b.blocks, limit = 25).map { Row(it, ScaleHint.best(it.a.mean, it.b.mean, refs)) }
        }
    }
}
