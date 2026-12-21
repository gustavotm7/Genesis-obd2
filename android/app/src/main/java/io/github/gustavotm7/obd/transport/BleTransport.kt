package io.github.gustavotm7.obd.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/**
 * ELM327 over a BLE "serial" GATT service. The service is found at runtime: the first service
 * with one notify (or indicate) characteristic and one write characteristic. On the Veepeak that
 * is normally FFF0 with FFF1 (notify) and FFF2 (write), which is tried first.
 *
 * Writes are split into chunks of at most 20 bytes and sent one at a time, since Android allows
 * only one GATT operation in flight.
 */
@SuppressLint("MissingPermission") // the UI asks for BLUETOOTH_CONNECT before creating this
class BleTransport(
    private val context: Context,
    private val device: BluetoothDevice,
) : Transport {

    override val label: String = "BLE ${device.name ?: "device"} (${device.address})"

    private val _state = MutableStateFlow(LinkState.IDLE)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    @Volatile override var details: String = ""
        private set

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT

    private val opLock = Mutex()
    @Volatile private var connected: CompletableDeferred<Unit>? = null
    @Volatile private var discovered: CompletableDeferred<Int>? = null
    @Volatile private var pendingOp: CompletableDeferred<Int>? = null
    @Volatile private var linkUp = false

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected?.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val err = IOException("GATT disconnected (status $status)")
                connected?.completeExceptionally(err)
                discovered?.completeExceptionally(err)
                pendingOp?.completeExceptionally(err)
                g.close()
                if (gatt === g) gatt = null
                // While still connecting, connect() decides whether to retry; only a link that
                // was up is reported as lost.
                if (linkUp) {
                    linkUp = false
                    _state.value = LinkState.DISCONNECTED
                    incoming.close()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            discovered?.complete(status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pendingOp?.complete(status)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pendingOp?.complete(status)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            pendingOp?.complete(status)
        }

        // Android 13+: the value comes as a parameter.
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(value.copyOf())
        }

        // Android 12 and older.
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                c.value?.let { incoming.trySend(it.copyOf()) }
            }
        }
    }

    override suspend fun connect() {
        _state.value = LinkState.CONNECTING
        var lastError: Exception? = null
        // Status 133 on the first attempt is common on Android; one retry usually fixes it.
        repeat(2) { attempt ->
            try {
                connectOnce()
                linkUp = true
                _state.value = LinkState.CONNECTED
                return
            } catch (e: Exception) {
                lastError = e
                gatt?.let { runCatching { it.disconnect(); it.close() } }
                gatt = null
                if (attempt == 0) delay(600)
            }
        }
        _state.value = LinkState.DISCONNECTED
        incoming.close()
        throw IOException(lastError?.message ?: "BLE connect failed", lastError)
    }

    private suspend fun connectOnce() {
        val conn = CompletableDeferred<Unit>().also { connected = it }
        @Suppress("DEPRECATION") // the replacement needs API 37; minSdk is 26
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("connectGatt returned null")
        gatt = g
        withTimeoutOrNull(12_000) { conn.await() } ?: throw IOException("Timed out connecting to ${device.address}")

        // Bigger MTU is optional; the 20-byte chunking works either way.
        opLock.withLock { gattOp(3000, required = false) { g.requestMtu(64) } }

        val disc = CompletableDeferred<Int>().also { discovered = it }
        if (!g.discoverServices()) throw IOException("Service discovery did not start")
        val st = withTimeoutOrNull(10_000) { disc.await() } ?: throw IOException("Service discovery timed out")
        if (st != BluetoothGatt.GATT_SUCCESS) throw IOException("Service discovery failed (status $st)")

        val pick = pickSerial(g.services) ?: throw IOException(
            "No serial service found. Services: " + g.services.joinToString { short(it.uuid) },
        )
        val (svc, notify, write) = pick
        writeChar = write
        writeType = if (write.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        enableNotify(g, notify)
        details = "Service ${short(svc.uuid)} · notify ${short(notify.uuid)} · write ${short(write.uuid)}" +
            if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) " (no response)" else " (with response)"
    }

    private suspend fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
        if (!g.setCharacteristicNotification(c, true)) throw IOException("Could not enable notifications")
        val cccd = c.getDescriptor(CCCD) ?: return // some clones notify without a CCCD
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        opLock.withLock {
            gattOp(3000, required = true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = value
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
            }
        }
    }

    override suspend fun write(bytes: ByteArray) {
        val g = gatt ?: throw IOException("Not connected")
        val c = writeChar ?: throw IOException("Not connected")
        opLock.withLock {
            var i = 0
            while (i < bytes.size) {
                val chunk = bytes.copyOfRange(i, minOf(i + CHUNK, bytes.size))
                writeChunk(g, c, chunk)
                i += chunk.size
            }
        }
    }

    private suspend fun writeChunk(g: BluetoothGatt, c: BluetoothGattCharacteristic, chunk: ByteArray) {
        // A write with no response still gets onCharacteristicWrite on Android once it is queued;
        // if that never comes, carry on after a short wait instead of failing.
        val noResponse = writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        gattOp(if (noResponse) 500 else 3000, required = !noResponse) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, chunk, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = writeType
                @Suppress("DEPRECATION")
                c.value = chunk
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }
    }

    /**
     * Starts one GATT operation and waits for its callback. Retries the start a few times when the
     * stack reports busy. Must be called with [opLock] held.
     */
    private suspend fun gattOp(timeoutMs: Long, required: Boolean, start: () -> Boolean) {
        val done = CompletableDeferred<Int>()
        pendingOp = done
        var started = false
        for (i in 0 until 10) {
            if (start()) { started = true; break }
            delay(15)
        }
        if (!started) {
            pendingOp = null
            if (required) throw IOException("GATT operation could not start") else return
        }
        val status = withTimeoutOrNull(timeoutMs) { done.await() }
        pendingOp = null
        if (required) {
            if (status == null) throw IOException("GATT operation timed out")
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("GATT operation failed (status $status)")
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    override fun setHighThroughput(on: Boolean) {
        val g = gatt ?: return
        val priority = if (on) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        // Asynchronous; the phone may grant a different interval. Not every stack accepts it.
        runCatching { g.requestConnectionPriority(priority) }
    }

    override suspend fun close() {
        val g = gatt
        if (g != null) {
            runCatching { g.disconnect() }
            // Wait briefly for the disconnect callback, then close regardless.
            withTimeoutOrNull(1500) { state.first { it == LinkState.DISCONNECTED } }
            runCatching { g.close() }
            gatt = null
        }
        linkUp = false
        _state.value = LinkState.DISCONNECTED
        incoming.close()
    }

    companion object {
        const val CHUNK = 20
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val FFF0 = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        private val SKIP = setOf(0x1800, 0x1801, 0x180A, 0x180F) // GAP, GATT, device info, battery

        private fun short(u: UUID): String {
            val s = u.toString()
            return if (s.endsWith("-0000-1000-8000-00805f9b34fb")) s.substring(4, 8).uppercase() else s
        }

        private fun isStandard(u: UUID): Int? {
            val s = u.toString()
            return if (s.endsWith("-0000-1000-8000-00805f9b34fb")) s.substring(4, 8).toInt(16) else null
        }

        /** Chooses the (service, notify, write) triple; FFF0 first, then any other custom service. */
        fun pickSerial(services: List<BluetoothGattService>): Triple<BluetoothGattService, BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
            val ordered = services.sortedBy { if (it.uuid == FFF0) 0 else 1 }
            for (s in ordered) {
                if (isStandard(s.uuid) in SKIP) continue
                val chars = s.characteristics
                val notify = chars.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                } ?: continue
                val write = chars.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                } ?: continue
                return Triple(s, notify, write)
            }
            return null
        }
    }
}
