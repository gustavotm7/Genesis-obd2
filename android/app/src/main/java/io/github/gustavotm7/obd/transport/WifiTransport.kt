package io.github.gustavotm7.obd.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * ELM327 over Wi-Fi: a plain TCP socket, usually 192.168.0.10:35000. Wi-Fi adapters run their
 * own network with no Internet, so Android may prefer mobile data for new sockets; the socket is
 * therefore opened on the Wi-Fi network explicitly when one is connected.
 */
class WifiTransport(
    private val context: Context,
    private val host: String = DEFAULT_HOST,
    private val port: Int = DEFAULT_PORT,
) : Transport {
    override val label: String = "Wi-Fi $host:$port"
    override var details: String = "TCP $host:$port"
        private set

    private val _state = MutableStateFlow(LinkState.IDLE)
    override val state: StateFlow<LinkState> = _state.asStateFlow()
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    @Volatile private var socket: Socket? = null

    private fun wifiNetwork(): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    override suspend fun connect() = withContext(Dispatchers.IO) {
        _state.value = LinkState.CONNECTING
        val net = wifiNetwork()
        val s = try {
            (net?.socketFactory?.createSocket() ?: Socket()).also {
                it.tcpNoDelay = true
                it.connect(InetSocketAddress(host, port), 5000)
            }
        } catch (e: IOException) {
            _state.value = LinkState.DISCONNECTED
            incoming.close()
            throw IOException(
                "Could not reach $host:$port (${e.message}). Join the adapter's Wi-Fi network first" +
                    if (net == null) "; no Wi-Fi network is connected." else ".",
                e,
            )
        }
        details = "TCP $host:$port" + if (net != null) " on Wi-Fi" else ""
        socket = s
        _state.value = LinkState.CONNECTED
        Thread({
            val buf = ByteArray(512)
            try {
                val input = s.getInputStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) incoming.trySend(buf.copyOf(n))
                }
            } catch (_: IOException) {
            }
            _state.value = LinkState.DISCONNECTED
            incoming.close()
        }, "wifi-reader").apply { isDaemon = true; start() }
        Unit
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        val s = socket ?: throw IOException("Not connected")
        s.getOutputStream().write(bytes)
        s.getOutputStream().flush()
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        runCatching { socket?.close() }
        socket = null
        _state.value = LinkState.DISCONNECTED
        incoming.close()
        Unit
    }

    companion object {
        const val DEFAULT_HOST = "192.168.0.10"
        const val DEFAULT_PORT = 35000

        /** "192.168.0.10:35000" or "192.168.0.10" → host and port. Null if it does not parse. */
        fun parse(text: String): Pair<String, Int>? {
            val t = text.trim()
            if (t.isEmpty()) return null
            val host = t.substringBefore(':')
            val port = if (':' in t) t.substringAfter(':').toIntOrNull() ?: return null else DEFAULT_PORT
            if (port !in 1..65535) return null
            if (!Regex("^[A-Za-z0-9.-]+$").matches(host)) return null
            return host to port
        }
    }
}
