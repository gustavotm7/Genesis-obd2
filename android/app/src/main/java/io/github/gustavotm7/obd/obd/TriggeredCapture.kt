package io.github.gustavotm7.obd.obd

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a few seconds of live values around a condition, for intermittent faults: it keeps a
 * rolling buffer of [preMs], and when [channel] crosses [threshold] it keeps recording for
 * [postMs], then hands back the whole window. It re-arms only after the condition has cleared,
 * so one event gives one capture.
 */
class TriggeredCapture(
    val channel: Int,
    val above: Boolean,
    val threshold: Double,
    val preMs: Long = 5_000,
    val postMs: Long = 10_000,
) {
    data class Sample(val t: Long, val wall: Long, val values: Map<Int, Double>)

    data class Capture(
        val channel: Int,
        val triggerWall: Long,
        val triggerT: Long,
        val triggerValue: Double,
        /** The most extreme value of [channel] in the window (max when above, min when below). */
        val peak: Double,
        val samples: List<Sample>,
    )

    private val buf = ArrayDeque<Sample>()
    private var trigger: Sample? = null
    /** False until the condition has been seen false once, so a value already past the threshold does not fire. */
    private var ready = false

    val triggered: Boolean get() = trigger != null

    fun condition(v: Double) = if (above) v > threshold else v < threshold

    /** Adds one sample; returns a finished capture once the post-trigger time has passed. */
    fun feed(s: Sample): Capture? {
        buf.addLast(s)
        val t0 = trigger
        if (t0 == null) {
            while (buf.size > 1 && s.t - buf.first().t > preMs) buf.removeFirst()
            val v = s.values[channel] ?: return null
            if (!condition(v)) {
                ready = true
            } else if (ready) {
                trigger = s
            }
            return null
        }
        if (s.t - t0.t < postMs) return null
        val vals = buf.mapNotNull { it.values[channel] }
        val cap = Capture(
            channel, t0.wall, t0.t, t0.values[channel] ?: Double.NaN,
            (if (above) vals.maxOrNull() else vals.minOrNull()) ?: Double.NaN,
            buf.toList(),
        )
        buf.clear()
        trigger = null
        ready = false
        return cap
    }

    companion object {
        /**
         * Writes a capture as CSV next to the session logs: time relative to the trigger, then one
         * column per value. Returns the file.
         */
        fun write(dir: File, vehicleId: String, cap: Capture, name: (Int) -> String, unit: (Int) -> String): File {
            dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(cap.triggerWall))
            val f = File(dir, "CAPTURE_${vehicleId.replace(Regex("[^A-Za-z0-9]"), "")}_$stamp.csv")
            val ids = cap.samples.flatMap { it.values.keys }.distinct().sortedWith(compareBy({ it != cap.channel }, { it }))
            f.bufferedWriter().use { w ->
                w.write("t_ms_from_trigger," + ids.joinToString(",") { id ->
                    val u = unit(id)
                    "\"" + name(id).replace("\"", "'") + (if (u.isNotEmpty()) " ($u)" else "") + "\""
                })
                w.newLine()
                for (s in cap.samples) {
                    w.write((s.t - cap.triggerT).toString() + "," + ids.joinToString(",") { id ->
                        s.values[id]?.let { "%.3f".format(Locale.US, it) } ?: ""
                    })
                    w.newLine()
                }
            }
            return f
        }
    }
}
