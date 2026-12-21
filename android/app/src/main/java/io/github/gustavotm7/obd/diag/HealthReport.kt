package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.AdapterInfo
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.Readiness
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.wheels.DriveReport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A plain-text summary of everything read from the car, to share or keep. */
object HealthReport {
    fun build(
        profile: VehicleProfile,
        nowMs: Long,
        adapter: AdapterInfo?,
        vin: String?,
        modules: List<ModuleInfo>,
        engineCodes: EngineCodes?,
        readiness: Readiness?,
        wheels: DriveReport?,
    ): String = buildString {
        appendLine("Vehicle health report")
        appendLine("${profile.displayName} · ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(nowMs))}")
        vin?.let { appendLine("VIN $it") }
        adapter?.let { appendLine("Adapter ${it.version} · battery ${it.voltage} · ${it.protocol}") }
        appendLine()

        val withCodes = modules.filter { (it.codes?.codes?.size ?: 0) > 0 }
        val engineCount = engineCodes?.all?.size ?: 0
        appendLine(
            when {
                modules.isEmpty() && engineCodes == null -> "Summary: nothing read yet"
                withCodes.isEmpty() && engineCount == 0 -> "Summary: no fault codes in ${modules.size} module(s)" +
                    if (engineCodes != null) " or the engine (OBD)" else ""
                else -> "Summary: codes in " + (withCodes.map { it.name } + if (engineCount > 0) listOf("engine (OBD)") else emptyList()).joinToString(", ")
            },
        )
        appendLine()

        if (modules.isNotEmpty()) {
            appendLine("Modules (${modules.size})")
            for (m in modules) {
                val sure = when (m.nameSource) {
                    NameSource.CONFIRMED, NameSource.STANDARD -> ""
                    NameSource.LIKELY -> " (likely)"
                    NameSource.UNKNOWN -> ""
                }
                appendLine("- ${m.req}/${m.resp} ${m.name}$sure${m.protocol?.let { " · $it" } ?: ""}")
                m.ident.forEach { appendLine("    ${it.label}: ${it.text}") }
                val c = m.codes
                when {
                    c == null -> appendLine("    Codes: not read")
                    !c.ok -> appendLine("    Codes: ${c.message}")
                    c.codes.isEmpty() -> appendLine("    Codes: none")
                    else -> c.codes.forEach { d ->
                        appendLine("    ${d.code} status ${d.statusHex}${d.description?.let { " · $it" } ?: ""}")
                        if (d.statusText.isNotEmpty()) appendLine("      ${d.statusText}")
                    }
                }
            }
            appendLine()
        }

        engineCodes?.let { e ->
            appendLine("Engine (OBD-II)")
            appendLine("- Stored: ${e.stored.joinToString { it.code }.ifEmpty { "none" }}")
            appendLine("- Pending: ${e.pending.joinToString { it.code }.ifEmpty { "none" }}")
            appendLine("- Permanent: ${e.permanent.joinToString { it.code }.ifEmpty { "none" }}")
            e.others.forEach { o -> appendLine("- ${o.name} (${o.ecu}): ${o.all.joinToString { it.code }.ifEmpty { "none" }}") }
            readiness?.let { r ->
                appendLine("- Check-engine light ${if (r.milOn) "ON" else "off"}; monitors not complete: ${r.incomplete.joinToString().ifEmpty { "none" }}")
            }
            appendLine()
        }

        wheels?.let { w ->
            appendLine("Last wheel-speed drive")
            appendLine("- ${w.verdict()}")
            w.lines().filter { it.first.trim().startsWith("Fault") || it.first in setOf("Duration", "Latched by ABS module", "RL/RR on straights") }
                .forEach { appendLine("- ${it.first.trim()}: ${it.second}") }
        }
    }.trimEnd()
}
