package io.github.gustavotm7.obd.util

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The units a person reads. Inside the app, in its calculations and in the CSV log everything is
 * metric. Values are converted here, at the moment they are shown, and what was typed is converted
 * back. A unit the table does not have (V, λ, %, rpm …) is shown as it is.
 */
enum class Units(val label: String, val says: String) {
    METRIC("Metric", "km/h · °C · bar · CV"),
    US("US", "mph · °F · psi · hp"),
    UK("UK", "mph · °C · psi · hp");

    companion object {
        /** The screens watch it and change at once. */
        var current: Units by mutableStateOf(METRIC)

        /** What the instruments of a car from that country show. */
        fun of(country: String): Units = when (country.uppercase(Locale.US)) {
            "US", "LR", "MM" -> US
            "GB" -> UK
            else -> METRIC
        }
    }
}

/** [factor] × the metric value + [offset]. */
private class Conversion(val unit: String, val factor: Double, val offset: Double = 0.0)

private val MILES = mapOf("km/h" to Conversion("mph", 1 / 1.609344), "km" to Conversion("mi", 1 / 1.609344))
private val POUNDS = mapOf(
    "kPa" to Conversion("psi", 1 / 6.894757), "bar" to Conversion("psi", 100 / 6.894757), "CV" to Conversion("hp", 735.49875 / 745.69987),
    "N·m" to Conversion("lb·ft", 1 / 1.3558179), "Nm" to Conversion("lb·ft", 1 / 1.3558179),
)
private val ONLY_US = mapOf("°C" to Conversion("°F", 1.8, 32.0), "m" to Conversion("ft", 1 / 0.3048), "mm" to Conversion("in", 1 / 25.4))
private val TABLE = mapOf(Units.METRIC to emptyMap(), Units.US to MILES + POUNDS + ONLY_US, Units.UK to MILES + POUNDS)

/** The unit in which a value in [unit] is shown. */
fun unitShown(unit: String, units: Units = Units.current): String = TABLE.getValue(units)[unit]?.unit ?: unit

/** What a person reads for [v], a value in [unit]. */
fun valueShown(v: Double, unit: String, units: Units = Units.current): Double = TABLE.getValue(units)[unit]?.let { v * it.factor + it.offset } ?: v

/** The way back: the value in [unit] for what a person typed. */
fun valueTyped(v: Double, unit: String, units: Units = Units.current): Double = TABLE.getValue(units)[unit]?.let { (v - it.offset) / it.factor } ?: v

/** Digits after the point that can still be read on a moving value. */
private fun digits(unit: String, v: Double) = when (unit) {
    "rpm", "km/h", "mph", "°C", "°F", "kPa", "CV", "hp", "N·m", "lb·ft" -> 0
    "λ" -> 3
    "V", "bar", "in" -> 2
    "psi" -> 1
    else -> if (abs(v) >= 100) 0 else 1
}

private fun text(shown: Double, unit: String, digits: Int?) = "%.${digits ?: digits(unit, shown)}f".format(Locale.US, shown)

/** Only the number, with [digits] after the point or as many as suit the unit; "–" without a value. */
fun numberShown(v: Double?, unit: String, digits: Int? = null): String =
    if (v == null || v.isNaN()) "–" else text(valueShown(v, unit), unitShown(unit), digits)

/** With its unit: "88 °C", "190 °F", "– mph". */
fun shown(v: Double?, unit: String, digits: Int? = null): String = "${numberShown(v, unit, digits)} ${unitShown(unit)}".trim()

/** A difference between two values: 5 °C more are 9 °F more, not 41. */
fun differenceShown(v: Double, unit: String, digits: Int? = null): String =
    "${text(valueShown(v, unit) - valueShown(0.0, unit), unitShown(unit), digits)} ${unitShown(unit)}"

/** Kilometres as on an odometer: "85,000 km", "52,817 mi". */
fun distanceShown(km: Double): String = "%,.0f %s".format(Locale.US, valueShown(km, "km"), unitShown("km"))

/** A range to aim for, in numbers that can be found on a dashboard: "60–90 km/h", "35–55 mph". */
fun rangeShown(from: Int, to: Int, unit: String): String {
    fun round(v: Int) = if (unitShown(unit) == unit) v else (valueShown(v.toDouble(), unit) / 5).roundToInt() * 5
    return "${round(from)}–${round(to)} ${unitShown(unit)}"
}

/** A number that was typed before the units changed [from] one [to] another: the same value in the new unit. */
fun retyped(typed: String, unit: String, from: Units, to: Units): String {
    val v = typed.replace(',', '.').toDoubleOrNull() ?: return typed
    if (unitShown(unit, from) == unitShown(unit, to)) return typed
    return text(valueShown(valueTyped(v, unit, from), unit, to), unitShown(unit, to), null)
}
