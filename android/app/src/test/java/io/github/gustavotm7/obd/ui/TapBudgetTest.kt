package io.github.gustavotm7.obd.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.gustavotm7.obd.transport.DemoCar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The everyday jobs, done by tapping through the real app on the demo car, and how many taps each may
 * take. A new feature must not make them longer. Counted from the car page, connected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TapBudgetTest : ScreenRig() {
    private fun budget(taps: Int) = assertEquals(path.joinToString(" → "), taps, path.size)

    private fun finished() {
        rule.waitUntil(60_000) { vm.workflows.running.value?.workflow?.state?.value?.done == true }
        rule.waitForIdle()
    }

    @Test fun seeTheCodes() {
        connected()
        shows("P0301")
        shows("C1513")
        budget(0)
        shot("a-car")
    }

    @Test fun clearAllCodes() {
        connected()
        tap("Clear 3")
        tap("Clear 3 codes")
        rule.waitUntil(30_000) { vm.diag.scan.value.let { it.busy == null && it.cleared != null } }
        budget(2)
    }

    /** The small button beside the ABS: only its codes go, the engine keeps its own. */
    @Test fun clearOnlyTheAbs() {
        connected()
        rule.onAllNodes(hasText("Clear") and hasClickAction()).assertCountEquals(2)[1].performClick()
        path += "Clear (ABS / ESC)"
        rule.waitForIdle()
        shows("ABS / ESC.")
        tap("Clear 1 code")
        rule.waitUntil(30_000) { vm.diag.scan.value.let { it.busy == null && it.cleared != null } }
        rule.waitForIdle()
        budget(2)
        assertEquals(listOf("7D1"), vm.diag.scan.value.cleared!!.entries.map { it.key })
        shows("P0301")
        assertFalse(has("C1513"))
    }

    /** Choosing it first does the same, for whoever wants to look at one ECU only. */
    @Test fun chooseTheAbsThenClear() {
        connected()
        tap("ABS / ESC", whole = false)
        tap("Clear 1")
        tap("Clear 1 code")
        rule.waitUntil(30_000) { vm.diag.scan.value.let { it.busy == null && it.cleared != null } }
        budget(3)
        assertEquals(listOf("7D1"), vm.diag.scan.value.cleared!!.entries.map { it.key })
    }

    @Test fun codesBeforeAndAfterARepair() {
        connected()
        tap("Clear 3")
        tap("Clear 3 codes")
        rule.waitUntil(30_000) { vm.diag.scan.value.let { it.busy == null && it.cleared != null } }
        rule.waitForIdle()
        tap("Scan all")
        rule.waitUntil(30_000) { idle() }
        rule.waitForIdle()
        shows("nothing came back so far")
        budget(3)
    }

    @Test fun readTwoEcusOnly() {
        connected(DemoCar.VW_11BIT)
        tap("Airbag")
        tap("Steering")
        tap("Scan 2 ECUs")
        budget(3)
    }

    @Test fun reportAsPdf() {
        connected()
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        rule.onNodeWithText("Share PDF").assertIsEnabled() // Android's PDF engine does not exist on the JVM
        path += "Share PDF"
        budget(2)
        shot("b-report")
    }

    @Test fun batteryAndCharging() {
        connected()
        vm.workflows.timeScale = 0.05
        tap("Tools")
        shot("c-tools")
        tap("Battery")
        tap("Loads are on")
        finished()
        shows("Cranking minimum")
        budget(3)
        shot("d-battery-result")
    }

    @Test fun misfireFromItsCode() {
        connected()
        vm.workflows.timeScale = 0.05
        tap("Misfire")
        tap("Clear codes, go on")
        finished()
        shows("stayed on #1")
        budget(2)
        tap("Done")
        shows("Scan all") // back at the codes it came from
    }

    @Test fun fuelTrims() {
        connected()
        vm.workflows.timeScale = 0.05
        tap("Tools")
        tap("Fuel trims")
        finished()
        shows("unmetered air")
        budget(2)
    }

    @Test fun catalystAndOxygenSensors() {
        connected()
        vm.workflows.timeScale = 0.05
        tap("Tools")
        tap("Catalyst / O2")
        finished()
        shows("The catalyst works")
        budget(2)
        shot("e-catalyst-result")
    }

    /** The page is not empty with a button on it: it reads when it opens. */
    @Test fun monitorTests() {
        connected()
        tap("Tools")
        tap("Monitor tests")
        rule.waitUntil(30_000) { vm.monitors.state.value.let { it.busy == null && it.report != null } }
        rule.waitForIdle()
        shows("1 test failing")
        budget(2)
        shot("f-monitors")
    }

    @Test fun liveInLargeNumbers() {
        connected()
        tap("Live")
        tap("Large")
        rule.waitUntil(20_000) { vm.live.state.value.values.isNotEmpty() }
        rule.waitForIdle()
        shows("BOOST")
        budget(2)
        shot("g-live-large")
    }

    @Test fun otherLiveValues() {
        connected()
        tap("Live")
        tap("Values")
        shot("i-live-values")
        tap("Fuel")
        rule.waitUntil(20_000) { 0x15 in vm.live.state.value.values }
        rule.waitForIdle()
        shows("STFT B1")
        budget(3)
        shot("h-live-fuel")
    }

    @Test fun liveData() {
        connected()
        tap("Live")
        rule.waitUntil(20_000) { vm.live.state.value.values.isNotEmpty() }
        budget(1)
    }
}
