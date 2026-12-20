package io.github.gustavotm7.obd.wheels

/**
 * Generates 4B1-style counter frames for tests: speed in km/h per wheel, 20 ms frames,
 * 92/94 pulses per rev (2 per tooth, 46/47 teeth), 2.00 m circumference. Counters are the floor of the true pulse count, mod 256.
 * The count is kept in pulse-milliseconds so round speeds give exact integers (no float drift).
 */
class Sim(start: IntArray = intArrayOf(0xF0, 0x09, 0x33, 0xCD)) {
    private val ppr = intArrayOf(92, 92, 94, 94)
    private val accMilli = DoubleArray(4) { start[it] * 1000.0 }
    var t = 0L
        private set

    fun frame(kmh: DoubleArray, periodMs: Long = 20): Pair<Long, IntArray> {
        t += periodMs
        for (i in 0 until 4) accMilli[i] += kmh[i] * ppr[i] / 7.2 * periodMs // pulses/s × ms
        return t to IntArray(4) { (Math.floor(accMilli[it] / 1000.0).toLong().toInt()) and 0xFF }
    }

    /** Current pulse count of [wheel], to freeze it with [set]. */
    fun hold(wheel: Int) = accMilli[wheel] / 1000.0

    fun set(wheel: Int, v: Double) { accMilli[wheel] = v * 1000.0 }
}

fun kmh4(v: Double) = doubleArrayOf(v, v, v, v)
