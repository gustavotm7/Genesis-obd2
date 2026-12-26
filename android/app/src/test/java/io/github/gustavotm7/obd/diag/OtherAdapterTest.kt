package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.diag.CarReader.Car
import io.github.gustavotm7.obd.transport.OtherAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Adapters that work, but not like the one this app was made with. */
class OtherAdapterTest {
    private fun compare(adapters: Map<String, (io.github.gustavotm7.obd.transport.DemoTransport) -> OtherAdapter>) = runBlocking(Dispatchers.Default) {
        val wrong = Car.entries.flatMap { car ->
            val truth = async { CarReader.read(CarReader.demo(car), car) }
            adapters.map { (name, make) ->
                async {
                    val said = CarReader.read(make(CarReader.demo(car)), car)
                    (truth.await().keys + said.keys).filter { truth.await()[it] != said[it] }.map { "$car, $name: $it is ${said[it]} instead of ${truth.await()[it]}".take(260) }
                }
            }
        }.awaitAll().flatten()
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    /** The same replies, printed as different chips and clones do. */
    @Test fun otherWaysToPrint() = compare(
        mapOf(
            // The ELM327 itself ends every byte with a space.
            "a space at the end" to { d -> OtherAdapter(d) { t -> t.split("\r").joinToString("\r") { if (Regex("[0-9A-F ]+").matches(it)) "$it " else it } } },
            "line feeds" to { d -> OtherAdapter(d) { it.replace("\r", "\r\n") } },
            "zero bytes" to { d -> OtherAdapter(d) { it.replace("\r", "\r\u0000") } },
            "small letters" to { d -> OtherAdapter(d) { it.lowercase() } },
            "frames filled up" to { d ->
                OtherAdapter(d) { t ->
                    t.split("\r").joinToString("\r") { l ->
                        val id = Regex("^(7E[89]|7D9|7DA|7CE|77[0-9A-F]|18 DA F1 [0-9A-F]{2}) ").find(l)?.value
                        if (id == null) l else id + (l.removePrefix(id).split(" ") + List(8) { "AA" }).take(8).joinToString(" ")
                    }
                }
            },
            "no OK for the timing" to { d -> OtherAdapter(d, Regex("ATAT.|ATST..")) },
            "knows no STI, AT@1" to { d -> OtherAdapter(d, Regex("STI|AT@1")) },
        ),
    )

    /** Some fakes pass on the first line of a long reply only: no VIN, but no wrong code list either. */
    @Test fun longRepliesAreCut() = runBlocking(Dispatchers.Default) {
        val later = Regex("^(7[0-9A-F]{2}|18 DA F1 [0-9A-F]{2}) 2[0-9A-F] .*")
        Car.entries.map { car ->
            async {
                val said = CarReader.read(OtherAdapter(CarReader.demo(car)) { t -> t.split("\r").filterNot(later::matches).joinToString("\r") }, car)
                assertEquals("$car", emptyList<String>(), CarReader.lies(CarReader.read(CarReader.demo(car), car), said))
                assertEquals("$car", null, said["vin"])
            }
        }.awaitAll()
        Unit
    }

    @Test fun protocolNumberUnknown() = compare(mapOf("no ATDPN" to { d -> OtherAdapter(d, Regex("ATDPN")) }))

    /**
     * Without a filter for one ID, an ELM327 hears no other 11-bit ECU than those of OBD-II. That is the
     * adapter's limit, not the car's. All 29-bit replies come through, and say who sent them.
     */
    @Test fun oneModuleAtATimeUnknown() = runBlocking(Dispatchers.Default) {
        fun without(car: Car) = OtherAdapter(CarReader.demo(car), Regex("ATCRA.*"))
        Car.entries.map { car ->
            async {
                val said = CarReader.read(without(car), car)
                if (car == Car.HONDA || car == Car.K_LINE) return@async assertEquals(CarReader.read(CarReader.demo(car), car), said)
                assertEquals(ModuleScanner.CANNOT_REACH.format("ATCRA"), said["modules"])
                assertEquals("the engine is read as ever", listOf("P0171[Pending]", "P0301[Stored]"), said["codes of ENGINE"])
            }
        }.awaitAll()
        Unit
    }
}
