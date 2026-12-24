package io.github.gustavotm7.obd.ui

import androidx.compose.ui.graphics.vector.ImageVector
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.control.WorkflowId

/** Instruments with a page of their own. */
enum class ToolId { MONITORS, WHEELS, TRACK, CAPTURE, CUSTOM_PIDS, FINDER, EXPLORER, TERMINAL, PROCEDURES, CAR_RECORD, LINK }

/** The part of the car a tool is about; the grid is sorted by it. */
enum class ToolGroup(val title: String, val symbol: ImageVector) {
    ENGINE("Engine", Symbols.engine),
    BRAKES("ABS / ESC", Symbols.brakes),
    ELECTRICAL("Electrical", Symbols.bolt),
    DRIVE("Drive", Symbols.car),
    ANY("Any ECU", Symbols.chip),
    ADAPTER("Adapter", Symbols.obdPlug),
}

/** One tile of the tools grid: a guided test or an instrument. The same tile stands beside a code it fits. */
data class Tool(val label: String, val symbol: ImageVector, val group: ToolGroup, val help: String, val test: WorkflowId? = null, val page: ToolId? = null)

object Tools {
    private fun test(id: WorkflowId, label: String, symbol: ImageVector, group: ToolGroup, help: String) = Tool(label, symbol, group, help, test = id)
    private fun page(id: ToolId, label: String, symbol: ImageVector, group: ToolGroup, help: String) = Tool(label, symbol, group, help, page = id)

    val all: List<Tool> = listOfNotNull(
        test(
            WorkflowId.MISFIRE, "Misfire", Symbols.sparkPlug, ToolGroup.ENGINE,
            "Counts the misfires of each cylinder (Mode 06). If one stands out, swap its ignition coil with another: if the misfires move with it, it is the " +
                "coil; if they stay, it is the spark plug, the injector or the compression. After the swap the engine codes are cleared, so that the counters start again.",
        ),
        test(
            WorkflowId.FUEL_TRIMS, "Fuel trims", Symbols.fuel, ToolGroup.ENGINE,
            "For lean and rich codes (P0171, P0172 and the like). Compares how much fuel the engine adds at idle and at 2,500 rpm, 30 seconds each, with a " +
                "warm engine. Lean only at idle points to a vacuum leak; lean everywhere to fuel pressure or the air flow sensor.",
        ),
        test(
            WorkflowId.CATALYST, "Catalyst / O2", Symbols.catalyst, ToolGroup.ENGINE,
            "For catalyst codes (P0420, P0430) and oxygen sensor codes (P0130 to P0167, and their heaters). First the ECU's own results. Then the warm engine at " +
                "2,500 rpm: in front of the catalyst the mixture swings, behind a good one the sensor stays calm. Three quick throttle presses show whether the " +
                "sensors react at all. In neutral or park, with the handbrake on.",
        ),
        test(
            WorkflowId.SENSORS, "Sensors", Symbols.sensors, ToolGroup.ENGINE,
            "Ignition on, engine off: sensors that must agree are compared with each other. Manifold pressure with barometric pressure, the temperature " +
                "sensors among themselves, throttle and air flow at rest. Best after the car has stood for 6 hours.",
        ),
        test(
            WorkflowId.WARM_UP, "Warm-up", Symbols.coolant, ToolGroup.ENGINE,
            "Records the coolant temperature from a cold start until the engine is warm, at most 25 minutes. A thermostat that is stuck open (P0128) shows as a " +
                "temperature that stops rising too early.",
        ),
        test(
            WorkflowId.READINESS, "Readiness", Symbols.road, ToolGroup.ENGINE,
            "Watches the emission monitors that are not complete while you drive, with a hint for each. Makers' exact drive cycles differ.",
        ),
        page(
            ToolId.MONITORS, "Monitor tests", Symbols.limits, ToolGroup.ENGINE,
            "The engine ECU's own test results with their limits (Mode 06; Mode 05 on older protocols), its software (calibration ID and CVN), and how often " +
                "each monitor ran (Mode 09). A CVN that differs from another car with the same calibration ID means modified software.",
        ),
        test(
            WorkflowId.WHEEL_SENSOR, "Wheel sensor", Symbols.toneRing, ToolGroup.BRAKES,
            "For C1207 on the Genesis: what to look at on the rear left sensor, then a drive that brings the fault back. The app records the first dropout.",
        ),
        page(
            ToolId.WHEELS, "Wheel speeds", Symbols.wheel, ToolGroup.BRAKES,
            "The four wheel speeds from the counters on the CAN bus, with dropouts, a drive report, and the calibration of the tyre size. Runs while this page is " +
                "open, also with the screen off. Once you have driven a little, or a fault came up, it counts as a drive: then it goes on while you look at another tab, and " +
                "the result stays until you start a new one.",
        ),
        test(
            WorkflowId.BATTERY, "Battery", Symbols.battery, ToolGroup.ELECTRICAL,
            "Voltage at rest, the lowest while cranking, charging at idle and with loads on. Measured by the adapter at the OBD socket: cheap adapters can be " +
                "0.1–0.3 V off, so compare once with a multimeter.",
        ),
        test(
            WorkflowId.TURBO_PULL, "Turbo pull", Symbols.turbo, ToolGroup.DRIVE,
            "One full-throttle pull: boost and where it comes, timing, mixture under boost, and how hot the intake air gets. Armed from the start: your foot " +
                "begins and ends the recording.",
        ),
        page(
            ToolId.TRACK, "Track", Symbols.track, ToolGroup.DRIVE,
            "Lap timing from the phone's GPS, live or from a recorded drive. About ±0.1–0.3 s per lap at one fix per second. A line is set across the road, 30 m " +
                "wide, at right angles to the way you drive; laps count only in that direction.",
        ),
        page(
            ToolId.CAPTURE, "Capture", Symbols.capture, ToolGroup.ANY,
            "For faults that show only now and then: saves the seconds before and after a value goes above or below a limit. It records the values chosen on the " +
                "Live page; fewer values give a faster rate. It is ready again once the value is back.",
        ),
        page(
            ToolId.CUSTOM_PIDS, "Custom PIDs", Symbols.formula, ToolGroup.ANY,
            "Values from any ECU for the Live page and Capture: a read-only request (services 01, 21, 22, 1A) and a formula. Import a Torque CSV (Name, ShortName, " +
                "ModeAndPID, Equation, Min, Max, Units, Header) or an OBDb signal set (github.com/OBDb, file signalsets/v3/default.json).",
        ),
        page(
            ToolId.FINDER, "Value finder", Symbols.finder, ToolGroup.ANY,
            "Finds a value nobody documented: reads every data block of an ECU (services 21 and 22, read only) in two states of the car, and shows which byte " +
                "changed. Works only with the car standing still.",
        ),
        page(
            ToolId.EXPLORER, "CAN explorer", Symbols.bus, ToolGroup.ANY,
            "Listens to the CAN bus, unfiltered and in short bursts, because small adapters overflow. Compares two states of the car, ranks the bytes that " +
                "changed, and saves one as a signal.",
        ),
        page(ToolId.TERMINAL, "Terminal", Symbols.terminal, ToolGroup.ANY, "Raw ELM327, OBD, KWP2000 and UDS commands. Commands that write to an ECU are blocked; clearing codes asks first."),
        // An experiment: it is not in the public (release) build.
        if (BuildConfig.DEBUG) page(
            ToolId.PROCEDURES, "Procedures", Symbols.procedure, ToolGroup.ANY,
            "Test build only. Records what another scan tool does on the same bus, and plays it back on the demo car. It refuses real cars.",
        ) else null,
        page(
            ToolId.CAR_RECORD, "Adapter check", Symbols.obdPlug, ToolGroup.ADAPTER,
            "Tests what this adapter can do. The car record is a text file with every read-only reply of this session, so that your car can be supported and " +
                "kept working. The last 6 characters of the VIN are left out.",
        ),
        page(
            ToolId.LINK, "Link speed", Symbols.link, ToolGroup.ADAPTER,
            "Finds the fastest settings that lose no values on this car. With one ECU answering, a request can say how many replies to expect, and the adapter does " +
                "not wait for more. Read only; run it with the engine idling.",
        ),
    )

