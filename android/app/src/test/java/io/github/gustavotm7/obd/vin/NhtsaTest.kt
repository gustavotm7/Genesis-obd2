package io.github.gustavotm7.obd.vin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing of NHTSA's vPIC and recalls JSON (shapes as the public APIs return them). */
class NhtsaTest {
    @Test fun decode() {
        val json = """
            {"Count":1,"Message":"Results returned successfully","SearchCriteria":"VIN:KMHHT6KD4EU115970",
             "Results":[{"Make":"HYUNDAI","Model":"Genesis Coupe","ModelYear":"2014","Trim":"2.0T R-Spec",
               "BodyClass":"Coupe","DisplacementL":"2.0","EngineCylinders":"4","Turbo":"Yes",
               "PlantCountry":"SOUTH KOREA","ErrorCode":"0","ErrorText":"0 - VIN decoded clean.","Series":"",
               "DriveType":"Not Applicable"}]}
        """.trimIndent()
        val d = Nhtsa.parseDecode(json)
        assertEquals("HYUNDAI", d.make)
        assertEquals("Genesis Coupe", d.model)
        assertEquals(2014, d.year)
        assertNull(d.error)
        assertTrue(("Engine (L)" to "2.0") in d.fields)
        assertTrue(d.fields.none { it.first == "Series" || it.first == "Drive" }) // empty / not applicable left out
    }

    @Test fun decodeWithCheckDigitError() {
        val json = """{"Results":[{"Make":"HYUNDAI","ModelYear":"2014","ErrorCode":"1","ErrorText":"1 - Check Digit (9th position) does not calculate properly"}]}"""
        val d = Nhtsa.parseDecode(json)
        assertTrue(d.error!!.contains("Check Digit"))
        assertNull(d.model)
    }

    @Test fun recalls() {
        val json = """
            {"Count":1,"Message":"Results returned successfully","results":[{"Manufacturer":"Hyundai Motor America",
             "NHTSACampaignNumber":"15V000000","ReportReceivedDate":"01/02/2015","Component":"STEERING",
             "Summary":"Example summary.","Consequence":"Example consequence.","Remedy":"Dealers will inspect."}]}
        """.trimIndent()
        val r = Nhtsa.parseRecalls(json).single()
        assertEquals("15V000000", r.campaign)
        assertEquals("STEERING", r.component)
        assertEquals(0, Nhtsa.parseRecalls("""{"Count":0,"results":[]}""").size)
    }

    @Test fun urls() {
        assertEquals("https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/KMHHT6KD4EU115970?format=json", Nhtsa.decodeUrl("KMHHT6KD4EU115970"))
        assertEquals(
            "https://api.nhtsa.gov/recalls/recallsByVehicle?make=HYUNDAI&model=Genesis%20Coupe&modelYear=2014",
            Nhtsa.recallsUrl("HYUNDAI", "Genesis Coupe", 2014),
        )
    }
}
