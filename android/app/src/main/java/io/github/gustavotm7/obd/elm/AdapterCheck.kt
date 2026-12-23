package io.github.gustavotm7.obd.elm

import io.github.gustavotm7.obd.diag.IsoTp

/**
 * What this adapter can do. ELM327 clones differ, and a limit of the adapter must not be reported
 * as a fault of the car. Only settings are tried, and reads every OBD-II car answers; the adapter is
 * put back to normal afterwards. ATCM/ATCF are never tried: they lock up some clones.
 */
object AdapterCheck {
    data class Result(val name: String, val ok: Boolean?, val detail: String) {
        override fun toString() = "$name: ${when (ok) { true -> "yes"; false -> "NO"; null -> "not tested" }} ($detail)"
    }

    suspend fun run(session: ElmSession, can: Boolean, restore: List<String>): List<Result> = session.exclusive {
        val out = mutableListOf<Result>()
        suspend fun setting(name: String, need: String, vararg cmds: String) {
            val bad = cmds.map { exec(it) }.firstOrNull { !it.isOk }
            out += Result(name, bad == null, if (bad == null) need else "${bad.command} → ${bad.text.ifEmpty { bad.error?.text ?: "no reply" }}")
        }
        try {
            for (c in restore) exec(c)
            // How long one short read takes: the limit for live data.
            val times = (1..5).mapNotNull { exec("0100").takeIf { r -> r.ok }?.elapsedMs }
            out += if (times.isEmpty()) Result("Car answers", false, "0100 got no reply") else Result("Car answers", true, "${times.sorted()[times.size / 2]} ms per read")
            if (can) {
                val vin = exec("0902")
                val lines = vin.lines.filter { it.isNotBlank() }.map { if (it.startsWith("18 D")) IsoTp.joinId29(it) else it }
                // The VIN is 20 bytes: 49 02 01 and 17 characters, in three or more frames.
                val msg = if (vin.ok && lines.isNotEmpty()) {
                    IsoTp.reassemble(lines.groupBy { it.substringBefore(' ') }.values.first())?.takeIf { it.size >= 20 && it[0] == 0x49 }
                } else {
                    null
                }
                out += Result(
                    "Long replies", if (vin.ok) msg != null else null,
                    if (!vin.ok) "the car does not give its VIN" else if (msg != null) "${lines.size} frames, complete" else "${lines.size} frames, some lost",
                )
                setting("One module at a time", "ABS, airbag and other modules", "ATSH7E0", "ATCRA7E8")
                setting("29-bit addresses", "many Hondas and newer cars", "ATCP18", "ATSHDA10F1", "ATCRA18DAF110")
                setting("Group filter", "accepted; needed to record another tool", "ATCRA7EX")
            }
            setting("Reply timeout", "slow modules", "ATSTFF", "ATST32")
            setting("Adaptive timing", "speed", "ATAT1")
        } finally {
            for (c in restore) exec(c)
        }
        out
    }
}
