package io.github.gustavotm7.obd.bt

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.os.Parcel
import androidx.test.core.app.ApplicationProvider
import io.github.gustavotm7.obd.transport.BleTransport
import io.github.gustavotm7.obd.transport.ClassicTransport
import io.github.gustavotm7.obd.transport.LinkState
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Other people's adapters: found and paired inside the app, on old and new Android versions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class BluetoothTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val adapter: BluetoothAdapter = app.getSystemService(BluetoothManager::class.java).adapter

    @Before fun bluetoothIsOn() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(adapter).setEnabled(true)
    }

    private fun deviceClass(major: Int): BluetoothClass = Parcel.obtain().run { writeInt(major); setDataPosition(0); BluetoothClass.CREATOR.createFromParcel(this) }

    private fun device(address: String, name: String?, type: Int = BluetoothDevice.DEVICE_TYPE_CLASSIC, major: Int = BluetoothClass.Device.Major.UNCATEGORIZED) =
        adapter.getRemoteDevice(address).also { d ->
            shadowOf(d).setName(name)
            shadowOf(d).setType(type)
            shadowOf(d).setBluetoothClass(deviceClass(major))
        }

    private fun inRange(d: BluetoothDevice, rssi: Short = -60, action: String = BluetoothDevice.ACTION_FOUND, name: String? = null) {
        app.sendBroadcast(Intent(action).putExtra(BluetoothDevice.EXTRA_DEVICE, d).putExtra(BluetoothDevice.EXTRA_RSSI, rssi).apply { name?.let { putExtra(BluetoothDevice.EXTRA_NAME, it) } })
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun classicAdaptersAreFoundBeforeTheyArePaired() {
        val paired = device("00:00:00:00:00:01", "OBDLink SX").also { shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED) }
        shadowOf(adapter).setBondedDevices(setOf(paired))
        val scanner = BluetoothScanner(app)
        scanner.startScan()
        assertTrue(adapter.isDiscovering)
        assertEquals(null, scanner.error.value)

        inRange(device("00:00:00:00:00:02", "OBDII"))
        inRange(device("00:00:00:00:00:03", "CHX"), rssi = -50) // a name nobody knows, but it does not say what it is
        inRange(device("00:00:00:00:00:04", "Living room TV", major = BluetoothClass.Device.Major.AUDIO_VIDEO))
        inRange(device("00:00:00:00:00:05", "OBDBLE", type = BluetoothDevice.DEVICE_TYPE_LE)) // the other search finds these
        inRange(paired)
        val nameless = device("00:00:00:00:00:06", null)
        inRange(nameless, rssi = -70)
        assertEquals("in range first, unknown names last", listOf("OBDII" to false, "OBDLink SX" to true, "CHX" to false), scanner.devices.value.map { it.name to it.paired })
        inRange(nameless, action = BluetoothDevice.ACTION_NAME_CHANGED, name = "V-LINK")
        assertTrue(scanner.devices.value.any { it.name == "V-LINK" && !it.paired })

        scanner.stopScan()
        assertFalse(adapter.isDiscovering)
        inRange(device("00:00:00:00:00:07", "ELM327"))
        assertFalse("not listening any more", scanner.devices.value.any { it.name == "ELM327" })
        scanner.startScan() // a second search starts over
        assertEquals(listOf("OBDLink SX"), scanner.devices.value.map { it.name })
        scanner.stopScan()
    }

    @Test fun connectingWaitsForTheEndOfTheSearch() = runBlocking {
        val scanner = BluetoothScanner(app)
        suspend fun ms(f: suspend () -> Unit) = System.nanoTime().let { t0 -> f(); (System.nanoTime() - t0) / 1_000_000 }
        assertTrue(ms { scanner.awaitQuiet() } < 200)
        adapter.startDiscovery()
        val waited = async(Dispatchers.IO) { ms { scanner.awaitQuiet() } }
        delay(300)
        adapter.cancelDiscovery()
        assertTrue("${waited.await()} ms", waited.await() in 250L..800L)
        adapter.startDiscovery()
        assertTrue("not for ever", ms { scanner.awaitQuiet() } in 900L..2_000L)
        scanner.stopScan()
        assertFalse(adapter.isDiscovering)
    }

    @Test fun anUnpairedAdapterIsPairedFirst() = runBlocking {
        val d = device("00:00:00:00:00:02", "OBDII")
        for (androidPairs in listOf(true, false)) {
            shadowOf(d).setBondState(BluetoothDevice.BOND_NONE)
            shadowOf(d).setCreatedBond(androidPairs)
            val t = ClassicTransport(adapter, d)
            t.connect()
            assertEquals(LinkState.CONNECTED, t.state.value)
            assertEquals(androidPairs, d.bondState == BluetoothDevice.BOND_BONDED)
            t.close()
        }
    }

    @Test fun cancelEndsAnAttempt() = runBlocking {
        val d = device("00:00:00:00:00:02", "OBDII")
        shadowOf(d).setBondState(BluetoothDevice.BOND_NONE)
        val t = ClassicTransport(adapter, d)
        t.close()
        assertEquals("Cancelled", runCatching { t.connect() }.exceptionOrNull()?.message)
        assertEquals(LinkState.DISCONNECTED, t.state.value)
    }

    /** What Android's PIN dialog does to the device while the app waits. */
    @Test fun waitsForThePin() = runBlocking {
        suspend fun result(vararg states: Int, maxS: Double = 60.0): String? {
            var i = 0
            return runCatching { ClassicTransport.awaitPaired(maxS, startS = 0.3) { states[minOf(i++, states.size - 1)] } }.exceptionOrNull()?.message
        }
        val (none, asking, paired) = listOf(BluetoothDevice.BOND_NONE, BluetoothDevice.BOND_BONDING, BluetoothDevice.BOND_BONDED)
        assertEquals("right PIN", null, result(none, asking, asking, paired))
        assertTrue("wrong PIN or Cancel", result(none, asking, none)!!.contains("usually 1234 or 0000"))
        assertTrue("nobody typed anything", result(asking, maxS = 0.3)!!.contains("no PIN was entered"))
        assertEquals("Android did not ask yet: connecting makes it", null, result(none))
    }

    /** Android 13 changed how a BLE adapter is written to and heard. The way before that is for phones nobody here has. */
    @Test fun bleTalksOnOldAndNewAndroid() = runBlocking {
        fun id(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
        val notify = BluetoothGattCharacteristic(id("fff1"), BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ)
        notify.addDescriptor(BluetoothGattDescriptor(BleTransport.CCCD, BluetoothGattDescriptor.PERMISSION_WRITE))
        val write = BluetoothGattCharacteristic(id("fff2"), BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE)
        val service = BluetoothGattService(id("fff0"), BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { addCharacteristic(notify); addCharacteristic(write) }

        val d = device("00:00:00:00:00:08", "VEEPEAK", type = BluetoothDevice.DEVICE_TYPE_LE)
        val t = BleTransport(app, d)
        val connecting = async(Dispatchers.IO) { t.connect() }
        val gatt = withTimeout(5_000) { while (shadowOf(d).bluetoothGatts.isEmpty()) delay(10); shadowOf(d).bluetoothGatts.first() }
        shadowOf(gatt).addDiscoverableService(service)
        shadowOf(gatt).allowCharacteristicNotification(notify)
        shadowOf(gatt).notifyConnection(d.address)
        withTimeout(10_000) { connecting.await() }
        assertEquals("Service FFF0 · notify FFF1 · write FFF2 (with response)", t.details)

        t.write("ATI\r".toByteArray())
        assertEquals("ATI\r", shadowOf(gatt).latestWrittenBytes.decodeToString())
        val reply = "ELM327 v1.5\r\r>".toByteArray()
        if (Build.VERSION.SDK_INT >= 33) shadowOf(gatt).gattCallback.onCharacteristicChanged(gatt, notify, reply)
        else {
            @Suppress("DEPRECATION") notify.setValue(reply)
            @Suppress("DEPRECATION") shadowOf(gatt).gattCallback.onCharacteristicChanged(gatt, notify)
        }
        assertEquals("ELM327 v1.5\r\r>", withTimeout(2_000) { t.incoming.receive() }.decodeToString())
    }
}
