package io.github.gustavotm7.obd.control

import android.net.Uri
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.RecordedFrame
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.util.text
import io.github.gustavotm7.obd.wheels.LogAnalysis
import io.github.gustavotm7.obd.wheels.LogAnalysisResult
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Runs a recorded drive through the same wheel-speed fault detection as the live monitor. */
class LogAnalysisController(private val g: AppGraph, private val connection: ConnectionController) {
    data class Analysis(val name: String, val frames: Int = 0, val result: LogAnalysisResult? = null, val error: String? = null)

    data class State(val busy: Boolean = false, val last: Analysis? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Only cars with a wheel-counter mapping have something to analyse. */
    val supported: Boolean get() = g.profile.wheels != null

    fun analyse(uri: Uri) = analyse { connection.readLog(uri) }
    fun analyse(f: File) = analyse { connection.readLog(f) }

    private fun analyse(read: () -> Pair<String, List<RecordedFrame>>) {
        val cfg = g.profile.wheels ?: return
        if (_state.value.busy) return
        _state.value = State(busy = true)
        g.scope.launch {
            val a = try {
                val (name, frames) = read()
                if (frames.isEmpty()) Analysis(name, error = "No ${cfg.canId} frames found")
                else Analysis(name, frames.size, LogAnalysis.analyse(frames, cfg, g.circumferenceM))
            } catch (e: Exception) {
                Analysis("", error = e.text)
            }
            a.result?.let { g.logger.log(Source.REPORT, name = "analysed_log", rawHex = a.name, value = it.report.verdict()) }
            _state.value = State(last = a)
        }
    }
}
