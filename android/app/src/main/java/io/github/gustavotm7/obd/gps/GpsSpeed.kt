package io.github.gustavotm7.obd.gps

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import io.github.gustavotm7.obd.util.shown
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Phone GPS speed in km/h, for circumference calibration. Needs ACCESS_FINE_LOCATION. */
class GpsSpeed(context: Context) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager?

    private val _kmh = MutableStateFlow<Double?>(null)
    val kmh: StateFlow<Double?> = _kmh.asStateFlow()

    private val _status = MutableStateFlow("GPS off")
    val status: StateFlow<String> = _status.asStateFlow()

    private val listener = LocationListener { loc: Location ->
        if (loc.hasSpeed()) {
            _kmh.value = loc.speed * 3.6
            _status.value = "GPS ±${shown(loc.accuracy.toDouble(), "m", 0)}"
        }
    }

    @SuppressLint("MissingPermission") // the UI asks for location first
    fun start() {
        val m = lm ?: run { _status.value = "No GPS on this phone"; return }
        if (!m.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            _status.value = "Turn on Location"
            return
        }
        _status.value = "Waiting for GPS fix…"
        runCatching { m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, Looper.getMainLooper()) }
            .onFailure { _status.value = "GPS error: ${it.message}" }
    }

    fun stop() {
        runCatching { lm?.removeUpdates(listener) }
        _kmh.value = null
        _status.value = "GPS off"
    }
}
