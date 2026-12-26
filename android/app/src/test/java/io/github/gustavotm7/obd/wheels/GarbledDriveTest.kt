package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.can.LineBuffer
import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.log.LogReader
import io.github.gustavotm7.obd.log.RecordedFrame
import io.github.gustavotm7.obd.transport.Fault
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recorded drives once more, but through a link that loses and doubles pieces of the text, as cheap
 * adapters do. A damaged frame must not look like a wheel that stands still: the highway drive keeps its
 * three real faults of the rear left sensor, the city drive has none.
 */
class GarbledDriveTest {
    private val cfg = Vehicles.GenesisBK2.wheels!!

    private fun frames(name: String): List<RecordedFrame> {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "testdata/fixtures").exists() }
        return LogReader.readFrames(File(dir, "testdata/fixtures/$name").readText())
    }

    private val highway by lazy { frames("genesis_4b1_highway_faults.csv") }
    private val city by lazy { frames("genesis_4b1_city_clean.csv") }

    /** What arrives of [drive], printed as the adapter does and cut into Bluetooth pieces, with [fault] in one piece of [oneIn]. */
    private fun garbled(drive: List<RecordedFrame>, fault: Fault, oneIn: Int, seed: Long): List<RecordedFrame> {
        val random = Random(seed)
        val out = mutableListOf<RecordedFrame>()
        var now = 0L
        val lines = LineBuffer { l -> ElmParser.parseFrame(l)?.takeIf { it.id == cfg.canId }?.let { out += RecordedFrame(now, it.data, it.rawData) } }
        val text = StringBuilder()
        fun arrives(piece: String) {
            if (random.nextInt(oneIn) != 0) return lines.feed(piece)
            when (fault) {
                Fault.LOST_PIECE -> Unit
                Fault.DOUBLE_PIECE -> { lines.feed(piece); lines.feed(piece) }
                Fault.LOST_CHARACTER -> lines.feed(random.nextInt(piece.length).let { piece.removeRange(it, it + 1) })
                Fault.ERROR_TEXT -> lines.feed("BUFFER FULL\r\r>")
                else -> error("not for a stream")
            }
        }
        for (f in drive) {
            // A pause: the adapter sends the rest without waiting for a full piece.
            if (f.tMs - now > 40 && text.isNotEmpty()) { arrives(text.toString()); text.clear() }
            text.append("${cfg.canId} ${f.data.joinToString(" ") { "%02X".format(it) }}\r")
            now = f.tMs
            while (text.length >= 20) { arrives(text.substring(0, 20)); text.delete(0, 20) }
        }
        return out
    }

    private fun check(fault: Fault) {
        val wrong = mutableListOf<String>()
        var lost = 0
        for (oneIn in listOf(8, 40, 200)) for (seed in 1L..8) {
            fun of(name: String, drive: List<RecordedFrame>, faults: Int) {
                val g = garbled(drive, fault, oneIn, seed)
                lost += drive.size - g.size
                val r = LogAnalysis.analyse(g, cfg, 2.0)
                val who = "$name, 1 in $oneIn, seed $seed"
                if (r.report.faults.size != faults || r.report.faults.any { it.wheel != RL }) wrong += "$who: faults ${r.report.faults.map { "${WHEELS[it.wheel]} ${it.speedKmh}" }}"
                if (r.report.stalls.sum() > 0) wrong += "$who: stalls ${r.report.stalls.toList()}"
                if (r.report.deviations > 0) wrong += "$who: ${r.report.deviations} deviations"
                r.report.rlRrStraight?.let { if (it !in 0.99..1.01) wrong += "$who: RL/RR %.3f".format(it) }
                if (r.report.maxKmh > (if (faults > 0) 130 else 90)) wrong += "$who: max ${r.report.maxKmh}"
            }
            of("highway", highway, 3)
            of("city", city, 0)
        }
        println("$fault: $lost frames lost, ${wrong.size} wrong")
        assertTrue(lost > 0 || fault == Fault.DOUBLE_PIECE)
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test fun lostPieces() = check(Fault.LOST_PIECE)
    @Test fun doublePieces() = check(Fault.DOUBLE_PIECE)
    @Test fun lostCharacters() = check(Fault.LOST_CHARACTER)
    @Test fun fullBuffers() = check(Fault.ERROR_TEXT)

    /** Another car may use the last byte for something else. A chance hit must not switch the check on. */
    @Test fun aCarWithoutTheSumStillWorks() {
        val other = city.mapIndexed { n, f -> RecordedFrame(f.tMs, f.data.copyOf().also { it[7] = n * 17 and 0xFF }, f.raw) }
        val r = LogAnalysis.analyse(other, cfg, 2.0).report
        assertTrue("${r.frames}", r.frames > city.size - 100)
        assertEquals("No faults seen", r.verdict().substringBefore('.'))
    }
}
