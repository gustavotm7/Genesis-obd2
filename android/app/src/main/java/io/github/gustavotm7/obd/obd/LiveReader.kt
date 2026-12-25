package io.github.gustavotm7.obd.obd

/**
 * Reads any mix of live values in one go: standard PIDs, the user's custom PIDs, and the values
 * calculated from them (boost, power, torque). Live data and triggered capture both use this, so
 * they agree with each other.
 */
class LiveReader(private val obd: ObdService, private val displacementL: () -> Double?) {
    /** Values for [ids] (and the PIDs they are calculated from), by ID. Missing values are left out. */
    suspend fun read(ids: Collection<Int>): Map<Int, Double> {
        val supported = obd.supportedPids()
        val pids = ids.flatMap { Virtual.needs(it) }.distinct().filter { it in supported }
        val custom = ids.mapNotNull { CustomPids.byId(it) }
        val out = HashMap<Int, Double>()
        obd.readLive(pids).forEach { (pid, v) -> out[pid] = v.value }
        out += obd.readCustom(custom)
        boostBar(out)?.let { out[Virtual.BOOST] = it }
        Power.estimate(out, displacementL())?.let { p ->
            out[Virtual.POWER] = p.cv
            p.torqueNm?.let { out[Virtual.TORQUE] = it }
        }
        return out
    }

    companion object {
        /** Manifold pressure above barometric, in bar. */
        fun boostBar(v: Map<Int, Double>): Double? {
            val map = v[0x0B] ?: return null
            val baro = v[0x33] ?: return null
            return (map - baro) / 100
        }
    }
}
