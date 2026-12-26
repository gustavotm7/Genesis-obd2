package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.obd.EcuCodes
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.vin.Brand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list of ECUs the car page is made of. */
class EcuTest {
    private fun obd(code: String) = Dtc(code, 0, Dtc.Protocol.OBD)
    private fun engine(vararg stored: String, pending: List<String> = emptyList(), others: List<EcuCodes> = emptyList(), read: Boolean = true) =
        EngineCodes(stored.map(::obd), pending.map(::obd), emptyList(), others, if (read) null else "no reply")

    private fun module(req: String, name: String, vararg codes: Dtc, ok: Boolean = true, source: NameSource = NameSource.STANDARD) =
        ModuleInfo(req, Address.of(req).resp, name, source, "KWP", emptyList(), DiagResult(ok, codes.toList(), "KWP", if (ok) "" else "no reply"), readAt = 5)

    @Test fun kindsFromNames() {
        assertEquals(EcuKind.ENGINE, EcuKind.ofName("Engine (ECM)"))
        assertEquals(EcuKind.GEARBOX, EcuKind.ofName("Transmission (TCM)"))
        assertEquals(EcuKind.BRAKES, EcuKind.ofName("VSA"))
        assertEquals(EcuKind.BRAKES, EcuKind.ofName("Electric parking brake"))
        assertEquals(EcuKind.AIRBAG, EcuKind.ofName("Airbag (SRS)"))
        assertEquals(EcuKind.CLUSTER, EcuKind.ofName("Instrument cluster"))
        assertEquals(EcuKind.STEERING, EcuKind.ofName("Power steering"))
        assertEquals(EcuKind.GATEWAY, EcuKind.ofName("Gateway"))
        assertEquals(EcuKind.OTHER, EcuKind.ofName("Module 7A5"))
        assertEquals("the address helps when the name does not", EcuKind.KEY, UsualAddresses.kindAt(Brand.HYUNDAI_KIA, Address("7A5", "7AD")))
        assertNull("makers disagree about 7B0", UsualAddresses.kindAt(Brand.OTHER, Address("7B0", "7B8")))
    }

    @Test fun beforeAnythingIsReadTheUsualOnesCanBeChosen() {
        val e = Ecus.of(null, null, emptyList())
        assertEquals(EcuKind.USUAL, e.map { it.kind })
        assertTrue(e.all { it.state == Ecu.State.UNKNOWN && it.address == null })
        assertEquals("the BK2 profile knows its ABS module", "7D1", Ecus.of(null, null, emptyList(), abs = Address("7D1", "7D9")).first { it.kind == EcuKind.BRAKES }.key)
        assertEquals("without CAN only the engine can be reached", listOf(EcuKind.ENGINE), Ecus.of(null, null, emptyList(), can = false).map { it.kind })
    }

    @Test fun oneEntryPerEcuAndPerCode() {
        val e = Ecus.of(
            engine("P0301", pending = listOf("P0301", "P0171"), others = listOf(EcuCodes("7E9", "Transmission (TCM)", listOf(obd("P0715")), emptyList(), emptyList()))), 9,
            listOf(module("7E0", "Engine (ECM)", Dtc("P0301", 0x60, Dtc.Protocol.KWP)), module("7E1", "Transmission (TCM)"), module("7D1", "ABS / ESC", Dtc("C1207", 0xE8, Dtc.Protocol.KWP))),
            complete = true,
        )
        assertEquals(listOf(Ecus.ENGINE, "7E1", "7D1"), e.map { it.key })
        assertEquals(listOf("P0301", "P0171"), e[0].codes.map { it.dtc.code })
        assertEquals(listOf("Stored", "Pending", "Active"), e[0].codes[0].tags)
        assertEquals(listOf("P0715"), e[1].codes.map { it.dtc.code })
        assertTrue(e[1].obd)
        assertEquals("Gearbox", e[1].label)
    }

    @Test fun unreadIsNeverClean() {
        val saved = ModuleStore.Car(listOf(ModuleStore.Saved(Address("7C6", "7CE"), "Instrument cluster", "UDS", true, NameSource.STANDARD)), fullScanDone = false)
        val e = Ecus.of(engine(read = false), 9, listOf(module("7D2", "Airbag", ok = false)), saved).associateBy { it.kind }
        assertEquals(Ecu.State.UNREAD, e.getValue(EcuKind.ENGINE).state)
        assertEquals(Ecu.State.UNREAD, e.getValue(EcuKind.AIRBAG).state)
        assertEquals("no reply", e.getValue(EcuKind.AIRBAG).problem)
        assertEquals("known from before, not read now", Ecu.State.UNKNOWN, e.getValue(EcuKind.CLUSTER).state)
        assertEquals("the list is complete: nothing else is offered", 3, e.size)
    }

