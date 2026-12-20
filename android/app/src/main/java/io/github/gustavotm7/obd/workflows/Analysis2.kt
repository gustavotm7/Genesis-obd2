package io.github.gustavotm7.obd.workflows

import java.util.Locale
import kotlin.math.abs

private fun f0(v: Double) = "%.0f".format(Locale.US, v)
private fun f1(v: Double) = "%.1f".format(Locale.US, v)
private fun f2(v: Double) = "%.2f".format(Locale.US, v)

/** Key on, engine off readings, averaged. Null = not supported or not read. */
data class KoeoReadings(
    val rpm: Double?, val ect: Double?, val iat: Double?, val ambient: Double?,
    val map: Double?, val baro: Double?, val tps: Double?, val maf: Double?,
)

/**
 * Sensor plausibility with the key on and the engine off. After a long cold soak, every
 * temperature sensor sees the same air temperature and the manifold sees atmospheric pressure,
 * so sensors can be checked against each other.
 */
object SensorSanity {
    fun evaluate(r: KoeoReadings): List<Finding> {
        val out = mutableListOf<Finding>()
        if ((r.rpm ?: 0.0) > 100) {
            return listOf(Finding(Severity.WARN, "The engine is running", "Switch the engine off, leave the ignition on, and run the check again."))
        }
        // Pressure: MAP must equal barometric pressure with the engine stopped.
        if (r.map != null && r.baro != null) {
            val d = r.map - r.baro
            out += if (abs(d) <= 3) Finding(Severity.OK, "MAP ${f0(r.map)} kPa matches barometric ${f0(r.baro)} kPa")
            else Finding(Severity.BAD, "MAP ${f0(r.map)} kPa vs barometric ${f0(r.baro)} kPa", "With the engine off they must agree within ±3 kPa: check the MAP sensor, its hose and reference voltage.")
        } else if (r.map != null) {
            out += Finding(Severity.INFO, "MAP ${f0(r.map)} kPa (no barometric PID to compare; expect ~85–103 kPa depending on altitude)")
        }
        // Temperatures: implausible values first.
        listOfNotNull(r.ect?.let { "Coolant" to it }, r.iat?.let { "Intake air" to it }, r.ambient?.let { "Ambient" to it }).forEach { (n, v) ->
            if (v <= -39 || v >= 140) out += Finding(Severity.BAD, "$n reads ${f0(v)} °C", "At the end of the sensor's range: open or short circuit.")
        }
        val ect = r.ect
        val iat = r.iat
        if (ect != null && iat != null) {
            if (ect > 45) {
                out += Finding(Severity.INFO, "Engine not cold (coolant ${f0(ect)} °C): temperature comparison skipped", "Run it after the car has stood for 6 h or more.")
            } else {
                val temps = listOfNotNull("Coolant" to ect, "Intake air" to iat, r.ambient?.let { "Ambient" to it })
                val spread = temps.maxOf { it.second } - temps.minOf { it.second }
                out += if (spread <= 5) {
                    Finding(Severity.OK, "Temperature sensors agree", temps.joinToString(", ") { "${it.first} ${f0(it.second)} °C" })
                } else {
                    // With three sensors, the odd one out is the suspect.
                    val suspect = if (temps.size == 3) temps.maxByOrNull { t -> temps.filter { it != t }.sumOf { abs(it.second - t.second) } }?.first else null
                    Finding(
                        Severity.WARN, "Temperature sensors differ by ${f0(spread)} °C",
                        temps.joinToString(", ") { "${it.first} ${f0(it.second)} °C" } +
                            (suspect?.let { ". $it is the odd one out." } ?: ". After a cold soak they should agree within 5 °C."),
                    )
                }
            }
        }
        r.tps?.let {
            out += if (it <= 25) Finding(Severity.OK, "Throttle ${f1(it)} % with the pedal released")
            else Finding(Severity.WARN, "Throttle ${f1(it)} % with the pedal released", "Expected a closed or rest position: check the pedal/throttle sensor and that the pedal was not pressed.")
        }
        r.maf?.let {
            out += if (it <= 1.0) Finding(Severity.OK, "MAF ${f2(it)} g/s with the engine off")
            else Finding(Severity.WARN, "MAF reads ${f2(it)} g/s with no air flowing", "A contaminated or failing MAF sensor reads an offset.")
        }
        if (out.isEmpty()) out += Finding(Severity.INFO, "No sensor data to compare")
        return out.sorted()
    }
}

/** Coolant temperature over time, seconds from start. */
data class TempSample(val tS: Double, val ect: Double)

/**
 * Warm-up / thermostat (P0128). A healthy engine rises steadily until the thermostat opens
 * (~80–95 °C) and then holds. A thermostat stuck open lets coolant flow through the radiator from
 * cold: the temperature flattens out well below that.
 */
