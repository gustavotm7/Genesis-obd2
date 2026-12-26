package io.github.gustavotm7.obd.can

import io.github.gustavotm7.obd.elm.CanFrame
import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import java.io.IOException

/** Splits adapter text into lines; the '>' prompt and blank lines are dropped. */
class LineBuffer(private val onLine: (String) -> Unit) {
    private val sb = StringBuilder()

    fun feed(text: String) {
        for (c in text) {
            when (c) {
                '\r', '\n' -> emit()
                '>' -> Unit
                else -> sb.append(c)
            }
        }
    }

    fun flush() = emit()

    private fun emit() {
        val l = sb.toString().trim()
        sb.setLength(0)
        if (l.isNotEmpty()) onLine(l)
    }
}

/** How one ATMA window ended. */
data class WindowResult(
    val frames: Int,
    /** True if the adapter ended the window itself (BUFFER FULL, STOPPED, error). */
    val endedByAdapter: Boolean,
    val bufferFull: Boolean,
    /** Lines that were not frames, e.g. "BUFFER FULL" or "STOPPED". */
    val otherLines: List<String>,
)

/**
 * Monitors one CAN ID with ATMA, in short windows so the adapter's buffer never overflows and
 * other commands can run in between. Per the Veepeak's quirks:
 * - always filter to one ID (ATCRA); unfiltered ATMA hits BUFFER FULL within a few frames;
 * - stop with a single character and no CR (see [ElmSession.AdapterLink.monitor]);
 * - if the adapter ends a window by itself (BUFFER FULL / STOPPED), the next window just restarts.
 */
class CanMonitor(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var setupGeneration = -1L
    private var setupId: String? = null

    /**
     * Runs one window of [windowMs]. [onFrame] gets every frame with the monotonic arrival time in
     * ms. [id] may end in X to hear a group of IDs (7DX), where the adapter can do that; [stop] ends
     * a long window early. Throws [IOException] if the adapter stops answering or the link drops.
     */
    suspend fun window(id: String, windowMs: Long, stop: () -> Boolean = { false }, onFrame: (CanFrame, Long) -> Unit): WindowResult =
        session.exclusive {
            if (setupGeneration != session.generation || setupId != id) {
                for (c in listOf("ATH1", "ATCAF0", "ATCRA$id")) {
                    val r = exec(c)
                    if (!r.isOk) throw IOException("Monitor setup failed: $c → ${r.text.ifEmpty { r.error?.text ?: "no reply" }}")
                }
                setupGeneration = session.generation
                setupId = id
            }

            var frames = 0
            val other = mutableListOf<String>()
            val lines = LineBuffer { line ->
                val f = ElmParser.parseFrame(line)
                // A damaged line can look like a frame with another ID.
                if (f != null && f.id.length == id.length && f.id.indices.all { id[it] == 'X' || id[it] == f.id[it] }) {
                    frames++
                    logger.log(Source.CAN, id = f.id, name = "frame", rawHex = f.rawData)
                    onFrame(f, clock())
                } else if (f == null) {
                    other += line
                }
            }

            val ended = monitor(windowMs, stop, lines::feed)
            lines.flush()
            val bufferFull = other.any { it.contains("BUFFER FULL", ignoreCase = true) }
            logger.log(
                Source.ELM, name = "ATMA $id",
                rawHex = if (other.isEmpty()) "" else other.joinToString(" | "),
                value = frames.toString(), unit = "frames",
            )
            if (other.any { it == "?" }) throw IOException("Adapter rejected ATMA")
            WindowResult(frames, ended, bufferFull, other)
        }

    /** Forget the filter setup, e.g. after the adapter was re-initialised. */
    fun invalidate() {
        setupGeneration = -1
    }
}
