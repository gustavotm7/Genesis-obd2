package io.github.gustavotm7.obd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.BuildConfig
import io.github.gustavotm7.obd.can.DiffRank
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.vehicles.SignalMapping
import io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow
import java.util.Locale
import kotlinx.coroutines.launch

enum class ToolId(val title: String, val subtitle: String, val advanced: Boolean = false) {
    PERFORMANCE("Performance gauges", "Boost, power ≈, timing, IAT, lambda, peaks"),
    MONITORS("Monitor tests", "Mode 06 results vs limits, calibration ID / CVN, monitor counts"),
    CAPTURE("Triggered capture", "Save the seconds around a condition, for intermittent faults"),
    WHEELS("Wheel speed monitor", "4B1 counters, fault onsets, drive report, calibration"),
    TRACK("Track (lap timer)", "GPS rate check, start/finish and sectors, laps live and from logs"),
    CAR_RECORD("Adapter check, car record", "What this adapter can do; what this car answers, to share"),
    CUSTOM_PIDS("Custom PIDs", "Enhanced PIDs with formulas, Torque CSV import", advanced = true),
    FINDER("Value finder", "Read a module's data blocks, compare two states, save the byte", advanced = true),
    TERMINAL("Terminal", "Guarded raw ELM / OBD / KWP / UDS commands", advanced = true),
    EXPLORER("CAN explorer", "Find IDs, A/B byte ranking, signal mappings", advanced = true),
    LINK("Link speed", "Response digit, timeout and BLE priority: test and tune", advanced = true),
    PROCEDURES("Procedures (test build)", "Record another scan tool; play back on the demo car only", advanced = true);

    companion object {
        /** The procedure recorder is an experiment: it is not in the public (release) build. */
        fun shown(wheels: Boolean): List<ToolId> = entries.filter {
            when (it) {
                WHEELS -> wheels
                PROCEDURES -> BuildConfig.DEBUG
                else -> true
            }
        }
    }
}

@Composable
private fun HubRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(Palette.card).clickable(onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        }
        Text("›", style = MaterialTheme.typography.headlineSmall, color = Palette.muted)
    }
}

/** Tools: guided workflows and instruments; the chosen one opens full-screen with a back row. */
@Composable
fun ToolsScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val open by vm.tool.collectAsStateWithLifecycle()
    val wf by vm.workflows.running.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    BackHandler(enabled = open != null) { vm.openTool(null) }
    BackHandler(enabled = wf != null) { vm.workflows.close() }

    wf?.let { (id, w) ->
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        WorkflowScreen(
            w, onClose = vm.workflows::close, onRestart = { vm.workflows.start(id) },
            onPdf = (w as? PrePurchaseWorkflow)?.let { pw ->
                { findings -> scope.launch { sharePdf(context, vm.reports.writePdf(vm.reports.prePurchase(pw, findings))) } }
            },
        )
        return
    }
    val tool = open
    if (tool == null) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!connected) BigButton("Connect", onConnect, Modifier.padding(top = 4.dp))
            vm.workflows.available.groupBy { it.group }.forEach { (group, list) ->
                SectionTitle(group.title)
                list.forEach { w -> HubRow(w.title, w.subtitle) { if (connected) vm.workflows.start(w) else onConnect() } }
            }
            ToolId.shown(vm.wheels.supported).groupBy { it.advanced }.forEach { (advanced, list) ->
                SectionTitle(if (advanced) "Advanced" else "Instruments")
                list.forEach { t -> HubRow(t.title, t.subtitle) { vm.openTool(t) } }
            }
            Spacer(Modifier.height(12.dp))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().clickable { vm.openTool(null) }.heightIn(min = 44.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("‹ Tools", color = Palette.accent, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(12.dp))
            Text(tool.title, style = MaterialTheme.typography.titleSmall, color = Palette.muted)
        }
        when (tool) {
            ToolId.WHEELS -> WheelsScreen(vm, onGoConnect = onConnect)
            ToolId.PERFORMANCE -> PerformanceScreen(vm, onGoConnect = onConnect)
            ToolId.TERMINAL -> TerminalScreen(vm)
            ToolId.EXPLORER -> ExplorerScreen(vm)
            ToolId.MONITORS -> MonitorTestsScreen(vm, onConnect)
            ToolId.CUSTOM_PIDS -> CustomPidsScreen(vm, onConnect)
            ToolId.CAR_RECORD -> CarRecordScreen(vm, onConnect)
            ToolId.FINDER -> ValueFinderScreen(vm, onConnect)
            ToolId.CAPTURE -> CaptureScreen(vm, onConnect)
            ToolId.LINK -> LinkSpeedScreen(vm, onConnect)
            ToolId.TRACK -> TrackScreen(vm)
            ToolId.PROCEDURES -> if (BuildConfig.DEBUG) ProceduresScreen(vm, onConnect)
        }
    }
}

