package io.github.gustavotm7.obd.ui

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Build
import io.github.gustavotm7.obd.transport.DemoCar
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Somebody else's phone: the first minutes with the app on the oldest Android it installs on, and on the newest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 37], qualifiers = "w360dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidVersionsTest : ScreenRig() {
    /** The adapter shows up in the app, also a classic one that was never paired in Android's settings. */
    @Test fun findsAnUnpairedAdapter() {
        val app = rule.activity.application
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(adapter).setEnabled(true)
        shows("Start here")
        tap("Connect")
        shows("Looking for adapters")
        val obd = adapter.getRemoteDevice("00:1D:A5:68:98:8B").also { shadowOf(it).setName("OBDII"); shadowOf(it).setType(BluetoothDevice.DEVICE_TYPE_CLASSIC) }
        app.sendBroadcast(Intent(BluetoothDevice.ACTION_FOUND).putExtra(BluetoothDevice.EXTRA_DEVICE, obd).putExtra(BluetoothDevice.EXTRA_RSSI, (-58).toShort()))
        rule.waitUntil(10_000) { has("OBDII") && has("Asks for a PIN") }
        shot("v-connect-${Build.VERSION.SDK_INT}")
    }

    @Test fun firstMinutes() {
        connected(DemoCar.HONDA_29BIT)
        shows("P0301")
        tap("Car details")
        shows("Honda")
        tap("‹ Car")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        shows("Codes were cleared recently")
        tap("‹ Car")

        tap("Live")
        tap("Large")
        rule.waitUntil(20_000) { vm.live.state.value.values.isNotEmpty() }

        vm.workflows.timeScale = 0.05
        tap("Tools")
        tap("Fuel trims")
        rule.waitUntil(60_000) { vm.workflows.running.value?.workflow?.state?.value?.findings != null }
        rule.waitForIdle()
        tap("Done")
        for (t in Tools.all.mapNotNull { it.page }) { rule.runOnUiThread { vm.openTool(t) }; rule.waitForIdle() }
        rule.runOnUiThread { vm.closeTool() }

        tap("Logs")
        tap("Demo", whole = false)
        shows("Units")
    }
}