object WarmUpAnalysis {
    fun evaluate(s: List<TempSample>): List<Finding> {
        if (s.size < 5) return listOf(Finding(Severity.WARN, "Not enough data", "Record for at least a few minutes from a cold start."))
        val out = mutableListOf<Finding>()
        val start = s.first()
        val max = s.maxOf { it.ect }
        val dur = s.last().tS - start.tS
        out += Finding(Severity.INFO, "Coolant ${f0(start.ect)} → ${f0(s.last().ect)} °C in ${f0(dur / 60)} min (max ${f0(max)} °C)")
        if (start.ect > 50) out += Finding(Severity.WARN, "Started warm (${f0(start.ect)} °C)", "For a thermostat test, start with the engine cold.")
        if (max > 110) out += Finding(Severity.BAD, "Overheating: ${f0(max)} °C", "Stop and check coolant level, fan, water pump and head gasket.")

        val to80 = s.firstOrNull { it.ect >= 80 }?.let { it.tS - start.tS }
        // Plateau: the last 3 minutes rose less than 1 °C while still below 75 °C.
        val last3 = s.filter { it.tS >= s.last().tS - 180 }
        val plateau = dur >= 300 && last3.size >= 3 && last3.last().ect - last3.first().ect < 1.0 && s.last().ect < 75
        out += when {
            plateau -> Finding(
                Severity.BAD, "Temperature stalls at ${f0(s.last().ect)} °C: thermostat stuck open",
                "The coolant stopped rising well below the thermostat's opening temperature. Replace the thermostat (and check the gauge sensor reads the same).",
            )
            to80 != null && to80 <= 15 * 60 -> Finding(Severity.OK, "Reached 80 °C in ${f1(to80 / 60)} min")
            to80 != null -> Finding(Severity.WARN, "Slow warm-up: 80 °C after ${f1(to80 / 60)} min", "Can be a thermostat opening early, or a long idle in cold weather. Repeat while driving.")
            dur < 10 * 60 -> Finding(Severity.INFO, "Not warm yet after ${f0(dur / 60)} min", "Keep recording until 80 °C, or 15 min of driving.")
            else -> Finding(Severity.WARN, "Did not reach 80 °C in ${f0(dur / 60)} min", "Likely a thermostat stuck open; confirm with a longer drive.")
        }
        return out.sorted()
    }
}

/** One sample during a pull. Pressures kPa, temperatures °C. */
data class PullSample(
    val tS: Double, val rpm: Double, val map: Double, val baro: Double, val iat: Double?,
    val timing: Double?, val tps: Double?, val lambda: Double?, val cv: Double?,
)

/** Full-throttle pull on a turbo engine: boost, spool, taper, heat soak, timing, mixture. */
object PullAnalysis {
    fun evaluate(s: List<PullSample>): List<Finding> {
        val wot = s.filter { (it.tps ?: 0.0) >= 70 }
        if (wot.size < 5) return listOf(Finding(Severity.WARN, "No full-throttle pull recorded", "Floor it in 3rd gear from ~2 000 rpm to near the limiter while recording."))
        val out = mutableListOf<Finding>()
        fun boost(x: PullSample) = (x.map - x.baro) / 100
        val peak = wot.maxBy { boost(it) }
        val peakBar = boost(peak)
        out += Finding(Severity.INFO, "Peak boost ${f2(peakBar)} bar at ${f0(peak.rpm)} rpm")
        wot.firstOrNull { boost(it) >= 0.9 * peakBar }?.let { out += Finding(Severity.INFO, "90 % of peak boost by ${f0(it.rpm)} rpm") }
        val end = wot.last()
        val taper = if (peakBar > 0.2) (peakBar - boost(end)) / peakBar else 0.0
        if (taper > 0.3) out += Finding(Severity.INFO, "Boost tapers to ${f2(boost(end))} bar by ${f0(end.rpm)} rpm", "Normal for many small turbos; a sharp drop can also mean a boost leak or a protective limit.")
        wot.mapNotNull { it.cv }.maxOrNull()?.let { out += Finding(Severity.INFO, "Power ≈ ${f0(it)} CV (estimate from air flow)") }

        // Mixture: under boost the engine should run rich. Lean under boost is the dangerous case.
        val boosted = wot.filter { boost(it) > 0.3 && it.lambda != null }
        if (boosted.isNotEmpty()) {
            val leanest = boosted.maxOf { it.lambda!! }
            out += if (leanest > 0.85) Finding(Severity.BAD, "Lean under boost: λ up to ${f2(leanest)}", "Under boost λ should be ~0.75–0.82. Check fuel pressure, injectors, and for a boost leak after the MAF. Stop pulls until fixed.")
            else Finding(Severity.OK, "Mixture rich under boost (λ ≤ ${f2(leanest)})")
        }
        // Timing: a fast drop while RPM rises suggests knock retard.
        val drops = wot.zipWithNext().filter { (a, b) -> a.timing != null && b.timing != null && b.tS - a.tS <= 0.6 && a.timing - b.timing >= 4 }
        out += if (drops.isNotEmpty()) Finding(Severity.WARN, "Timing pulled ${f0(drops.maxOf { it.first.timing!! - it.second.timing!! })}° suddenly at ${f0(drops.first().second.rpm)} rpm", "A sudden drop at full throttle is usually knock retard: fuel quality, heat soak, or too much boost.")
        else Finding(Severity.OK, "No sudden timing drops")
        // Heat soak
        val iats = wot.mapNotNull { it.iat }
        if (iats.size >= 2) {
            val rise = iats.last() - iats.first()
            out += if (rise > 15) Finding(Severity.WARN, "Intake air rose ${f0(rise)} °C during the pull", "Intercooler heat soak: let it cool and compare runs at the same IAT.")
            else Finding(Severity.OK, "Intake air ${f0(iats.first())} → ${f0(iats.last())} °C")
        }
        return out.sorted()
    }
}

