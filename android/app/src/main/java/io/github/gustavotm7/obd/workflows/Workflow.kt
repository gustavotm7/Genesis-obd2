package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.util.shown
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Above this the engine runs; the starter alone turns it at 150–300 rpm. */
internal const val RUNNING_RPM = 400.0

internal fun f0(v: Double?) = v?.let { "%.0f".format(Locale.US, it) } ?: "–"
internal fun f1(v: Double?) = v?.let { "%.1f".format(Locale.US, it) } ?: "–"
internal fun f2(v: Double?) = v?.let { "%.2f".format(Locale.US, it) } ?: "–"
internal fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()

/** A live value on a step. */
data class Readout(val label: String, val value: String, val severity: Severity? = null)

/** One thing to look at on the car; the user ticks it when something is wrong there. */
data class Check(val title: String, val text: String)

/** What a step asks for, in a form the demo car can act on. */
enum class Ask { ENGINE_OFF, CRANK, IDLE, HOLD_2500, REV, LOADS_ON, SWAP_COIL, COLD_START, PULL, DRIVE }

/** What the screen shows while a test runs. */
data class StepView(
    /** Which of [Workflow.steps] this is. */
    val index: Int,
    /** What to do now, in a few words. */
    val title: String,
    val text: String = "",
    /** The value to watch. */
    val big: String? = null,
    val readouts: List<Readout> = emptyList(),
    /** 0..1 while measuring, else null. */
    val progress: Float? = null,
    /** Button labels; null hides the button. */
    val primary: String? = null,
    val secondary: String? = null,
    /** A number field, with its hint and starting value. */
    val inputHint: String? = null,
    val inputValue: String = "",
    val checks: List<Check> = emptyList(),
    val ask: Ask? = null,
)

data class WorkflowState(
    val step: StepView? = null,
    /** What the finished steps measured, by their place in [Workflow.steps]. */
    val results: Map<Int, String> = emptyMap(),
    val findings: List<Finding>? = null,
    val error: String? = null,
) {
    val done get() = findings != null || error != null
}

enum class UserAction { PRIMARY, SECONDARY }

/**
 * A guided test, written as a linear script. It starts at once and moves on when the car's own
 * values show that the user did what it asked; there is a button only where the car cannot tell,
 * and one to skip. Runs on [start]'s scope, so it survives screen changes.
 */
abstract class Workflow(
    val title: String,
    /** Names of the steps, for the list under the current one. One-step tests have none. */
    val steps: List<String> = emptyList(),
) {
    /** Durations are multiplied by this (tests run them faster). */
    var timeScale: Double = 1.0

    private val _state = MutableStateFlow(WorkflowState())
    val state: StateFlow<WorkflowState> = _state.asStateFlow()
    @Volatile private var waiting: CompletableDeferred<UserAction>? = null
    private var job: Job? = null

    /** Text typed in the current step's field. */
    @Volatile var input: String = ""

    /** Which of the current step's checks the user ticked. */
    @Volatile var ticked: Set<Int> = emptySet()

    fun start(scope: CoroutineScope) {
        job = scope.launch {
            try {
                val f = run()
                _state.update { it.copy(step = null, findings = f) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(step = null, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun act(a: UserAction) { waiting?.complete(a) }
    fun cancel() { job?.cancel() }

    protected abstract suspend fun run(): List<Finding>

    protected fun show(v: StepView) = _state.update { it.copy(step = v) }
    protected fun result(index: Int, text: String) = _state.update { it.copy(results = it.results + (index to text)) }

    /** How a wait ended: the car showed it, the user tapped, or it took too long. */
    protected enum class End { SEEN, PRIMARY, SECONDARY, TIME }

    private fun since(t0: Long) = (System.nanoTime() - t0) / 1e9

    /**
     * Shows [view] of the latest [sample] until [seen] has been true for [holdS] seconds, the user
     * taps a button, or [maxS] seconds have passed. Returns how it ended.
     */
    protected suspend fun <T> await(
        sample: suspend () -> T, holdS: Double = 0.0, maxS: Double = Double.MAX_VALUE, everyMs: Long = 40,
        seen: (T) -> Boolean = { false }, view: (T?) -> StepView,
    ): End {
        val tap = CompletableDeferred<UserAction>()
        // Until the first value is in, the last one stays instead of a dash.
        val first = view(null).let { v -> v.copy(big = v.big?.let { b -> _state.value.step?.big?.takeIf { it.takeLast(2) == b.takeLast(2) } ?: b }) }
        input = first.inputValue
        waiting = tap
        show(first)
        val start = System.nanoTime()
        var from: Long? = null
        try {
            while (true) {
                val s = sample()
                from = if (seen(s)) from ?: System.nanoTime() else null
                if (from != null && since(from) >= holdS * timeScale) return End.SEEN
                if (since(start) >= maxS * timeScale) return End.TIME
                show(view(s))
                withTimeoutOrNull(everyMs) { tap.await() }?.let { return if (it == UserAction.PRIMARY) End.PRIMARY else End.SECONDARY }
            }
        } finally {
            waiting = null
        }
    }

    /** Waits for a running engine at 80 °C. One that does not report its temperature is taken as warm. */
    protected suspend fun awaitWarm(obd: ObdService, index: Int) = await(
        sample = { obd.readLive(listOf(0x0C, 0x05)).mapValues { it.value.value } },
        seen = { v -> (v[0x0C] ?: 0.0) > RUNNING_RPM && (v[0x05] ?: 99.0) >= 80 },
    ) { v ->
        val off = v != null && (v[0x0C] ?: 0.0) <= RUNNING_RPM
        StepView(
            index, if (off) "Start the engine" else "Warming up", if (off) "" else "Goes on by itself at ${shown(80.0, "°C")}.",
            big = shown(v?.get(0x05), "°C"), secondary = "Measure now", ask = Ask.IDLE,
        )
    }

    /**
     * Collects samples that [keep] accepts until they cover [seconds]. Time with other values does
     * not count, so a slip only makes it longer. A tap ends it early, with what there is.
     */
    protected suspend fun <T> collect(seconds: Double, sample: suspend () -> T, keep: (T) -> Boolean, view: (T?, Float) -> StepView): List<T> {
        val out = mutableListOf<T>()
        val need = seconds * timeScale
        var got = 0.0
        var last = System.nanoTime()
        await(
            sample = {
                val s = sample()
                val now = System.nanoTime()
                if (keep(s)) {
                    out += s
                    got += ((now - last) / 1e9).coerceAtMost(1.0)
                }
                last = now
                s
            },
            seen = { got >= need },
            view = { s -> view(s, (got / need).toFloat().coerceIn(0f, 1f)) },
        )
        return out
    }
}
