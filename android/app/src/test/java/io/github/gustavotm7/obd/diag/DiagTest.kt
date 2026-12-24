package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DiagTest {
    @org.junit.Before fun hyundaiCodes() = DtcDescriptions.useFor(io.github.gustavotm7.obd.vin.Brand.HYUNDAI_KIA, emptyMap())

    @Test fun dtcCodes() {
        assertEquals("C1207", Dtc.code(0x52, 0x07))
        assertEquals("C1513", Dtc.code(0x55, 0x13))
        assertEquals("C1206", Dtc.code(0x52, 0x06))
        assertEquals("P0300", Dtc.code(0x03, 0x00))
        assertEquals("U0100", Dtc.code(0xC1, 0x00))
        assertEquals("B1A2F", Dtc.code(0x9A, 0x2F))
    }

    @Test fun kwpReply() {
        val codes = Dtc.parseKwp(listOf(0x58, 0x02, 0x52, 0x07, 0xE8, 0x55, 0x13, 0xF8))!!
        assertEquals(listOf("C1207", "C1513"), codes.map { it.code })
        assertEquals("E8", codes[0].statusHex)
        assertTrue(codes[0].statusText, codes[0].statusText.contains("present and stored"))
        assertTrue(codes[0].statusText.contains("warning lamp on"))
        assertTrue(codes[0].description!!.contains("range/performance"))
        assertEquals(emptyList<Dtc>(), Dtc.parseKwp(listOf(0x58, 0x00)))
        assertNull(Dtc.parseKwp(listOf(0x7F, 0x18, 0x11)))
    }

    @Test fun c1206AndC1207AreTold() {
        assertTrue(Dtc("C1206", 0xE8, Dtc.Protocol.KWP).description!!.contains("open or short"))
        assertTrue(Dtc("C1207", 0xE8, Dtc.Protocol.KWP).description!!.contains("circuit intact"))
    }

    @Test fun udsReply() {
        val codes = Dtc.parseUds(listOf(0x59, 0x02, 0xFF, 0x52, 0x07, 0x00, 0x09))!!
        assertEquals("C1207", codes.single().code)
        assertEquals("test failed, confirmed", codes.single().statusText)
    }

    @Test fun isoTpSingleAndMulti() {
        assertEquals(listOf(0x58, 0x00), IsoTp.reassemble(listOf("58 00")))
        val multi = listOf("00B", "0: 58 03 52 07 E8 55", "1: 13 F8 52 06 E8 00 00")
        assertEquals(listOf(0x58, 0x03, 0x52, 0x07, 0xE8, 0x55, 0x13, 0xF8, 0x52, 0x06, 0xE8), IsoTp.reassemble(multi))
        assertEquals(listOf(0x58, 0x01, 0x52, 0x07, 0xE8), IsoTp.reassemble(listOf("7D9 05 58 01 52 07 E8")))
        val withIds = listOf("7E8 10 14 49 02 01 4B 4D 48", "7E8 21 48 54 36 4B 44 34 45", "7E8 22 55 31 30 30 30 30 30")
        assertEquals(20, IsoTp.reassemble(withIds)!!.size)
        assertNull(IsoTp.reassemble(listOf("NO DATA")))
    }

    @Test fun readAndClearOnTheDemoModule() = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("d").toFile(), "GenesisBK2")
        val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        session.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2)
        val abs = ModuleClient(session, log, Vehicles.GenesisBK2)
        val r = abs.readCodes("7D1", "7D9", "abs")
        assertTrue(r.message, r.ok)
        assertEquals("KWP", r.protocol)
        assertEquals(0, r.codes.size)
        val c = abs.clearCodes("7D1", "7D9", "abs")
        assertTrue(c.message, c.ok)
        // Back in the normal state afterwards: engine requests work.
        assertEquals("7E8 06 41 00 BE 3F A8 13", session.command("0100").text)
        session.disconnect()
    }
}
