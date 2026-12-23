package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** "Any car": protocol detection, every OBD-II ECU, module scans by maker, saved module lists. */
class AnyCarTest {
    private class Rig(val session: ElmSession, val obd: ObdService, val scanner: ModuleScanner, val store: ModuleStore, val prefs: MutableMap<String, String>)

    private fun rig(car: DemoCar, profile: io.github.gustavotm7.obd.vehicles.VehicleProfile = Vehicles.AnyCar): Rig = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("any").toFile(), profile.id)
        val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        session.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = true, car = car), profile)
        val obd = ObdService(session, log, profile)
        val prefs = mutableMapOf<String, String>()
        val store = ModuleStore({ prefs[it] }, { k, v -> if (v == null) prefs.remove(k) else prefs[k] = v })
        val scanner = ModuleScanner(
            session, log, profile,
            restore = { obd.restoreCommands() }, bus = { obd.isCan to obd.is29 }, protocol = { obd.protocolNumber },
            vinSource = { obd.cachedVin() }, store = store,
        )
        Rig(session, obd, scanner, store, prefs)
    }

    @Test fun brands() {
        assertEquals(Brand.HYUNDAI_KIA, Makes.brand("KMHHT6KD4EU100000"))
        assertEquals(Brand.VW_GROUP, Makes.brand("WVWZZZAUZHW000001"))
        assertEquals(Brand.HONDA, Makes.brand("SHHFK7H50KU000001"))
        assertEquals(Brand.TOYOTA, Makes.brand("JTDKB20U093000001"))
        assertEquals(Brand.OTHER, Makes.brand("XYZ"))
        assertEquals(Brand.OTHER, Makes.brand(null))
        assertEquals(Vehicles.GenesisBK2, Vehicles.forVin("KMHHT6KD4EU100000"))
        assertNull(Vehicles.forVin("WVWZZZAUZHW000001"))
    }

    @Test fun scanPlans() {
        val quickHyundai = ScanPlan.quick(Brand.HYUNDAI_KIA, emptySet(), include29 = false)
        assertEquals(48, quickHyundai.size)
        val full = ScanPlan.full(Brand.OTHER, setOf("7A0"), include29 = false)
        // 700–7F7 (248), minus 7DF, the busy 7A0, and 798 (its replies would come from 7A0).
        assertEquals(0xF8 - 3, full.size)
        assertTrue(full.none { it.req == "7DF" || it.req == "7A0" })
        assertTrue(ScanPlan.full(Brand.VW_GROUP, emptySet(), false).any { it == Address("713", "77D") })
        assertEquals(255, ScanPlan.full(Brand.OTHER, emptySet(), true).count { it.is29 })
        assertEquals(listOf("ATCP18", "ATSHDA28F1", "ATCRA18DAF128"), ModuleClient.addressing("18DA28F1", "18DAF128"))
        assertEquals(listOf("ATSH7D1", "ATCRA7D9"), ModuleClient.addressing("7D1", "7D9"))
    }

    @Test fun elevenBitCarWithTwoObdEcus() = runBlocking {
        val r = rig(DemoCar.VW_11BIT)
        val codes = r.obd.codes()
        assertEquals("6", r.obd.protocolNumber)
        assertTrue(r.obd.isCan)
        assertFalse(r.obd.is29)
        assertEquals(listOf("P0301"), codes.stored.map { it.code })      // engine
        val tcm = codes.others.single()
        assertEquals("7E9", tcm.ecu)
        assertEquals("Transmission (TCM)", tcm.name)
        assertEquals(listOf("P0715"), tcm.stored.map { it.code })
        assertEquals(setOf("P0301", "P0171", "P0715"), codes.all.map { it.code }.toSet())
        // Two ECUs answer 0100, so live data does not use the response digit, and still reads the engine.
        assertEquals(800.0, r.obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0)
        assertEquals(2, r.obd.ecuCount)
        r.session.disconnect()
    }

    @Test fun twentyNineBitCar() = runBlocking {
        val r = rig(DemoCar.HONDA_29BIT)
        assertEquals("SHHFK7H50KU000001", r.obd.vin())
        assertEquals("7", r.obd.protocolNumber)
        assertTrue(r.obd.is29)
        val codes = r.obd.codes()
        assertEquals(listOf("P0301"), codes.stored.map { it.code })
        assertEquals("18DAF118", codes.others.single().ecu)
        assertEquals(800.0, r.obd.readLive(listOf(0x0C, 0x0D))[0x0C]!!.value, 0.0)
        // Only the 29-bit range is worth probing on this car; the quick list finds VSA and SRS.
        val found = r.scanner.scan()
        assertEquals(listOf("18DA10F1", "18DA18F1", "18DA28F1", "18DA53F1"), found.map { it.req })
        val vsa = found.first { it.req == "18DA28F1" }
        assertEquals("VSA", vsa.name)                                    // its own name (DID F197)
        assertEquals(1, vsa.codes!!.codes.size)
        assertTrue(vsa.codes!!.codes.single().code.startsWith("C"))
        r.session.disconnect()
    }

    @Test fun vwModulesAndSavedList() = runBlocking {
        val r = rig(DemoCar.VW_11BIT)
        // Quick scan: the VW ranges include the +0x6A pairs.
        val quick = r.scanner.scan()
        assertTrue(quick.map { it.req }.containsAll(listOf("7E0", "7E1", "710", "713")))
        assertEquals("quick", r.scanner.lastSummary!!.mode)
        val abs = quick.first { it.req == "713" }
        assertEquals("77D", abs.resp)
        assertEquals("ABS", abs.name)
        assertEquals(1, abs.codes!!.codes.size)
        // Saved by VIN; untick the gateway: the next scan reads only the ticked modules, without probing.
        val vin = "WVWZZZAUZHW000001"
        assertEquals(4, r.store.load(vin)!!.modules.size)
        r.store.setSelected(vin, Address("710", "77A"), false)
        val again = r.scanner.scan()
        assertEquals("saved", r.scanner.lastSummary!!.mode)
        assertEquals(0, r.scanner.lastSummary!!.probed)
        assertFalse(again.any { it.req == "710" })
        assertEquals(3, again.size)
        r.session.disconnect()
    }

    @Test fun fullScanListensFirstAndRecordsTheCar() = runBlocking {
        val r = rig(DemoCar.VW_11BIT)
        val phases = mutableSetOf<ScanProgress.Phase>()
        val found = r.scanner.scan(full = true, onProgress = { phases += it.phase })
        assertTrue(phases.containsAll(listOf(ScanProgress.Phase.LISTENING, ScanProgress.Phase.PROBING, ScanProgress.Phase.READING)))
        assertEquals(setOf("7E0", "7E1", "710", "713"), found.map { it.req }.toSet())
        assertTrue(r.store.load("WVWZZZAUZHW000001")!!.fullScanDone)
        assertEquals("full", r.scanner.lastSummary!!.mode)
        // The engine still works afterwards: the adapter was put back as it was.
        assertEquals(800.0, r.obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0)
        r.session.disconnect()
    }

    @Test fun scanCanBeStoppedAndTheAdapterStaysUsable() = runBlocking {
        val r = rig(DemoCar.VW_11BIT)
        val job = async(Dispatchers.Default) { runCatching { r.scanner.scan(full = true) } }
        delay(600)
        job.cancel()
        runCatching { job.await() }
        // Other work gets the adapter and the normal setup back.
        assertEquals(800.0, r.obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0)
        r.session.disconnect()
    }

    @Test fun customPidsReach29BitModules() = runBlocking {
        val r = rig(DemoCar.HONDA_29BIT)
        r.obd.vin()
        fun pid(id: Int, header: String, request: String) = io.github.gustavotm7.obd.obd.CustomPid(id, "p$id", "p", "", header, request, "A")
        val first = io.github.gustavotm7.obd.obd.CustomPid.FIRST_ID
        val v = r.obd.readCustom(listOf(pid(first, "18DA28F1", "22F187"), pid(first + 1, "", "0105")))
        assertEquals('5'.code.toDouble(), v[first]!!, 0.0) // the VSA part number starts with "5"
        assertEquals(0x5A.toDouble(), v[first + 1]!!, 0.0) // and the engine still answers the default header
        assertEquals(800.0, r.obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0)
        r.session.disconnect()
    }

    @Test fun genesisStillScansItsKnownModules() = runBlocking {
        val r = rig(DemoCar.GENESIS, Vehicles.GenesisBK2)
        val found = r.scanner.scan(broadcastIds = Vehicles.GenesisBK2.busIds)
        assertEquals(listOf("7C6", "7D1", "7D2", "7E0"), found.map { it.req })
        assertEquals("ABS / ESC", found.first { it.req == "7D1" }.name)
        r.session.disconnect()
    }

    @Test fun vehicleInfoAndOdometerPid() = runBlocking {
        val r = rig(DemoCar.VW_11BIT)
        val info = r.obd.vehicleInfo()
        assertNotNull(info)
        assertNull(info.odometerKm) // the demo car does not support PID A6
        assertEquals(12345.6, io.github.gustavotm7.obd.obd.Pids.decode(0xA6, listOf(0x00, 0x01, 0xE2, 0x40))!!.value, 1e-9)
        r.session.disconnect()
    }
}
