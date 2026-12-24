package io.github.gustavotm7.obd.ui

import android.content.Context
import io.github.gustavotm7.obd.ObdApp
import io.github.gustavotm7.obd.vehicles.Vehicles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            getSharedPreferences("obd", Context.MODE_PRIVATE).edit().putString("vehicle", Vehicles.GenesisBK2.id).commit()
            super.onCreate()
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
