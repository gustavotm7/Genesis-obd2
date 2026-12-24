package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.vin.Brand

/**
 * What an ECU looks after: how people look for it, whatever its maker calls it. The app shows one
 * symbol per kind, on the car page and in the tools.
 */
enum class EcuKind(
    /** Short enough for a tile. */
    val label: String,
    /** Abbreviations in module names, as whole words. */
    private val short: Set<String>,
    /** Beginnings of words in module names. */
    private val stems: List<String> = emptyList(),
) {
    ENGINE("Engine", setOf("ecm", "pcm", "dme", "dde"), listOf("engine")),
    GEARBOX("Gearbox", setOf("tcm", "egs", "cvt"), listOf("transmission", "gearbox")),
    BRAKES("ABS / ESC", setOf("abs", "esc", "esp", "vsa", "vsc", "dsc", "ebcm", "epb"), listOf("brake")),
    AIRBAG("Airbag", setOf("srs", "rcm", "sdm"), listOf("airbag", "restraint")),
    STEERING("Steering", setOf("eps", "mdps", "pscm"), listOf("steering")),
    BODY("Body", setOf("bcm", "gem"), listOf("body", "door")),
    CLUSTER("Cluster", setOf("ipc"), listOf("cluster", "instrument", "meter", "kombi")),
    CLIMATE("Climate", setOf("hvac", "fatc", "ac"), listOf("climate", "heater")),
    KEY("Key", setOf("smk", "pks"), listOf("immobil", "key")),
    TYRES("Tyres", setOf("tpms"), listOf("tyre", "tire")),
    AWD("AWD", setOf("awd", "4wd", "haldex"), listOf("transfer", "differential")),
    ASSIST("Assist", setOf("adas", "acc", "scc", "lkas", "pam", "pdc"), listOf("radar", "camera", "parking", "lane", "cruise")),
    LIGHTS("Lights", setOf("afs", "hcm"), listOf("light", "headl", "lamp")),
    HYBRID("Hybrid", setOf("bms", "obc", "ldc", "hcu"), listOf("hybrid", "inverter", "charger")),
    AUDIO("Audio", setOf("avn", "amp", "apim"), listOf("audio", "radio", "navi", "telem", "infot", "multimedia")),
    GATEWAY("Gateway", setOf("gwm", "cgw"), listOf("gateway")),
    OTHER("Module", emptySet());

    companion object {
        /** The ones nearly every car has: offered before anything is known about the car. */
        val USUAL = listOf(ENGINE, GEARBOX, BRAKES, AIRBAG, STEERING, BODY, CLUSTER, CLIMATE)

        /** From the name a module goes by, e.g. "Instrument cluster", "VSA", "5Q0907379 ABS". */
        fun ofName(name: String): EcuKind {
            val words = name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
            return entries.firstOrNull { k -> words.any { w -> w in k.short || k.stems.any(w::startsWith) } } ?: OTHER
        }
    }
}

/**
 * Where makers usually put each kind of ECU, so that one can be read without searching the whole
 * car. From maker conventions and open-source projects, not from this car: whatever answers there
 * is named after what it says about itself, and only as "likely" otherwise.
 */
object UsualAddresses {
    /** Request IDs by kind; the reply comes from request + [offset]. */
    private class Places(val offset: Int, vararg val at: Pair<EcuKind, String>)

