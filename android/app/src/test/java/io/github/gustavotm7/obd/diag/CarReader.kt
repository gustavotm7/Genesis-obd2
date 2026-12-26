package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.EngineCodes
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Reads everything from a simulated car, as the app does, to compare what it says with different adapters. */
object CarReader {
    enum class Car(val profile: VehicleProfile, val demo: DemoCar) {
        GENESIS(Vehicles.AnyCar, DemoCar.GENESIS), VW(Vehicles.AnyCar, DemoCar.VW_11BIT),
        HONDA(Vehicles.AnyCar, DemoCar.HONDA_29BIT), K_LINE(Vehicles.S2000, DemoCar.GENESIS),
    }

    fun demo(car: Car) = DemoTransport(responseDelayMs = 1, startMonitoring = false, faults = true, car = car.demo, speedKmh = 0.0)

    /** Everything the app reads from a car, by what it is about. Null: the app says that it was not read. */
    suspend fun read(t: Transport, car: Car): Map<String, Any?> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("bad").toFile()
        val log = SessionLogger(dir, "x")
        val session = ElmSession(scope, log)
        val said = LinkedHashMap<String, Any?>()
        try {
            val obd = ObdService(session, log, car.profile)
            val scanner = ModuleScanner(
                session, log, car.profile, restore = { obd.restoreCommands() }, bus = { obd.isCan to obd.is29 },
                protocol = { obd.protocolNumber }, vinSource = { obd.cachedVin() },
            )
            session.connect(t, car.profile)
            suspend fun ask(name: String, block: suspend () -> Any?) {
                said[name] = try { block() } catch (_: IOException) { null }
            }
            ask("vin") { obd.cachedVin() }
            var codes: EngineCodes? = null
            ask("obd") { codes = obd.codes(); "read" }
            var modules = emptyList<ModuleInfo>()
            // As the app does: without a protocol it says that the car does not answer.
            ask("modules") { if (obd.carAnswers()) { modules = scanner.scan(); scanner.lastSummary!!.notes.firstOrNull() ?: "read" } else null }
            for (e in Ecus.of(codes, 1, modules, complete = true)) {
                said["codes of ${e.key}"] = if (e.state == Ecu.State.READ) e.codes.map { it.dtc.code + it.tags }.sorted() else null
            }
            ask("readiness") { obd.readiness() }
            ask("freeze frame") { obd.freezeFrames().firstOrNull()?.let { f -> f.cause } }
            ask("voltage") { obd.voltage() }
            ask("live") { obd.readLive(listOf(0x0C, 0x05, 0x0F, 0x0B, 0x42)).takeIf { it.isNotEmpty() }?.mapValues { it.value.value } }
            ask("facts") { obd.vehicleInfo() }
            ask("supported") { obd.supportedPids().takeIf { it.isNotEmpty() } }
            ask("tests") { obd.monitorReport().let { it.tests + it.o2 }.map { it.toString() } }
            ask("misfires") { obd.misfireCounts().map { it.toString() } }
            ask("since the last clear") { obd.readFacts(listOf(0x21, 0x30, 0x31, 0x4D, 0x4E)).map { (pid, v) -> pid to v.value } }
        } finally {
            session.disconnect()
            scope.cancel()
            log.close()
            dir.deleteRecursively()
        }
        return said
    }

    /** What was said and is not true. */
    fun lies(truth: Map<String, Any?>, said: Map<String, Any?>): List<String> = said.mapNotNull { (what, value) ->
        val really = truth[what]
        when {
            value == null || value == really -> null
            // Some of several values: fine, as long as they are right.
            value is Map<*, *> && really is Map<*, *> && value.all { really[it.key] == it.value } -> null
            value is Collection<*> && really is Collection<*> -> "$what: said also ${value - really.toSet()}, not ${really - value.toSet()}"
            else -> "$what: said $value, really $really"
        }
    } + truth.keys.filter { it.startsWith("codes of") && it !in said }.filter {
        // A scan that broke off is shown as "Not finished", and the list as incomplete.
        said["modules"] != null && said["obd"] != null
    }.map { "$it: not mentioned" }
}