    fun of(test: WorkflowId) = all.first { it.test == test }
    fun of(page: ToolId) = all.first { it.page == page }

    /** Oxygen sensor codes outside the P0 range: signal stuck lean or rich, or biased. */
    private val O2_CODES = setOf("P2195", "P2196", "P2197", "P2198", "P2270", "P2271", "P2272", "P2273", "P2A00", "P2A01", "P2A03", "P2A04")

    /** What helps with [code], by the usual meaning of the code. The wheel sensor codes are Hyundai's. */
    fun forCode(code: String): Tool? {
        val p0 = if (code.startsWith("P0")) code.drop(2).toIntOrNull() ?: -1 else -1
        val c12 = if (code.startsWith("C12")) code.drop(3).toIntOrNull() ?: -1 else -1
        return when {
            p0 in 300..312 -> of(WorkflowId.MISFIRE)
            p0 in 170..175 || code in setOf("P2177", "P2178", "P2187", "P2188", "P2189", "P2190") -> of(WorkflowId.FUEL_TRIMS)
            p0 == 125 || p0 == 126 || p0 == 128 -> of(WorkflowId.WARM_UP)
            p0 == 68 || p0 in 100..124 -> of(WorkflowId.SENSORS)
            p0 in 234..238 || p0 == 299 -> of(WorkflowId.TURBO_PULL)
            p0 in 560..563 || p0 in 620..622 -> of(WorkflowId.BATTERY)
            p0 in 130..167 || p0 in 420..434 || p0 in 30..38 || p0 in 50..58 || code in O2_CODES -> of(WorkflowId.CATALYST)
            p0 in 400..409 || p0 in 440..459 -> of(ToolId.MONITORS)
            c12 in 6..8 -> of(WorkflowId.WHEEL_SENSOR)
            c12 in 0..11 -> of(ToolId.WHEELS)
            else -> null
        }
    }
}

/** The tools this car can use. */
fun MainViewModel.tools(): List<Tool> = Tools.all.filter { t ->
    when {
        t.test != null -> workflows.available(t.test)
        t.page == ToolId.WHEELS -> wheels.supported
        else -> true
    }
}

fun MainViewModel.toolFor(code: String): Tool? = Tools.forCode(code)?.takeIf { it in tools() }
