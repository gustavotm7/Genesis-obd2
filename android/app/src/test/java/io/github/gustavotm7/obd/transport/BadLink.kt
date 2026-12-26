package io.github.gustavotm7.obd.transport

import java.util.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a cheap adapter or a weak link does to a reply. */
enum class Fault {
    /** One Bluetooth notification (20 characters) never arrives. */
    LOST_PIECE,

    /** One character is lost between the two chips in the adapter. */
    LOST_CHARACTER,

    /** One line of the reply is missing. */
    LOST_LINE,

    /** A notification arrives twice. */
    DOUBLE_PIECE,

    /** The adapter prints one of its errors instead of the reply, or behind the data. */
    ERROR_TEXT,

    /** One character of the command is lost on its way to the adapter. */
    LOST_IN_COMMAND,

    /** The supply voltage dips: the adapter starts again and forgets every setting. */
    RESTART,

    /** The reply comes after the app has given up waiting. */
    LATE,

    /** The prompt that ends the reply is lost. */
    LOST_PROMPT,
}

/** [demo] behind an adapter that does [fault] to one reply in [oneIn]. The same [seed] does the same again. */
class BadLink(private val demo: DemoTransport, private val fault: Fault, private val oneIn: Int, seed: Long) : Transport by demo {
    private val random = Random(seed)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    /** How often it happened. */
    @Volatile var count = 0
        private set

    /** The adapter works well from now on. */
    @Volatile var healed = false

    /** A command was sent without its CR: the echo is wanted before the prompt. */
    @Volatile private var typing = false

    private fun hit() = !healed && random.nextInt(oneIn) == 0

    override suspend fun connect() {
        demo.connect()
        scope.launch {
            val reply = StringBuilder()
            for (piece in demo.incoming) {
                reply.append(String(piece, Charsets.ISO_8859_1))
                if (typing && '>' !in reply) {
                    incoming.send(reply.toString().toByteArray(Charsets.ISO_8859_1))
                    reply.setLength(0)
                }
                while (true) {
                    val end = reply.indexOf(">")
                    if (end < 0) break
                    pass(reply.substring(0, end + 1))
                    reply.delete(0, end + 1)
                }
            }
            incoming.close()
        }
    }

    private suspend fun pass(text: String) {
        val pieces = text.chunked(20).toMutableList()
        val hit = fault != Fault.LOST_IN_COMMAND && fault != Fault.RESTART && hit()
        if (hit) {
            count++
            when (fault) {
                Fault.LOST_PIECE -> if (pieces.size > 1) pieces.removeAt(random.nextInt(pieces.size - 1)) else pieces[0] = ">"
                Fault.DOUBLE_PIECE -> random.nextInt(pieces.size).let { if ('>' !in pieces[it]) pieces.add(it, pieces[it]) }
                Fault.LOST_CHARACTER -> return send(random.nextInt(maxOf(1, text.length - 1)).let { text.removeRange(it, minOf(it + 1, text.length - 1)) })
                Fault.LOST_LINE -> {
                    val lines = text.dropLast(1).split("\r").toMutableList()
                    val full = lines.indices.filter { lines[it].isNotBlank() }
                    if (full.isNotEmpty()) lines.removeAt(full[random.nextInt(full.size)])
                    return send(lines.joinToString("\r") + ">")
                }
                Fault.ERROR_TEXT -> {
                    val error = ERRORS[random.nextInt(ERRORS.size)]
                    return send(if (error.startsWith("<")) text.trimEnd('>', '\r') + " $error\r\r>" else "$error\r\r>")
                }
                Fault.LATE -> delay(5_300)
                Fault.LOST_PROMPT -> return send(text.dropLast(1))
                Fault.LOST_IN_COMMAND, Fault.RESTART -> Unit
            }
        }
        pieces.forEach { incoming.send(it.toByteArray(Charsets.ISO_8859_1)) }
    }

    private suspend fun send(text: String) = text.chunked(20).forEach { incoming.send(it.toByteArray(Charsets.ISO_8859_1)) }

    override suspend fun write(bytes: ByteArray) {
        val text = String(bytes, Charsets.ISO_8859_1)
        typing = text.length > 1 && '\r' !in text
        val hit = (fault == Fault.LOST_IN_COMMAND || fault == Fault.RESTART) && text.length > 1 && hit()
        if (hit) count++
        if (hit && fault == Fault.RESTART) return demo.restart()
        demo.write(
            when {
                !hit -> bytes
                else -> random.nextInt(text.length - 1).let { text.removeRange(it, it + 1) }.toByteArray(Charsets.ISO_8859_1)
            },
        )
    }

    override suspend fun close() {
        scope.cancel()
        demo.close()
        incoming.close()
    }

    companion object {
        /** From the ELM327 data sheet and what clones print. */
        val ERRORS = listOf(
            "CAN ERROR", "BUS BUSY", "BUS ERROR", "BUFFER FULL", "FB ERROR", "STOPPED", "UNABLE TO CONNECT", "ERR94", "LP ALERT", "?",
            "DATA ERROR", "<DATA ERROR", "<RX ERROR",
        )
    }
}
