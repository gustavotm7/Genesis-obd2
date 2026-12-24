package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vin.Brand

/** One module address: request ID and the ID its replies come from (11-bit "7D1"/"7D9", or 29-bit "18DA28F1"/"18DAF128"). */
data class Address(val req: String, val resp: String) {
    val is29: Boolean get() = req.length == 8

    companion object {
        /** The usual pairing: the reply comes from request + 8. */
        fun plus8(req: Int) = Address("%03X".format(req), "%03X".format(req + 8))

        /** The module that listens on [req] (3 or 8 hex digits). */
        fun of(req: String): Address = if (req.length == 8) ext29(req.substring(4, 6).toInt(16)) else plus8(req.toInt(16))

        /** ISO 15765-4 29-bit physical addressing: 18DA[target]F1 → 18DAF1[target]. */
        fun ext29(target: Int) = Address("18DA%02XF1".format(target), "18DAF1%02X".format(target))
    }
}

/**
 * Which addresses to try. A quick scan covers the ranges the car's maker uses (a few seconds);
 * a full scan covers every 11-bit diagnostic pair (and optionally every 29-bit one) and is run
 * once per car, after which the found list is saved (see [ModuleStore]).
 *
 * IDs heard as normal broadcast traffic are never sent to, so a probe can never look like a
 * real message on the bus.
 */
object ScanPlan {
    /** Hyundai/Kia: the ranges confirmed on the BK2. */
    private val HYUNDAI = listOf(0x7A0, 0x7B0, 0x7C0, 0x7D0, 0x7E0, 0x770)

    /** 11-bit +8 ranges by maker; sources: maker conventions as used by common scan tools. */
    private fun bases(brand: Brand): List<Int> = when (brand) {
        Brand.NISSAN, Brand.PSA_RENAULT -> listOf(0x7E0)
        Brand.HYUNDAI_KIA -> HYUNDAI
        Brand.FORD -> listOf(0x720, 0x730, 0x760, 0x7A0, 0x7E0)
        Brand.TOYOTA -> listOf(0x780, 0x7A0, 0x7B0, 0x7C0, 0x7E0)
        Brand.MAZDA -> listOf(0x720, 0x730, 0x760, 0x7A0, 0x7E0)
        else -> listOf(0x720, 0x740, 0x760, 0x7A0, 0x7B0, 0x7C0, 0x7D0, 0x7E0)
    }

    /** Pairs that do not follow request + 8. */
    private fun exceptions(brand: Brand, quick: Boolean): List<Address> = when (brand) {
        // VW group UDS: reply = request + 0x6A (e.g. 710 → 77A gateway, 713 → 77D ABS).
        Brand.VW_GROUP -> (if (quick) 0x710..0x71F else 0x700..0x77F).map { Address("%03X".format(it), "%03X".format(it + 0x6A)) }
        // Nissan and Renault: reply = request + 0x20 (e.g. 740 → 760 ABS).
        Brand.NISSAN, Brand.PSA_RENAULT -> (0x740..0x75F).map { Address("%03X".format(it), "%03X".format(it + 0x20)) }
        // GM body modules: 24x → 64x.
        Brand.GM -> (0x240..0x25F).map { Address("%03X".format(it), "%03X".format(it + 0x400)) }
        else -> emptyList()
    }

    /** Common 29-bit targets (engine, transmission, chassis, body), for a quick look on 29-bit cars. */
    private val QUICK_29 = listOf(0x10, 0x11, 0x17, 0x18, 0x1E, 0x28, 0x29, 0x2A, 0x30, 0x3A, 0x40, 0x50, 0x53, 0x58, 0x60, 0x61, 0x70, 0xB0)

    private fun free(a: Address, busy: Set<String>): Boolean =
        a.is29 || (a.req !in busy && a.resp !in busy && a.req != "7DF")

    /** The usual places of [kinds] on cars of [brand], leaving out IDs in normal use on the bus. */
    fun usual(brand: Brand, busy: Set<String>, is29: Boolean, kinds: Collection<EcuKind> = EcuKind.entries): List<Pair<EcuKind, Address>> {
        val up = busy.map { it.uppercase() }.toSet()
        return UsualAddresses.of(brand, is29).filter { (k, a) -> k in kinds && free(a, up) }
    }

    /** The maker for scan ranges: from the VIN, else from a car-specific profile (the BK2 is a Hyundai). */
    fun brandFor(vinBrand: Brand, profile: VehicleProfile): Brand = when {
        vinBrand != Brand.OTHER -> vinBrand
        profile.vinPrefixes.any { it.startsWith("KMH") } -> Brand.HYUNDAI_KIA
        else -> Brand.OTHER
    }

    /** The usual places first, so that ABS and airbag codes are there before the search is over. */
    fun quick(brand: Brand, busy: Set<String>, include29: Boolean): List<Address> {
        val usual = UsualAddresses.of(brand, false).map { it.second } + if (include29) UsualAddresses.of(brand, true).map { it.second } else emptyList()
        val ranges = bases(brand).flatMap { base -> (0 until 8).map { Address.plus8(base + it) } } +
            exceptions(brand, quick = true) + (if (include29) QUICK_29.map(Address::ext29) else emptyList())
        val up = busy.map { it.uppercase() }.toSet()
        // On a known make, its own reply ID wins; on an unknown one, every pair is worth a try.
        val list = if (brand == Brand.OTHER) (ranges + usual).distinct() else (usual + ranges).distinctBy { it.req }
        return list.filter { free(it, up) }
    }

    fun full(brand: Brand, busy: Set<String>, include29: Boolean): List<Address> {
        val eleven = (0x700..0x7F7).map(Address::plus8)
        val list = eleven + exceptions(brand, quick = false) + (if (include29) (0x00..0xFF).filter { it != 0xF1 }.map(Address::ext29) else emptyList())
        val up = busy.map { it.uppercase() }.toSet()
        return list.distinctBy { it.req to it.resp }.filter { free(it, up) }
    }
}
