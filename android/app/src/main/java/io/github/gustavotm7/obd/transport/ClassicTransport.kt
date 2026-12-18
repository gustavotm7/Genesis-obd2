package io.github.gustavotm7.obd.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/** ELM327 over Bluetooth Classic RFCOMM (Serial Port Profile). The device must be paired first. */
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
    private var reader: Thread? = null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        _state.value = LinkState.CONNECTING
        runCatching { adapter.cancelDiscovery() }
        val s = try {
            device.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
        } catch (first: IOException) {
            // Some clones only accept an insecure socket.
            try {
                device.createInsecureRfcommSocketToServiceRecord(SPP).also { it.connect() }
            } catch (e: IOException) {
                _state.value = LinkState.DISCONNECTED
                incoming.close()
                throw IOException("SPP connect failed: ${first.message}", e)
            }
        }
        socket = s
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

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        val s = socket ?: throw IOException("Not connected")
        s.outputStream.write(bytes)
        s.outputStream.flush()
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        runCatching { socket?.close() }
        socket = null
        _state.value = LinkState.DISCONNECTED
        incoming.close()
        Unit
    }

    companion object {
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
