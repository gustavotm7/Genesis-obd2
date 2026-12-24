package io.github.gustavotm7.obd.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import io.github.gustavotm7.obd.ObdApp
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.gps.GpsLogger
import io.github.gustavotm7.obd.gps.GpsSpeed
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.service.WheelService
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What the screens share: which tool is open, and access to the controllers. The work itself is in
 * the `control` package, one class per area, and outlives the screen.
 */
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val g = app.graph
    private val c = g.controllers

    val session = g.session
    val scanner = g.scanner
    val logger = g.logger
    val logDir = g.logDir
    val profile get() = g.profile
    val chosenVehicle get() = g.chosen
    val wheels = g.wheels

    val connection = c.connection
    val diag = c.diag
    val live = c.live
    val capture = c.capture
    val linkTest = c.linkTest
    val monitors = c.monitors
    val customPids = c.customPids
    val finder = c.finder
    val procedures get() = c.procedures
    val vinLookup = c.vinLookup
    val workflows = c.workflows
    val terminal = c.terminal
    val explorer = c.explorer
    val logAnalysis = c.logAnalysis
    val reports = c.reports
    val records = c.records

    private val support = (app as ObdApp).support
    private val _crash = MutableStateFlow(support.crash != null)

    /** The app crashed last time and the user has not dealt with it yet. */
    val crashed: StateFlow<Boolean> = _crash.asStateFlow()

    fun forgetCrash() {
        support.forgetCrash()
        _crash.value = false
    }

    /** Writes a problem report to share. */
    suspend fun problemReport(what: String): File = withContext(Dispatchers.IO) {
        logger.flush()
        support.writeReport(what, profile.id, diag.detectedProtocol(), (session.state.value as? SessionState.Ready)?.info, logger.file)
    }

    fun useUnits(u: Units) = c.useUnits(u)

    /** GPS speed for the wheel calibration. */
    val gps = GpsSpeed(app)

    /** Track mode: GPS logging, lap timer, lap analysis. */
    val track = TrackController(g, GpsLogger(app, g.logger))

    private val _tool = MutableStateFlow<ToolId?>(null)
    val tool: StateFlow<ToolId?> = _tool.asStateFlow()
    fun openTool(t: ToolId?) { _tool.value = t }

    /** Opens an instrument, or starts a guided test. */
    fun open(t: Tool) {
        closeTool()
        if (t.test != null) workflows.start(t.test) else _tool.value = t.page
    }

    fun closeTool() {
        workflows.close()
        if (_tool.value == ToolId.WHEELS) wheels.stop()
        _tool.value = null
    }

    /** Another tab was opened. Wheel speeds go on only if they record a drive: they slow down everything else. */
    fun leaveTools() {
        if (_tool.value == ToolId.WHEELS && !wheels.recordsDrive) wheels.stop()
    }

    /** For a car that does not report its VIN. */
    fun chooseVehicle(p: VehicleProfile) = g.choose(p, diag.engine.value.vin)

    fun startWheels() {
        wheels.start()
        if (wheels.isRunning) WheelService.start(getApplication())
    }

    val defaultCircumferenceM: Double get() = profile.wheels?.defaultCircumferenceM ?: 2.0
    fun setCircumference(m: Double) { g.circumferenceM = m }

    override fun onCleared() {
        track.stopGps()
        gps.stop()
        super.onCleared()
    }
}
