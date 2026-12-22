package io.github.gustavotm7.obd.log

/** One recorded wheel frame: time in ms (from the log), data bytes and their hex text. */
class RecordedFrame(val tMs: Long, val data: IntArray, val raw: String)

/**
 * Reads CAN frames for one ID from a recorded log, in any of these forms:
 * - this app's session CSV (`CAN,4B1,frame,<hex>` rows);
 * - the web tool's CSV (`CAN,4B1,FL_count,<hex>,…` — several rows per frame, which are merged);
 * - the test fixtures' CSV (`id,timestamp_ms,raw_hex`, one row per frame);
 * - plain monitor text, one `4B1 F0 09 33 CD 00 00 00 F9` per line, with no times: frames are then
 *   spaced at [assumedPeriodMs].
 * The CSV columns are found by name, so their order does not matter.
 */
object LogReader {
    private val HEXBYTES = Regex("^(?:[0-9A-Fa-f]{2}\\s*){1,8}$")
    private val FRAME_LINE = Regex("^([0-9A-Fa-f]{3})\\s+((?:[0-9A-Fa-f]{2}\\s*){1,8})$")

    fun readFrames(text: String, id: String = "4B1", assumedPeriodMs: Long = 21): List<RecordedFrame> {
        val lines = text.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()
        val header = lines.first()
        return if (header.contains("timestamp_ms") && header.contains("raw_hex")) readCsv(lines, id) else readPlain(lines, id, assumedPeriodMs)
    }

    private fun readCsv(lines: List<String>, id: String): List<RecordedFrame> {
        val header = splitCsv(lines.first())
        val iT = header.indexOf("timestamp_ms")
        val iSrc = header.indexOf("source") // absent in the fixtures: every row is a frame
        val iId = header.indexOf("id")
        val iRaw = header.indexOf("raw_hex")
        if (iT < 0 || iId < 0 || iRaw < 0) return emptyList()
        // Only the web tool writes several rows per frame (one per wheel, named in "name").
        val merge = header.contains("name")
        val out = ArrayList<RecordedFrame>()
        var lastRaw: String? = null
        var lastT = Long.MIN_VALUE
        for (l in lines.drop(1)) {
            val f = splitCsv(l)
            if (f.size <= maxOf(iT, iSrc, iId, iRaw)) continue
            if (iSrc >= 0 && !f[iSrc].equals("CAN", true)) continue
            if (!f[iId].equals(id, true)) continue
            val raw = f[iRaw].trim().uppercase()
            if (!HEXBYTES.matches(raw)) continue
            val t = f[iT].trim().toLongOrNull() ?: continue
            // The web tool writes several rows for each frame; the counter byte 8 changes every
            // frame, so equal hex within a few ms is the same frame.
            if (merge && raw == lastRaw && t - lastT <= 5) continue
            out += RecordedFrame(t, bytes(raw), normalise(raw))
            lastRaw = raw
            lastT = t
        }
        return out
    }

    private fun readPlain(lines: List<String>, id: String, periodMs: Long): List<RecordedFrame> {
        var t = 0L
        return lines.mapNotNull { l ->
            val m = FRAME_LINE.matchEntire(l.trim()) ?: return@mapNotNull null
            if (!m.groupValues[1].equals(id, true)) return@mapNotNull null
            val raw = m.groupValues[2].trim().uppercase()
            RecordedFrame(t, bytes(raw), normalise(raw)).also { t += periodMs }
        }
    }

    private fun bytes(raw: String): IntArray {
        val hex = raw.filterNot { it.isWhitespace() }
        return IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
    }

    private fun normalise(raw: String) = raw.filterNot { it.isWhitespace() }.chunked(2).joinToString(" ")

    /** Splits one CSV line, honouring double quotes. */
    fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                q && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> q = !q
                c == ',' && !q -> { out += sb.toString(); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    /** Shortens gaps over 2 s (between joined recordings) to 2 s, so a replay does not sit idle. */
    fun compressGaps(f: List<RecordedFrame>): List<RecordedFrame> {
        var shift = 0L
        return f.mapIndexed { i, x ->
            if (i > 0) {
                val gap = x.tMs - f[i - 1].tMs
                if (gap > 2000) shift += gap - 2000
            }
            RecordedFrame(x.tMs - shift, x.data, x.raw)
        }
    }

    /** GPS fixes from a session CSV (rows with source GPS, name fix), in time order. */
    fun readGps(text: String): List<io.github.gustavotm7.obd.track.Fix> {
        val lines = text.lineSequence().map { it.trimEnd('\r') }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()
        val header = splitCsv(lines.first())
        val iSrc = header.indexOf("source"); val iName = header.indexOf("name")
        val iRaw = header.indexOf("raw_hex"); val iVal = header.indexOf("value")
        if (iSrc < 0 || iName < 0 || iRaw < 0) return emptyList()
        return lines.drop(1).mapNotNull { l ->
            val f = splitCsv(l)
            if (f.size <= maxOf(iSrc, iName, iRaw, iVal) || f[iSrc] != "GPS" || f[iName] != "fix") return@mapNotNull null
            val p = f[iRaw].split(";")
            if (p.size < 5) return@mapNotNull null
            io.github.gustavotm7.obd.track.Fix(
                p[4].toDoubleOrNull() ?: return@mapNotNull null,
                p[0].toDoubleOrNull() ?: return@mapNotNull null,
                p[1].toDoubleOrNull() ?: return@mapNotNull null,
                f.getOrNull(iVal)?.toDoubleOrNull(), p[2].toDoubleOrNull(), p[3].toDoubleOrNull(),
            )
        }.sortedBy { it.tMs }
    }
}
