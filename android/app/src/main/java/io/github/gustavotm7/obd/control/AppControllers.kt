package io.github.gustavotm7.obd.control

import android.app.Application
import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.LiveReader
import io.github.gustavotm7.obd.util.Units
import kotlinx.coroutines.launch

/**
 * One controller per area of the app. They live as long as the process, so codes that were read,
 * a running scan and a workflow survive leaving the app and coming back.
 */
class AppControllers(private val g: AppGraph, app: Application) {
    private val poller = Poller(g.scope, g.session)
    private val reader = LiveReader(g.obd) { g.profile.displacementL }

    val connection = ConnectionController(g, app)
    val explorer = ExplorerController(g)
    val diag = DiagnosticsController(g, busIds = { explorer.state.value.seen.map { it.id }.toSet() })
    val live = LiveController(g, poller, reader)
    val capture = CaptureController(g, poller, reader) { live.state.value.selected }
    val linkTest = LinkTestController(g, poller)
    val monitors = MonitorsController(g, poller)
    val customPids = CustomPidController(g, poller, diag)
    /** Debug builds only: every use is behind BuildConfig.DEBUG, so the release build has none of this code. */
    val procedures by lazy { ProcedureController(g, app, diag) }
    val finder = ValueFinderController(g, poller, reader, diag)
    val vinLookup = VinLookupController(g)
    val workflows = WorkflowController(g, poller, diag, connection)
    val terminal = TerminalController(g, g.scope)
    val logAnalysis = LogAnalysisController(g, connection)
    val reports = ReportController(g, app, diag, vinLookup)
    val records = RecordController(g, app, diag)

    /** Shows everything in other units. What was typed keeps its meaning. */
    fun useUnits(to: Units) {
        val from = Units.current
        g.saveUnits(to)
        capture.unitsChanged(from, to)
        reports.unitsChanged(from, to)
    }

    /** Another car: show what was saved for it. */
    fun vehicleChanged() {
        live.vehicleChanged()
        explorer.vehicleChanged()
        customPids.vehicleChanged()
    }

    init {
        // On every new connection: forget the last car, then read this one, or at least find out which it is.
        // Replays and the demo too, so the workflow can be tried without a car.
        g.scope.launch {
            var seen = 0L
            g.session.state.collect { st ->
                if (st !is SessionState.Ready || g.session.connectionId == seen) return@collect
                seen = g.session.connectionId
                diag.newConnection()
                explorer.newConnection()
                monitors.newConnection()
                live.newConnection()
                records.newConnection()
                reports.newConnection()
                customPids.newConnection()
                finder.newConnection()
                if (BuildConfig.DEBUG) procedures.newConnection()
                if (diag.autoScan.on.value) diag.scan(automatic = true) else diag.meet()
            }
        }
    }
}
