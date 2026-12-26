package io.github.gustavotm7.obd.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import io.github.gustavotm7.obd.MainActivity
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.util.Units
import java.io.File
import java.lang.reflect.Modifier
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule

/** The real app on a phone screen, on the JVM: what the screen tests have in common. */
abstract class ScreenRig {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    protected val vm: MainViewModel get() = ViewModelProvider(rule.activity)[MainViewModel::class.java]

    /** Taps so far, and where. */
    protected val path = mutableListOf<String>()

    /**
     * Ends what the test started, then lets go of its app: Android's ViewModel factory keeps the first
     * application object it sees for the whole process, so the next test would get this one.
     */
    @After fun reset() {
        rule.runOnUiThread { vm.closeTool(); vm.customPids.closeCandidates(); vm.connection.disconnect() }
        vm.workflows.timeScale = 1.0
        rule.waitUntil(10_000) { vm.session.state.value == SessionState.Disconnected }
        vm.diag.forgetModules()
        vm.diag.forgetCleared()
        vm.diag.autoScan.set(true)
        rule.runOnUiThread { vm.useUnits(Units.METRIC) }
        vm.live.large.set(false)
        vm.live.select(liveValues)
        runBlocking { vm.diag.newConnection() }
        ViewModelProvider.AndroidViewModelFactory::class.java.declaredFields
            .single { Modifier.isStatic(it.modifiers) && it.type == ViewModelProvider.AndroidViewModelFactory::class.java }
            .apply { isAccessible = true }.set(null, null)
    }

    /** The simulated adapter answers faster than a real one: what is tested here is the app. */
    @Before fun quickAdapter() {
        vm.connection.demoDelayMs = 2
        liveValues = vm.live.state.value.selected
    }

    private lateinit var liveValues: List<Int>

    protected fun idle() = vm.diag.scan.value.let { it.lastScanMs != null && it.busy == null }

    protected fun connected(car: DemoCar = DemoCar.GENESIS) {
        vm.connection.connectDemo(car)
        // Idle, and no longer with what the last car said.
        rule.waitUntil(60_000) { idle() && vm.diag.scan.value.vin == car.vin }
        rule.waitForIdle()
    }

    private fun button(label: String, whole: Boolean) = hasText(label, substring = !whole) and hasClickAction()

    /** Taps what says [label], scrolling to it if needed. */
    protected fun tap(label: String, whole: Boolean = true) {
        val m = button(label, whole)
        rule.waitUntil("a button “$label”", 60_000) { exists(label, whole) || scrollTo(label, whole) }
        rule.onAllNodes(m)[0].performClick()
        rule.waitForIdle()
        path += label
    }

    private fun exists(label: String, whole: Boolean) = rule.onAllNodes(button(label, whole)).fetchSemanticsNodes().any { it.boundsInWindow.height > 0 }

    private fun scrollTo(label: String, whole: Boolean): Boolean {
        val lists = rule.onAllNodes(hasScrollAction())
        // Scrolling a list without any height never ends: such a list is a fault of the page.
        val high = lists.fetchSemanticsNodes().withIndex().filter { it.value.boundsInWindow.height > 1 }.map { it.index }
        return high.any { i -> runCatching { lists[i].performScrollToNode(button(label, whole)) }.isSuccess && exists(label, whole) }
    }

    /** Everything that can be read now, in every window. */
    protected fun texts(): List<String> = rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    protected fun has(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    protected fun shows(text: String) = assertTrue("expected “$text”", has(text))

    /** The app's window and any dialog or sheet above it. */
    private fun windows(): List<View> {
        val c = Class.forName("android.view.WindowManagerGlobal")
        val field = c.getDeclaredField("mViews").apply { isAccessible = true }
        return (field.get(c.getMethod("getInstance").invoke(null)) as List<*>).filterIsInstance<View>()
    }

    /** Writes a picture of the screen when the PDF_OUT folder is set, to look at the layout. */
    protected fun shot(name: String) {
        val dir = System.getProperty("pdf.out") ?: return
        val main = rule.activity.window.decorView
        val b = Bitmap.createBitmap(main.width, main.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { windows().forEach { v -> v.draw(Canvas(b).apply { IntArray(2).also(v::getLocationOnScreen).let { translate(it[0].toFloat(), it[1].toFloat()) } }) } }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
