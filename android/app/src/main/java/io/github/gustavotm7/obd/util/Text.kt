package io.github.gustavotm7.obd.util

/** "7F 19 78": bytes as two-digit hex. */

fun Iterable<Int>.hex(separator: String = " "): String = joinToString(separator) { "%02X".format(it) }

/** "1 code", "3 codes". */
fun plural(n: Int, one: String, many: String = one + "s"): String = "$n ${if (n == 1) one else many}"

/** What to show the user for an exception. */
val Throwable.text: String get() = message ?: javaClass.simpleName

/** Counts events and gives the rate per second over the last few seconds. */
class RateMeter(private val windowS: Double = 5.0, private val clock: () -> Long = System::nanoTime) {
    private var count = 0
    private var start = clock()

    /** Call once per event; returns the current rate. */
    fun tick(): Double {
        count++
        val s = (clock() - start) / 1e9
        val rate = if (s > 0) count / s else 0.0
        if (s > windowS) {
            count = 0
            start = clock()
        }
        return rate
    }
}
