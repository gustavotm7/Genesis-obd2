package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.BadLink
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.Fault
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guided tests with a bad adapter: they may say that something was not measured, or end with an
 * error. They may not come to another result than with a good one.
 */
class BadAdapterWorkflowTest {
    private enum class Guided(val scale: Double, val faults: Boolean, val make: (ObdService) -> Workflow) {
        BATTERY(0.1, false, { BatteryWorkflow(it) }),
        TRIMS(0.05, false, { FuelTrimWorkflow(it) }),
        CATALYST(0.1, true, { CatalystWorkflow(it) }),
        MISFIRE(0.05, true, { obd -> MisfireWorkflow(obd, 4) { obd.clearCodes() } }),
        SENSORS(0.05, false, { SensorSanityWorkflow(it) }),
        WARM_UP(0.05, false, { WarmUpWorkflow(it) }),
        TURBO(0.3, false, { TurboPullWorkflow(it, Vehicles.GenesisBK2) }),
        READINESS(0.001, true, { ReadinessDriveWorkflow(it) }),
    }

    /** What the test says, without the numbers, which differ a little each time. Null: an error. */
    private suspend fun run(g: Guided, link: (DemoTransport) -> Transport): List<String>? {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = Files.createTempDirectory("bw").toFile()
        val log = SessionLogger(dir, "x")
        val session = ElmSession(scope, log)
        try {
            val car = DemoTransport(responseDelayMs = 3, faults = g.faults)
            session.connect(link(car), Vehicles.GenesisBK2)
            val w = g.make(ObdService(session, log, Vehicles.GenesisBK2))
            w.timeScale = g.scale
            w.start(scope)
            val driver = scope.launch { DemoPerson(car).follow(w) }
            var answered: String? = null
            withTimeoutOrNull(40_000) {
                while (!w.state.value.done) {
                    val st = w.state.value.step
                    if (st != null && st.title != answered) {
                        if (g == Guided.READINESS && st.secondary != null) { answered = st.title; w.act(UserAction.SECONDARY) }
                        else if (st.primary != null) { answered = st.title; w.act(UserAction.PRIMARY) }
                    }
                    delay(5)
                }
            } ?: return listOf("NEVER ENDED at ${w.state.value.step?.title}")
            driver.cancel()
            return w.state.value.findings?.map { "${it.severity} " + it.title.replace(Regex("-?\\d+(\\.\\d+)?"), "#") }
        } finally {
            session.disconnect()
            scope.cancel()
            log.close()
            dir.deleteRecursively()
        }
    }

    private fun check(vararg tests: Guided) = runBlocking {
        // A few at a time: the steps are timed.
        val turns = Semaphore(8)
        val wrong = withContext(Dispatchers.Default) {
            tests.flatMap { g ->
                val truth = async { turns.withPermit { run(g) { it } }!! }
                listOf(Fault.LOST_PIECE, Fault.LOST_CHARACTER, Fault.LOST_LINE, Fault.DOUBLE_PIECE, Fault.ERROR_TEXT, Fault.RESTART).flatMap { fault ->
                    (1L..3).map { seed ->
                        async {
                            var link: BadLink? = null
                            val said = turns.withPermit { run(g) { car -> BadLink(car, fault, if (fault == Fault.RESTART) 100 else 12, seed).also { link = it } } }
                            assertTrue(link!!.count > 0 || fault == Fault.RESTART)
                            // Fewer readings on a slow machine, or a lost answer to "clear": to say so is honest.
                            val new = (said.orEmpty() - truth.await().toSet()).filterNot { it.startsWith("INFO") && ("too slowly" in it || "not read often enough" in it) || "Not measured" in it || "did not confirm the clear" in it }
                            val missing = truth.await() - said.orEmpty().toSet()
                            if (said == null) println("$g $fault $seed: error")
                            if (new.isEmpty()) null else "$g $fault $seed: said $new instead of $missing"
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        println("${tests.toList()}: ${wrong.size} different")
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test fun engineTests() = check(Guided.TRIMS, Guided.CATALYST, Guided.MISFIRE, Guided.SENSORS)
    @Test fun drivesAndBattery() = check(Guided.BATTERY, Guided.WARM_UP, Guided.TURBO, Guided.READINESS)
}
