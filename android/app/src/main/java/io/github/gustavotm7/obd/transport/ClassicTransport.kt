package io.github.gustavotm7.obd.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** ELM327 over Bluetooth Classic RFCOMM (Serial Port Profile). An adapter that is not paired yet is paired first: Android asks for its PIN. */
@SuppressLint("MissingPermission")
class ClassicTransport(
    private val adapter: BluetoothAdapter,
    private val device: BluetoothDevice,
) : Transport {

    override val label: String = "SPP ${device.name ?: "device"} (${device.address})"
    override val details: String = "RFCOMM serial port 00001101"

    private val _state = MutableStateFlow(LinkState.IDLE)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var closed = false
    private var reader: Thread? = null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        _state.value = LinkState.CONNECTING
        val s = try {
            runCatching { adapter.cancelDiscovery() }
            if (device.bondState != BluetoothDevice.BOND_BONDED && device.createBond()) awaitPaired { if (closed) throw IOException(CANCELLED) else device.bondState }
            try {
                open(device.createRfcommSocketToServiceRecord(SPP))
            } catch (first: IOException) {
                if (closed) throw first
                // Some clones only accept an insecure socket.
                try {
                    open(device.createInsecureRfcommSocketToServiceRecord(SPP))
                } catch (e: IOException) {
                    throw IOException("SPP connect failed: ${first.message}", e)
                }
            }
        } catch (e: IOException) {
            _state.value = LinkState.DISCONNECTED
            incoming.close()
            throw e
        }
        _state.value = LinkState.CONNECTED
        reader = Thread({
            val buf = ByteArray(512)
            try {
                val input = s.inputStream
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) incoming.trySend(buf.copyOf(n))
                }
            } catch (_: IOException) {
            }
            _state.value = LinkState.DISCONNECTED
            incoming.close()
        }, "spp-reader").apply { isDaemon = true; start() }
    }

    /** Known from the start, so that [close] also ends a connection that is still being made. */
    private fun open(s: BluetoothSocket): BluetoothSocket {
        socket = s
        if (closed) throw IOException(CANCELLED)
        try {
            s.connect()
        } catch (e: IOException) {
            runCatching { s.close() }
            throw e
        }
        return s
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        val s = socket ?: throw IOException("Not connected")
        s.outputStream.write(bytes)
        s.outputStream.flush()
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        closed = true
        runCatching { socket?.close() }
        socket = null
        _state.value = LinkState.DISCONNECTED
        incoming.close()
        Unit
    }

    companion object {
        private const val CANCELLED = "Cancelled"
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /**
         * Waits while Android asks the person for the PIN. Returns when the device is paired, or when
         * Android never began to ask: connecting makes it ask as well.
         */
        suspend fun awaitPaired(maxS: Double = 60.0, startS: Double = 5.0, bondState: () -> Int) {
            val start = System.nanoTime()
            var asked = false
            while (true) {
                val s = (System.nanoTime() - start) / 1e9
                when (bondState()) {
                    BluetoothDevice.BOND_BONDED -> return
                    BluetoothDevice.BOND_BONDING -> asked = true
                    else -> if (asked) throw IOException("Not paired. The adapter's PIN is usually 1234 or 0000.") else if (s > startS) return
                }
                if (s > maxS) throw IOException("Not paired: no PIN was entered.")
                delay(100)
            }
        }
    }
}
