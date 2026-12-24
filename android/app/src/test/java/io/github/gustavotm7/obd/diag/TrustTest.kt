package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.report.Inspection
import io.github.gustavotm7.obd.report.InspectionData
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.workflows.Finding
import io.github.gustavotm7.obd.workflows.Severity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * The app must never say "fine" about something it could not read, never report a fault that is
 * not one, and never describe one maker's code with another maker's meaning.
 */
class TrustTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private inner class Rig(t: DemoTransport, val profile: VehicleProfile = Vehicles.AnyCar) {
        val log = SessionLogger(Files.createTempDirectory("trust").toFile(), profile.id)
        val session = ElmSession(scope, log)
        val obd = ObdService(session, log, profile)
        val store = HashMap<String, String?>().let { m -> ModuleStore({ m[it] }, { k, v -> m[k] = v }) }
        val scanner = ModuleScanner(
            session, log, profile, restore = { obd.restoreCommands() }, bus = { obd.isCan to obd.is29 },
            protocol = { obd.protocolNumber }, vinSource = { obd.cachedVin() }, store = store,
        )

        init { runBlocking { session.connect(t, profile) } }

        /** What a report says about this car. */
        suspend fun report(): List<Finding> {
            val vin = obd.vin()
            val codes = obd.codes()
            val ecus = Ecus.of(codes, 1, scanner.scan(everyKnownModule = true), complete = true)
            return Inspection.evaluate(InspectionData(vinEcu = vin, ecus = ecus, readiness = obd.readiness()))
        }
    }

    private fun demo(car: DemoCar = DemoCar.VW_11BIT, faults: Boolean = false, unanswered: Set<String> = emptySet(), slow: Boolean = false, late: Boolean = false) =
        DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = faults, car = car, unanswered = unanswered, slowModules = slow, lateModules = late)

    @Test fun engineThatDoesNotAnswerIsNotClean() = runBlocking {
        val f = Rig(demo(DemoCar.HONDA_29BIT, unanswered = setOf("03"))).report()
        assertFalse(f.joinToString("\n"), f.any { it.severity == Severity.OK && it.title.startsWith("No codes") })
        assertTrue(f.joinToString("\n"), f.any { it.severity == Severity.WARN && it.title.startsWith("Could not be read") && it.title.contains("Engine") })
    }

    @Test fun unreadReadinessIsNotComplete() = runBlocking {
        val f = Rig(demo(unanswered = setOf("0101"))).report()
        assertFalse(f.any { it.title.startsWith("All readiness monitors complete") })
        assertTrue(f.any { it.severity == Severity.WARN && it.title.startsWith("Readiness could not be read") })
    }

    @Test fun moduleThatDoesNotAnswerIsNamed() = runBlocking {
        val f = Rig(demo(DemoCar.HONDA_29BIT, unanswered = setOf("1902FF", "1800FF00"))).report()
        assertFalse(f.any { it.severity == Severity.OK && it.title.startsWith("No codes") })
        assertTrue(f.joinToString("\n"), f.any { it.severity == Severity.WARN && it.title.contains("VSA") })
    }

    @Test fun testsThatNeverRanAreNotFaults() = runBlocking {
        val r = Rig(demo())
        r.obd.vin()
        val abs = r.scanner.scan().first { it.req == "713" }
        assertEquals(listOf("C1012"), abs.codes!!.codes.map { it.code })
    }

    @Test fun responsePendingIsWaitedFor() = runBlocking {
        val r = Rig(demo(slow = true))
        val abs = r.scanner.scan().first { it.req == "713" }
        assertTrue(abs.codes!!.message, abs.codes!!.ok)
        assertTrue(r.scanner.clearCodes(abs).ok)
    }

    /** A module that is slower than it should be is asked again with a longer wait, instead of being called unread. */
    @Test fun aLateModuleGetsASecondChance() = runBlocking {
        val r = Rig(demo(late = true))
        val found = r.scanner.scan().associate { it.req to it.codes!! }
        val inTime = Rig(demo()).scanner.scan().associate { it.req to it.codes!! }
        assertEquals(inTime.mapValues { it.value.ok }, found.mapValues { it.value.ok })
        assertEquals(listOf("C1012"), found.getValue("713").codes.map { it.code })
        assertEquals("quick again for the engine", 800.0, r.obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0)
    }

    @Test fun makerCodesKeepTheirMaker() {
        DtcDescriptions.useFor(io.github.gustavotm7.obd.vin.Brand.HYUNDAI_KIA, emptyMap())
        assertTrue(Dtc("C1207", 0xE8, Dtc.Protocol.KWP).description!!.startsWith("RL wheel speed sensor"))
        DtcDescriptions.useFor(io.github.gustavotm7.obd.vin.Brand.BMW, emptyMap())
        assertNull(Dtc("C1207", 0xE8, Dtc.Protocol.KWP).description)
        assertEquals("Cylinder 1 misfire detected", Dtc("P0301", 0, Dtc.Protocol.OBD).description)
    }

    @Test fun inspectionReadsModulesTheUserUnticked() = runBlocking {
        val r = Rig(demo())
        val vin = r.obd.vin()
        r.scanner.scan()
        r.store.setSelected(vin, Address("713", "77D"), false)
        val f = r.report()
        assertTrue("an unticked module's code must still count", f.any { it.detail.contains("C1012") })
    }

    @Test fun aSecondCarDoesNotInheritTheFirst() = runBlocking {
        val r = Rig(demo(DemoCar.HONDA_29BIT, faults = true))
        assertEquals(DemoCar.HONDA_29BIT.vin, r.obd.cachedVin())
        r.session.connect(demo(DemoCar.VW_11BIT), r.profile)
        assertEquals(DemoCar.VW_11BIT.vin, r.obd.cachedVin())
        assertFalse(r.obd.is29)
        assertTrue(r.obd.codes().stored.isEmpty())
    }
}
