package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** Tests the adapter, and shares what this car answered so it can be supported and kept working. */
@Composable
fun CarRecordScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.records.state.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    ToolColumn {
        if (!connectedOrPrompt(vm, onConnect)) return@ToolColumn
        (st.busy ?: scan.busy)?.let { Text(it, color = Palette.muted) }
        st.message?.let { Text(it, color = Palette.warn) }
        val idle = st.busy == null && scan.busy == null
        SectionCard {
            Label("Adapter")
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
            Spacer(Modifier.height(6.dp))
            BigOutlinedButton("Check adapter", vm.records::checkAdapter, enabled = idle)
        }
        SectionCard {
            Label("Car record")
            Text(
                if (scan.scanned) "${scan.modules.size} modules scanned" else "Scan all systems first",
                color = if (scan.scanned) Palette.ink else Palette.warn,
            )
            Text(
                "Every read-only reply of this session, as a text file. The last 6 characters of the VIN are left out.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(6.dp))
            if (scan.scanned) {
                BigButton("Share car record", { scope.launch { vm.records.write()?.let { shareFiles(context, listOf(it), "text/plain") } } }, enabled = idle)
            } else {
                BigButton("Scan all systems", { vm.diag.scan() }, enabled = idle)
            }
        }
    }
}
