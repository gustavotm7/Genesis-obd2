package io.github.gustavotm7.obd.transport

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.StateFlow

/** Link state of one physical (or simulated) connection to the adapter. */
enum class LinkState { IDLE, CONNECTING, CONNECTED, DISCONNECTED }

/**
 * A byte pipe to an ELM327 adapter. Implementations: BLE GATT serial, Bluetooth Classic SPP, demo.
 *
 * Only [io.github.gustavotm7.obd.elm.ElmSession] talks to a transport, so there is never more
 * than one reader or writer.
 */
interface Transport {
    /** Short human label, e.g. "BLE VEEPEAK (AA:BB:..)". */
    val label: String

    /** True for the demo and for replays: nothing read comes from a real car. */
    val simulated: Boolean get() = false

    val state: StateFlow<LinkState>

    /** Raw bytes from the adapter, in arrival order. */
    val incoming: ReceiveChannel<ByteArray>

    /** Extra details found while connecting (e.g. the GATT service and characteristics used). */
    val details: String

    /** Connects; throws with a readable message on failure. */
    suspend fun connect()

    /** Writes bytes; the transport splits them into chunks its link can carry. */
    suspend fun write(bytes: ByteArray)

    suspend fun close()

    /**
     * Asks for a faster, lower-latency link while data streams (BLE: connection priority high),
     * and back to the balanced, power-saving setting when [on] is false. Optional.
     */
    fun setHighThroughput(on: Boolean) {}
}
