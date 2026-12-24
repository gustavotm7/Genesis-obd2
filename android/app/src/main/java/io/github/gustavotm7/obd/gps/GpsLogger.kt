package io.github.gustavotm7.obd.gps

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.track.Fix
import io.github.gustavotm7.obd.util.shown
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Every GPS fix, as fast as the phone gives them, into the session CSV (source GPS) and to
 * [onFix]. Shows the real fix rate and accuracy, which decide how good GPS lap times can be.
 * Needs ACCESS_FINE_LOCATION.
 */
class GpsLogger(context: Context, private val logger: SessionLogger) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager?

    data class Stats(
        val running: Boolean = false,
        val status: String = "GPS off",
        val fixes: Int = 0,
        val hz: Double = 0.0,
        val accuracyM: Double? = null,
        val speedKmh: Double? = null,
        val last: Fix? = null,
    )

    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    @Volatile var onFix: (Fix) -> Unit = {}
    private val recent = ArrayDeque<Double>()

    private val listener = LocationListener { loc: Location -> handle(loc) }

    private fun handle(loc: Location) {
        val t = loc.elapsedRealtimeNanos / 1e6
        val fix = Fix(
            t, loc.latitude, loc.longitude,
            if (loc.hasSpeed()) loc.speed * 3.6 else null,
            if (loc.hasBearing()) loc.bearing.toDouble() else null,
            if (loc.hasAccuracy()) loc.accuracy.toDouble() else null,
        )
        logger.log(
            Source.GPS, name = "fix",
            rawHex = "%.7f;%.7f;%s;%s;%.0f".format(
                Locale.US, fix.lat, fix.lon, fix.bearingDeg?.let { "%.1f".format(Locale.US, it) } ?: "",
                fix.accuracyM?.let { "%.1f".format(Locale.US, it) } ?: "", t,
            ),
            value = fix.speedKmh?.let { "%.1f".format(Locale.US, it) } ?: "", unit = "km/h",
        )
        recent.addLast(t)
        while (recent.size > 1 && t - recent.first() > 10_000) recent.removeFirst()
        val hz = if (recent.size > 1) (recent.size - 1) * 1000.0 / (recent.last() - recent.first()) else 0.0
        _stats.value = _stats.value.copy(
            status = "GPS ±${shown(fix.accuracyM ?: 0.0, "m", 0)}", fixes = _stats.value.fixes + 1,
            hz = hz, accuracyM = fix.accuracyM, speedKmh = fix.speedKmh, last = fix,
        )
        onFix(fix)
    }

    @SuppressLint("MissingPermission") // the UI asks for location first
    fun start() {
        val m = lm ?: run { _stats.value = Stats(status = "No GPS on this phone"); return }
        if (!m.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            _stats.value = Stats(status = "Turn on Location")
            return
        }
        recent.clear()
        _stats.value = Stats(running = true, status = "Waiting for GPS fix…")
        logger.log(Source.GPS, name = "start")
        // 0 ms / 0 m: every fix the receiver makes (usually 1 Hz on phones, some give 5–10 Hz).
        runCatching { m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper()) }
            .onFailure { _stats.value = Stats(status = "GPS error: ${it.message}") }
    }

    fun stop() {
        runCatching { lm?.removeUpdates(listener) }
        if (_stats.value.running) logger.log(Source.GPS, name = "stop", value = _stats.value.fixes.toString(), unit = "fixes")
        _stats.value = _stats.value.copy(running = false, status = "GPS off")
    }
}
