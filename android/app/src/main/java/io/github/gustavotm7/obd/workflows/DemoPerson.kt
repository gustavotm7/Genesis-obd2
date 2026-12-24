package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.transport.DemoTransport
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * Does the person's part of a guided test in the demo car: switches the engine off, cranks it,
 * holds the revs. So every test can be tried, and checked, without a car.
 */
class DemoPerson(private val car: DemoTransport) {
    private var pids = emptyMap<Int, List<Int>>()

    private fun word(v: Double) = v.toInt().coerceIn(0, 65535).let { listOf(it shr 8, it and 0xFF) }
    private fun percent(v: Double) = listOf((v * 255 / 100).toInt().coerceIn(0, 255))

    private fun set(vararg values: Pair<Int, List<Int>>) {
        pids = pids + values
        car.demoPids = pids
    }

    private fun rpm(v: Double) = 0x0C to word(v * 4)
    private fun celsius(pid: Int, v: Double) = pid to listOf((v + 40).toInt().coerceIn(0, 255))
    private fun lambda(v: Double) = 0x24 to word(v * 32768) + listOf(0x66, 0x66)
    private fun rearO2(volts: Double) = 0x15 to listOf((volts * 200).toInt().coerceIn(0, 255), 0xFF)
    private fun trim(pid: Int, v: Double) = pid to listOf((v * 1.28 + 128).toInt().coerceIn(0, 255))

    /** Follows [w] until it ends, then leaves the car as it was. */
    suspend fun follow(w: Workflow) = coroutineScope {
        var acting: Job? = null
        try {
            w.state.takeWhile { !it.done }.map { it.step?.ask }.distinctUntilChanged().collect { ask ->
                acting?.cancel()
                if (ask != null) acting = act(ask, w.timeScale)
            }
        } finally {
            acting?.cancel()
            car.demoPids = emptyMap()
            car.demoVolts = null
        }
    }

    private fun CoroutineScope.act(ask: Ask, scale: Double): Job = launch {
        suspend fun wait(s: Double) = delay((s * 1000 * scale).toLong().coerceAtLeast(1))
        when (ask) {
            Ask.ENGINE_OFF -> {
                wait(1.0)
                set(rpm(0.0), 0x0B to listOf(101), 0x33 to listOf(101), celsius(0x05, 21.0), celsius(0x0F, 22.0), celsius(0x46, 20.0), 0x10 to word(0.0), 0x11 to percent(14.9))
                car.demoVolts = 12.5
            }
            Ask.CRANK -> {
                wait(1.5)
                for (v in listOf(10.6, 10.2, 10.4, 10.9)) { car.demoVolts = v; wait(0.25) }
                set(rpm(1100.0), 0x0B to listOf(38))
                car.demoVolts = 14.3
            }
            Ask.IDLE -> {
                // P0171 is pending on the demo car: lean at idle and better at speed, as with a vacuum leak.
                set(rpm(800.0), 0x0B to listOf(38), celsius(0x05, 88.0), trim(0x06, 6.0), trim(0x07, 11.0), 0x10 to word(290.0))
                car.demoVolts = 14.2
            }
            Ask.HOLD_2500 -> {
                wait(1.5)
                set(rpm(2500.0), trim(0x06, 1.5), trim(0x07, 3.0), 0x10 to word(1150.0))
                // The mixture swings about once a second; behind the catalyst hardly anything of it is left.
                var t = 0.0
                while (true) {
                    set(lambda(1 + 0.02 * sin(2 * PI * t)), rearO2(0.68 + 0.05 * sin(2 * PI * t / 7)))
                    wait(0.1)
                    t += 0.1
                }
            }
            Ask.REV -> {
                set(rpm(800.0), lambda(1.0), rearO2(0.7))
                wait(1.5)
                repeat(3) {
                    set(rpm(2600.0), lambda(0.9)); wait(0.2)
                    set(rpm(4100.0), lambda(0.86), rearO2(0.84)); wait(0.5)
                    // Foot off: the fuel is cut, and only air goes through the exhaust.
                    set(rpm(2900.0), lambda(1.9)); wait(0.4)
                    set(rpm(1700.0), rearO2(0.08)); wait(0.6)
                    set(rpm(800.0), lambda(1.0)); wait(0.8)
                    set(rearO2(0.7)); wait(1.0)
                }
            }
            Ask.LOADS_ON -> car.demoVolts = 13.9
            Ask.SWAP_COIL -> set(rpm(0.0))
            Ask.COLD_START -> {
                set(rpm(0.0), celsius(0x05, 18.0))
                wait(1.5)
                set(rpm(1200.0))
                var t = 18.0
                while (t < 92) { t += 1; set(celsius(0x05, t)); wait(0.5) }
            }
            Ask.PULL -> {
                set(rpm(2000.0), 0x11 to percent(15.0), 0x0B to listOf(60), 0x33 to listOf(101), celsius(0x0F, 28.0))
                wait(2.0)
                for (i in 0..24) {
                    set(rpm(2100.0 + i * 170), 0x11 to percent(100.0), 0x0B to listOf(110 + minOf(i, 9) * 10), 0x0E to listOf((64 + 12) * 2), 0x24 to word(0.79 * 32768) + listOf(0x66, 0x66), 0x10 to word(2500.0 + i * 550))
                    wait(0.2)
                }
                set(0x11 to percent(5.0), 0x0B to listOf(35))
            }
            Ask.DRIVE -> Unit
        }
    }
}
