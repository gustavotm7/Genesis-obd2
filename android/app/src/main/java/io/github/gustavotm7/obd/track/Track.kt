package io.github.gustavotm7.obd.track

import io.github.gustavotm7.obd.vin.Json
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One GPS fix. [tMs] is monotonic time (Location.elapsedRealtimeNanos / 1e6 on the phone), so lap
 * times do not jump when the wall clock is adjusted.
 */
data class Fix(
    val tMs: Double,
    val lat: Double,
    val lon: Double,
    val speedKmh: Double? = null,
    val bearingDeg: Double? = null,
    val accuracyM: Double? = null,
)

/** A point in metres east (x) and north (y) of the projection origin. */
data class P(val x: Double, val y: Double) {
    operator fun minus(o: P) = P(x - o.x, y - o.y)
    operator fun plus(o: P) = P(x + o.x, y + o.y)
    operator fun times(k: Double) = P(x * k, y * k)
    infix fun dot(o: P) = x * o.x + y * o.y
    fun cross(o: P) = x * o.y - y * o.x
    val length get() = sqrt(x * x + y * y)
}

/** Equirectangular projection around one point: exact enough over a few kilometres. */
class Projection(val lat0: Double, val lon0: Double) {
    private val kx = EARTH_M * PI / 180 * cos(lat0 * PI / 180)
    private val ky = EARTH_M * PI / 180

    fun toP(lat: Double, lon: Double) = P((lon - lon0) * kx, (lat - lat0) * ky)
    fun toP(f: Fix) = toP(f.lat, f.lon)
    fun toLatLon(p: P) = (lat0 + p.y / ky) to (lon0 + p.x / kx)

    companion object { const val EARTH_M = 6_371_000.0 }
}

/**
 * A timing line: through ([lat], [lon]), at right angles to the driving direction [bearingDeg]
 * (degrees clockwise from north), [widthM] wide. Only crossings in the driving direction count.
 */
data class Gate(val lat: Double, val lon: Double, val bearingDeg: Double, val widthM: Double = 30.0) {
    /** Unit vector of the driving direction (x east, y north). */
    fun direction(): P = P(sin(bearingDeg * PI / 180), cos(bearingDeg * PI / 180))

    /** The line's two ends, in [proj] coordinates. */
    fun ends(proj: Projection): Pair<P, P> {
        val c = proj.toP(lat, lon)
        val d = direction()
        val n = P(d.y, -d.x) * (widthM / 2)
        return (c - n) to (c + n)
    }
}

/** A circuit (or any loop): the start/finish line and optional sector lines, in driving order. */
data class Track(
    val name: String,
    val startFinish: Gate,
    val sectors: List<Gate> = emptyList(),
    /** Crossings sooner than this after the last one are ignored (a car park loop, GPS noise). */
    val minLapS: Double = 20.0,
) {
    fun toJson(): String = buildString {
        fun g(x: Gate) = "{\"lat\":%.7f,\"lon\":%.7f,\"bearing\":%.1f,\"width\":%.1f}".format(Locale.US, x.lat, x.lon, x.bearingDeg, x.widthM)
        append("{\"name\":").append(jsonString(name))
        append(",\"startFinish\":").append(g(startFinish))
        append(",\"sectors\":[").append(sectors.joinToString(",") { g(it) }).append("]")
        append(",\"minLapS\":").append("%.1f".format(Locale.US, minLapS))
        append("}")
    }

    companion object {
        private fun jsonString(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        @Suppress("UNCHECKED_CAST")
        private fun gate(o: Any?): Gate? {
            val m = o as? Map<String, Any?> ?: return null
            return Gate(
                (m["lat"] as? Double) ?: return null, (m["lon"] as? Double) ?: return null,
                (m["bearing"] as? Double) ?: return null, (m["width"] as? Double) ?: 30.0,
            )
        }

        @Suppress("UNCHECKED_CAST")
        fun fromJson(text: String): Track? = runCatching {
            val m = Json.parse(text) as Map<String, Any?>
            Track(
                m["name"] as String,
                gate(m["startFinish"])!!,
                (m["sectors"] as? List<Any?>).orEmpty().mapNotNull(::gate),
                (m["minLapS"] as? Double) ?: 20.0,
            )
        }.getOrNull()

        /** A list of tracks, one JSON object per line. */
        fun listFromText(text: String): List<Track> = text.lines().filter { it.isNotBlank() }.mapNotNull(::fromJson)
        fun listToText(l: List<Track>): String = l.joinToString("\n") { it.toJson() }
    }
}

/** Where the segment a→b crosses c→d, as the fraction along a→b (0..1), or null. */
fun crossing(a: P, b: P, c: P, d: P): Double? {
    val r = b - a
    val s = d - c
    val den = r.cross(s)
    if (abs(den) < 1e-12) return null // parallel
    val t = (c - a).cross(s) / den
    val u = (c - a).cross(r) / den
    return if (t in 0.0..1.0 && u in 0.0..1.0) t else null
}
