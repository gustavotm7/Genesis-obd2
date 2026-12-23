package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** The main workflow on a car with faults: scan everything, inspect, clear, verify. */
class WorkflowTest {
    @org.junit.Before fun hyundaiCodes() = DtcDescriptions.useFor(io.github.gustavotm7.obd.vin.Brand.HYUNDAI_KIA, emptyMap())

    @Test fun scanInspectClearVerify() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("w").toFile(), "GenesisBK2")
        val s = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        s.connect(DemoTransport(responseDelayMs = 5, faults = true), Vehicles.GenesisBK2)
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        val scanner = ModuleScanner(s, log, Vehicles.GenesisBK2)

        // Scan
        val modules = scanner.scan(Vehicles.GenesisBK2.busIds)
        val esc = modules.single { it.req == "7D1" }
        assertEquals(listOf("C1513"), esc.codes!!.codes.map { it.code })
        assertEquals(listOf("Active"), esc.codes.codes.single().chips)
        assertEquals("Brake light switch", esc.codes.codes.single().description)
        val codes = obd.codes()
        assertEquals(listOf("P0301"), codes.stored.map { it.code })
        assertEquals(listOf("P0171"), codes.pending.map { it.code })
        assertEquals("Cylinder 1 misfire detected", codes.stored.single().description)
        assertEquals("System too lean (bank 1)", codes.pending.single().description)
        val r = obd.readiness()!!
        assertTrue(r.milOn)
        assertEquals(1, r.dtcCount)

        // Inspect: the freeze frame belongs to P0301
        val ff = obd.freezeFrame()
        assertEquals("P0301", ff.cause)
        assertEquals(800.0, ff.values.single { it.pid == 0x0C }.value, 0.0)

        // Clear all, then verify
        assertTrue(obd.clearCodes())
        assertTrue(scanner.clearCodes(esc).ok)
        assertTrue(obd.codes().stored.isEmpty())
        assertFalse(obd.readiness()!!.milOn)
        assertTrue(scanner.readCodes(esc).codes.isEmpty())
        s.disconnect()
    }

    @Test fun genericDescriptionsAndStructure() {
        assertEquals("Catalyst system efficiency below threshold (bank 1)", DtcDescriptions.describe("P0420"))
        assertEquals("Lost communication with ABS control module", DtcDescriptions.describe("U0121"))
        // The car's own descriptions come first.
        assertTrue(DtcDescriptions.describe("C1207")!!.contains("range/performance"))
        assertEquals("Powertrain · manufacturer-specific code", DtcDescriptions.structure("P1326"))
        assertEquals("Powertrain · generic (SAE) code", DtcDescriptions.structure("P2263"))
        assertEquals("Chassis · manufacturer-specific code", DtcDescriptions.structure("C1207"))
        assertEquals("Network · generic (SAE) code", DtcDescriptions.structure("U0402"))
        assertTrue(DtcDescriptions.size > 120)
    }
}
