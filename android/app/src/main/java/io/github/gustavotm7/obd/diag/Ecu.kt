package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.vin.Brand

/**
 * One ECU as the app shows it: what it looks after, whether it answered, and its codes from every
 * service that reads them (OBD-II, KWP2000, UDS), each code once.
 */
data class Ecu(
    /** What it is chosen by: [Ecus.ENGINE], its request ID ("7D1"), or its kind while the address is not known. */
    val key: String,
    val kind: EcuKind,
    /** For a tile: "ABS / ESC", with the address when the car has several of a kind. */
    val label: String,
    val name: String,
    /** The name was guessed from the address or the part number; the module did not say it itself. */
    val unsure: Boolean = false,
    val address: Address? = null,
    val state: State = State.UNKNOWN,
    val codes: List<Found> = emptyList(),
    val module: ModuleInfo? = null,
    /** Its codes (also) come over OBD-II, which clears and reads them together with the engine's. */
    val obd: Boolean = false,
    val readAt: Long? = null,
    /** Why the codes could not be read. */
    val problem: String? = null,
) {
    /** How many of its codes a clear can erase: a permanent one stays until the car's own test passes. */
    val clearable: Int get() = codes.count { !it.onlyPermanent }

    enum class State {
        /** Not asked yet. */
        UNKNOWN,
        READ,

        /** It is there, but its codes could not be read: never the same as "no codes". */
        UNREAD,

        /** Nothing answered at its usual places. */
        ABSENT,
    }

    /** One code, and how it is stored: "Stored", "Pending", "Active" … */
    data class Found(val dtc: Dtc, val tags: List<String>) {
        /** Only kept as proof until the car's own test passes; no tool can clear it. */
        val onlyPermanent: Boolean get() = tags == listOf(PERMANENT)
    }

    companion object {
        const val PERMANENT = "Permanent"
    }
}

/** Builds the list of ECUs from everything that was read, saved or is usual on a car. */
object Ecus {
    const val ENGINE = "ENGINE"
    private const val KIND = "kind:"

    fun keyOf(kind: EcuKind) = if (kind == EcuKind.ENGINE) ENGINE else KIND + kind.name
    fun keyOf(a: Address) = if (isEngine(a)) ENGINE else a.req

    /** The kind a key stands for while no address is known, else null. */
    fun kindOf(key: String): EcuKind? = if (key == ENGINE) EcuKind.ENGINE else EcuKind.entries.firstOrNull { KIND + it.name == key }

    private fun isEngine(a: Address) = a.req == "7E0" || a.req == "18DA10F1"

    /** The request ID that belongs to an OBD-II reply ID: 7E9 → 7E1, 18DAF118 → 18DA18F1. */
    fun requestFor(reply: String): String? = when (reply.length) {
        3 -> "%03X".format(reply.toInt(16) - 8)
        8 -> "18DA" + reply.takeLast(2) + "F1"
        else -> null
    }

    /** Short enough for a tile: "7A5", or the target of a 29-bit address, "28". */
    private fun Address.short() = if (is29) req.substring(4, 6) else req