    private val HYUNDAI = Places(
        8, EcuKind.BRAKES to "7D1", EcuKind.AIRBAG to "7D2", EcuKind.STEERING to "7D4", EcuKind.BODY to "7A0 770",
        EcuKind.CLUSTER to "7C6", EcuKind.CLIMATE to "7B3", EcuKind.KEY to "7A5", EcuKind.ASSIST to "7D0 7C4",
    )
    private val FORD = Places(
        8, EcuKind.BRAKES to "760", EcuKind.AIRBAG to "737", EcuKind.STEERING to "730", EcuKind.BODY to "726", EcuKind.CLUSTER to "720",
        EcuKind.CLIMATE to "733", EcuKind.GATEWAY to "716", EcuKind.ASSIST to "736", EcuKind.AUDIO to "7D0",
    )
    private val MAZDA = Places(8, EcuKind.BRAKES to "760", EcuKind.AIRBAG to "737", EcuKind.STEERING to "730", EcuKind.BODY to "726", EcuKind.CLUSTER to "720")
    private val TOYOTA = Places(8, EcuKind.BRAKES to "7B0", EcuKind.AIRBAG to "780", EcuKind.STEERING to "7A1", EcuKind.CLUSTER to "7C0", EcuKind.CLIMATE to "7C4")
    private val SUBARU = Places(8, EcuKind.BRAKES to "7B0", EcuKind.AIRBAG to "780", EcuKind.STEERING to "746")
    private val NISSAN = Places(
        0x20, EcuKind.BRAKES to "740", EcuKind.STEERING to "742", EcuKind.CLUSTER to "743", EcuKind.CLIMATE to "744", EcuKind.BODY to "745",
        EcuKind.AIRBAG to "752",
    )
    private val VW = Places(
        0x6A, EcuKind.GATEWAY to "710", EcuKind.STEERING to "712", EcuKind.BRAKES to "713", EcuKind.CLUSTER to "714", EcuKind.AIRBAG to "715",
        EcuKind.BODY to "70E", EcuKind.CLIMATE to "746", EcuKind.ASSIST to "757", EcuKind.AUDIO to "773",
    )
    private val GM = Places(0x400, EcuKind.BODY to "241", EcuKind.STEERING to "242", EcuKind.BRAKES to "243", EcuKind.CLUSTER to "24C")

    /** 29-bit targets (18DAxxF1). */
    private val HONDA_29 = listOf(
        EcuKind.GEARBOX to 0x1E, EcuKind.BRAKES to 0x28, EcuKind.STEERING to 0x30, EcuKind.AIRBAG to 0x53, EcuKind.CLUSTER to 0x60,
        EcuKind.ASSIST to 0xB0, EcuKind.GATEWAY to 0xEF,
    )

    private val BY_BRAND = mapOf(
        Brand.HYUNDAI_KIA to HYUNDAI, Brand.FORD to FORD, Brand.JLR to FORD, Brand.MAZDA to MAZDA, Brand.TOYOTA to TOYOTA,
        Brand.SUBARU to SUBARU, Brand.NISSAN to NISSAN, Brand.PSA_RENAULT to NISSAN, Brand.VW_GROUP to VW, Brand.GM to GM,
    )

    /** Brakes and airbag first: what people wait for. */
    private fun Places.list(): List<Pair<EcuKind, Address>> = at.sortedBy { it.first }.flatMap { (k, ids) ->
        ids.split(' ').map { k to Address(it, "%03X".format(it.toInt(16) + offset)) }
    }

    private val obd11 = listOf(EcuKind.ENGINE to Address("7E0", "7E8"), EcuKind.GEARBOX to Address("7E1", "7E9"))
    private val obd29 = listOf(EcuKind.ENGINE to Address.ext29(0x10), EcuKind.GEARBOX to Address.ext29(0x18))

    /** Every usual place on cars of [brand]; on an unknown make, those of every make. */
    fun of(brand: Brand, is29: Boolean): List<Pair<EcuKind, Address>> {
        if (is29) return obd29 + HONDA_29.map { (k, t) -> k to Address.ext29(t) }
        val own = BY_BRAND[brand]
        return obd11 + (own?.list() ?: BY_BRAND.values.distinct().flatMap { it.list() })
    }

    /** What usually sits at [a] on cars of [brand]. Nothing for an unknown make: the makers disagree. */
    fun kindAt(brand: Brand, a: Address): EcuKind? = when {
        a.is29 -> if (brand == Brand.HONDA) of(brand, true).firstOrNull { it.second.req == a.req }?.first else null
        else -> BY_BRAND[brand]?.list()?.firstOrNull { it.second == a }?.first
    }
}
