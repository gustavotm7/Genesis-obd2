package io.github.gustavotm7.obd.ui

import io.github.gustavotm7.obd.ObdApp
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.util.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The whole app with US units, on the car that has every tool: no page may still show a metric unit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = GenesisProfileTest.App::class, qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UsUnitsTest : ScreenRig() {
    private val metric = Regex("""(^|[\s(\d–])(km/h|km|°C|kPa|bar|CV|N·m)($|[\s).,:·])""")

    private fun noMetric(page: String) {
        rule.waitForIdle()
        shot("us-$page")
        val left = texts().filter { metric.containsMatchIn(it) }
        assertTrue("$page still shows $left", left.isEmpty())
    }

    @Test fun nothingMetricIsLeft() {
        vm.useUnits(Units.US)
        connected()
        tap("Car details")
        noMetric("details")
        tap("‹ Car")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.runOnUiThread { vm.reports.setOdometer("19") }
        rule.waitForIdle()
        shows("Impossible: 26 mi since codes were cleared, but 19 mi on the dash")
        noMetric("report")
        tap("‹ Car")

        rule.runOnUiThread { vm.live.select(listOf(0x0D, 0x05, 0x0B, Virtual.BOOST, Virtual.POWER, Virtual.TORQUE, 0x0C, 0x3C, 0x24)) }
        tap("Live")
        rule.waitUntil(20_000) { vm.live.state.value.values.containsKey(Virtual.TORQUE) }
        rule.waitForIdle()
        for (u in listOf("mph", "°F", "psi", "hp", "lb·ft")) assertTrue("$u in ${texts()}", texts().any { it.trim() == u })
        noMetric("live")
        tap("Large")
        noMetric("large")
        tap("Values")
        noMetric("values")
        tap("Done")

        tap("Tools")
        fun open(t: ToolId) { rule.runOnUiThread { vm.openTool(t) }; rule.waitForIdle() }
        open(ToolId.MONITORS)
        rule.waitUntil(30_000) { vm.monitors.state.value.let { it.busy == null && it.report != null } }
        noMetric("monitors")
        open(ToolId.WHEELS)
        rule.waitUntil(20_000) { vm.wheels.state.value.let { it.speeds != null && it.report != null } }
        noMetric("wheels")
        tap("Calibrate")
        noMetric("calibration")
        tap("Back")
        tap("Report")
        noMetric("drive-report")
        rule.runOnUiThread { vm.closeTool() }
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
        rule.runOnUiThread { vm.capture.set { it.copy(channel = Virtual.BOOST) } }
        for (t in listOf(ToolId.CAPTURE, ToolId.TRACK, ToolId.CUSTOM_PIDS, ToolId.FINDER, ToolId.EXPLORER)) { open(t); noMetric(t.name.lowercase()) }

        tap("Car")
        tap("P0301", whole = false)
        shows("FREEZE FRAME")
        noMetric("freeze-frame")
    }

    /** From the connection sheet: one tap, and every page follows at once, also the one under the sheet. */
    @Test fun chosenInTheConnectionSheet() {
        connected()
        assertEquals(Units.METRIC, Units.current)
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        shows("42 km ago")
        tap("Demo", whole = false)
        shows("km/h · °C · bar · CV")
        tap("US")
        shows("mph · °F · psi · hp")
        shows("26 mi ago")
        assertFalse(has("42 km ago"))
        shot("us-setting")
        assertEquals("kept for the next start", "US", rule.activity.getSharedPreferences("obd", 0).getString("units", null))
    }
}

/** A new install takes the units of the phone's country. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ObdApp::class)
class FirstUnitsTest {
    @Test @Config(qualifiers = "en-rUS") fun unitedStates() = assertEquals(Units.US, Units.current)
    @Test @Config(qualifiers = "en-rGB") fun unitedKingdom() = assertEquals(Units.UK, Units.current)
    @Test @Config(qualifiers = "pt-rBR") fun brazil() = assertEquals(Units.METRIC, Units.current)

    /** The user's own phone: used before there was a choice. */
    @Test @Config(qualifiers = "en-rUS", application = UsedBefore::class) fun olderInstall() = assertEquals(Units.METRIC, Units.current)

    class UsedBefore : ObdApp() {
        override fun onCreate() {
            getSharedPreferences("obd", MODE_PRIVATE).edit().putString("last_addr", "00:11").commit()
            super.onCreate()
        }
    }
}
