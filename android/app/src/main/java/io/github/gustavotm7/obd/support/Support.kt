package io.github.gustavotm7.obd.support

import android.content.Context
import android.os.Build
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.elm.AdapterInfo
import io.github.gustavotm7.obd.log.fileStamp
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Keeps the details of a crash on the phone, and builds a problem report to share. Nothing is ever
 * sent by itself: the user sees the text and picks where it goes.
 */
class Support(context: Context) {
    private val crashFile = File(context.filesDir, "last_crash.txt")
    private val outDir = File(context.cacheDir, "reports")

    /** Saves a crash to a file, then lets Android handle it as usual. */
    fun install() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { saveCrash(e, System.currentTimeMillis()) }
            before?.uncaughtException(thread, e)
        }
    }

    fun saveCrash(e: Throwable, nowMs: Long) {
        val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
        crashFile.writeText("${fileStamp(nowMs)} · version ${BuildConfig.VERSION_NAME}\n${trace.take(MAX_TRACE)}")
    }

    /** The last crash that was not yet dealt with. */
    val crash: String? get() = runCatching { crashFile.takeIf { it.exists() }?.readText() }.getOrNull()

    fun forgetCrash() {
        crashFile.delete()
    }

    /** Writes the report: what happened, the phone, the adapter, and the end of the session log. */
    fun writeReport(what: String, profile: String, protocol: String?, adapter: AdapterInfo?, log: File, nowMs: Long = System.currentTimeMillis()): File {
        outDir.mkdirs()
        val text = buildString {
            appendLine("OBD Bench problem report")
            appendLine("What happened: ${what.trim().ifEmpty { "(not described)" }}")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
            appendLine("Vehicle profile: $profile")
            if (adapter == null) {
                appendLine("Adapter: not connected")
            } else {
                appendLine("Adapter: ${adapter.version} · ${adapter.description} · ${adapter.transport}${adapter.stn?.let { " · $it" } ?: ""}")
                appendLine("Protocol: ${protocol ?: adapter.protocol} (${adapter.protocolNumber}) · car answers: ${adapter.vehicleResponds} (${adapter.vehicleReply})")
                if (adapter.initProblems.isNotEmpty()) appendLine("Init problems: ${adapter.initProblems.joinToString("; ")}")
            }
            crash?.let { appendLine().appendLine("Last crash:").appendLine(it) }
            appendLine().appendLine("End of the session log:")
        }
        val rows = tail(log, MAX_LOG).mapNotNull { Scrub.row(it) }
        return File(outDir, "OBDBench_problem_${fileStamp(nowMs)}.txt").apply { writeText(Scrub.text(text) + rows.joinToString("\n") + "\n") }
    }

    companion object {
        private const val MAX_TRACE = 20_000
        private const val MAX_LOG = 300_000L

        /** The last whole lines of a file, reading at most [maxBytes] of it. */
        fun tail(f: File, maxBytes: Long): List<String> {
            if (!f.exists()) return emptyList()
            f.inputStream().use { s ->
                val skip = (f.length() - maxBytes).coerceAtLeast(0)
                s.channel.position(skip)
                val lines = s.readBytes().toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
                return if (skip > 0) lines.drop(1) else lines
            }
        }
    }
}
