package io.github.gustavotm7.obd.vin

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * NHTSA's free public services: vPIC decodes a VIN (make, model, engine, plant …) and the
 * recalls API lists safety recalls by make, model and year. Used only when the user taps the
 * button, and only the VIN (then make/model/year) is sent. No key, no account.
 */
object Nhtsa {
    data class Decoded(val fields: List<Pair<String, String>>, val make: String?, val model: String?, val year: Int?, val error: String?)

    data class Recall(val campaign: String, val component: String, val summary: String, val consequence: String, val remedy: String, val date: String)

    /** The fields shown, in order, with their vPIC names. */
    private val FIELDS = listOf(
        "Make" to "Make", "Model" to "Model", "ModelYear" to "Year", "Trim" to "Trim", "Series" to "Series",
        "BodyClass" to "Body", "DriveType" to "Drive", "TransmissionStyle" to "Transmission",
        "DisplacementL" to "Engine (L)", "EngineCylinders" to "Cylinders", "EngineModel" to "Engine model",
        "EngineHP" to "Engine power (hp)", "Turbo" to "Turbo", "FuelTypePrimary" to "Fuel",
        "PlantCity" to "Plant city", "PlantCountry" to "Plant country", "Manufacturer" to "Manufacturer",
    )

    fun decodeUrl(vin: String) = "https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/${URLEncoder.encode(vin, "UTF-8")}?format=json"

    fun recallsUrl(make: String, model: String, year: Int): String =
        "https://api.nhtsa.gov/recalls/recallsByVehicle?make=${enc(make)}&model=${enc(model)}&modelYear=$year"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    @Suppress("UNCHECKED_CAST")
    private fun Any?.obj() = this as? Map<String, Any?>

    private fun Map<String, Any?>.text(k: String): String = when (val v = this[k]) {
        null -> ""
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        else -> v.toString()
    }.trim()

    fun parseDecode(json: String): Decoded {
        val r = (Json.parse(json).obj()?.get("Results") as? List<*>)?.firstOrNull().obj()
            ?: throw java.io.IOException("Unexpected reply from vPIC")
        fun v(k: String) = r.text(k).takeIf { it.isNotEmpty() && it != "null" && it != "Not Applicable" }
        val fields = FIELDS.mapNotNull { (k, label) -> v(k)?.let { label to it } }
        // ErrorCode "0" means clean; other codes (e.g. "1" check digit) come with readable text.
        val code = v("ErrorCode")
        val error = if (code != null && code.split(",").any { it.trim() != "0" }) v("ErrorText") else null
        return Decoded(fields, v("Make"), v("Model"), v("ModelYear")?.toIntOrNull(), error)
    }

    fun parseRecalls(json: String): List<Recall> {
        val o = Json.parse(json).obj() ?: return emptyList()
        val arr = (o["results"] ?: o["Results"]) as? List<*> ?: return emptyList()
        return arr.mapNotNull { it.obj() }.map { r ->
            Recall(r.text("NHTSACampaignNumber"), r.text("Component"), r.text("Summary"), r.text("Consequence"), r.text("Remedy"), r.text("ReportReceivedDate"))
        }
    }

    /** Blocking GET; call from a background thread. */
    fun get(url: String, timeoutMs: Int = 15_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("Accept", "application/json")
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code from ${URL(url).host}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
