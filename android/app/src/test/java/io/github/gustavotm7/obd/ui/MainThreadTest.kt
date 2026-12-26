package io.github.gustavotm7.obd.ui

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app changes its values in the background, and Compose draws them on the main thread. The first
 * version of the test rule drew wherever the news came from, and now and then a test failed for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MainThreadTest : ScreenRig() {
    @Test fun screensAreDrawnOnTheMainThread() {
        val value = MutableStateFlow(0)
        val elsewhere = Collections.synchronizedSet(mutableSetOf<String>())
        rule.runOnUiThread {
            rule.activity.setContent {
                val v by value.collectAsState()
                if (Looper.myLooper() != Looper.getMainLooper()) elsewhere += Thread.currentThread().name
                Text("Value $v")
            }
        }
        rule.waitForIdle()
        // The old rule goes wrong when the test's clock moves on just as the background asks for a frame.
        val work = CoroutineScope(Dispatchers.Default).launch { repeat(UPDATES) { value.value++; if (it % 4 == 0) delay(1) } }
        while (work.isActive) rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        shows("Value $UPDATES")
        assertEquals(emptySet<String>(), elsewhere)
    }

    private companion object {
        const val UPDATES = 8000
    }
}
