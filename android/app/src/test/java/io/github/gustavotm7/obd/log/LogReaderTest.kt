package io.github.gustavotm7.obd.log

import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.LogAnalysis
import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.wheels.Sim
import io.github.gustavotm7.obd.wheels.kmh4
import org.junit.Assert.assertEquals
import org.junit.Test

class LogReaderTest {
    @Test fun appCsv() {
        val csv = """
            timestamp_ms,source,id,name,raw_hex,value,unit
            1000,ELM,,ATI,ELM327 v1.5,26,ms
            1021,CAN,4B1,frame,F0 09 33 CD 00 00 00 F9,,
            1042,CAN,4B1,frame,F4 0D 37 D1 00 00 00 0A,,
            1050,CAN,153,frame,00 11 22,,
        """.trimIndent()
        val f = LogReader.readFrames(csv)
        assertEquals(2, f.size)
        assertEquals(1021L, f[0].tMs)
        assertEquals(listOf(0xF0, 0x09, 0x33, 0xCD, 0, 0, 0, 0xF9), f[0].data.toList())
    }

    @Test fun webToolCsvRowsAreMerged() {
        // The web tool writes 4 count rows and 4 speed rows per frame, all with the same hex.
        val rows = mutableListOf("timestamp_ms,source,id,name,raw_hex,value,unit")
        listOf("FL_count", "FR_count", "RL_count", "RR_count", "FL", "FR", "RL", "RR").forEachIndexed { i, n ->
            rows += "${5000 + i / 4},CAN,4B1,$n,F0 09 33 CD 00 00 00 F9,1,count"
        }
        rows += "5021,CAN,4B1,FL_count,F4 0D 37 D1 00 00 00 0A,1,count"
        rows += "\"5022\",CAN,4B1,\"FR,quoted\",F4 0D 37 D1 00 00 00 0A,1,count"
        assertEquals(2, LogReader.readFrames(rows.joinToString("\n")).size)
    }

    @Test fun plainMonitorText() {
        val f = LogReader.readFrames("4B1 F0 09 33 CD 00 00 00 F9\r\n4B1 F4 0D 37 D1 00 00 00 0A\nSTOPPED\n")
        assertEquals(listOf(0L, 21L), f.map { it.tMs })
    }

    @Test fun recordedLatchThroughTheAnalysis() {
        // Write a log with an RL latch at 110 km/h, read it back, analyse it.
        val sim = Sim()
        val rows = mutableListOf("timestamp_ms,source,id,name,raw_hex,value,unit")
        var frozen: Double? = null
        repeat(50 * 60) { k ->
            if (k == 50 * 30) frozen = sim.hold(RL)
            val (t, n) = sim.frame(kmh4(110.0))
            frozen?.let { sim.set(RL, it); n[RL] = it.toLong().toInt() and 0xFF }
            rows += "$t,CAN,4B1,frame,${n.joinToString(" ") { "%02X".format(it) }} 00 00 00 ${"%02X".format(n.sum() and 0xFF)},,"
        }
        val r = LogAnalysis.analyse(LogReader.readFrames(rows.joinToString("\n")), Vehicles.GenesisBK2.wheels!!, 2.0).report
        assertEquals(1, r.faults.size)
        assertEquals(110.0, r.faults[0].speedKmh!!, 1.0)
        assertEquals(30.0, r.latchedS[RL], 0.5)
    }
}
