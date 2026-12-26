package io.github.gustavotm7.obd.vehicles

import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes

/**
 * What the app needs to know about one car. Phase 0 uses only the id and the init sequence;
 * wheel mapping and module addresses are filled in by later phases.
 */
data class VehicleProfile(
    /** Used in the session CSV filename, so letters and digits only. */
    val id: String,
    val displayName: String,
    /** Adapter init, run after the stop-and-drain on every connect. The app connects as [Vehicles.AnyCar] and only starts with the protocol named here. */
    val initCommands: List<String>,
    /** ABS/ESC module request and response CAN IDs, if known. */
    val absRequestId: String? = null,
    val absResponseId: String? = null,
    /** Wheel pulse counters on the CAN bus, if mapped. */
    val wheels: WheelConfig? = null,
    /** CAN (ISO 15765-4) or not (K-line ISO 9141-2 / KWP2000, J1850). Affects reply parsing. */
    val can: Boolean = true,
    /** What is confirmed on the car and what is still a guess, shown on the Connect tab. */
    val notes: String = "",
    /** Engine displacement in litres, for the power estimate. */
    val displacementL: Double? = null,
    /** Number of cylinders, so per-cylinder data for cylinders that do not exist is dropped. */
    val cylinders: Int? = null,
    /** Turbocharged: offers boost displays and the turbo pull workflow. */
    val turbo: Boolean = false,
    /** Normal broadcast IDs seen on this car's bus; the module scan never sends to these. */
    val busIds: Set<String> = emptySet(),
    /** Detects the protocol on connect and adapts (any OBD-II car) instead of assuming one. */
    val generic: Boolean = false,
    /** VIN prefixes of the cars this profile is for. */
    val vinPrefixes: List<String> = emptyList(),
    val make: Brand = Brand.OTHER,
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
    /** The last byte of a frame is the sum of the others: a damaged frame can be told. */
    val sumInLastByte: Boolean = false,
) {
    val pulsesPerRev: List<Int> get() = teeth.map { it * pulsesPerTooth }
}

object Vehicles {
    /** 2014 Hyundai Genesis Coupe 2.0T (BK2): ISO 15765-4 CAN, 11-bit, 500 kbps. */
    val GenesisBK2 = VehicleProfile(
        id = "GenesisBK2",
        vinPrefixes = listOf("KMHHT", "KMHHU"),
        make = Brand.HYUNDAI_KIA,
        displayName = "2014 Genesis Coupe 2.0T (BK2)",
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP6", "ATAT1"),
        absRequestId = "7D1",
        absResponseId = "7D9",
        displacementL = 1.998,
        cylinders = 4,
        turbo = true,
        busIds = setOf("153", "18F", "1F1", "220", "260", "2A0", "2B0", "2C0", "316", "329", "350", "382", "430", "4B1", "4F0", "545"),
        notes = "Confirmed: ISO 15765-4 CAN 11/500, wheel counters on 4B1 (92/94 pulses per rev), ABS/ESC on 7D1/7D9 (KWP2000).",
        // 4B1 bytes 1-4 (1-based) = FL FR RL RR pulse counters, ~50 Hz (47/s over BLE).
        // Teeth from the shop manual; the counters count both edges, so 92 / 94 pulses per rev
        // (confirmed on the car: with teeth alone the highway read ~200 km/h).
        wheels = WheelConfig(
            canId = "4B1",
            byteIndex = listOf(0, 1, 2, 3),
            teeth = listOf(46, 46, 47, 47),
            pulsesPerTooth = 2,
            defaultCircumferenceM = 2.00,
            // Byte 8 = the sum of bytes 1-7, in all 19,968 recorded frames.
            sumInLastByte = true,
        ),
    )

    /** 2000 Honda S2000 (AP1): OBD-II over K-line, ISO 9141-2. Engine data only. */
    val S2000 = VehicleProfile(
        id = "S2000",
        vinPrefixes = listOf("JHMAP1"),
        make = Brand.HONDA,
        displayName = "2000 Honda S2000 (AP1)",
        // K-line: headers off (they would be 3-byte K-line headers plus a checksum).
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH0", "ATSP3", "ATAT1"),
        can = false,
        displacementL = 1.997,
        cylinders = 4,
        notes = "ISO 9141-2 K-line (ATSP3), from the plan. Engine data only. The first request after connecting " +
            "takes a few seconds (5-baud bus init).",
    )

    /** Honda Civic Si (FA5, 2006–2011). Engine data only; protocol not yet confirmed. */
    val CivicSiFA5 = VehicleProfile(
        id = "CivicSiFA5",
        displayName = "Honda Civic Si (FA5)",
        make = Brand.HONDA,
        displacementL = 1.998,
        cylinders = 4,
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP0", "ATAT1"),
        can = true,
        notes = "Expected ISO 15765-4 CAN; not confirmed, so the protocol is detected automatically (ATSP0). " +
            "Check 'Protocol' after connecting. Engine data only.",
    )

    /** BMW 330i (E46). Engine data only; protocol not yet confirmed. */
    val E46_330i = VehicleProfile(
        id = "E46330i",
        displayName = "BMW 330i (E46)",
        make = Brand.BMW,
        displacementL = 2.979,
        cylinders = 6,
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH0", "ATSP0", "ATAT1"),
        can = false,
        notes = "Expected ISO 9141-2 K-line; not confirmed, so the protocol is detected automatically (ATSP0). " +
            "Check 'Protocol' after connecting. Engine data only.",
    )

    /**
     * Any OBD-II car: the protocol is found on connect (CAN 11/29-bit, K-line, J1850), codes are
     * read from every ECU that answers, and the module scan sweeps the whole address range.
     */
    val AnyCar = VehicleProfile(
        id = "AnyCar",
        displayName = "Any OBD-II car (auto-detect)",
        initCommands = listOf("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP0", "ATAT1"),
        can = true,
        generic = true,
        notes = "Protocol detected on connect. Engine and transmission OBD-II codes, readiness, freeze frames and " +
            "VIN on every OBD-II car (US 1996+, EU 2001+ petrol / 2004+ diesel). Other modules on CAN cars through " +
            "the module scan.",
    )

    val default = AnyCar
    val all = listOf(AnyCar, GenesisBK2, S2000, CivicSiFA5, E46_330i)

    /** The specific profile whose VIN prefix matches, if any. */
    fun forVin(vin: String?): VehicleProfile? =
        vin?.let { v -> all.firstOrNull { p -> p.vinPrefixes.any { v.uppercase().startsWith(it) } } }

    /**
     * The profile for the car that is connected. Its VIN decides; what the user has [chosen] counts for
     * a car that reports none, or one that this app cannot tell from others of the same make.
     */
    fun forCar(chosen: VehicleProfile, vin: String?): VehicleProfile = when {
        vin == null -> chosen
        else -> forVin(vin) ?: chosen.takeIf { it.vinPrefixes.isEmpty() && it.make != Brand.OTHER && it.make == Makes.brand(vin) } ?: AnyCar
    }

    /** How to connect: any protocol, but [first] the one that is likely, which is much faster than a search. */
    fun link(first: String?): VehicleProfile =
        if (first == null) AnyCar else AnyCar.copy(initCommands = AnyCar.initCommands.map { if (it == "ATSP0") "ATSP$first" else it })

    fun byId(id: String?): VehicleProfile = all.firstOrNull { it.id == id } ?: default
}
