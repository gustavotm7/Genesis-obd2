package io.github.gustavotm7.obd.support

import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.ModuleScanner
import io.github.gustavotm7.obd.elm.AdapterCheck
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A scan becomes a record, and the record becomes a car that scans the same way. */
class CarRecordTest {
    private class Scan(val modules: List<ModuleInfo>, val codes: List<String>, val vin: String?, val rows: List<String>, val protocol: String?, val adapter: List<AdapterCheck.Result>)

    private fun scan(t: DemoTransport): Scan = runBlocking {
        val profile = Vehicles.AnyCar
        val log = SessionLogger(Files.createTempDirectory("rec").toFile(), profile.id)
        val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        session.connect(t, profile)
        val obd = ObdService(session, log, profile)
        val scanner = ModuleScanner(
            session, log, profile, restore = { obd.restoreCommands() }, bus = { obd.isCan to obd.is29 },
            protocol = { obd.protocolNumber }, vinSource = { obd.cachedVin() },
        )
        val vin = obd.cachedVin()
        val codes = obd.codes().all.map { it.code }
        obd.readLive(listOf(0x0C, 0x05))
        val modules = if (obd.isCan) scanner.scan() else emptyList()
        val adapter = AdapterCheck.run(session, obd.isCan, obd.restoreCommands())
        assertEquals("the adapter still works after the check", codes, obd.codes().all.map { it.code })
        session.disconnect()
        log.flush()
        Scan(modules, codes, vin, log.file.readLines(), obd.protocolNumber, adapter)
    }

    private fun summary(m: List<ModuleInfo>) = m.map { listOf(it.req, it.resp, it.protocol, it.partNumber, it.codes?.ok, it.codes?.codes?.map { c -> c.code to c.status }) }

    @Test fun everyDemoCarSurvivesTheRoundTrip() {
        for (car in DemoCar.entries) {
            val real = scan(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = true, car = car))
            assertEquals(car.vin, real.vin)
            val text = CarRecord.fromLog(real.rows, linkedMapOf("car" to car.label, "protocol" to "${real.protocol} CAN"), listOf("7E0 7E8 test"), real.vin).encode()

            // The serial number is in no form in the file.
            val serial = car.vin.takeLast(6)
            assertFalse(text.contains(serial))
            assertFalse(text.contains(serial.map { "%02X".format(it.code) }.joinToString(" ")))
            assertTrue(text, text.contains("vin: ${car.vin.take(11)}\n"))

            val record = CarRecord.decode(text)
            assertEquals(text, record.encode())
            val copy = scan(DemoTransport(responseDelayMs = 1, record = record))
            assertEquals(car.vin.take(11) + "000000", copy.vin)
            assertEquals(real.protocol, copy.protocol)
            assertEquals(real.codes, copy.codes)
            assertTrue(real.modules.isNotEmpty())
            assertEquals(summary(real.modules), summary(copy.modules))
        }
    }

    @Test fun kLineRepliesAreKeptPerLine() {
        val rows = listOf(
            "1,SYS,,connect,Adapter,,", "2,ELM,,ATSP3,OK,1,ms", "3,ELM,,ATH0,OK,1,ms",
            "4,ELM,,0100,41 00 BE 3F A8 13,1,ms", "5,ELM,,03,43 03 01 00 00 00 00 | 43 01 71 00 00 00 00,1,ms",
            "6,ELM,,0902,49 02 01 00 00 00 4B,1,ms", "7,ELM,,07,NO DATA,1,ms", "8,ELM,,04,44,1,ms",
        )
        val r = CarRecord.fromLog(rows, mapOf("protocol" to "3"), emptyList(), null)
        assertEquals(listOf("0100", "03", "03"), r.replies.map { it.request }) // no VIN read, no clear, no failed read
        val copy = scan(DemoTransport(responseDelayMs = 1, record = CarRecord.decode(r.encode())))
        assertEquals("3", copy.protocol)
        assertEquals(listOf("P0301", "P0171"), copy.codes)
        assertNull(copy.vin)
    }

    @Test fun anotherCarsVinIsLeftOut() {
        val other = "KMHHT6KD4EU200000".map { "%02X".format(it.code) }.joinToString(" ")
        val rows = listOf("1,SYS,,connect,A,,", "2,ELM,,ATSH7D1,OK,1,ms", "3,ELM,,ATCRA7D9,OK,1,ms", "4,ELM,,1A90,5A 90 $other,1,ms", "5,ELM,,3E00,7E 00,1,ms")
        val r = CarRecord.fromLog(rows, mapOf("protocol" to "6"), emptyList(), "KMHHT6KD4EU100000")
        assertEquals(listOf(CarRecord.Reply("7D1", "3E00", "7D9", listOf(0x7E, 0x00))), r.replies)
    }

    @Test fun otherFilesAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { CarRecord.decode("timestamp_ms,source\n") }
    }

    @Test fun adapterCheckFindsWhatWorks() {
        val r = scan(DemoTransport(responseDelayMs = 1, startMonitoring = false, car = DemoCar.HONDA_29BIT)).adapter
        assertTrue(r.toString(), r.all { it.ok == true })
        assertTrue(r.any { it.name == "Long replies" })
    }

    /** Every record kept in the repository (testdata/cars) must still scan as it did on the car. */
    @Test fun recordsOfRealCars() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "testdata/cars") }.first { it.isDirectory }
        for (f in dir.listFiles().orEmpty().filter { it.extension == "txt" }) {
            val record = CarRecord.decode(f.readText())
            val found = scan(DemoTransport(responseDelayMs = 1, record = record)).modules.map { it.req }.toSet()
            val missing = record.modules.map { it.substringBefore(' ') }.filter { it !in found }
            assertTrue("${f.name}: no longer found: $missing", missing.isEmpty())
        }
    }
}
