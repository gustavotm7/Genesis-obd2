package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.workflows.AbsAccess
import io.github.gustavotm7.obd.workflows.BatteryWorkflow
import io.github.gustavotm7.obd.workflows.CatalystWorkflow
import io.github.gustavotm7.obd.workflows.DemoPerson
import io.github.gustavotm7.obd.workflows.FuelTrimWorkflow
import io.github.gustavotm7.obd.workflows.MisfireWorkflow
import io.github.gustavotm7.obd.workflows.ReadinessDriveWorkflow
import io.github.gustavotm7.obd.workflows.SensorSanityWorkflow
import io.github.gustavotm7.obd.workflows.TurboPullWorkflow
import io.github.gustavotm7.obd.workflows.WarmUpWorkflow
import io.github.gustavotm7.obd.workflows.WheelSensorWorkflow
import io.github.gustavotm7.obd.workflows.Workflow
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The guided tests. */
enum class WorkflowId { MISFIRE, FUEL_TRIMS, CATALYST, SENSORS, WARM_UP, READINESS, BATTERY, WHEEL_SENSOR, TURBO_PULL }

/** Runs one guided test at a time and logs its result. */
class WorkflowController(
    private val g: AppGraph,
    private val poller: Poller,
    private val diag: DiagnosticsController,
    private val connection: ConnectionController,
) {
    data class Running(val id: WorkflowId, val workflow: Workflow)

    private val _running = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = _running.asStateFlow()
    private var logJob: Job? = null
    private var person: Job? = null

    /** For tests: runs the tests faster than real time. */
    var timeScale: Double = 1.0

    /** Tests that need something this vehicle has (a turbo, a wheel-counter mapping). */
    fun available(id: WorkflowId): Boolean = when (id) {
        WorkflowId.TURBO_PULL -> g.profile.turbo
        WorkflowId.WHEEL_SENSOR -> g.wheels.supported && diag.absKey != null
        else -> true
    }

    fun start(id: WorkflowId) {
        close()
        // The test needs the adapter for itself: a voltage dip or a pull lasts only a moment.
        poller.stop()
        diag.stopScan()
        val w = create(id)
        w.timeScale = timeScale
        g.logger.log(Source.SYS, name = "workflow_start", rawHex = w.title)
        w.start(g.scope)
        _running.value = Running(id, w)
        connection.demo?.let { car -> person = g.scope.launch { DemoPerson(car).follow(w) } }
        logJob = g.scope.launch {
            val done = w.state.first { it.done }
            done.findings?.forEach {
                g.logger.log(Source.REPORT, name = "workflow ${w.title}", rawHex = it.severity.name, value = it.title + if (it.detail.isNotEmpty()) " — ${it.detail}" else "")
            }
            done.error?.let { g.logger.log(Source.SYS, name = "workflow_error", rawHex = w.title, value = it) }
        }
    }

    private fun create(id: WorkflowId): Workflow = when (id) {
        WorkflowId.BATTERY -> BatteryWorkflow(g.obd)
        WorkflowId.FUEL_TRIMS -> FuelTrimWorkflow(g.obd)
        WorkflowId.CATALYST -> CatalystWorkflow(g.obd)
        WorkflowId.MISFIRE -> MisfireWorkflow(g.obd, g.profile.cylinders) { diag.clearNow(setOf(Ecus.ENGINE)) }
        WorkflowId.SENSORS -> SensorSanityWorkflow(g.obd)
        WorkflowId.WARM_UP -> WarmUpWorkflow(g.obd)
        WorkflowId.TURBO_PULL -> TurboPullWorkflow(g.obd, g.profile)
        WorkflowId.READINESS -> ReadinessDriveWorkflow(g.obd)
        WorkflowId.WHEEL_SENSOR -> WheelSensorWorkflow(g.wheels, abs)
    }

    /** The ABS module as the car page sees it, so that both always show the same codes. */
    private val abs = object : AbsAccess {
        private val keys get() = setOfNotNull(diag.absKey)

        override suspend fun read(): List<Pair<String, String>>? {
            diag.scanOnly(keys).join()
            val ecu = diag.ecus().firstOrNull { it.key in keys }
            return ecu?.takeIf { it.state == Ecu.State.READ }?.codes?.map { it.dtc.code to it.tags.joinToString() }
        }

        override suspend fun clear() = diag.clearNow(keys)
    }

    fun close() {
        _running.value?.workflow?.cancel()
        person?.cancel()
        logJob?.cancel()
        _running.value = null
    }
}