    fun of(
        engine: EngineCodes?,
        engineReadAt: Long?,
        modules: List<ModuleInfo>,
        car: ModuleStore.Car? = null,
        /** The whole car was searched, so an ECU that is not in the list is not there. */
        complete: Boolean = car?.complete == true,
        absent: Set<EcuKind> = emptySet(),
        brand: Brand = Brand.OTHER,
        /** The car has CAN diagnosis; without it only the OBD-II ECUs can be reached. */
        can: Boolean = true,
        /** The ABS module's address, when the vehicle profile knows it. */
        abs: Address? = null,
    ): List<Ecu> {
        val out = mutableListOf<Ecu>()
        // One module per request ID: a list saved by an older version can hold the same one with two reply IDs.
        val left = modules.sortedByDescending { it.codes?.ok == true }.distinctBy { it.req }.associateByTo(LinkedHashMap()) { it.address }
        fun take(a: (Address) -> Boolean) = left.keys.firstOrNull(a)?.let { left.remove(it) }

        val engineModule = take(::isEngine)
        out += Ecu(
            ENGINE, EcuKind.ENGINE, EcuKind.ENGINE.label, EcuKind.ENGINE.label,
            address = engineModule?.address, module = engineModule, obd = true, readAt = engineReadAt,
            state = when { engine == null -> Ecu.State.UNKNOWN; engine.read -> Ecu.State.READ; else -> Ecu.State.UNREAD },
            codes = merge(engine?.let { obdCodes(it.stored, it.pending, it.permanent) }.orEmpty(), engineModule),
            problem = engine?.problem,
        )
        // Other ECUs that answered over OBD-II (gearbox, hybrid …): their own module is the same box.
        for (o in engine?.others.orEmpty()) {
            val req = requestFor(o.ecu) ?: continue
            val m = take { it.req == req }
            val name = m?.name ?: o.name
            out += Ecu(
                req, kind(name, m?.address, brand), "", name, address = m?.address ?: Address(req, o.ecu), module = m, obd = true,
                state = if (o.problem == null) Ecu.State.READ else Ecu.State.UNREAD, codes = merge(obdCodes(o.stored, o.pending, o.permanent), m), readAt = engineReadAt,
                problem = o.problem,
            )
        }
        for (m in left.values) {
            val r = m.codes
            out += Ecu(
                m.req, kind(m.name, m.address, brand), "", m.name, unsure(m.nameSource), m.address, module = m,
                state = when { r == null -> Ecu.State.UNKNOWN; r.ok -> Ecu.State.READ; else -> Ecu.State.UNREAD },
                codes = merge(emptyList(), m), readAt = m.readAt.takeIf { r != null }, problem = r?.takeIf { !it.ok }?.message,
            )
        }
        // Known from an earlier scan, not read since the app connected.
        for (s in car?.modules.orEmpty()) {
            if (isEngine(s.address) || out.any { it.key == s.address.req }) continue
            out += Ecu(s.address.req, kind(s.name, s.address, brand), "", s.name, unsure(s.source ?: NameSource.LIKELY), s.address)
        }
        // A car that was never searched: the usual ECUs can still be chosen.
        if (can && !complete) for (k in EcuKind.USUAL) {
            if (out.any { it.kind == k }) continue
            val known = abs.takeIf { k == EcuKind.BRAKES }
            out += Ecu(known?.req ?: keyOf(k), k, "", k.label, address = known, state = if (k in absent) Ecu.State.ABSENT else Ecu.State.UNKNOWN)
        }
        val several = out.groupingBy { it.kind }.eachCount().filterValues { it > 1 }.keys
        return out.map { e ->
            e.copy(
                label = when {
                    e.kind == EcuKind.OTHER -> e.name.takeIf { !e.unsure && it.length <= 9 } ?: e.address?.short() ?: e.kind.label
                    e.kind in several && e.kind != EcuKind.ENGINE -> "${e.kind.label} ${e.address?.short().orEmpty()}".trim()
                    else -> e.kind.label
                },
            )
        }.sortedWith(compareBy({ it.kind.ordinal }, { it.key }))
    }

    private fun kind(name: String, a: Address?, brand: Brand): EcuKind =
        EcuKind.ofName(name).takeIf { it != EcuKind.OTHER } ?: a?.let { UsualAddresses.kindAt(brand, it) } ?: EcuKind.OTHER

    private fun unsure(s: NameSource) = s == NameSource.LIKELY || s == NameSource.UNKNOWN

    private fun obdCodes(stored: List<Dtc>, pending: List<Dtc>, permanent: List<Dtc>) =
        stored.map { Ecu.Found(it, listOf("Stored")) } + pending.map { Ecu.Found(it, listOf("Pending")) } +
            permanent.map { Ecu.Found(it, listOf(Ecu.PERMANENT)) }

    /** Each code once, with everything the services said about it; the module's own entry has more detail. */
    private fun merge(obd: List<Ecu.Found>, m: ModuleInfo?): List<Ecu.Found> {
        val own = m?.codes?.codes.orEmpty().map { Ecu.Found(it, it.chips) }
        return (obd + own).groupBy { it.dtc.code }.map { (_, same) ->
            Ecu.Found(same.last().dtc, same.flatMap { it.tags }.distinct())
        }
    }
}
