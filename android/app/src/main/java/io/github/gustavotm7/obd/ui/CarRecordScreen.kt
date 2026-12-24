package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import kotlinx.coroutines.launch

/** Tests the adapter as soon as the page opens, and shares what this car answered so it can be supported and kept working. */
@Composable
fun CarRecordScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.records.state.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(connected) { if (connected && st.adapter.isEmpty()) vm.records.checkAdapter() }
    Column(Modifier.fillMaxSize()) {
        ToolColumn(Modifier.weight(1f)) {
            (st.busy ?: scan.busy)?.let {
                Text(it, color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            st.message?.let { Text(it, color = Palette.warn) }
            if (st.adapter.isNotEmpty()) SectionCard {
                st.adapter.forEach { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(
                            when (r.ok) { true -> "✓"; false -> "✗"; null -> "–" },
                            color = when (r.ok) { true -> Palette.ok; false -> Palette.bad; null -> Palette.muted },
                            modifier = Modifier.width(22.dp),
                        )
                        Text(r.name, Modifier.weight(1f))
                        Text(r.detail, Modifier.weight(1.2f), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        ActionBar {
            if (!connected) BarButton("Connect", onConnect, main = true) else {
                val idle = st.busy == null && scan.busy == null
                BarButton("Share car record", { scope.launch { vm.records.write()?.let { shareFiles(context, listOf(it), "text/plain") } } }, 1.5f, main = true, enabled = idle)
                BarButton("Check again", vm.records::checkAdapter, enabled = idle)
            }
        }
    }
}
