package io.github.gustavotm7.obd.ui

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.gps.GpsLogger
import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.track.Gate
import io.github.gustavotm7.obd.track.Lap
import io.github.gustavotm7.obd.track.LapEvent
import io.github.gustavotm7.obd.track.LapSummary
import io.github.gustavotm7.obd.track.LapTimer
import io.github.gustavotm7.obd.track.Track
import io.github.gustavotm7.obd.track.lapText
import io.github.gustavotm7.obd.util.shown
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Track mode, first steps (T0–T1 of docs/track_day_plan.md): GPS logging with the real fix rate,
 * tracks with a start/finish line and sectors, a live lap timer, and lap analysis of recorded logs.
 */
class TrackController(private val g: AppGraph, val gps: GpsLogger) {
    data class State(
        val tracks: List<Track> = emptyList(),
        val selected: String? = null,
        /** Live timing on the selected track. */
        val lapStartMs: Double? = null,
        val laps: List<Lap> = emptyList(),
        val lastSplit: String? = null,
        /** Lap analysis of a log. */
        val analysedFile: String? = null,
        val analysis: LapSummary? = null,
        val fixesInLog: Int = 0,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State(tracks = load()))
    val state: StateFlow<State> = _state.asStateFlow()
    private var timer: LapTimer? = null

    private fun load(): List<Track> = Track.listFromText(g.prefs.getString("tracks", "") ?: "")

    private fun save(l: List<Track>) {
        g.prefs.edit().putString("tracks", Track.listToText(l)).apply()
        _state.update { it.copy(tracks = l) }
    }

    init {
        gps.onFix = { fix ->
            timer?.let { t ->
                for (e in t.feed(fix)) when (e) {
                    is LapEvent.Started -> {
                        g.logger.log(Source.LAP, name = "start", value = t.track.name)
                        _state.update { it.copy(lapStartMs = e.tMs, message = "Timing started") }
                    }
                    is LapEvent.Sector -> {
                        g.logger.log(Source.LAP, name = "sector", id = "S${e.index + 1}", value = "%.3f".format(Locale.US, e.splitS), unit = "s")
                        _state.update { it.copy(lastSplit = "S${e.index + 1} ${lapText(e.splitS)}") }
                    }
                    is LapEvent.Completed -> {
                        g.logger.log(Source.LAP, name = "lap", id = e.lap.number.toString(), value = "%.3f".format(Locale.US, e.lap.timeS), unit = "s")
                        _state.update { it.copy(laps = t.laps.toList(), lapStartMs = t.currentLapStartMs, lastSplit = null) }
                    }
                }
            }
        }
    }

    fun startGps() = gps.start()
    fun stopGps() = gps.stop()

    private fun current(): Track? = _state.value.tracks.firstOrNull { it.name == _state.value.selected }

    fun select(name: String?) {
        _state.update { it.copy(selected = name, laps = emptyList(), lapStartMs = null, lastSplit = null, message = null) }
        timer = current()?.let { LapTimer(it) }
    }

    /** A line across the road here, at right angles to the way the car is going. Needs to be moving. */
    private fun gateHere(): Gate? {
        val f = gps.stats.value.last
        val b = f?.bearingDeg
        if (f == null || b == null || (f.speedKmh ?: 0.0) < 10) {
            _state.update { it.copy(message = "Drive across the line at ${shown(10.0, "km/h")} or more, then tap: the direction comes from GPS.") }
            return null
        }
        return Gate(f.lat, f.lon, b)
    }

    fun setStartFinishHere(name: String, minLapS: Double) {
        val gate = gateHere() ?: return
        val n = name.trim().ifEmpty { "Track ${_state.value.tracks.size + 1}" }
        val t = Track(n, gate, emptyList(), minLapS)
        save(_state.value.tracks.filter { it.name != n } + t)
        select(n)
        _state.update { it.copy(message = "Start/finish set for $n") }
    }

    fun addSectorHere() {
        val t = current() ?: return _state.update { it.copy(message = "Choose or create a track first") }
        val gate = gateHere() ?: return
        val updated = t.copy(sectors = t.sectors + gate)
        save(_state.value.tracks.map { if (it.name == t.name) updated else it })
        select(t.name)
        _state.update { it.copy(message = "Sector line ${updated.sectors.size} added") }
    }

    fun delete(name: String) {
        save(_state.value.tracks.filter { it.name != name })
        if (_state.value.selected == name) select(null)
    }

    /** Laps in a recorded session log, on the selected track. */
    fun analyse(file: File) {
        val t = current() ?: return _state.update { it.copy(message = "Choose a track to time the log on") }
        g.scope.launch(Dispatchers.IO) {
            val fixes = runCatching { LogReader.readGps(file.readText()) }.getOrDefault(emptyList())
            val laps = LapTimer.laps(t, fixes)
            _state.update {
                it.copy(
                    analysedFile = file.name, analysis = LapSummary.of(laps), fixesInLog = fixes.size,
                    message = if (fixes.isEmpty()) "No GPS fixes in ${file.name}: log with GPS on first" else null,
                )
            }
        }
    }

    /** Session logs, newest first. */
    fun logs(): List<File> = g.logDir.listFiles { f -> f.name.startsWith("OBD_") && f.name.endsWith(".csv") }
        ?.sortedByDescending { it.name }.orEmpty()
}
