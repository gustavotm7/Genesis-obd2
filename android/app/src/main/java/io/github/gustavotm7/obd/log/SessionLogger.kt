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
 * One CSV file per app session, created when the app starts and used until it closes, or until
 * another car is connected:
 * `OBD_<vehicle>_<YYYYMMDD_HHMMSS>.csv` with columns
 * `timestamp_ms, source, id, name, raw_hex, value, unit`.
 *
 * Writes go through one background thread, so callers on any thread never block on disk.
 */
class SessionLogger(dir: File, vehicleId: String, now: Date = Date()) {
    @Volatile var file: File
        private set
    private var writer: BufferedWriter
    private val io = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "session-log").apply { isDaemon = true }
    }
    private val rows = AtomicLong(0)

    val rowCount: Long get() = rows.get()

    init {
        dir.mkdirs()
        file = File(dir, fileName(vehicleId, now))
        writer = open(file)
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

    private fun open(f: File) = f.bufferedWriter().apply { write(HEADER); newLine(); flush() }

    /**
     * It is known now which car this is. If the file is only about that car ([sameFile]) it gets the
     * car's name. Otherwise a new one starts, with the rows of this connection: they are about the new car.
     */
    fun vehicle(id: String, sameFile: Boolean) {
        runCatching {
            io.submit {
                writer.flush()
                val old = file
                val time = if (sameFile) old.name.removePrefix("OBD_").substringAfter("_") else "${fileStamp(System.currentTimeMillis())}.csv"
                val f = File(old.parentFile, "OBD_${safe(id)}_$time")
                if (sameFile) {
                    if (old.renameTo(f)) file = f
                } else {
                    val rows = old.readLines().drop(1)
                    val next = open(f)
                    rows.drop(rows.indexOfLast { it.contains(",${Source.SYS},,connect,") }.coerceAtLeast(0)).forEach { next.write(it); next.newLine() }
                    writer.close()
                    writer = next
                    file = f
                }
            }.get(5, TimeUnit.SECONDS)
        }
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
            return "OBD_${safe(vehicleId)}_${fileStamp(now.time)}.csv"
        }

        private fun safe(vehicleId: String) = vehicleId.filter { it.isLetterOrDigit() }.ifEmpty { "Unknown" }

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
