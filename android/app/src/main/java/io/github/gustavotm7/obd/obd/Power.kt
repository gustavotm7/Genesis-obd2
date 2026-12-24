package io.github.gustavotm7.obd.obd

import kotlin.math.PI
import kotlin.math.max

/**
 * Engine power estimated from air flow, in metric horsepower (CV, 735.5 W).
 *
 * Power is limited by the air the engine breathes: fuel burnt = air ÷ 14.7 (stoichiometric
 * petrol), × 43 kJ/g (fuel energy) × [efficiency] (brake thermal efficiency, ~30 % for a petrol
 * engine at load). Running rich (λ < 1) adds fuel but not power; running lean (λ > 1) divides
 * the fuel and the power by λ. Air flow comes from, in order of preference:
 * 1. the MAF sensor (PID 10);
 * 2. absolute load (PID 43) × displacement × air density × rpm ÷ 120;
 * 3. speed-density from MAP, intake temperature and rpm, assuming 90 % volumetric efficiency.
 * It is an estimate, not a dyno figure.
 */
object Power {
    const val CV_W = 735.49875
    private const val AFR = 14.7
    private const val FUEL_KJ_PER_G = 43.0
    private const val AIR_G_PER_L = 1.184 // at 25 °C, 101.3 kPa

    data class Estimate(val cv: Double, val torqueNm: Double?, val airGs: Double, val method: String)

    /** Whether a car with these [pids] can give an estimate. */
    fun possible(pids: Set<Int>, displacementL: Double?): Boolean =
        0x0C in pids && (0x10 in pids || displacementL != null && (0x43 in pids || 0x0B in pids && 0x0F in pids))

    fun estimate(v: Map<Int, Double>, displacementL: Double?, efficiency: Double = 0.30): Estimate? {
        val rpm = v[0x0C] ?: return null
        val (air, method) = when {
            v[0x10] != null -> v.getValue(0x10) to "MAF"
            v[0x43] != null && displacementL != null ->
                v.getValue(0x43) / 100 * displacementL * AIR_G_PER_L * rpm / 120 to "absolute load"
            v[0x0B] != null && v[0x0F] != null && displacementL != null -> {
                val density = v.getValue(0x0B) * 1000 / (287.05 * (v.getValue(0x0F) + 273.15)) // g/L
                density * displacementL * 0.90 * rpm / 120 to "MAP (speed-density)"
            }
            else -> return null
        }
        val lambda = v[0x24] ?: v[0x34] ?: 1.0
        val watts = air / AFR * FUEL_KJ_PER_G * 1000 * efficiency / max(lambda, 1.0)
        val torque = if (rpm > 300) watts / (rpm * 2 * PI / 60) else null
        return Estimate(watts / CV_W, torque, air, method)
    }
}
