package io.github.gustavotm7.obd.can

import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.vehicles.VehicleProfile
import java.io.IOException

/** An ID seen on the bus during discovery. */
data class SeenId(val id: String, val frames: Int, val lastData: String, val dlc: Int)

/** Frames per ID from one capture. */
class Capture(val label: String, val frames: Map<String, List<IntArray>>) {
    val total: Int get() = frames.values.sumOf { it.size }
}

/**
 * Finds which CAN IDs are on the bus and captures their frames for A/B comparison.
 *
 * Discovery has to run unfiltered, which on this Veepeak clone fills the buffer within a few
 * frames, so it runs many short bursts: each ends at BUFFER FULL or after [burstMs], and the IDs
 * are pooled. Capturing then uses one filtered window per ID ([CanMonitor]), which the adapter
 * handles at full rate.
 */
class CanExplorer(
    private val session: ElmSession,
    private val logger: SessionLogger,
    private val profile: VehicleProfile,
    /** Commands that put the adapter back to normal (the detected protocol for "any car"). */
    private val restoreCommands: () -> List<String> = { profile.initCommands },
) {
    private val monitor = CanMonitor(session, logger)

    suspend fun discover(bursts: Int = 25, burstMs: Long = 400, onProgress: (Int) -> Unit = {}): List<SeenId> {
        val seen = LinkedHashMap<String, MutableList<String>>()
        var setupGen = -1L
        repeat(bursts) { n ->
            session.exclusive {
                if (setupGen != session.generation) {
                    // Clear any ATCRA filter (only ATD does that on this clone), then headers on, CAF off.
                    for (c in restoreCommands() + listOf("ATH1", "ATCAF0")) exec(c)
                    setupGen = session.generation
                }
                val lines = LineBuffer { line ->
                    ElmParser.parseFrame(line)?.let { f -> seen.getOrPut(f.id) { mutableListOf() } += f.rawData }
                }
                writeRaw("ATMA\r")
                if (readUntilPrompt(burstMs, lines::feed) == null) {
                    writeRaw("X")
                    if (readUntilPrompt(2500, lines::feed) == null) {
                        writeRaw("X")
                        readUntilPrompt(2500, lines::feed) ?: throw IOException("Adapter did not stop monitoring")
                    }
                }
                lines.flush()
            }
            onProgress(n + 1)
        }
        // Leave the adapter in its normal state.
        session.exclusive { for (c in restoreCommands()) exec(c) }
        monitor.invalidate()
        val result = seen.entries.sortedBy { it.key }.map { (id, data) ->
            SeenId(id, data.size, data.last(), data.last().split(" ").size)
        }
        logger.log(Source.SYS, name = "can_discover", rawHex = result.joinToString(" ") { "${it.id}:${it.frames}" }, value = result.size.toString(), unit = "ids")
        return result
    }

    /** Captures each of [ids] for [perIdMs], one filtered window per ID. */
    suspend fun capture(label: String, ids: List<String>, perIdMs: Long = 1000, onProgress: (Int) -> Unit = {}): Capture {
        val out = LinkedHashMap<String, MutableList<IntArray>>()
        ids.forEachIndexed { n, id ->
            monitor.window(id, perIdMs) { f, _ -> if (f.id == id) out.getOrPut(id) { mutableListOf() } += f.data }
            onProgress(n + 1)
        }
        session.exclusive { for (c in restoreCommands()) exec(c) }
        monitor.invalidate()
        logger.log(Source.SYS, name = "can_capture", rawHex = label, value = out.values.sumOf { it.size }.toString(), unit = "frames")
        return Capture(label, out)
    }

    /** One filtered window on [id], for watching a mapped signal. */
    suspend fun watch(id: String, windowMs: Long, onFrame: (IntArray) -> Unit) {
        monitor.window(id, windowMs) { f, _ -> if (f.id == id) onFrame(f.data) }
    }

    /** Restores the adapter after watching. */
    suspend fun restore() {
        session.exclusive { for (c in restoreCommands()) exec(c) }
        monitor.invalidate()
    }
}
