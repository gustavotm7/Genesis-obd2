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

/**
 * The real app on a small phone (320 dp wide), no adapter connected: every tool opens from the
 * Tools tab without crashing and shows its main control. Runs on the JVM with Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w320dp-h640dp-xhdpi")
class ScreensSmokeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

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
        for (t in ToolId.entries) {
            if (t == ToolId.WHEELS && !vm.wheels.supported) continue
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
}