    /** A permanent code goes by itself; offering to clear it would only reset the readiness monitors. */
    @Test fun permanentCodesAreNotClearable() {
        val e = Ecus.of(EngineCodes(emptyList(), emptyList(), listOf(obd("P0301")), emptyList()), 9, emptyList(), complete = true).single()
        assertEquals(1, e.codes.size)
        assertEquals(0, e.clearable)
        val both = Ecus.of(EngineCodes(listOf(obd("P0301")), emptyList(), listOf(obd("P0301")), emptyList()), 9, emptyList(), complete = true).single()
        assertEquals("stored as well: it can be cleared", 1, both.clearable)
    }

    /** The same module saved with two reply IDs: one ECU, and the pair that answers counts. */
    @Test fun oneEcuPerRequestId() {
        val wrong = ModuleInfo("713", "71B", "ABS", NameSource.LIKELY, null, emptyList(), DiagResult(false, message = "no reply"), readAt = 5)
        val right = ModuleInfo("713", "77D", "ABS", NameSource.LIKELY, "UDS", emptyList(), DiagResult(true, listOf(Dtc("C1012", 9, Dtc.Protocol.UDS)), "UDS", ""), readAt = 5)
        val saved = ModuleStore.Car(listOf(wrong, right).map { ModuleStore.Saved(it.address, it.name, it.protocol, true, it.nameSource) }, fullScanDone = false)
        val e = Ecus.of(null, null, listOf(wrong, right), saved).filter { it.kind == EcuKind.BRAKES }
        assertEquals("77D", e.single().address!!.resp)
        assertEquals(Ecu.State.READ, e.single().state)
        assertEquals(1, Ecus.of(null, null, emptyList(), saved).count { it.kind == EcuKind.BRAKES })
    }

    @Test fun severalOfAKindAreTold() {
        val e = Ecus.of(null, null, listOf(module("7A0", "Body control (BCM)"), module("770", "Body junction"), module("7A5", "Module 7A5", source = NameSource.UNKNOWN)), complete = true)
        assertEquals(listOf("Engine", "Body 770", "Body 7A0", "7A5"), e.map { it.label })
    }

    @Test fun whatCameBackAfterClearing() {
        val before = ClearedCodes(listOf(ClearedCodes.Entry(Ecus.ENGINE, "Engine", 100, setOf("P0301", "P0171")), ClearedCodes.Entry("7D1", "ABS / ESC", 100, setOf("C1513"))))
        assertEquals(before, ClearedCodes.decode(before.encode()))
        assertNull(ClearedCodes.decode(null))
        fun abs(vararg codes: Dtc, at: Long, ok: Boolean = true) = module("7D1", "ABS / ESC", *codes, ok = ok).copy(readAt = at)

        val notYet = before.compare(Ecus.of(engine("P0301"), 50, listOf(abs(at = 50)), complete = true))
        assertNull("read before the clear: says nothing", notYet.checkedAt)
        assertEquals(listOf("Engine", "ABS / ESC"), notYet.unread)

        val back = before.compare(Ecus.of(engine("P0301", "P0420"), 200, listOf(abs(at = 210, ok = false)), complete = true))
        assertEquals(mapOf("Engine" to setOf("P0301")), back.back)
        assertEquals(mapOf("Engine" to setOf("P0420")), back.new)
        assertEquals(1, back.gone)
        assertEquals("an ECU that does not answer is not fixed", listOf("ABS / ESC"), back.unread)

        val permanent = EngineCodes(emptyList(), emptyList(), listOf(obd("P0301")), emptyList())
        val fine = before.compare(Ecus.of(permanent, 200, listOf(abs(at = 210)), complete = true))
        assertTrue("a permanent code is not the fault coming back", fine.back.isEmpty() && fine.unread.isEmpty())
        assertEquals(3, fine.gone)

        // Clearing one ECU again starts it over; the other keeps its own time.
        val again = before + listOf(ClearedCodes.Entry("7D1", "ABS / ESC", 300, setOf("C1207")))
        assertEquals(mapOf(Ecus.ENGINE to 100L, "7D1" to 300L), again.entries.associate { it.key to it.timeMs })
    }

    @Test fun replyToRequest() {
        assertEquals("7E1", Ecus.requestFor("7E9"))
        assertEquals("18DA18F1", Ecus.requestFor("18DAF118"))
        assertNull(Ecus.requestFor(""))
        assertFalse(Ecus.kindOf("7D1") != null)
        assertEquals(EcuKind.BRAKES, Ecus.kindOf(Ecus.keyOf(EcuKind.BRAKES)))
    }
}
