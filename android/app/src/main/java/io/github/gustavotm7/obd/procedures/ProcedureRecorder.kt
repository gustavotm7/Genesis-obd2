package io.github.gustavotm7.obd.procedures

import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.util.hex

/** One request heard on the bus, and the module's answer to it. */
data class Exchange(val tMs: Long, val request: List<Int>, val reply: List<Int>?) {
    override fun toString() = "${request.hex()} → ${reply?.hex() ?: "no reply"}"
}

/**
 * Puts the CAN frames between another scan tool and one module back together (ISO-TP), and turns
 * them into a [Procedure]. It only listens. A recording with a lost frame is never used.
 */
class ProcedureRecorder(private val module: Address) {
    private class Partial(val length: Int, val data: MutableList<Int>, var next: Int)

    private val partial = HashMap<String, Partial>()
    private val _exchanges = mutableListOf<Exchange>()
    val exchanges: List<Exchange> get() = _exchanges

    /** Frames missing from a longer message, or anything else that does not fit. */
    var lost = 0
        private set

    fun feed(id: String, data: List<Int>, tMs: Long) {
        if (id != module.req && id != module.resp || data.isEmpty()) return
        when (data[0] shr 4) {
            0 -> {
                if (partial.remove(id) != null) lost++
                val n = data[0] and 0x0F
                if (n == 0 || data.size <= n) lost++ else message(id, data.subList(1, 1 + n), tMs)
            }
            1 -> {
                if (partial.containsKey(id) || data.size < 8) lost++
                partial[id] = Partial(((data[0] and 0x0F) shl 8) or data.getOrElse(1) { 0 }, data.drop(2).toMutableList(), 1)
            }
            2 -> {
                val p = partial[id]
                if (p == null || p.next != data[0] and 0x0F) {
                    lost++
                    partial.remove(id)
                    return
                }
                p.data += data.drop(1)
                p.next = (p.next + 1) and 0x0F
                if (p.data.size >= p.length) {
                    partial.remove(id)
                    message(id, p.data.take(p.length), tMs)
                }
            }
            3 -> Unit // flow control: the receiver says go on
            else -> lost++
        }
    }

    private fun message(id: String, m: List<Int>, tMs: Long) {
        if (id == module.req) {
            _exchanges += Exchange(tMs, m, null)
            return
        }
        // "Response pending": the real answer is still coming.
        if (m.size >= 3 && m[0] == 0x7F && m[2] == 0x78) return
        val i = _exchanges.lastIndex
        if (i < 0 || _exchanges[i].reply != null) lost++ else _exchanges[i] = _exchanges[i].copy(reply = m)
    }

    /** The recording as a procedure, or why it cannot be one. */
    fun build(name: String, vin: String, partNumber: String, engine: EngineState): Result<Procedure> = runCatching {
        require(lost == 0 && partial.isEmpty()) { "Some messages were lost. Record it again." }
        val keepAlive = _exchanges.firstOrNull { it.request[0] == 0x3E }?.request
        // Reads change nothing, so they are not part of the procedure.
        val active = _exchanges.filter { it.request[0] !in READS && it.request[0] != 0x3E }
        require(active.isNotEmpty()) { "Only reads were heard: nothing to play back" }
        val steps = active.mapIndexed { i, e ->
            Procedure.refusal(e.request)?.let { throw IllegalArgumentException(it) }
            val reply = requireNotNull(e.reply) { "${e.request.hex()} got no reply" }
            require(reply[0] == e.request[0] + 0x40) { "The module refused ${e.request.hex()}" }
            // What the reply repeats from the request must come back; the rest may differ each time.
            val same = (1 until minOf(reply.size, e.request.size)).takeWhile { reply[it] == e.request[it] }.size
            Step(e.request, reply.take(1 + same), active.getOrNull(i + 1)?.let { it.tMs - e.tMs } ?: 0)
        }
        val stop = steps.takeLastWhile { Procedure.stops(it.request) }
        val main = steps.dropLast(stop.size)
        Procedure(
            name = name, vin = vin, module = module, partNumber = partNumber, engine = engine, minVolts = 12.0,
            maxSeconds = (main.sumOf { it.waitMs } / 1000 + 5).toInt().coerceAtMost(Procedure.MAX_SECONDS),
            keepAlive = keepAlive, steps = main, stop = stop.map { it.copy(waitMs = 0) },
        ).also { p -> p.problem()?.let { throw IllegalArgumentException(it) } }
    }

    private companion object {
        val READS = setOf(0x18, 0x19, 0x1A, 0x21, 0x22)
    }
}
