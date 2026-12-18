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
)

object Vehicles {
    /** 2014 Hyundai Genesis Coupe 2.0T (BK2): ISO 15765-4 CAN, 11-bit, 500 kbps. */
    val GenesisBK2 = VehicleProfile(
        id = "GenesisBK2",
        displayName = "2014 Genesis Coupe 2.0T (BK2)",
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP6", "ATAT1"),
        absRequestId = "7D1",
        absResponseId = "7D9",
    )

    val default = GenesisBK2
    val all = listOf(GenesisBK2)
}
