package io.github.gustavotm7.obd.ui

import android.content.Context
import io.github.gustavotm7.obd.ObdApp
import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app as it is installed for the Genesis Coupe: its own profile, with the wheel and turbo tools. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = GenesisProfileTest.App::class, qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GenesisProfileTest : ScreenRig() {
    class App : ObdApp() {
        override fun onCreate() {
            val prefs = getSharedPreferences("obd", Context.MODE_PRIVATE)
            prefs.edit().putString("vehicle", Vehicles.GenesisBK2.id).commit()
            super.onCreate()
            prefs.edit().remove("vehicle").commit() // the storage may be shared with the next test class
        }
    }

    @Test fun carAndTools() {
        connected()
        shows("2014 Genesis Coupe 2.0T (BK2)")
        assertFalse("the profile is in use already", has("has its own profile"))
        shows("P0301")
        shows("C1513")
        shot("g-car")
        tap("Tools")
        for (t in listOf("Wheel sensor", "Wheel speeds", "Turbo pull")) shows(t)
        shot("g-tools")
    }

    /** The ABS alone, by its known address, on a car that was not scanned yet. */
    @Test fun onlyTheAbs() {
        vm.diag.autoScan.set(false)
        vm.connection.connectDemo()
        rule.waitUntil(20_000) { vm.diag.scan.value.let { it.vin != null && it.busy == null } }
        rule.waitForIdle()
        tap("ABS / ESC")
        tap("Scan ABS / ESC")
        rule.waitUntil(20_000) { idle() }
        rule.waitForIdle()
        shows("C1513")
        assertEquals(listOf("7D1"), vm.diag.scan.value.modules.map { it.req })
    }

    /** Wheel speeds run while their page is open, and end with it: running on unseen, they would slow down everything else. */
    @Test fun wheelSpeedsStartAndStopByThemselves() {
        connected()
        tap("Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.speeds != null }
        rule.waitForIdle()
        shot("g-wheels")
        assertFalse("nothing was driven", vm.wheels.recordsDrive)
        tap("Live")
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
        rule.waitUntil(20_000) { vm.live.state.value.hz > 5 }

        // The page is still open there, so it starts over. Also when it was closed only a moment ago.
        tap("Tools")
        rule.waitUntil(20_000) { vm.wheels.isRunning }
        tap("‹ Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.let { it.running && !it.stopping && it.speeds != null } }
        tap("‹ Tools")
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
    }

    /** A drive that is being recorded goes on, whatever else is looked at, and stays on the page when it ends. */
    @Test fun aRecordedDriveIsNotLost() {
        connected()
        tap("Tools")
        tap("Wheel speeds")
        rule.waitUntil(20_000) { vm.wheels.state.value.speeds != null }
        (vm.connection.demo ?: error("no demo car")).demoSpeed = 240.0
        rule.waitUntil(40_000) { vm.wheels.recordsDrive } // half a kilometre
        tap("Live")
        rule.waitUntil(20_000) { vm.live.state.value.values.isNotEmpty() }
        rule.waitForIdle()
        shows("shared with Wheel speeds")
        assertTrue(vm.wheels.isRunning)
        tap("Tools")
        tap("‹ Tools")
        rule.waitUntil(20_000) { !vm.wheels.isRunning }
        val km = vm.wheels.state.value.report!!.distanceKm
        tap("Wheel speeds")
        shows("Start")
        assertFalse(vm.wheels.isRunning)
        assertEquals(km, vm.wheels.state.value.report!!.distanceKm, 0.0)
    }

    /** C1207: the checklist, clearing and the drive are 3 taps from the car page, and Finish. */
    @Test fun wheelSensorTest() {
        connected()
        vm.workflows.timeScale = 0.001
        path.clear()
        tap("Tools")
        tap("Wheel sensor")
        rule.waitUntil(20_000) { has("C1513") } // the ABS codes, read again when the test starts
        shot("g-wheel-sensor")
        tap("Clear codes, drive")
        rule.waitUntil(20_000) { vm.workflows.running.value?.workflow?.state?.value?.let { it.done || it.step?.secondary == "Finish" } == true }
        rule.waitForIdle()
        assertEquals(path.joinToString(" → "), 3, path.size)
        if (has("Finish")) tap("Finish")
        rule.waitUntil(20_000) { vm.workflows.running.value?.workflow?.state?.value?.done == true }
        rule.waitForIdle()
        shows("Done")
        assertEquals("the car page knows what was cleared", listOf("7D1"), vm.diag.scan.value.cleared!!.entries.map { it.key })
    }
}
