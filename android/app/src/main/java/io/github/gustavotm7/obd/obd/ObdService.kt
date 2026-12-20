package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.IsoTp
import io.github.gustavotm7.obd.elm.ElmResponse
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import java.util.Locale

/** Codes from mode 03 (stored), 07 (pending) or 0A (permanent). */
data class EngineCodes(val stored: List<Dtc>, val pending: List<Dtc>, val permanent: List<Dtc>, val notes: List<String>)

data class FreezeFrame(val cause: String?, val values: List<PidValue>)

/**
 * Standard OBD-II on the engine ECU (SAE J1979): live PIDs, codes, readiness, freeze frame, VIN.
 * Every call takes the adapter exclusively and first restores the profile's init (headers on,
 * auto formatting, default request header, no receive filter) if anything else, such as the
 * wheel monitor's ATCRA filter, has changed it.
 */
class ObdService(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val profile: VehicleProfile,
) {
    private var setupGeneration = -1L
    private var supported: Set<Int>? = null
    /** Several PIDs per request is a CAN feature; K-line ECUs answer one at a time. */
    private var multiPidWorks: Boolean? = if (profile.can) null else false

    /** Engine replies come from 7E8 on 11-bit CAN; other ECUs (e.g. 7E9) are ignored. */
    private val ecu = "7E8"

    private suspend fun <T> withAdapter(block: suspend ElmSession.AdapterLink.() -> T): T = session.exclusive {
        if (setupGeneration != session.generation) {
            for (c in profile.initCommands) exec(c)
            setupGeneration = session.generation
        }
        block()
    }

    /** The message from the engine ECU, reassembled, or null. */
    private fun message(r: ElmResponse): List<Int>? {
        if (r.error != null) return null
        val byId = r.lines.groupBy { it.substringBefore(' ').uppercase() }
        val lines = byId[ecu] ?: byId.entries.firstOrNull { it.key.length == 3 }?.value ?: r.lines
        return IsoTp.reassemble(lines)
    }

    private fun log(name: String, value: String) = logger.log(Source.DIAG, id = ecu, name = name, value = value)

    suspend fun supportedPids(): Set<Int> = supported ?: withAdapter {
        val s = mutableSetOf<Int>()
        var base = 0
        while (base <= 0xC0) {
            val m = message(exec("01%02X".format(base)))
            if (m == null || m.size < 6 || m[0] != 0x41 || m[1] != base) break
            val bits = Pids.supported(base, m.subList(2, 6))
            s += bits
            if (base + 0x20 !in bits) break
            base += 0x20
        }
        supported = s
        log("supported_pids", s.sorted().joinToString(" ") { "%02X".format(it) })
        s
    }

    /** Reads [pids] (mode 01), six per request when the ECU accepts it, else one at a time. */
    suspend fun readLive(pids: List<Int>): Map<Int, PidValue> = withAdapter {
        val out = LinkedHashMap<Int, PidValue>()
        val todo = pids.filter { Pids.ALL.containsKey(it) }
        if (multiPidWorks != false) {
            for (chunk in todo.chunked(6)) {
                val m = message(exec("01" + chunk.joinToString("") { "%02X".format(it) }))
                val parts = m?.takeIf { it.firstOrNull() == 0x41 }?.let { Pids.split(it.drop(1)) }
                if (parts == null || parts.isEmpty()) {
                    if (multiPidWorks == null) multiPidWorks = false
                    break
                }
                multiPidWorks = true
                for ((pid, data) in parts) Pids.decode(pid, data)?.let { out[pid] = it }
            }
        }
        if (multiPidWorks == false) {
            for (pid in todo) {
                val m = message(exec("01%02X".format(pid))) ?: continue
                if (m.size >= 3 && m[0] == 0x41 && m[1] == pid) Pids.decode(pid, m.drop(2))?.let { out[pid] = it }
            }
        }
        for (v in out.values) logger.log(Source.CALC, id = ecu, name = v.name, rawHex = v.raw.joinToString(" ") { "%02X".format(it) }, value = v.text(), unit = v.unit)
        out
    }

    /** Adapter supply voltage at the OBD socket (ATRV), or null. Fast: one AT command. */
    suspend fun voltage(): Double? = withAdapter {
        exec("ATRV", 1000).text.filter { it.isDigit() || it == '.' }.toDoubleOrNull()
    }

    /**
     * Mode 06 misfire counters per cylinder (OBDMID A2… = cylinder 1…), or empty if the ECU
     * does not support them.
     */
    suspend fun misfireCounts(): List<io.github.gustavotm7.obd.workflows.MisfireCount> = withAdapter {
        val bitmap = message(exec("06A0"))
        if (bitmap == null || bitmap.size < 6 || bitmap[0] != 0x46 || bitmap[1] != 0xA0) return@withAdapter emptyList()
        val mids = Pids.supported(0xA0, bitmap.subList(2, 6)).filter { it in 0xA2..0xAD }
        mids.flatMap { mid ->
            val m = message(exec("06%02X".format(mid))) ?: return@flatMap emptyList()
            io.github.gustavotm7.obd.workflows.MisfireAnalysis.parse(m)
        }
    }.also { c -> log("mode06_misfire", c.joinToString(" ") { "#${it.cylinder}:${it.current}/${it.average}" }) }

    suspend fun readiness(): Readiness? = withAdapter {
        val m = message(exec("0101"))
        m?.takeIf { it.size >= 6 && it[0] == 0x41 && it[1] == 0x01 }?.let { Readiness.decode(it.subList(2, 6)) }
    }.also { r -> log("readiness", r?.let { "MIL ${if (it.milOn) "on" else "off"}, ${it.dtcCount} codes, incomplete: ${it.incomplete}" } ?: "no reply") }

    suspend fun codes(): EngineCodes = withAdapter {
        val notes = mutableListOf<String>()
        val stored = readMode(this, "03", 0x43, notes)
        val pending = readMode(this, "07", 0x47, notes)
        val permanent = readMode(this, "0A", 0x4A, notes)
        EngineCodes(stored, pending, permanent, notes)
    }.also { c ->
        log("codes", "stored ${c.stored.map { it.code }} pending ${c.pending.map { it.code }} permanent ${c.permanent.map { it.code }}")
    }

    private suspend fun readMode(link: ElmSession.AdapterLink, mode: String, positive: Int, notes: MutableList<String>): List<Dtc> {
        val r = link.exec(mode)
        if (r.error != null) {
            notes += "Mode $mode: ${r.error.text}"
            return emptyList()
        }
        if (!profile.can) {
            // K-line: each line is its own message, "43 A1 B1 A2 B2 A3 B3", no count byte.
            return r.lines.map { l -> l.split(" ").filter { it.length == 2 }.mapNotNull { it.toIntOrNull(16) } }
                .filter { it.firstOrNull() == positive }
                .flatMap { parseCodes(it.drop(1), can = false) }
        }
        val m = message(r) ?: return emptyList()
        if (m.firstOrNull() != positive) {
            notes += "Mode $mode: unexpected reply ${m.joinToString(" ") { "%02X".format(it) }}"
            return emptyList()
        }
        return parseCodes(m.drop(1))
    }

    /** Clears engine codes (mode 04). The caller must have asked the user to confirm. */
    suspend fun clearCodes(): Boolean = withAdapter {
        val m = message(exec("04", 5000))
        m?.firstOrNull() == 0x44
    }.also { log("clear_codes", if (it) "cleared" else "not confirmed") }

    suspend fun freezeFrame(): FreezeFrame = withAdapter {
        val causeMsg = message(exec("020200"))
        val cause = causeMsg?.takeIf { it.size >= 5 && it[0] == 0x42 && it[1] == 0x02 }?.let {
            if (it[3] == 0 && it[4] == 0) null else Dtc.code(it[3], it[4])
        }
        val values = mutableListOf<PidValue>()
        if (cause != null) {
            for (pid in Pids.LIVE) {
                val m = message(exec("02%02X00".format(pid))) ?: continue
                if (m.size >= 4 && m[0] == 0x42 && m[1] == pid) Pids.decode(pid, m.drop(3))?.let { values += it }
            }
        }
        FreezeFrame(cause, values)
    }.also { f -> log("freeze_frame", f.cause?.let { "$it: " + f.values.joinToString { v -> "${v.name} ${v.text()} ${v.unit}" } } ?: "none") }

    suspend fun vin(): String? = withAdapter {
        val m = message(exec("0902", 5000))
        m?.takeIf { it.size >= 3 && it[0] == 0x49 && it[1] == 0x02 }?.drop(3)
            ?.map { it.toChar() }?.joinToString("")?.trim { it <= ' ' }?.takeIf { it.length == 17 }
    }.also { log("vin", it ?: "no reply") }

    companion object {
        /**
         * Codes from a 43/47/4A reply body. On CAN the first byte is the count; older protocols
         * have no count and pad with 00 00.
         */
        fun parseCodes(body: List<Int>, can: Boolean = true): List<Dtc> {
            val pairs = if (can && body.isNotEmpty() && body.size % 2 == 1) body.drop(1) else body
            return pairs.chunked(2).filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }
                .map { Dtc(Dtc.code(it[0], it[1]), 0, Dtc.Protocol.OBD) }
        }

        /** Model year from VIN position 10 (2001–2030 cycle). */
        fun modelYear(vin: String): Int? {
            if (vin.length != 17) return null
            val codes = "123456789ABCDEFGHJKLMNPRSTVWXY"
            val i = codes.indexOf(vin[9])
            return if (i < 0) null else 2001 + i
        }

        fun maker(vin: String): String? = when (vin.take(3)) {
            "KMH" -> "Hyundai (Korea)"
            "JHM" -> "Honda (Japan)"
            "WBA" -> "BMW (Germany)"
            else -> null
        }

        fun fmt(v: Double) = "%.1f".format(Locale.US, v)
    }
}
