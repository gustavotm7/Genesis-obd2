package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.util.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * The one loop that may poll the car: live data, the gauges, a triggered capture, the link test.
 * Starting one ends the one before it, so two screens never fight over the adapter. The Bluetooth
 * link is held in its fast mode while a loop runs.
 */
class Poller(private val scope: CoroutineScope, private val session: ElmSession) {
    private var job: Job? = null
    private var owner: Any? = null

    /** Loops that have not finished yet, the onEnd call included. A stopped loop still ends its last command. */
    private val ending = mutableSetOf<Job>()

    val connected: Boolean get() = session.state.value is SessionState.Ready

    /**
     * Runs [block] for [by] until it returns, fails or is stopped. [onEnd] is always called once at
     * the end, also when it was stopped before it could begin, with the error text if it failed.
     */
    @Synchronized
    fun start(by: Any, onEnd: (error: String?) -> Unit, block: suspend CoroutineScope.() -> Unit) {
        job?.cancel()
        val before = ending.toList()
        val ended = Job()
        ending += ended
        owner = by
        var error: String? = null
        val j = scope.launch(start = CoroutineStart.LAZY) {
            try {
                before.joinAll()
                session.holdFastLink(true)
                try {
                    block()
                } finally {
                    session.holdFastLink(false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.text
            }
        }
        j.invokeOnCompletion {
            onEnd(error)
            synchronized(this) { ending -= ended }
            ended.complete()
        }
        job = j
        j.start()
    }

    /** Stops the loop if it belongs to [by]; without [by], whichever runs. */
    @Synchronized
    fun stop(by: Any? = null) {
        if (by == null || by === owner) job?.cancel()
    }
}
