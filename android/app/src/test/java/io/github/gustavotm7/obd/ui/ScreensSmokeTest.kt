package io.github.gustavotm7.obd.ui

import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import io.github.gustavotm7.obd.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The real app on a small phone (320 dp wide), no adapter connected: every tool opens from the
 * Tools tab without crashing and shows its main control. Runs on the JVM with Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    /** The app object outlives a test, so leave it as it was found: not connected, no tool open. */
    @org.junit.After fun reset() {
        val vm = rule.activity.let { a -> androidx.lifecycle.ViewModelProvider(a)[MainViewModel::class.java] }
        rule.runOnUiThread { vm.openTool(null); vm.customPids.closeCandidates(); vm.connection.disconnect() }
        rule.waitUntil(10_000) { vm.session.state.value == io.github.gustavotm7.obd.elm.SessionState.Disconnected }
        kotlinx.coroutines.runBlocking { vm.diag.newConnection() } // and nothing scanned
    }

    private fun openTools() {
        rule.onNodeWithText("Tools", useUnmergedTree = true).performClick()
        rule.waitForIdle()
    }

    private fun shows(text: String) =
        assertTrue("expected '$text'", rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty())

    @Test fun everyToolOpens() {
        openTools()
        val expected = mapOf(
            ToolId.MONITORS to "Connect",
            ToolId.CUSTOM_PIDS to "Add PID",
            ToolId.CAPTURE to "Seconds before",
            ToolId.LINK to "Response digit",
            ToolId.TERMINAL to "Terminal ready",
            ToolId.PERFORMANCE to "Go to Connect",
        )
        val vm = rule.activity.let { a -> androidx.lifecycle.ViewModelProvider(a)[MainViewModel::class.java] }
        for (t in ToolId.shown(vm.wheels.supported)) {
            rule.onNode(hasScrollAction()).performScrollToNode(hasText(t.title))
            rule.onNodeWithText(t.title).performClick()
            rule.waitForIdle()
            shows("‹ Tools")
            expected[t]?.let(::shows)
            rule.onNodeWithText("‹ Tools").performClick()
            rule.waitForIdle()
        }
    }

    @Test fun customPidDialogValidates() {
        openTools()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(ToolId.CUSTOM_PIDS.title))
        rule.onNodeWithText(ToolId.CUSTOM_PIDS.title).performClick()
        rule.onNodeWithText("Add PID").performClick()
        rule.onNodeWithText("Save").performClick()
        shows("Give it a name")
    }

    /** A stranger's first minute: start card, demo car, scan, codes, and the way to report a problem. */
    @Test fun firstRunToCodes() {
        shows("Start here")
        shot("1-first-run")
        rule.onNodeWithText("Try a demo car").performClick()
        rule.waitUntil(60_000) { rule.onAllNodesWithText("Last scan", substring = true).fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithText("Scanning…").fetchSemanticsNodes().isEmpty() }
        shows("Demo data: not a real car")
        shot("2-overview")
        rule.onNodeWithText("Codes  ›").performClick()
        rule.waitForIdle()
        shows("P0301")
        shot("3-codes")
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("C1012", substring = true))
        openTools()
        shows("CHECK A CAR")
        shot("4-tools")
        rule.onNodeWithText("Logs", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        shot("5-logs")
    }

    /** The new tools with a scanned demo car: record, value finder, procedures. */
    @Test fun carKnowledgeTools() {
        val vm = rule.activity.let { a -> androidx.lifecycle.ViewModelProvider(a)[MainViewModel::class.java] }
        vm.connection.connectDemo()
        rule.waitUntil(60_000) { vm.diag.scan.value.let { it.lastScanMs != null && it.busy == null } }
        openTools()
        fun open(t: ToolId) { rule.runOnUiThread { vm.openTool(t) }; rule.waitForIdle() }

        open(ToolId.CAR_RECORD)
        rule.onNodeWithText("Check adapter").performClick()
        rule.waitUntil(30_000) { vm.records.state.value.let { it.busy == null && it.adapter.isNotEmpty() } }
        rule.waitForIdle()
        shows("Long replies")
        shows("Share car record")
        shot("6-car-record")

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
        shot("7-finder")

        open(ToolId.CUSTOM_PIDS)
        rule.runOnUiThread { vm.customPids.import("""{"commands":[{"hdr":"7D1","rax":"7D9","cmd":{"21":"01"},"signals":[{"id":"S","name":"Vehicle speed (ESC)","fmt":{"bix":32,"len":8,"max":255,"unit":"kilometersPerHour"}}]}]}""") }
        rule.waitForIdle()
        rule.onNodeWithText("Try on this car").performClick()
        rule.waitUntil(30_000) { vm.customPids.state.value.let { it.busy == null && it.candidates?.tried == true } }
        rule.waitForIdle()
        shows("Vehicle speed (ESC)")
        shot("8-obdb")

        open(ToolId.PROCEDURES)
        rule.runOnUiThread { vm.procedures.choose(vm.diag.scan.value.modules.first { it.req == "7D1" }); vm.procedures.record(io.github.gustavotm7.obd.procedures.EngineState.RUNNING) }
        rule.waitUntil(30_000) { vm.procedures.state.value.heard.lastOrNull()?.let { it.request.first() == 0x10 && it.request[1] == 1 && it.reply != null } == true }
        rule.runOnUiThread { vm.procedures.stopRecording() }
        rule.waitUntil(30_000) { vm.procedures.state.value.draft != null }
        rule.runOnUiThread { vm.procedures.save("Demo output") }
        rule.waitForIdle()
        shows("Demo output")
        shot("9-procedures")
    }

    @Test fun problemCanBeReported() {
        rule.onNodeWithText("Connect", useUnmergedTree = true, substring = false)
        rule.onAllNodesWithText("Connect")[0].performClick()
        rule.waitForIdle()
        rule.onAllNodes(hasScrollAction())[1].performScrollToNode(hasText("Report a problem"))
        rule.onNodeWithText("Report a problem").performClick()
        rule.waitForIdle()
        shows("What did you do, and what happened?")
    }

    /** Writes a picture of the screen when the PDF_OUT folder is set, to look at the layout. */
    private fun shot(name: String) {
        val dir = System.getProperty("pdf.out") ?: return
        val v = rule.activity.window.decorView
        val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(android.graphics.Canvas(b)) }
        java.io.File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
}
