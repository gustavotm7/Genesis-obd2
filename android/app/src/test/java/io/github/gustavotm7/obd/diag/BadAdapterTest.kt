package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.transport.BadLink
import io.github.gustavotm7.obd.transport.Fault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The release rule "nothing false about a car", with adapters and links that lose, double, delay or
 * garble replies. The app may say that it could not read something. It may not call something clean
 * that it did not read, show a code the car does not have, or leave one out without a word.
 */
class BadAdapterTest {
    private fun check(fault: Fault, oneIn: Int, seeds: Int) = runBlocking { report(fault, oneIn, seeds) }

    private suspend fun report(fault: Fault, oneIn: Int, seeds: Int) = withContext(Dispatchers.Default) {
        val found = coroutineScope {
            CarReader.Car.entries.flatMap { car ->
                val truth = async { CarReader.read(CarReader.demo(car), car) }
                (1L..seeds).map { seed ->
                    async {
                        val demo = CarReader.demo(car)
                        val link = BadLink(demo, fault, oneIn, seed)
                        val said = CarReader.read(link, car)
                        assertEquals("$car $fault $seed: codes cleared without being asked to", 0, demo.clears)
                        Triple("$car seed $seed", link.count, CarReader.lies(truth.await(), said) to said.count { it.value == null })
                    }
                }
            }.awaitAll()
        }
        println("$fault: ${found.sumOf { it.second }} faults, ${found.sumOf { it.third.second }} not read, ${found.sumOf { it.third.first.size }} false")
        val false_ = found.flatMap { (who, _, r) -> r.first.map { "$who: $it" } }
        assertTrue("it never happened", found.any { it.second > 0 })
        assertEquals(false_.joinToString("\n"), 0, false_.size)
    }

    @Test fun lostPieces() = check(Fault.LOST_PIECE, oneIn = 12, seeds = 12)
    @Test fun lostCharacters() = check(Fault.LOST_CHARACTER, oneIn = 12, seeds = 12)
    @Test fun lostLines() = check(Fault.LOST_LINE, oneIn = 12, seeds = 12)
    @Test fun doublePieces() = check(Fault.DOUBLE_PIECE, oneIn = 12, seeds = 12)
    @Test fun errorTexts() = check(Fault.ERROR_TEXT, oneIn = 12, seeds = 12)
    @Test fun lostInCommands() = check(Fault.LOST_IN_COMMAND, oneIn = 30, seeds = 20)
    @Test fun restarts() = check(Fault.RESTART, oneIn = 200, seeds = 20)

    /** These wait for real timeouts, so there are fewer of them, and both kinds run together. */
    @Test fun repliesThatDoNotEnd() = runBlocking {
        awaitAll(async { report(Fault.LATE, oneIn = 150, seeds = 5) }, async { report(Fault.LOST_PROMPT, oneIn = 150, seeds = 5) })
        Unit
    }
}
