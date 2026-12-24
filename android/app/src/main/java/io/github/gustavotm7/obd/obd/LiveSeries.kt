package io.github.gustavotm7.obd.obd

/** Calculated live values, shown alongside real PIDs. Ids above 0xFF can't clash with PIDs. */

object Virtual {
    const val BOOST = 0x1000
    const val POWER = 0x1001
    const val TORQUE = 0x1002
    val ALL = listOf(BOOST, POWER, TORQUE)

    fun name(id: Int) = when (id) {
        BOOST -> "Boost (MAP − baro)"
        POWER -> "Power ≈ (from air flow)"
        TORQUE -> "Torque ≈ (from power and engine speed)"
        else -> Pids.ALL[id]?.name ?: CustomPids.byId(id)?.name ?: "PID %02X".format(id)
    }

    fun short(id: Int) = when (id) {
        BOOST -> "BOOST"
        POWER -> "POWER ≈"
        TORQUE -> "TORQUE ≈"
        else -> Pids.ALL[id]?.short ?: CustomPids.byId(id)?.short ?: "%02X".format(id)
    }

    fun unit(id: Int) = when (id) {
        BOOST -> "bar"
        POWER -> "CV"
        TORQUE -> "N·m"
        else -> Pids.ALL[id]?.unit ?: CustomPids.byId(id)?.unit ?: ""
    }

    /** The PIDs a value is calculated from, as far as the car has them. */
    fun needs(id: Int): List<Int> = when (id) {
        BOOST -> listOf(0x0B, 0x33)
        POWER, TORQUE -> listOf(0x0C, 0x10, 0x43, 0x0B, 0x0F, 0x24)
        else -> listOf(id)
    }

    /** Whether a car with these [pids] can give the value. */
    fun possible(id: Int, pids: Set<Int>, displacementL: Double?): Boolean = when (id) {
        BOOST -> 0x0B in pids && 0x33 in pids
        POWER, TORQUE -> Power.possible(pids, displacementL)
        else -> id in pids
    }
}

/**
 * Live history of one value: the last [windowMs] of samples for graphs, and min / max since
 * [reset]. Times are monotonic ms.
 */
class LiveSeries(private val windowMs: Long = 60_000) {
    private val t = ArrayDeque<Long>()
    private val v = ArrayDeque<Double>()
    var min = Double.NaN; private set
    var max = Double.NaN; private set
    var last = Double.NaN; private set

    fun add(timeMs: Long, value: Double) {
        if (value.isNaN()) return
        t.addLast(timeMs); v.addLast(value)
        while (t.isNotEmpty() && timeMs - t.first() > windowMs) { t.removeFirst(); v.removeFirst() }
        last = value
        min = if (min.isNaN()) value else minOf(min, value)
        max = if (max.isNaN()) value else maxOf(max, value)
    }

    fun reset() { t.clear(); v.clear(); min = Double.NaN; max = Double.NaN; last = Double.NaN }

    fun points(): List<Pair<Long, Double>> = t.zip(v)
}
