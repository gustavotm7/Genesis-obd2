package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.vehicles.WheelConfig

/**
 * Takes the four counters out of a wheel frame, and leaves out frames that were damaged on the way
 * from the adapter: a wrong byte looks like a wheel that stands still or jumps.
 */
class FrameCheck(private val cfg: WheelConfig) {
    private var right = 0
    private var wrong = 0

    /** Frames left out. */
    var damaged = 0
        private set

    fun counts(data: IntArray): IntArray? {
        if (data.size != BYTES || !sumFits(data)) {
            damaged++
            return null
        }
        return IntArray(4) { data[cfg.byteIndex[it]] }
    }

    private fun sumFits(data: IntArray): Boolean {
        if (!cfg.sumInLastByte) return true
        if (data.take(BYTES - 1).sum() and 0xFF == data.last()) { right++; return true }
        wrong++
        // Hardly ever right: then this car uses the byte for something else, and nothing can be checked.
        return right + wrong >= TRIES && right * 5 < wrong
    }

    private companion object {
        const val BYTES = 8
        const val TRIES = 50
    }
}
