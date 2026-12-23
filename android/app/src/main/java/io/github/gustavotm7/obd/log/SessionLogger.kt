package io.github.gustavotm7.obd.log

import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** "20261223_142501": the time as used in the names of files the app writes. */
fun fileStamp(ms: Long): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(ms))

/** Where a log row came from. */
object Source {
    const val SYS = "SYS"   // app and connection events
    const val TX = "TX"     // bytes written to the adapter
    const val ELM = "ELM"   // a command and the adapter's full reply
    const val RX = "RX"     // adapter output outside a command (drain, stray data)
    const val TERM = "TERM" // terminal decisions (blocked, confirmed)
    const val CAN = "CAN"   // a monitored CAN frame
    const val CALC = "CALC" // values computed by the app (wheel speeds)
    const val ALARM = "ALARM"
    const val REPORT = "REPORT"
    const val FAULT = "FAULT" // wheel fault onsets and their 2 s snapshot
    const val DIAG = "DIAG"   // module code reads and clears
    const val GPS = "GPS"     // a GPS fix: raw = lat;lon;bearing;accuracy;elapsed_ms, value = speed
    const val LAP = "LAP"     // lap timer events
}

/**
 * One CSV file per app session, created when the app starts and used until it closes:
 * `OBD_<vehicle>_<YYYYMMDD_HHMMSS>.csv` with columns
 * `timestamp_ms, source, id, name, raw_hex, value, unit`.
 *
 * Writes go through one background thread, so callers on any thread never block on disk.
 */
class SessionLogger(dir: File, vehicleId: String, now: Date = Date()) {
    val file: File
    private val writer: BufferedWriter
    private val io = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "session-log").apply { isDaemon = true }
    }
    private val rows = AtomicLong(0)

    val rowCount: Long get() = rows.get()

    init {
        dir.mkdirs()
        file = File(dir, fileName(vehicleId, now))
        writer = file.bufferedWriter()
        writer.write(HEADER)
        writer.newLine()
        writer.flush()
        io.scheduleWithFixedDelay({ runCatching { writer.flush() } }, 1, 1, TimeUnit.SECONDS)
    }

    fun log(
        source: String,
        id: String = "",
        name: String = "",
        rawHex: String = "",
        value: String = "",
        unit: String = "",
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val line = formatRow(timestampMs, source, id, name, rawHex, value, unit)
        rows.incrementAndGet()
        io.execute { runCatching { writer.write(line); writer.newLine() } }
    }

    /** Writes everything queued so far to disk; call before sharing the file. */
    fun flush() {
        runCatching { io.submit { writer.flush() }.get(2, TimeUnit.SECONDS) }
    }

    fun close() {
        flush()
        io.execute { runCatching { writer.close() } }
        io.shutdown()
    }

    companion object {
        const val HEADER = "timestamp_ms,source,id,name,raw_hex,value,unit"

        fun fileName(vehicleId: String, now: Date): String {
            val stamp = fileStamp(now.time)
            val safe = vehicleId.filter { it.isLetterOrDigit() }.ifEmpty { "Unknown" }
            return "OBD_${safe}_$stamp.csv"
        }

        fun formatRow(
            timestampMs: Long, source: String, id: String, name: String,
            rawHex: String, value: String, unit: String,
        ): String = listOf(timestampMs.toString(), source, id, name, rawHex, value, unit)
            .joinToString(",") { csv(it) }

        /** RFC 4180 quoting; line breaks inside a field become visible "\r" / "\n". */
        fun csv(field: String): String {
            val f = field.replace("\r", "\\r").replace("\n", "\\n")
            return if (f.any { it == ',' || it == '"' }) "\"" + f.replace("\"", "\"\"") + "\"" else f
        }
    }
}