/** Generic hints for completing each readiness monitor. Makers' exact drive cycles differ. */
object DriveCycleHints {
    fun hint(monitor: String): String = when {
        monitor.startsWith("Catalyst") || monitor.startsWith("Heated catalyst") -> "Steady 60–90 km/h for 5+ min, then a few gentle decelerations"
        monitor.startsWith("O2 sensor heater") -> "Cold start, then idle 2 min"
        monitor.startsWith("O2 sensor") -> "Steady cruise, then idle 1–2 min"
        monitor.startsWith("Evaporative") -> "Cold start after 8 h parked, fuel tank 15–85 %; often needs two days"
        monitor.startsWith("EGR") -> "Decelerations from 70–90 km/h with the throttle closed"
        monitor.startsWith("Secondary air") -> "Cold start, idle 2–3 min"
        else -> "Normal mixed driving"
    }
}

/** Before vs after a repair. */
object RepairDiff {
    fun evaluate(before: Map<String, Set<String>>, after: Map<String, Set<String>>, cleared: Boolean): List<Finding> {
        val out = mutableListOf<Finding>()
        val systems = (before.keys + after.keys).distinct()
        var anyBack = false
        var anyNew = false
        for (sys in systems) {
            val b = before[sys].orEmpty()
            val a = after[sys].orEmpty()
            val gone = b - a
            val back = a.intersect(b)
            val new = a - b
            if (gone.isNotEmpty()) out += Finding(Severity.OK, "$sys: ${gone.joinToString()} gone")
            if (back.isNotEmpty()) {
                anyBack = true
                out += Finding(
                    if (cleared) Severity.BAD else Severity.WARN,
                    "$sys: ${back.joinToString()} " + if (cleared) "came back" else "still stored (not cleared)",
                    if (cleared) "The fault is still there: the repair did not fix it, or there is a second cause." else "",
                )
            }
            if (new.isNotEmpty()) { anyNew = true; out += Finding(Severity.WARN, "$sys: new ${new.joinToString()}") }
        }
        if (before.values.all { it.isEmpty() } && after.values.all { it.isEmpty() }) out += Finding(Severity.OK, "No codes before or after")
        else if (!anyBack && !anyNew) out += Finding(Severity.OK, "Repair verified: no codes returned")
        return out.sorted()
    }
}

/** Highway reproduction drive for a wheel speed sensor fault. */
object WheelDriveAnalysis {
    fun evaluate(onsetSpeeds: List<Double>, kmAbove95: Double, minutesDriven: Double, mechanicalProblems: List<String>): List<Finding> {
        val out = mutableListOf<Finding>()
        mechanicalProblems.forEach { out += Finding(Severity.WARN, "Inspection: $it") }
        out += when {
            onsetSpeeds.isNotEmpty() -> Finding(
                Severity.BAD, "RL fault reproduced at ${onsetSpeeds.joinToString { f0(it) }} km/h",
                "C1207 (range/performance) with the signal cutting out at speed points to the sensor/tone-ring gap or the sensor itself " +
                    "(air gap 0.5–1.5 mm, bolt 6.9–10.8 N·m), a cracked tone ring, or wheel-bearing play.",
            )
            kmAbove95 >= 20 -> Finding(Severity.OK, "No fault in ${f1(kmAbove95)} km above 95 km/h", "The faults so far appeared within that distance; this looks fixed.")
            else -> Finding(Severity.WARN, "No fault, but only ${f1(kmAbove95)} km above 95 km/h", "Drive at least 20 km above 95 km/h before calling it fixed.")
        }
        out += Finding(Severity.INFO, "${f0(minutesDriven)} min recorded")
        return out.sorted()
    }
}
