package io.github.gustavotm7.obd.vehicles

/**
 * What the app needs to know about one car. Phase 0 uses only the id and the init sequence;
 * wheel mapping and module addresses are filled in by later phases.
 */
data class VehicleProfile(
    /** Used in the session CSV filename, so letters and digits only. */
    val id: String,
    val displayName: String,
    /** Adapter init, run after the stop-and-drain on every connect. */
    val initCommands: List<String>,
    /** ABS/ESC module request and response CAN IDs, if known. */
    val absRequestId: String? = null,
    val absResponseId: String? = null,
    /** Wheel pulse counters on the CAN bus, if mapped. */
    val wheels: WheelConfig? = null,
)

/**
 * Where the wheel pulse counters are. [byteIndex] is 0-based (FL, FR, RL, RR); each is an 8-bit
 * counter that wraps at 255.
 */
data class WheelConfig(
    val canId: String,
    val byteIndex: List<Int>,
    val teeth: List<Int>,
    /** Counter steps per tooth: 2 when both edges are counted. */
    val pulsesPerTooth: Int,
    val defaultCircumferenceM: Double,
) {
    val pulsesPerRev: List<Int> get() = teeth.map { it * pulsesPerTooth }
}

object Vehicles {
    /** 2014 Hyundai Genesis Coupe 2.0T (BK2): ISO 15765-4 CAN, 11-bit, 500 kbps. */
    val GenesisBK2 = VehicleProfile(
        id = "GenesisBK2",
        displayName = "2014 Genesis Coupe 2.0T (BK2)",
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP6", "ATAT1"),
        absRequestId = "7D1",
        absResponseId = "7D9",
        // 4B1 bytes 1-4 (1-based) = FL FR RL RR pulse counters, ~50 Hz (47/s over BLE).
        // Teeth from the shop manual; the counters count both edges, so 92 / 94 pulses per rev
        // (confirmed on the car: with teeth alone the highway read ~200 km/h).
        wheels = WheelConfig(
            canId = "4B1",
            byteIndex = listOf(0, 1, 2, 3),
            teeth = listOf(46, 46, 47, 47),
            pulsesPerTooth = 2,
            defaultCircumferenceM = 2.00,
        ),
    )

    val default = GenesisBK2
    val all = listOf(GenesisBK2)
}
