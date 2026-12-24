package io.github.gustavotm7.obd.bt

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** A device in the picker. */
data class FoundDevice(
    val address: String,
    val name: String,
    val rssi: Int?,
    val kind: Kind,
    /** False: Android will ask for the PIN of a classic adapter. BLE and Wi-Fi need none. */
    val paired: Boolean = true,
) {
    enum class Kind(val short: String) { BLE("BLE"), CLASSIC("SPP"), WIFI("Wi-Fi") }

    /** Names the Veepeak and similar adapters advertise. */
    val looksLikeObd: Boolean
        get() = OBD_NAME.containsMatchIn(name)

    companion object {
        private val OBD_NAME = Regex("veepeak|obd|elm|vlink|v-link|vgate|icar|konnwei|viecar|carista|lelink|unicarscan|kiwi", RegexOption.IGNORE_CASE)
    }
}

object BtPermissions {
    /** Runtime permissions needed to scan and connect on this Android version. */
    val required: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun granted(context: Context): Boolean = required.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
}

/** Looks for adapters: BLE ones, and classic ones, paired or not. */
@SuppressLint("MissingPermission")
class BluetoothScanner(private val context: Context) {
    val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter

    private val _devices = MutableStateFlow<List<FoundDevice>>(emptyList())
    val devices: StateFlow<List<FoundDevice>> = _devices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val found = LinkedHashMap<String, FoundDevice>()

    val isEnabled: Boolean get() = adapter?.isEnabled == true

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = add(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::add)
        override fun onScanFailed(errorCode: Int) {
            _error.value = "BLE scan failed (code $errorCode)"
            _scanning.value = false
        }
    }

    /** Classic devices in range that were never paired. Their name can come later than they do. */
    private val classic = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (d.type == BluetoothDevice.DEVICE_TYPE_LE || d.bondState == BluetoothDevice.BOND_BONDED) return
            val name = i.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: d.name ?: return
            synchronized(found) {
                val key = d.address + SPP
                val rssi = i.getShortExtra(BluetoothDevice.EXTRA_RSSI, NO_RSSI).takeIf { it != NO_RSSI }?.toInt() ?: found[key]?.rssi
                val f = FoundDevice(d.address, name, rssi, FoundDevice.Kind.CLASSIC, paired = false)
                // Phones, televisions and headphones say what they are; an adapter does not.
                if (!f.looksLikeObd && d.bluetoothClass?.majorDeviceClass !in UNKNOWN_CLASS) return
                found[key] = f
                publish()
            }
        }
    }
    private var listening = false

    private fun add(r: ScanResult) {
        val name = r.scanRecord?.deviceName ?: r.device.name ?: return // unnamed beacons are noise
        synchronized(found) {
            found[r.device.address] = FoundDevice(r.device.address, name, r.rssi, FoundDevice.Kind.BLE)
            publish()
        }
    }

    private fun publish() {
        _devices.value = found.values.sortedWith(
            compareByDescending<FoundDevice> { it.looksLikeObd }
                .thenBy { it.kind }
                .thenByDescending { it.rssi ?: -200 },
        )
    }

    fun startScan() {
        val a = adapter ?: run { _error.value = "This phone has no Bluetooth"; return }
        val scanner = a.bluetoothLeScanner ?: run { _error.value = "Turn Bluetooth on"; return }
        _error.value = null
        synchronized(found) {
            found.clear()
            addPaired()
            publish()
            if (!listening) {
                // Sent by Android's Bluetooth process, which counts as another app: the receiver has to be exported.
                val filter = IntentFilter(BluetoothDevice.ACTION_FOUND).apply { addAction(BluetoothDevice.ACTION_NAME_CHANGED) }
                ContextCompat.registerReceiver(context, classic, filter, ContextCompat.RECEIVER_EXPORTED)
                listening = true
            }
        }
        runCatching { a.startDiscovery() }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        runCatching { scanner.startScan(null, settings, callback) }
            .onSuccess { _scanning.value = true }
            .onFailure { _error.value = "Could not start scan: ${it.message}" }
    }

    /** The search for classic adapters ends a moment after [stopScan]. Connecting before that is slow, or fails. */
    suspend fun awaitQuiet() {
        withTimeoutOrNull(1_000) { while (runCatching { adapter?.isDiscovering }.getOrNull() == true) delay(50) }
    }

    fun stopScan() {
        synchronized(found) {
            if (listening) context.unregisterReceiver(classic)
            listening = false
        }
        runCatching { if (adapter?.isDiscovering == true) adapter.cancelDiscovery() }
        if (!_scanning.value) return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        _scanning.value = false
    }

    /** Paired Classic devices, for SPP. Call with the lock on [found] held. */
    private fun addPaired() {
        val bonded = runCatching { adapter?.bondedDevices }.getOrNull() ?: return
        for (d in bonded) {
            if (d.type == BluetoothDevice.DEVICE_TYPE_LE) continue
            found[d.address + SPP] = FoundDevice(d.address, d.name ?: d.address, null, FoundDevice.Kind.CLASSIC)
        }
    }

    fun remoteDevice(address: String): BluetoothDevice? = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()

    private companion object {
        /** Some adapters answer both ways, and are listed twice. */
        const val SPP = "/spp"
        const val NO_RSSI = Short.MIN_VALUE
        val UNKNOWN_CLASS = setOf(BluetoothClass.Device.Major.UNCATEGORIZED, BluetoothClass.Device.Major.MISC)
    }
}
