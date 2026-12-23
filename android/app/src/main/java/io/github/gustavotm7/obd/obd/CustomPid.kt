package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.safety.CommandGuard
import io.github.gustavotm7.obd.safety.GuardDecision

/** How far a custom PID can be trusted before it is confirmed on the car. */
enum class Trust(val label: String) {
    REPORTED("reported by others"),
    GUESS("a guess"),
}

/**
 * A user-defined (enhanced) PID: a read-only request to one module, and a formula over the
 * reply's data bytes, the way Torque and Car Scanner define them.
 *
 * [header] is the CAN request ID (e.g. "7E0" engine, "7D1" ESC on the BK2); empty means the
 * profile's default (functional 7DF). [request] is the hex request, e.g. "221234", "2101", "010C".
 * In the [formula], A is the first data byte after the reply's echo of the request
 * (62 12 34 → A, B, C …), then B, C … Z, AA, AB …
 */
data class CustomPid(
    val id: Int,
    val name: String,
    val short: String,
    val unit: String,
    val header: String,
    val request: String,
    val formula: String,
    val trust: Trust = Trust.GUESS,
    /** The car (its VIN) on which the user compared this value with a known one and found it right. */
    val confirmedOn: String = "",
) {
    fun confirmedOn(car: String?): Boolean = car != null && confirmedOn == car

    /**
     * For the lists: whether this value can be relied on for [car]. Only a value confirmed on that
     * car may ever decide a result in a workflow or go in a report.
     */
    fun trustLabel(car: String?): String = when {
        confirmedOn(car) -> "confirmed on this car"
        confirmedOn.isNotEmpty() -> "confirmed on another car"
        else -> trust.label
    }

    val requestBytes: List<Int> get() = request.chunked(2).map { it.toInt(16) }

    /** The value from a full reply message (positive response byte first), or null. */
    fun evaluate(message: List<Int>): Double? {
        val req = requestBytes
        if (message.size < req.size || message[0] != req[0] + 0x40) return null
        // The reply echoes the request's parameters (PID / local ID / DID) after the service byte.
        for (i in 1 until req.size) if (message[i] != req[i]) return null
        val data = message.drop(req.size)
        return runCatching { Formula.parse(formula).eval(data) }.getOrNull()?.takeIf { it.isFinite() }
    }

    fun encode(): String = listOf(id.toString(), name, short, unit, header, request, formula, trust.name, confirmedOn).joinToString("\t") { it.replace("\t", " ").replace("\n", " ") }

    companion object {
        /** IDs for custom PIDs start here, above the standard PIDs (≤ 0xFF) and calculated values (0x1000). */
        const val FIRST_ID = 0x2000

        fun decode(line: String): CustomPid? {
            val f = line.split("\t")
            if (f.size < 7) return null
            return CustomPid(
                f[0].toIntOrNull() ?: return null, f[1], f[2], f[3], f[4], f[5], f[6],
                // Lists saved by older versions end here.
                trust = Trust.entries.firstOrNull { it.name == f.getOrNull(7) } ?: Trust.GUESS,
                confirmedOn = f.getOrNull(8).orEmpty(),
            )
        }

        fun decodeAll(s: String): List<CustomPid> = s.lines().filter { it.isNotBlank() }.mapNotNull { decode(it) }
        fun encodeAll(l: List<CustomPid>): String = l.joinToString("\n") { it.encode() }

        /**
         * Checks a definition. Null when it is fine, else the reason. Requests must be read-only
         * services the command guard allows without confirmation (01, 21, 22 …).
         */
        fun validate(header: String, request: String, formula: String): String? {
            val req = request.uppercase().filterNot { it.isWhitespace() }.removePrefix("0X")
            if (req.isEmpty() || req.length % 2 != 0 || req.any { it !in "0123456789ABCDEF" }) return "Request must be hex bytes, e.g. 221234"
            if (req.length < 4) return "Request needs a service and an ID, e.g. 010C or 2101"
            if (header.isNotEmpty() && !Regex("^[0-9A-Fa-f]{3}$|^[0-9A-Fa-f]{8}$").matches(header)) return "Header must be 3 hex digits (11-bit), e.g. 7E0"
            when (val d = CommandGuard.check(req)) {
                is GuardDecision.Allowed -> Unit
                is GuardDecision.Blocked -> return d.reason
                is GuardDecision.NeedsConfirm -> return "Only read-only requests can be polled"
            }
            if (req.take(2) !in setOf("01", "21", "22", "1A")) return "Only services 01, 21, 22 and 1A can be polled as values"
            return runCatching { Formula.parse(formula); null }.getOrElse { "Formula: ${it.message}" }
        }

        /**
         * Imports a Torque-style PID list (CSV): Name, ShortName, ModeAndPID, Equation, Min, Max,
         * Units, Header. Returns the PIDs that passed [validate] and the lines that did not.
         */
        fun importTorqueCsv(text: String, firstId: Int): Pair<List<CustomPid>, List<String>> {
            val ok = mutableListOf<CustomPid>()
            val rejected = mutableListOf<String>()
            var next = firstId
            for (raw in text.lines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
                val f = csv(line)
                if (f.size < 4) { rejected += "$line (too few fields)"; continue }
                if (f[0].trimStart('~', '0', '_').equals("name", ignoreCase = true) || f[2].equals("ModeAndPID", ignoreCase = true)) continue
                val name = f[0].replace(Regex("^\\d+_"), "").trim() // Torque sorts with "000_" prefixes
                val req = f[2].trim().removePrefix("0x").removePrefix("0X").uppercase()
                val formula = torqueFormula(f[3])
                val unit = f.getOrNull(6)?.trim().orEmpty()
                val header = f.getOrNull(7)?.trim()?.removePrefix("0x")?.uppercase().orEmpty()
                val problem = validate(header, req, formula)
                if (problem != null) { rejected += "$name: $problem"; continue }
                ok += CustomPid(next++, name, f[1].trim().ifEmpty { name.take(10) }, unit, header, req, formula, Trust.REPORTED)
            }
            return ok to rejected
        }

        /** Torque writes Signed(A) and {A:3}; the formula parser accepts those, plus lower case. */
        private fun torqueFormula(f: String) = f.trim().replace(Regex("(?i)signed\\("), "signed(")

        /** Splits one CSV line, honouring double quotes. */
        fun csv(line: String): List<String> {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var quoted = false
            var i = 0
            while (i < line.length) {
                val c = line[i]
                when {
                    c == '"' && quoted && line.getOrNull(i + 1) == '"' -> { cur.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    c == ',' && !quoted -> { out += cur.toString(); cur.setLength(0) }
                    else -> cur.append(c)
                }
                i++
            }
            out += cur.toString()
            return out
        }
    }
}

/**
 * Formula language: numbers, + − × ÷, parentheses, unary minus, byte variables A … Z, AA … ZZ,
 * `{A:n}` (bit n of A), `signed(x)` (8-bit two's complement), `signed16(x)`, `min(a,b)`,
 * `max(a,b)`, `abs(x)`, and `&`, `|`, `>>`, `<<` on whole numbers.
 */
sealed interface Formula {
    fun eval(data: List<Int>): Double

    private class Num(val v: Double) : Formula { override fun eval(data: List<Int>) = v }
    private class Var(val index: Int) : Formula {
        override fun eval(data: List<Int>): Double =
            data.getOrNull(index)?.toDouble() ?: throw IllegalArgumentException("reply has no byte ${name(index)}")
    }
    private class Bit(val index: Int, val bit: Int) : Formula {
        override fun eval(data: List<Int>): Double =
            ((data.getOrNull(index) ?: throw IllegalArgumentException("reply has no byte ${name(index)}")) shr bit and 1).toDouble()
    }
    private class Neg(val a: Formula) : Formula { override fun eval(data: List<Int>) = -a.eval(data) }
    private class Bin(val op: String, val a: Formula, val b: Formula) : Formula {
        override fun eval(data: List<Int>): Double {
            val x = a.eval(data); val y = b.eval(data)
            return when (op) {
                "+" -> x + y
                "-" -> x - y
                "*" -> x * y
                "/" -> if (y == 0.0) throw ArithmeticException("division by zero") else x / y
                "&" -> (x.toLong() and y.toLong()).toDouble()
                "|" -> (x.toLong() or y.toLong()).toDouble()
                ">>" -> (x.toLong() shr y.toInt()).toDouble()
                "<<" -> (x.toLong() shl y.toInt()).toDouble()
                else -> error(op)
            }
        }
    }
    private class Fn(val name: String, val args: List<Formula>) : Formula {
        override fun eval(data: List<Int>): Double {
            val v = args.map { it.eval(data) }
            return when (name) {
                "signed" -> v[0].toInt().let { (if (it and 0x80 != 0) it - 0x100 else it and 0xFF).toDouble() }
                "signed16" -> v[0].toInt().let { (if (it and 0x8000 != 0) it - 0x10000 else it and 0xFFFF).toDouble() }
                "min" -> minOf(v[0], v[1])
                "max" -> maxOf(v[0], v[1])
                "abs" -> Math.abs(v[0])
                else -> error(name)
            }
        }
    }

    companion object {
        private val ARITY = mapOf("signed" to 1, "signed16" to 1, "min" to 2, "max" to 2, "abs" to 1)

        fun name(index: Int): String = if (index < 26) ('A' + index).toString() else "" + ('A' + (index / 26 - 1)) + ('A' + index % 26)

        /** The last byte that has a name (ZZ). */
        const val MAX_INDEX = 26 * 27 - 1

        private fun varIndex(v: String): Int? = when {
            v.length == 1 && v[0] in 'A'..'Z' -> v[0] - 'A'
            v.length == 2 && v.all { it in 'A'..'Z' } -> 26 * (v[0] - 'A' + 1) + (v[1] - 'A')
            else -> null
        }

        fun parse(text: String): Formula {
            val p = Parser(text)
            val f = p.expr()
            p.skip()
            if (!p.done()) throw IllegalArgumentException("unexpected '${p.rest()}'")
            return f
        }

        private class Parser(val s: String) {
            var i = 0
            fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }
            fun done() = i >= s.length
            fun rest() = s.substring(i).take(10)
            fun peek(t: String): Boolean { skip(); return s.startsWith(t, i) }
            fun eat(t: String): Boolean { if (peek(t)) { i += t.length; return true }; return false }

            // expr := shift (('&' | '|') shift)*
            fun expr(): Formula {
                var a = shift()
                while (true) {
                    a = when {
                        eat("&") -> Bin("&", a, shift())
                        eat("|") -> Bin("|", a, shift())
                        else -> return a
                    }
                }
            }
            fun shift(): Formula {
                var a = sum()
                while (true) {
                    a = when {
                        eat(">>") -> Bin(">>", a, sum())
                        eat("<<") -> Bin("<<", a, sum())
                        else -> return a
                    }
                }
            }
            fun sum(): Formula {
                var a = term()
                while (true) {
                    a = when {
                        eat("+") -> Bin("+", a, term())
                        eat("-") -> Bin("-", a, term())
                        else -> return a
                    }
                }
            }
            fun term(): Formula {
                var a = unary()
                while (true) {
                    a = when {
                        eat("*") -> Bin("*", a, unary())
                        eat("/") -> Bin("/", a, unary())
                        else -> return a
                    }
                }
            }
            fun unary(): Formula = if (eat("-")) Neg(unary()) else if (eat("+")) unary() else atom()
            fun atom(): Formula {
                skip()
                if (done()) throw IllegalArgumentException("formula ends too early")
                if (eat("(")) {
                    val e = expr()
                    if (!eat(")")) throw IllegalArgumentException("missing )")
                    return e
                }
                if (eat("{")) {
                    skip()
                    val v = word().uppercase()
                    val idx = varIndex(v) ?: throw IllegalArgumentException("unknown byte '$v'")
                    if (!eat(":")) throw IllegalArgumentException("expected {A:bit}")
                    skip()
                    val bit = number().toInt()
                    if (bit !in 0..7) throw IllegalArgumentException("bit must be 0–7")
                    if (!eat("}")) throw IllegalArgumentException("missing }")
                    return Bit(idx, bit)
                }
                val c = s[i]
                if (c.isDigit() || c == '.') return Num(number())
                if (c.isLetter()) {
                    val w = word()
                    val fn = w.lowercase()
                    if (fn in ARITY && peek("(")) {
                        eat("(")
                        val args = mutableListOf(expr())
                        while (eat(",")) args += expr()
                        if (!eat(")")) throw IllegalArgumentException("missing ) after $fn(")
                        if (args.size != ARITY[fn]) throw IllegalArgumentException("$fn takes ${ARITY[fn]} argument(s)")
                        return Fn(fn, args)
                    }
                    val idx = varIndex(w.uppercase()) ?: throw IllegalArgumentException("unknown name '$w'")
                    return Var(idx)
                }
                throw IllegalArgumentException("unexpected '$c'")
            }
            fun word(): String { val st = i; while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++; return s.substring(st, i) }
            fun number(): Double {
                val st = i
                if (s.startsWith("0x", i) || s.startsWith("0X", i)) {
                    i += 2
                    while (i < s.length && s[i] in "0123456789abcdefABCDEF") i++
                    return s.substring(st + 2, i).toLong(16).toDouble()
                }
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                return s.substring(st, i).toDoubleOrNull() ?: throw IllegalArgumentException("bad number")
            }
        }
    }
}

/** The custom PIDs of the current vehicle, so names and units resolve anywhere in the UI. */
object CustomPids {
    @Volatile var all: List<CustomPid> = emptyList()
    fun byId(id: Int): CustomPid? = all.firstOrNull { it.id == id }
}
