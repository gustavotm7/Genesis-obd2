package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.AppGraph
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.workflows.AfterRepairWorkflow
import io.github.gustavotm7.obd.workflows.BatteryWorkflow
import io.github.gustavotm7.obd.workflows.FuelTrimWorkflow
import io.github.gustavotm7.obd.workflows.MisfireWorkflow
import io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow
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

enum class WorkflowGroup(val title: String) { CHECK("Check a car"), FAULT("Find a fault"), PERFORMANCE("Performance") }

enum class WorkflowId(val title: String, val subtitle: String, val group: WorkflowGroup = WorkflowGroup.FAULT) {
    PRE_PURCHASE("Pre-purchase check", "All systems, VIN, readiness, codes cleared recently", WorkflowGroup.CHECK),
    AFTER_REPAIR("After-repair check", "Codes before, clear, test drive, compare", WorkflowGroup.CHECK),
    READINESS("Emissions readiness drive", "Live incomplete monitors with drive hints", WorkflowGroup.CHECK),
    MISFIRE("Misfire (coil swap)", "Per-cylinder counts, guided coil swap"),
    FUEL_TRIMS("Fuel trims (lean / rich)", "Idle vs 2 500 rpm: vacuum leak, fuel delivery or MAF"),
    BATTERY("Battery and charging", "Resting, cranking dip, charging at idle and under load"),
    SENSORS("Sensor sanity (KOEO)", "Temperatures, MAP vs baro, throttle, MAF at rest"),
    WARM_UP("Thermostat / warm-up", "Coolant curve from cold: stuck-open thermostat (P0128)"),
    WHEEL_SENSOR("Wheel speed sensor (C1207)", "Inspection, ABS codes, highway reproduction drive"),
    TURBO_PULL("Turbo pull", "Boost, spool, taper, timing, λ under boost, heat soak", WorkflowGroup.PERFORMANCE),
}

/** Runs one guided workflow at a time and logs its result. */
class WorkflowController(private val g: AppGraph, private val poller: Poller) {
    data class Running(val id: WorkflowId, val workflow: Workflow)

    private val _running = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = _running.asStateFlow()
    private var logJob: Job? = null

    /** Workflows that need something this vehicle has (a turbo, a wheel-counter mapping). */
    val available: List<WorkflowId>
        get() = WorkflowId.entries.filter {
            when (it) {
                WorkflowId.TURBO_PULL -> g.profile.turbo
                WorkflowId.WHEEL_SENSOR -> g.wheels.supported && g.abs.supported
                else -> true
            }
        }

    fun start(id: WorkflowId) {
        close()
        poller.stop()
        val w = create(id)
        g.logger.log(Source.SYS, name = "workflow_start", rawHex = w.title)
        w.start(g.scope)
        _running.value = Running(id, w)
        logJob = g.scope.launch {
            val done = w.state.first { it.done }
            done.findings?.forEach {
                g.logger.log(Source.REPORT, name = "workflow ${w.title}", rawHex = it.severity.name, value = it.title + if (it.detail.isNotEmpty()) " — ${it.detail}" else "")
            }
            done.error?.let { g.logger.log(Source.SYS, name = "workflow_error", rawHex = w.title, value = it) }
        }
    }

    private fun create(id: WorkflowId): Workflow = when (id) {
        WorkflowId.PRE_PURCHASE -> PrePurchaseWorkflow(g.obd, g.modules, g.profile)
        WorkflowId.BATTERY -> BatteryWorkflow(g.obd)
        WorkflowId.FUEL_TRIMS -> FuelTrimWorkflow(g.obd)
        WorkflowId.MISFIRE -> MisfireWorkflow(g.obd, g.profile.cylinders)
        WorkflowId.SENSORS -> SensorSanityWorkflow(g.obd)
        WorkflowId.WARM_UP -> WarmUpWorkflow(g.obd)
        WorkflowId.TURBO_PULL -> TurboPullWorkflow(g.obd, g.profile)
        WorkflowId.READINESS -> ReadinessDriveWorkflow(g.obd)
        WorkflowId.AFTER_REPAIR -> AfterRepairWorkflow(g.obd, g.modules, g.profile) { g.wheels.codesCleared() }
        WorkflowId.WHEEL_SENSOR -> WheelSensorWorkflow(g.wheels, g.abs)
    }

    fun close() {
        _running.value?.workflow?.cancel()
        logJob?.cancel()
        _running.value = null
    }
}
