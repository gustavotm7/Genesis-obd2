package io.github.gustavotm7.obd.control

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.util.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The one loop that may poll the car: live data, the gauges, a triggered capture, the link test.
 * Starting one ends the one before it, so two screens never fight over the adapter. The Bluetooth
 * link is held in its fast mode while a loop runs.
 */
class Poller(private val scope: CoroutineScope, private val session: ElmSession) {
    private var job: Job? = null

    val connected: Boolean get() = session.state.value is SessionState.Ready

    /**
     * Runs [block] until it returns, fails or is stopped. [onEnd] is always called once at the end,
     * with the error text if it failed.
     */
    @Synchronized
    fun start(onEnd: (error: String?) -> Unit, block: suspend CoroutineScope.() -> Unit) {
        val previous = job
        previous?.cancel()
        job = scope.launch {
            var error: String? = null
            try {
                previous?.join()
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
            } finally {
                onEnd(error)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
    }
}
