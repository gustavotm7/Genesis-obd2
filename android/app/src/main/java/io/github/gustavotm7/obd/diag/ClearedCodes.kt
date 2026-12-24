package io.github.gustavotm7.obd.diag

/**
 * What was stored when codes were last cleared, so that every later read can say what came back.
 * Kept per car, because the drive that brings a fault back may be days later.
 */
data class ClearedCodes(val entries: List<Entry>) {
    data class Entry(val key: String, val label: String, val timeMs: Long, val codes: Set<String>)

    data class Result(
        /** Label of the ECU to the codes that came back, or that were not there before. */
        val back: Map<String, Set<String>>,
        val new: Map<String, Set<String>>,
        val gone: Int,
        /** Not read since the clear, so nothing can be said about them. */
        val unread: List<String>,
        val checkedAt: Long?,
    )

    val timeMs: Long get() = entries.maxOf { it.timeMs }
    val total: Int get() = entries.sumOf { it.codes.size }

    /** An ECU that is cleared again starts over. */
    operator fun plus(more: List<Entry>): ClearedCodes {
        val keys = more.map { it.key }.toSet()
        return ClearedCodes(entries.filter { it.key !in keys } + more)
    }

    fun compare(now: List<Ecu>): Result {
        val back = LinkedHashMap<String, Set<String>>()
        val new = LinkedHashMap<String, Set<String>>()
        val unread = mutableListOf<String>()
        var gone = 0
        var checked: Long? = null
        for (e in entries) {
            val ecu = now.firstOrNull { it.key == e.key }
            val at = ecu?.readAt
            if (ecu == null || at == null || at < e.timeMs || ecu.state != Ecu.State.READ) {
                unread += e.label
                continue
            }
            checked = maxOf(checked ?: 0, at)
            // A permanent code stays until the car's own test passes: that is not the fault coming back.
            val codes = ecu.codes.filterNot { it.onlyPermanent }.map { it.dtc.code }.toSet()
            (codes intersect e.codes).takeIf { it.isNotEmpty() }?.let { back[e.label] = it }
            (codes - e.codes).takeIf { it.isNotEmpty() }?.let { new[e.label] = it }
            gone += (e.codes - codes).size
        }
        return Result(back, new, gone, unread, checked)
    }

    fun encode(): String = entries.joinToString("\n") { listOf(it.key, it.label.replace('\t', ' '), it.timeMs, it.codes.joinToString(" ")).joinToString("\t") }

    companion object {
        fun decode(text: String?): ClearedCodes? = text?.lines()?.mapNotNull { l ->
            val f = l.split('\t')
            val time = f.getOrNull(2)?.toLongOrNull()
            if (f.size < 4 || time == null) null else Entry(f[0], f[1], time, f[3].split(' ').filter { it.isNotEmpty() }.toSet())
        }?.takeIf { it.isNotEmpty() }?.let(::ClearedCodes)
    }
}
