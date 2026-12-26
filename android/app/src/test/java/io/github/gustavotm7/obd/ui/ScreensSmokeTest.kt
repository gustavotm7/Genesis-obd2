package io.github.gustavotm7.obd.ui

import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.diag.EcuKind
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.OtherAdapter
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.workflows.Ask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** On a small phone (320 dp wide): every page opens and shows its main control. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensSmokeTest : ScreenRig() {
    @Test fun everyToolOpensWithItsHelp() {
        tap("Tools")
        val expected = mapOf(
            ToolId.MONITORS to "Connect", ToolId.CUSTOM_PIDS to "Add PID", ToolId.CAPTURE to "Seconds before",
            ToolId.LINK to "Response digit", ToolId.TERMINAL to "Terminal ready", ToolId.CAR_RECORD to "Connect",
        )
        for (t in vm.tools().filter { it.page != null }) {
            tap(t.label)
            shows("‹ Tools")
            expected[t.page]?.let(::shows)
            tap("?")
            shows(t.help.take(30))
            tap("Close")
            tap("‹ Tools")
        }
    }

    /** The grid with every tool there is, as the Genesis profile shows it. */
    @Test fun everyTileOpensItsTool() {
        val opened = mutableListOf<Tool>()
        rule.runOnUiThread { rule.activity.setContent { ObdTheme { ToolGrid(Tools.all) { opened += it } } } }
        rule.waitForIdle()
        shot("28-all-tools")
        for (t in Tools.all) tap(t.label)
        assertEquals(Tools.all, opened)
    }

    /** Small groups fill the rest of a line; a group that does not fit there starts a new one. */
    @Test fun gridLinesAreFilled() {
        val lines = gridLines(Tools.all, 3).map { l -> l.map { it.label } }
        assertEquals(Tools.all.map { it.label }, lines.flatten())
        assertEquals(listOf("Monitor tests", "Wheel sensor", "Wheel speeds"), lines[2])
        assertEquals("no line more than needed: $lines", (Tools.all.size + 2) / 3, lines.size)
        assertEquals("nothing is split without need", 2, gridLines(Tools.all.filter { it.group == ToolGroup.ANY }, 3).size)
    }

    /** Large numbers: a phone upright and on its side, a tablet, very few and very many values. */
    @Test fun largeNumbersUseTheScreen() {
        fun columns(n: Int, w: Int, h: Int) = fitTiles(n, w.dp, h.dp).columns
        assertEquals(2, columns(12, 328, 512))
        for (h in listOf(200, 218)) assertEquals(4, columns(12, 628, h))
        assertEquals(2, columns(12, 768, 1040))
        assertEquals(1, columns(2, 328, 512))
        assertEquals("they scroll, so more of them side by side", 2, columns(30, 328, 512))
        for ((n, w, h) in listOf(Triple(12, 328, 512), Triple(12, 628, 218), Triple(12, 768, 1040), Triple(2, 328, 512), Triple(1, 328, 512))) {
            val f = fitTiles(n, w.dp, h.dp)
            val rows = (n + f.columns - 1) / f.columns
            assertTrue("$n on $w × $h: all in view", (f.height + 6.dp) * rows <= h.dp + 1.dp)
            assertTrue("the number fits its tile", f.number * 1.1f <= f.height - 32.dp)
        }
    }

    @Test fun customPidDialogValidates() {
        tap("Tools")
        tap("Custom PIDs")
        tap("Add PID")
        tap("Save")
        shows("Give it a name")
    }

    /** A stranger's first minute: start card, demo car, codes with the test that fits, one ECU chosen. */
    @Test fun firstRunToCodes() {
        shows("Start here")
        shot("1-first-run")
        tap("Try a demo car")
        rule.waitUntil(60_000) { idle() }
        rule.waitForIdle()
        shows("Demo data: not a real car")
        shows("P0301")
        shot("2-car")
        rule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("C1012", substring = true))
        shot("3-car-scrolled")

        // One ECU chosen: the page is about this one.
        tap("ABS / ESC", whole = false)
        shows("1 of 7 ECUs chosen")
        assertFalse(has("P0301"))
        shows("C1012")
        shows("Scan ABS / ESC")
        shot("4-chosen")
        tap("Show all")
        shows("P0301")

        tap("P0301", whole = false)
        shows("FREEZE FRAME")
        shot("5-code")
        tap("Close")
        tap("Tools")
        shows("Engine")
        shot("6-tools")
        tap("Logs")
        shot("7-logs")
    }

    /** The tools of a car the app knows are there as soon as its VIN is read, and gone with the next car. */
    @Test fun theToolsFollowTheCar() {
        connected()
        shows("2014 Genesis Coupe")
        tap("Tools")
        for (t in listOf("Wheel speeds", "Wheel sensor", "Turbo pull")) assertTrue(t, vm.tools().any { it.label == t })
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.speeds != null }
        connected(DemoCar.VW_11BIT)
        assertFalse(vm.tools().any { it.page == ToolId.WHEELS })
        shows("No wheel-speed mapping")
        tap("‹ Tools")
        assertFalse(has("Wheel speeds"))
    }

    /** Ignition off: what to do is on the page at once, while the app still tries other protocols. */
    @Test fun silentCar() {
        val demo = DemoTransport(responseDelayMs = 60, startMonitoring = false, unanswered = setOf("0100"))
        val real = object : Transport by demo { override val simulated = false }
        kotlinx.coroutines.runBlocking { rule.activity.application.graph.connect(real) }
        rule.waitUntil(20_000) { has("The car does not answer") }
        rule.waitUntil(20_000) { vm.diag.scan.value.let { it.busy == null && it.message != null } }
        rule.waitForIdle()
        shows("Try again")
        shot("29-silent")
    }

    /** An adapter that cannot reach ABS and airbag: the page and the report say so, instead of calling the car clean. */
    @Test fun limitedAdapter() {
        val adapter = OtherAdapter(DemoTransport(responseDelayMs = 2, startMonitoring = false), Regex("ATCRA.*"))
        kotlinx.coroutines.runBlocking { rule.activity.application.graph.connect(adapter) }
        rule.waitUntil(60_000) { idle() }
        rule.waitForIdle()
        shows("This adapter cannot reach ABS, airbag and the other ECUs")
        shot("30-limited")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        shows("No codes found, but not everything could be read")
        shows("ABS, airbag and the other ECUs were not read")
        assertFalse("said once", has("Could not be read: ABS"))
        shot("31-limited-report")
    }

    @Test fun beforeTheFirstScan() {
        vm.diag.autoScan.set(false)
        vm.connection.connectDemo(DemoCar.VW_11BIT)
        rule.waitUntil(20_000) { vm.diag.scan.value.let { it.vin != null && it.busy == null } }
        rule.waitForIdle()
        for (k in EcuKind.USUAL) shows(k.label)
        shows("Tap: choose")
        shot("8-not-scanned")
        tap("Airbag")
        tap("Steering")
        shows("Scan 2 ECUs")
        shot("9-two-chosen")
        tap("Scan 2 ECUs")
        rule.waitUntil(20_000) { idle() }
        rule.waitForIdle()
        shows("No codes in Airbag, Steering")
        assertEquals(setOf("712", "715"), vm.diag.scan.value.modules.map { it.req }.toSet())
    }

    /** Holding a tile reads this ECU at once, also while the whole car is being read. */
    @Test fun holdingATileReadsOneEcu() {
        vm.diag.autoScan.set(false)
        vm.connection.connectDemo(DemoCar.VW_11BIT)
        rule.waitUntil(20_000) { vm.diag.scan.value.let { it.vin != null && it.busy == null } }
        tap("Scan all")
        rule.onNodeWithText("ABS / ESC").performTouchInput { longClick() }
        rule.waitUntil(20_000) { idle() }
        rule.waitForIdle()
        shows("1 of ")
        shows("C1012")
        shows("Scan ABS / ESC")
        assertFalse("the engine is not on this page now", has("P0301"))
    }

    /** With the phone's text at its largest, fewer tiles stand side by side and every name can still be read. */
    @Test fun largeText() {
        RuntimeEnvironment.setFontScale(1.5f)
        rule.activityRule.scenario.recreate()
        connected(DemoCar.VW_11BIT)
        for (l in listOf("Engine", "Gearbox", "ABS / ESC", "Airbag")) shows(l)
        shows("Scan all")
        shot("25-large-car")
        tap("Tools")
        shows("Monitor tests")
        shot("26-large-tools")
        tap("Car")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        shot("27-large-report")
    }

    @Test fun detailsAndReport() {
        connected(DemoCar.VW_11BIT)
        tap("Car details")
        shows("VW group")
        shot("10-details")
        rule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("Search the whole car", substring = true))
        shot("11-details-ecus")
        tap("‹ Car")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        shows("4 codes in 3 ECUs")
        shows("Codes were cleared recently")
        shot("12-report")
        tap("‹ Car")
    }

    @Test fun clearingAsksOnceAndCompares() {
        connected()
        tap("Clear 3")
        shows("Clear 3 codes?")
        shows("saved in the log first")
        shot("13-clear")
        tap("Clear 3 codes")
        rule.waitUntil(30_000) { vm.diag.scan.value.let { it.busy == null && it.cleared != null } }
        rule.waitForIdle()
        shows("nothing came back so far")
        shot("14-cleared")
    }

    @Test fun guidedTestPages() {
        connected()
        vm.workflows.timeScale = 0.2
        for ((id, ask, name) in listOf(Triple(WorkflowId.BATTERY, null, "15-battery"), Triple(WorkflowId.MISFIRE, Ask.SWAP_COIL, "16-misfire"), Triple(WorkflowId.FUEL_TRIMS, Ask.HOLD_2500, "17-trims"))) {
            rule.runOnUiThread { vm.open(Tools.of(id)) }
            if (id == WorkflowId.BATTERY) tap("Tools")
            val w = vm.workflows.running.value!!.workflow
            rule.waitUntil(60_000) { w.state.value.step.let { if (ask == null) it?.primary == "Loads are on" else it?.ask == ask } }
            rule.waitForIdle()
            shot(name)
        }
        rule.waitUntil(60_000) { vm.workflows.running.value!!.workflow.state.value.done }
        rule.waitForIdle()
        shows("unmetered air")
        shot("18-result")
    }

    /** The tools for unknown values with a scanned demo car: record, value finder, procedures. */
    @Test fun carKnowledgeTools() {
        connected()
        tap("Tools")
        fun open(t: ToolId) { rule.runOnUiThread { vm.openTool(t) }; rule.waitForIdle() }

        open(ToolId.CAR_RECORD)
        rule.waitUntil(30_000) { vm.records.state.value.let { it.busy == null && it.adapter.isNotEmpty() } }
        rule.waitForIdle()
        shows("Long replies")
        shows("Share car record")
        shot("20-car-record")

        open(ToolId.FINDER)
        rule.runOnUiThread { vm.finder.choose(vm.diag.scan.value.modules.first { it.req == "7D1" }) }
        rule.runOnUiThread { vm.finder.sweep() }
        rule.waitUntil(30_000) { vm.finder.state.value.let { it.busy == null && it.swept } }
        rule.waitForIdle()
        shows("2101")
        rule.runOnUiThread { vm.finder.capture(true) }
        rule.waitUntil(30_000) { vm.finder.state.value.let { it.busy == null && it.a != null } }
        rule.runOnUiThread { vm.finder.capture(false) }
        rule.waitUntil(30_000) { vm.finder.state.value.let { it.busy == null && it.b != null } }
        rule.waitForIdle()
        shot("21-finder")

        open(ToolId.CUSTOM_PIDS)
        rule.runOnUiThread { vm.customPids.import("""{"commands":[{"hdr":"7D1","rax":"7D9","cmd":{"21":"01"},"signals":[{"id":"S","name":"Vehicle speed (ESC)","fmt":{"bix":32,"len":8,"max":255,"unit":"kilometersPerHour"}}]}]}""") }
        rule.waitForIdle()
        tap("Try on this car")
        rule.waitUntil(30_000) { vm.customPids.state.value.let { it.busy == null && it.candidates?.tried == true } }
        rule.waitForIdle()
        shows("Vehicle speed (ESC)")
        shot("22-obdb")

        if (!BuildConfig.DEBUG) return // not in the store version
        open(ToolId.PROCEDURES)
        rule.runOnUiThread { vm.procedures.choose(vm.diag.scan.value.modules.first { it.req == "7D1" }); vm.procedures.record(io.github.gustavotm7.obd.procedures.EngineState.RUNNING) }
        rule.waitUntil(30_000) { vm.procedures.state.value.heard.lastOrNull()?.let { it.request.first() == 0x10 && it.request[1] == 1 && it.reply != null } == true }
        rule.runOnUiThread { vm.procedures.stopRecording() }
        rule.waitUntil(30_000) { vm.procedures.state.value.draft != null }
        rule.runOnUiThread { vm.procedures.save("Demo output") }
        rule.waitForIdle()
        shows("Demo output")
        shot("23-procedures")
    }

    @Test fun connectionSheetAndProblemReport() {
        tap("Connect")
        shot("24-connect")
        rule.onAllNodes(hasScrollAction())[1].performScrollToNode(hasText("Report a problem"))
        rule.onNodeWithText("Report a problem").performClick()
        rule.waitForIdle()
        shows("What did you do, and what happened?")
    }

    @Test fun everyKindOfEcuHasItsOwnSymbol() {
        assertEquals(EcuKind.entries.size, EcuKind.entries.map { it.symbol }.toSet().size)
        assertEquals("one symbol per tool", Tools.all.size, Tools.all.map { it.symbol }.toSet().size)
        assertEquals("one tile per page", ToolId.entries.filter { it != ToolId.PROCEDURES || BuildConfig.DEBUG }.toSet(), Tools.all.mapNotNull { it.page }.toSet())
        assertEquals("one tile per guided test", WorkflowId.entries.toSet(), Tools.all.mapNotNull { it.test }.toSet())
        assertEquals("Misfire", Tools.forCode("P0304")!!.label)
        assertEquals("Fuel trims", Tools.forCode("P0171")!!.label)
        assertEquals("Warm-up", Tools.forCode("P0128")!!.label)
        assertEquals("Sensors", Tools.forCode("P0101")!!.label)
        assertEquals("Wheel sensor", Tools.forCode("C1207")!!.label)
        assertEquals("Monitor tests", Tools.forCode("P0442")!!.label)
        for (code in listOf("P0420", "P0430", "P0131", "P0141", "P0161", "P0037", "P2196", "P2A00")) assertEquals(code, "Catalyst / O2", Tools.forCode(code)!!.label)
        assertEquals(null, Tools.forCode("P0705"))
        assertEquals(null, Tools.forCode("U0100"))
        assertEquals("the wheel sensor test needs the Genesis profile", null, vm.toolFor("C1207"))
        assertEquals(EcuKind.ENGINE, Ecus.kindOf(Ecus.ENGINE))
        assertEquals(0, rule.onAllNodesWithText("no such text").fetchSemanticsNodes().size)
    }
}
