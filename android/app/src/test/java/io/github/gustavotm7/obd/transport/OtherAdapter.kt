package io.github.gustavotm7.obd.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * [demo] with an adapter that works, but is another one: it [lacks] some commands and answers them with
 * "?", or it [prints] its replies in another way.
 */
class OtherAdapter(private val demo: DemoTransport, private val lacks: Regex? = null, private val prints: (String) -> String = { it }) : Transport by demo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    /** Without ATCRA an ELM327 hears the OBD-II replies only: 7E8 to 7EF, or 18DAF1xx. */
    private val hearsAll = lacks == null || !lacks.matches("ATCRA7D9")
    private val line = StringBuilder()

    override suspend fun connect() {
        demo.connect()
        scope.launch {
            val reply = StringBuilder()
            for (piece in demo.incoming) {
                reply.append(String(piece, Charsets.ISO_8859_1))
                while (true) {
                    val end = reply.indexOf(">")
                    if (end < 0) break
                    send(prints(heard(reply.substring(0, end))) + ">")
                    reply.delete(0, end + 1)
                }
            }
            incoming.close()
        }
    }

    private fun heard(text: String): String {
        if (hearsAll) return text
        val lines = text.split("\r")
        val left = lines.filterNot { Regex("^[0-7][0-9A-F]{2} [0-9A-F]{2}.*").matches(it) && !it.startsWith("7E") }
        return if (left.size == lines.size || left.any { it.isNotBlank() }) left.joinToString("\r") else "NO DATA\r\r"
    }

    private suspend fun send(text: String) = text.chunked(20).forEach { incoming.send(it.toByteArray(Charsets.ISO_8859_1)) }

    override suspend fun write(bytes: ByteArray) {
        for (c in String(bytes, Charsets.ISO_8859_1)) {
            if (c != '\r') { line.append(c); if (c == 'X' && line.length == 1) { demo.write("X".toByteArray()); line.clear() }; continue }
            val cmd = line.toString()
            line.clear()
            if (lacks?.matches(cmd.filterNot(Char::isWhitespace).uppercase()) == true) send("?\r\r>") else demo.write((cmd + "\r").toByteArray())
        }
    }

    override suspend fun close() {
        scope.cancel()
        demo.close()
        incoming.close()
    }
}
