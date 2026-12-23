package io.github.gustavotm7.obd.support

import io.github.gustavotm7.obd.diag.IsoTp
import io.github.gustavotm7.obd.elm.ElmParser
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.util.hex

/**
 * What one car answered during a scan, as a small text file. It can be replayed as a simulated car
 * ([io.github.gustavotm7.obd.transport.DemoTransport]), so every car ever tested stays tested.
 *
 * The VIN is kept without its last six characters (the car's own serial number). Where a reply
 * holds the VIN, the file says `VIN`, and the simulated car answers with zeros at the end.
 */
class CarRecord(
    /** Facts such as "protocol" or "adapter", in the order they are written. */
    val facts: Map<String, String>,
    /** One line per module: request ID, reply ID, name, what it said about its codes. */
    val modules: List<String>,
    val replies: List<Reply>,
) {
    /** [header] is the request's address, or [OBD] for the one every OBD-II ECU listens to; [from] is empty on K-line. */
    data class Reply(val header: String, val request: String, val from: String, val payload: List<Int>)

    /** ELM327 protocol number, e.g. "6". */
    val protocol: String get() = facts["protocol"].orEmpty().substringBefore(' ')
    val name: String get() = facts["car"] ?: "recorded car"

    /** The VIN the simulated car uses: the real one with zeros for the serial number. */
    val vin: String? get() = facts["vin"]?.let { it.take(VIN_KEPT).padEnd(17, '0') }

    private val byRequest = replies.groupBy { it.header to it.request }

    fun answer(header: String, request: String): List<Reply> =
        byRequest[(if (header in FUNCTIONAL) OBD else header) to request].orEmpty()

    fun encode(): String = buildString {
        appendLine(TITLE)
        facts.forEach { (k, v) -> appendLine("$k: ${v.replace('\n', ' ')}") }
        modules.forEach { appendLine("module: $it") }
        for (r in replies) {
            val hex = vin?.let { v -> hideVin(r.payload, v) } ?: r.payload.hex()
            appendLine("reply: ${r.header} ${r.request} ${r.from.ifEmpty { "-" }} $hex")
        }
    }

    companion object {
        const val OBD = "OBD"
        private const val TITLE = "OBD Bench car record 1"
        private const val VIN_KEPT = 11
        private const val VIN_WORD = "VIN"
        private val FUNCTIONAL = setOf("7DF", "18DB33F1")

        /** Services that only read; anything else in the log is left out. */
        private val READS = setOf("01", "02", "03", "05", "06", "07", "09", "0A", "18", "19", "1A", "21", "22", "3E")

        private fun indexOfVin(payload: List<Int>, vin: String): Int =
            payload.windowed(vin.length).indexOfFirst { w -> w.indices.all { w[it] == vin[it].code } }

        private fun hideVin(payload: List<Int>, vin: String): String {
            val i = indexOfVin(payload, vin)
            if (i < 0) return payload.hex()
            return (payload.take(i).map { "%02X".format(it) } + VIN_WORD + payload.drop(i + vin.length).map { "%02X".format(it) }).joinToString(" ")
        }

        fun decode(text: String): CarRecord {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            require(lines.firstOrNull() == TITLE) { "This is not a car record" }
            val facts = LinkedHashMap<String, String>()
            val modules = mutableListOf<String>()
            val replies = mutableListOf<List<String>>()
            for (l in lines.drop(1)) {
                val key = l.substringBefore(':')
                val value = l.substringAfter(':', "").trim()
                when (key) {
                    "module" -> modules += value
                    "reply" -> replies += value.split(' ').filter { it.isNotEmpty() }
                    else -> facts[key] = value
                }
            }
            val vin = facts["vin"]?.take(VIN_KEPT)?.padEnd(17, '0').orEmpty()
            return CarRecord(facts, modules, replies.filter { it.size >= 4 }.map { f ->
                Reply(f[0], f[1], f[2].takeIf { it != "-" }.orEmpty(), f.drop(3).flatMap { b -> if (b == VIN_WORD) vin.map { it.code } else listOf(b.toInt(16)) })
            })
        }

        /**
         * Builds a record from the session log's [rows], from the last connection on. [vin] is the
         * full VIN, used only to find and remove it.
         */
        fun fromLog(rows: List<String>, facts: Map<String, String>, modules: List<String>, vin: String?): CarRecord {
            val start = rows.indexOfLast { it.contains(",${Source.SYS},,connect,") }.coerceAtLeast(0)
            val replies = LinkedHashMap<Pair<String, String>, List<Reply>>()
            val adapter = AdapterState()
            for (row in rows.drop(start)) {
                if (!row.contains(",${Source.ELM},")) continue
                val f = CustomPid.csv(row)
                if (f.size < 5 || f[1] != Source.ELM) continue
                val cmd = ElmParser.normalise(f[3])
                if (cmd.startsWith("AT")) { adapter.apply(cmd.drop(2)); continue }
                // A digit after the request is only the number of replies to wait for.
                val request = if (cmd.length % 2 == 1) cmd.dropLast(1) else cmd
                if (request.take(2) !in READS || request.any { it !in "0123456789ABCDEF" }) continue
                val key = adapter.header to request
                if (key in replies) continue
                val lines = f[4].split(" | ").map { it.trim() }.filter { it.isNotEmpty() }
                if (lines.isEmpty() || ElmParser.detectError(lines) != null || lines[0].startsWith("TIMEOUT")) continue
                adapter.read(request, lines).mapNotNull { withoutSerial(it, vin) }.takeIf { it.isNotEmpty() }?.let { replies[key] = it }
            }
            val all = LinkedHashMap(facts)
            vin?.let { all["vin"] = it.take(VIN_KEPT) }
            return CarRecord(all, modules, replies.values.flatten())
        }

        /** The reply with the serial number zeroed, or null if a part of the VIN is left in it. */
        private fun withoutSerial(r: Reply, vin: String?): Reply? {
            if (vin == null) return r.takeUnless { r.request in VIN_REQUESTS }
            val i = indexOfVin(r.payload, vin)
            val clean = if (i < 0) r.payload else r.payload.mapIndexed { n, b -> if (n - i in VIN_KEPT until vin.length) '0'.code else b }
            if (indexOfVin(clean, vin.takeLast(6)) >= 0) return null
            // A VIN read that does not hold this VIN could be another one (a used module).
            return if (i < 0 && r.request in VIN_REQUESTS) null else r.copy(payload = clean)
        }

        val VIN_REQUESTS = setOf("0902", "22F190", "1A90")
    }

    /** Follows the adapter's settings through the log, to know who each request was sent to. */
    private class AdapterState {
        var header = OBD
            private set
        private var priority = "18"
        private var filter = ""
        private var headersOn = false

        fun apply(at: String) {
            when {
                at == "D" || at == "Z" || at == "WS" -> { header = OBD; priority = "18"; filter = ""; headersOn = false }
                at == "H0" -> headersOn = false
                at == "H1" -> headersOn = true
                at.startsWith("CP") -> priority = at.drop(2)
                at.startsWith("CRA") -> filter = at.drop(3)
                at.startsWith("SH") -> header = at.drop(2).let { if (it.length == 6) priority + it else it }.let { if (it in FUNCTIONAL) OBD else it }
            }
        }

        fun read(request: String, lines: List<String>): List<Reply> {
            if (headersOn) {
                return lines.map { if (it.startsWith("18 D")) IsoTp.joinId29(it) else it }.groupBy { it.substringBefore(' ').uppercase() }.mapNotNull { (id, l) ->
                    if (id.length != 3 && id.length != 8) null else IsoTp.reassemble(l)?.let { Reply(header, request, id, it) }
                }
            }
            if (filter.isNotEmpty()) return listOfNotNull(IsoTp.reassemble(lines)?.let { Reply(header, request, filter, it) })
            // K-line: every line is a message of its own.
            return lines.mapNotNull { l -> IsoTp.reassemble(listOf(l))?.let { Reply(header, request, "", it) } }
        }
    }
}
