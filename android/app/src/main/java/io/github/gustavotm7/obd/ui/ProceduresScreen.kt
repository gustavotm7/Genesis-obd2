package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.procedures.EngineState

/** Test build only: record what another scan tool does to a module, and play it on the demo car. */
@Composable
fun ProceduresScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.procedures.state.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    var engine by remember { mutableStateOf(EngineState.OFF) }
    var name by remember { mutableStateOf("") }
    KeepScreenOn(st.busy)
    ToolColumn {
        if (!connectedOrPrompt(vm, onConnect)) return@ToolColumn
        (st.running ?: scan.busy)?.let { Text(it, color = Palette.muted) }
        st.message?.let { Text(it, color = Palette.warn) }
        if (st.running != null) BigButton("STOP", vm.procedures::stopPlaying, color = Palette.bad)
        val idle = !st.busy && scan.busy == null
        if (scan.modules.isEmpty()) {
            Text("Scan all systems first: the list of modules comes from there.", color = Palette.muted)
            BigButton("Scan all systems", { vm.diag.scan() }, enabled = idle)
            return@ToolColumn
        }
        SectionCard {
            Label("1 · Record another scan tool")
            Text(
                "Connect the other tool to the same car (splitter cable), start here, then run the procedure there. This app only listens.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                scan.modules.forEach { m -> FilterChip(st.module?.req == m.req, { vm.procedures.choose(m) }, { Text(m.name) }, enabled = idle) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(engine == EngineState.OFF, { engine = EngineState.OFF }, { Text("Engine off") }, enabled = idle)
                FilterChip(engine == EngineState.RUNNING, { engine = EngineState.RUNNING }, { Text("Engine running") }, enabled = idle)
            }
            if (st.recording) BigButton("Stop recording", vm.procedures::stopRecording, color = Palette.bad)
            else BigButton("Record", { vm.procedures.record(engine) }, enabled = idle && st.module != null)
            st.heard.takeLast(12).forEach { Text(it.toString(), style = Mono.copy(fontSize = 11.sp), color = Palette.muted) }
        }
        st.draft?.let { d ->
            SectionCard {
                Label("2 · Save")
                (d.steps.map { "send  $it" } + d.stop.map { "stop  $it" }).forEach { Text(it, style = Mono.copy(fontSize = 11.sp)) }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                BigButton("Save", { vm.procedures.save(name); name = "" })
            }
        }
        if (st.saved.isNotEmpty()) SectionCard {
            Label("Saved")
            Text("Playing works on the demo car only, and only while it stands still.", color = Palette.warn, style = MaterialTheme.typography.bodySmall)
            BigOutlinedButton("Connect the parked demo car", vm.connection::connectParkedDemo, enabled = idle)
            st.saved.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider(color = Palette.line)
                Text(p.name)
                Text("${p.module.req} · ${p.partNumber} · ${p.steps.size} steps · max ${p.maxSeconds} s", style = Mono.copy(fontSize = 11.sp), color = Palette.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("Play on demo", { vm.procedures.play(p) }, Modifier.weight(1f), enabled = idle && vm.procedures.canPlay)
                    BigOutlinedButton("Delete", { vm.procedures.delete(p) }, Modifier.weight(1f), enabled = idle)
                }
            }
        }
    }
}
