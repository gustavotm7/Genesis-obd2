package io.github.gustavotm7.obd.vin

/** Car makers by World Manufacturer Identifier (VIN positions 1–3), for module naming and scan tables. */

enum class Brand(val label: String) {
    HYUNDAI_KIA("Hyundai / Kia"),
    HONDA("Honda"),
    TOYOTA("Toyota"),
    NISSAN("Nissan"),
    MAZDA("Mazda"),
    SUBARU("Subaru"),
    MITSUBISHI("Mitsubishi"),
    BMW("BMW"),
    VW_GROUP("VW group"),
    MERCEDES("Mercedes"),
    GM("GM"),
    FORD("Ford"),
    STELLANTIS("Stellantis"),
    VOLVO("Volvo"),
    JLR("JLR"),
    PSA_RENAULT("PSA / Renault"),
    OTHER("Other"),
}

object Makes {
    /** Longest prefix wins. */
    private val PREFIXES: List<Pair<String, Brand>> = listOf(
        "KMH" to Brand.HYUNDAI_KIA, "KM8" to Brand.HYUNDAI_KIA, "KNA" to Brand.HYUNDAI_KIA, "KND" to Brand.HYUNDAI_KIA,
        "KNM" to Brand.HYUNDAI_KIA, "5NP" to Brand.HYUNDAI_KIA, "5NM" to Brand.HYUNDAI_KIA, "5XY" to Brand.HYUNDAI_KIA,
        "KMT" to Brand.HYUNDAI_KIA,
        "JHM" to Brand.HONDA, "JHL" to Brand.HONDA, "JH4" to Brand.HONDA, "1HG" to Brand.HONDA, "2HG" to Brand.HONDA,
        "5FN" to Brand.HONDA, "5J6" to Brand.HONDA, "19X" to Brand.HONDA, "19U" to Brand.HONDA, "SHH" to Brand.HONDA,
        "SHS" to Brand.HONDA,
        "JT" to Brand.TOYOTA, "2T" to Brand.TOYOTA, "4T" to Brand.TOYOTA, "5T" to Brand.TOYOTA, "SB1" to Brand.TOYOTA,
        "JN" to Brand.NISSAN, "1N4" to Brand.NISSAN, "3N1" to Brand.NISSAN, "5N1" to Brand.NISSAN, "SJN" to Brand.NISSAN,
        "JM" to Brand.MAZDA, "1YV" to Brand.MAZDA, "3MZ" to Brand.MAZDA,
        "JF" to Brand.SUBARU, "4S3" to Brand.SUBARU, "4S4" to Brand.SUBARU,
        "JA" to Brand.MITSUBISHI, "4A3" to Brand.MITSUBISHI,
        "WBA" to Brand.BMW, "WBS" to Brand.BMW, "WBX" to Brand.BMW, "WBY" to Brand.BMW, "4US" to Brand.BMW,
        "5UX" to Brand.BMW, "5YM" to Brand.BMW, "WMW" to Brand.BMW,
        "WVW" to Brand.VW_GROUP, "WVG" to Brand.VW_GROUP, "WV1" to Brand.VW_GROUP, "WV2" to Brand.VW_GROUP,
        "1VW" to Brand.VW_GROUP, "3VW" to Brand.VW_GROUP, "WAU" to Brand.VW_GROUP, "WA1" to Brand.VW_GROUP,
        "TRU" to Brand.VW_GROUP, "WUA" to Brand.VW_GROUP, "TMB" to Brand.VW_GROUP, "VSS" to Brand.VW_GROUP,
        "WDB" to Brand.MERCEDES, "WDD" to Brand.MERCEDES, "WDC" to Brand.MERCEDES, "W1K" to Brand.MERCEDES,
        "W1N" to Brand.MERCEDES, "4JG" to Brand.MERCEDES, "55S" to Brand.MERCEDES,
        "1G" to Brand.GM, "2G" to Brand.GM, "3G" to Brand.GM, "KL" to Brand.GM, "W0L" to Brand.GM,
        "1F" to Brand.FORD, "2F" to Brand.FORD, "3F" to Brand.FORD, "WF0" to Brand.FORD, "1L" to Brand.FORD,
        "5L" to Brand.FORD,
        "1C" to Brand.STELLANTIS, "2C" to Brand.STELLANTIS, "3C" to Brand.STELLANTIS, "1J" to Brand.STELLANTIS,
        "ZFA" to Brand.STELLANTIS, "ZAR" to Brand.STELLANTIS, "1D" to Brand.STELLANTIS, "3D" to Brand.STELLANTIS,
        "YV1" to Brand.VOLVO, "YV4" to Brand.VOLVO, "7JR" to Brand.VOLVO,
        "SAL" to Brand.JLR, "SAJ" to Brand.JLR, "SAD" to Brand.JLR,
        "VF1" to Brand.PSA_RENAULT, "VF3" to Brand.PSA_RENAULT, "VF7" to Brand.PSA_RENAULT, "VR3" to Brand.PSA_RENAULT,
    ).sortedByDescending { it.first.length }

    fun brand(vin: String?): Brand {
        val v = vin?.uppercase()?.trim() ?: return Brand.OTHER
        if (v.length < 3) return Brand.OTHER
        return PREFIXES.firstOrNull { v.startsWith(it.first) }?.second ?: Brand.OTHER
    }
}