@Composable
private fun ExplorerScreen(vm: MainViewModel) {
    val st by vm.explorer.state.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val idle = connected && st.busy == null
    var mapFrom by remember { mutableStateOf<SignalMapping?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!connected) Text("Connect to the adapter (or the demo) first.", color = Palette.warn)
        st.busy?.let { Text(it, color = Palette.muted) }
        st.message?.let { Text(it, color = Palette.warn) }

        // 1. Discover
        SectionCard {
            Label("1 · Find the IDs on the bus")
            Text(
                "Listens unfiltered in short bursts (this adapter's buffer fills after a few frames) and pools what it hears.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            BigButton("Find IDs", vm.explorer::discover, enabled = idle)
            // Once a capture exists the list folds away, so the ranking is near the top.
            var showIds by remember(st.a == null && st.b == null) { mutableStateOf(st.a == null && st.b == null) }
            if (st.seen.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${st.selected.size} of ${st.seen.size} IDs ticked", color = Palette.muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showIds = !showIds }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (showIds) "Hide list" else "Show list")
                    }
                }
            }
            if (st.seen.isNotEmpty() && showIds) {
                st.seen.forEach { s ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { vm.explorer.toggle(s.id) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = s.id in st.selected, onCheckedChange = { vm.explorer.toggle(s.id) })
                        Text(s.id, style = Mono, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
                        Column {
                            Text(s.lastData, style = Mono)
                            Text("${s.frames} heard · ${s.dlc} bytes", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                        }
                    }
                }
            }
        }

        // 2. Capture A / B
        SectionCard {
            Label("2 · Capture A and B")
            Text(
                "Capture A in one state (e.g. parked, wheel straight) and B in another (rolling, wheel turned). " +
                    "Each ticked ID is recorded for 1 s.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(st.a?.let { "A ✓ (${it.total})" } ?: "Capture A", { vm.explorer.capture('A') }, Modifier.weight(1f), enabled = idle)
                BigButton(st.b?.let { "B ✓ (${it.total})" } ?: "Capture B", { vm.explorer.capture('B') }, Modifier.weight(1f), enabled = idle)
            }
        }

        // 3. Ranking
        if (st.ranking.isNotEmpty()) {
            SectionCard {
                Label("3 · What changed between A and B")
                st.ranking.take(20).forEachIndexed { i, r ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    RankRow(r) {
                        mapFrom = SignalMapping("", r.id, r.start + 1, r.length)
                    }
                }
            }
        }

        // 4. Mappings
        SectionCard {
            Label("Mapped signals · ${vm.profile.displayName}")
            if (st.mappings.isEmpty()) Text("None yet. Tap a row in the ranking to map it.", color = Palette.muted)
            st.mappings.forEach { m ->
                val watching = st.watching == m
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text(m.name, style = MaterialTheme.typography.titleMedium)
                    Text(m.describe(), style = Mono, color = Palette.muted)
                    if (watching) {
                        Text(
                            (st.watchValue?.let { "%.2f %s".format(Locale.US, it, m.unit) } ?: "waiting for ${m.id}…"),
                            fontSize = 28.sp, fontWeight = FontWeight.SemiBold,
                        )
                        st.watchRaw?.let { Text(it, style = Mono, color = Palette.muted) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (watching) BigOutlinedButton("Stop", vm.explorer::stopWatch, Modifier.weight(1f))
                        else BigOutlinedButton("Watch live", { vm.explorer.watch(m) }, Modifier.weight(1f), enabled = idle)
                        BigOutlinedButton("Edit", { mapFrom = m }, Modifier.weight(1f))
                        BigOutlinedButton("Delete", { vm.explorer.delete(m) }, Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    mapFrom?.let { m -> MappingDialog(m, onDismiss = { mapFrom = null }, onSave = { vm.explorer.save(it); mapFrom = null }) }
}

@Composable
internal fun RankRow(r: DiffRank, note: String? = null, onMap: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onMap).padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("%.1f".format(Locale.US, r.score), color = Palette.muted, style = MaterialTheme.typography.labelMedium)
        }
        Text(r.summary(), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.accent) }
    }
}

@Composable
private fun MappingDialog(start: SignalMapping, onDismiss: () -> Unit, onSave: (SignalMapping) -> Unit) {
    var name by remember { mutableStateOf(start.name) }
    var byteText by remember { mutableStateOf(start.startByte.toString()) }
    var two by remember { mutableStateOf(start.length == 2) }
    var be by remember { mutableStateOf(start.bigEndian) }
    var signed by remember { mutableStateOf(start.signed) }
    var scale by remember { mutableStateOf(start.scale.toString()) }
    var offset by remember { mutableStateOf(start.offset.toString()) }
    var unit by remember { mutableStateOf(start.unit) }
    val result = byteText.toIntOrNull()?.let { b ->
        val sc = scale.toDoubleOrNull()
        val of = offset.toDoubleOrNull()
        if (name.isBlank() || sc == null || of == null || b !in 1..8) null
        else SignalMapping(name.trim(), start.id, b, if (two) 2 else 1, be, signed, sc, of, unit.trim())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Map ${start.id}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name (e.g. Vehicle speed)") }, singleLine = true)
                OutlinedTextField(byteText, { byteText = it.filter(Char::isDigit) }, label = { Text("First byte (1–8)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                ToggleRow("16-bit (this byte and the next)", two) { two = it }
                if (two) ToggleRow("Big-endian (high byte first)", be) { be = it }
                ToggleRow("Signed", signed) { signed = it }
                OutlinedTextField(scale, { scale = it }, label = { Text("Scale") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(offset, { offset = it }, label = { Text("Offset") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(unit, { unit = it }, label = { Text("Unit (metric, e.g. km/h, °, °C)") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { result?.let(onSave) }, enabled = result != null) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}
