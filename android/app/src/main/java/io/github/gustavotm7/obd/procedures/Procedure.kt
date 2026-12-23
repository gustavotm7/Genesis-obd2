package io.github.gustavotm7.obd.procedures

import io.github.gustavotm7.obd.diag.Address
import io.github.gustavotm7.obd.util.hex

/** One message to the module, how its reply must begin, and the time until the next one. */
data class Step(val request: List<Int>, val expect: List<Int>, val waitMs: Long = 0) {
    override fun toString() = "${request.hex()} -> ${expect.hex()}" + if (waitMs > 0) " | wait $waitMs" else ""

    companion object {
        fun parse(s: String): Step {
            fun bytes(t: String) = t.trim().split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).also { b -> require(b in 0..0xFF) { "'$t' is not hex bytes" } } }
            val (messages, wait) = (s.split("|") + "").let { it[0] to it[1].trim().removePrefix("wait").trim() }
            val parts = messages.split("->")
            require(parts.size == 2) { "A step needs 'request -> reply'" }
            return Step(bytes(parts[0]), bytes(parts[1]), if (wait.isEmpty()) 0 else wait.toLong())
        }
    }
}

enum class EngineState { OFF, RUNNING }

/**
 * An active procedure as another scan tool did it on one car: the exact messages, never made up.
 * It is tied to that car (VIN) and that module (part number), and it always knows how to stop.
 *
 * This is not part of what the app normally sends: the terminal and
 * [io.github.gustavotm7.obd.safety.CommandGuard] keep refusing these services, and
 * [ProcedurePlayer] runs on the simulated car only.
 */
data class Procedure(
    val name: String,
    val vin: String,
    val module: Address,
    val partNumber: String,
    val engine: EngineState,
    val minVolts: Double,
    val maxSeconds: Int,
    /** The "tester present" message the other tool repeated, if it did. */
    val keepAlive: List<Int>?,
    val steps: List<Step>,
    /** Sent at the end and whenever anything goes wrong. */
    val stop: List<Step>,
) {
    /** Why this must not be played, or null. */
    fun problem(): String? {
        if (vin.length != 17) return "It is not tied to a car: the VIN is missing"
        if (partNumber.isBlank()) return "It is not tied to a module: the part number is missing"
        if (steps.isEmpty()) return "There are no steps"
        if (stop.isEmpty()) return "There is no step that stops it"
        if (maxSeconds !in 1..MAX_SECONDS) return "The time limit must be 1 to $MAX_SECONDS s"
        if (keepAlive != null && keepAlive.firstOrNull() != 0x3E) return "The keep-alive message must be tester present (3E)"
        for (s in steps + stop) {
            refusal(s.request)?.let { return it }
            if (s.expect.firstOrNull() != s.request[0] + 0x40) return "${s.request.hex()}: the expected reply is not a positive one"
            if (s.waitMs !in 0..MAX_SECONDS * 1000L) return "${s.request.hex()}: the wait is too long"
        }
        stop.firstOrNull { !stops(it.request) }?.let { return "${it.request.hex()} does not stop anything" }
        if (steps.sumOf { it.waitMs } > maxSeconds * 1000L) return "It takes longer than its time limit"
        return null
    }

    fun encode(): String = buildString {
        appendLine(TITLE)
        appendLine("name: ${name.replace('\n', ' ')}")
        appendLine("vin: $vin")
        appendLine("module: ${module.req} ${module.resp}")
        appendLine("part number: $partNumber")
        appendLine("engine: ${engine.name.lowercase()}")
        appendLine("min volts: $minVolts")
        appendLine("max seconds: $maxSeconds")
        keepAlive?.let { appendLine("keep alive: ${it.hex()}") }
        steps.forEach { appendLine("step: $it") }
        stop.forEach { appendLine("stop: $it") }
    }

    companion object {
        private const val TITLE = "OBD Bench procedure 1"
        const val MAX_SECONDS = 60

        /** Default sessions, and the extended one. Anything else could be a programming session. */
        private val SESSIONS = setOf(0x01, 0x03, 0x81)

        /** Output and routine control, and what goes with it. */
        private val SERVICES = setOf(0x10, 0x20, 0x2F, 0x30, 0x31, 0x32)

        /** Why this message may never be in a procedure, or null. */
        fun refusal(request: List<Int>): String? = when {
            request.isEmpty() -> "An empty message"
            request[0] == 0x27 -> "It unlocks the module (27). The app never does that."
            request[0] == 0x10 && request.getOrNull(1) !in SESSIONS -> "${request.hex()} starts a session that could be for programming"
            request[0] !in SERVICES -> "Service %02X is not allowed in a procedure".format(request[0])
            else -> null
        }

        /** True for messages that end something: output back to the module, routine or session stopped. */
        fun stops(r: List<Int>): Boolean = when (r.firstOrNull()) {
            0x2F -> r.size == 4 && r[3] == 0x00
            0x30 -> r.size == 3 && r[2] == 0x00
            0x31 -> r.size >= 4 && r[1] == 0x02 // UDS stopRoutine; KWP uses 32
            0x32, 0x20 -> true
            0x10 -> r.getOrNull(1) == 0x01 || r.getOrNull(1) == 0x81
            else -> false
        }

        fun decode(text: String): Procedure {
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            require(lines.firstOrNull() == TITLE) { "This is not a procedure" }
            val fields = lines.drop(1).map { it.substringBefore(':') to it.substringAfter(':', "").trim() }
            fun one(k: String) = requireNotNull(fields.firstOrNull { it.first == k }?.second) { "'$k' is missing" }
            val ids = one("module").split(' ')
            require(ids.size == 2) { "'module' needs two IDs" }
            return Procedure(
                name = one("name"), vin = one("vin"), module = Address(ids[0], ids[1]), partNumber = one("part number"),
                engine = EngineState.entries.first { it.name.equals(one("engine"), true) },
                minVolts = one("min volts").toDouble(), maxSeconds = one("max seconds").toInt(),
                keepAlive = fields.firstOrNull { it.first == "keep alive" }?.second?.split(' ')?.map { it.toInt(16) },
                steps = fields.filter { it.first == "step" }.map { Step.parse(it.second) },
                stop = fields.filter { it.first == "stop" }.map { Step.parse(it.second) },
            )
        }
    }
}
