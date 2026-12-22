package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.can.DiffRank
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.vehicles.SignalMapping
import kotlinx.coroutines.launch
import java.util.Locale

enum class ToolId(val title: String, val subtitle: String) {
    WHEELS("Wheel speed monitor", "4B1 counters, fault onsets, drive report, calibration"),
    PERFORMANCE("Performance gauges", "Boost, power ≈, timing, IAT, lambda, peaks"),
    TERMINAL("Terminal", "Guarded raw ELM / OBD / KWP / UDS commands"),
    EXPLORER("CAN explorer", "Find IDs, A/B byte ranking, signal mappings"),
    MONITORS("Monitor tests", "Mode 06 results vs limits, calibration ID / CVN, monitor counts"),
    CUSTOM_PIDS("Custom PIDs", "Enhanced PIDs with formulas, Torque CSV import"),
    CAPTURE("Triggered capture", "Save the seconds around a condition, for intermittent faults"),
    LINK("Link speed", "Response digit, timeout and BLE priority: test and tune"),
    TRACK("Track (lap timer)", "GPS rate check, start/finish and sectors, laps live and from logs"),
}

enum class WorkflowId(val title: String, val subtitle: String) {
    PRE_PURCHASE("Pre-purchase check", "All systems, VIN, readiness, codes cleared recently"),
    BATTERY("Battery and charging", "Resting, cranking dip, charging at idle and under load"),
    FUEL_TRIMS("Fuel trims (lean / rich)", "Idle vs 2 500 rpm: vacuum leak, fuel delivery or MAF"),
    MISFIRE("Misfire (coil swap)", "Per-cylinder counts, guided coil swap"),
    SENSORS("Sensor sanity (KOEO)", "Temperatures, MAP vs baro, throttle, MAF at rest"),
    WARM_UP("Thermostat / warm-up", "Coolant curve from cold: stuck-open thermostat (P0128)"),
    TURBO_PULL("Turbo pull", "Boost, spool, taper, timing, λ under boost, heat soak"),
    READINESS("Emissions readiness drive", "Live incomplete monitors with drive hints"),
    AFTER_REPAIR("After-repair check", "Codes before, clear, test drive, compare"),
    WHEEL_SENSOR("Wheel speed sensor (C1207)", "Inspection, ABS codes, highway reproduction drive"),
}

@Composable
private fun HubRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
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
    val wf by vm.workflow.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is io.github.gustavotm7.obd.elm.SessionState.Ready
    androidx.activity.compose.BackHandler(enabled = open != null) { vm.openTool(null) }
    androidx.activity.compose.BackHandler(enabled = wf != null) { vm.closeWorkflow() }

    wf?.let { (_, w) ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        WorkflowScreen(
            w, onClose = vm::closeWorkflow, onRestart = { vm.startWorkflow(wf!!.first) },
            onPdf = (w as? io.github.gustavotm7.obd.workflows.PrePurchaseWorkflow)?.let { pw ->
                { findings -> scope.launch { sharePdf(context, vm.writePdf(vm.reportFromPrePurchase(pw, findings))) } }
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
            SectionTitle("Workflows")
            if (!connected) BigButton("Connect", onConnect)
            WorkflowId.entries.filter { vm.workflowAvailable(it) }.forEach { w ->
                HubRow(w.title, w.subtitle) { if (connected) vm.startWorkflow(w) else onConnect() }
            }
            SectionTitle("Instruments")
            ToolId.entries.filter { it != ToolId.WHEELS || vm.wheels.supported }.forEach { t ->
                HubRow(t.title, t.subtitle) { vm.openTool(t) }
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
            ToolId.CUSTOM_PIDS -> CustomPidsScreen(vm)
            ToolId.CAPTURE -> CaptureScreen(vm, onConnect)
            ToolId.LINK -> LinkSpeedScreen(vm, onConnect)
            ToolId.TRACK -> TrackScreen(vm)
        }
    }
}

@Composable
private fun ExplorerScreen(vm: MainViewModel) {
    val st by vm.explorer.collectAsStateWithLifecycle()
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
            BigButton("Find IDs", vm::discoverIds, enabled = idle)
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
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { vm.toggleId(s.id) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = s.id in st.selected, onCheckedChange = { vm.toggleId(s.id) })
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
                BigButton(st.a?.let { "A ✓ (${it.total})" } ?: "Capture A", { vm.capture('A') }, Modifier.weight(1f), enabled = idle)
                BigButton(st.b?.let { "B ✓ (${it.total})" } ?: "Capture B", { vm.capture('B') }, Modifier.weight(1f), enabled = idle)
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
                        if (watching) BigOutlinedButton("Stop", vm::stopWatch, Modifier.weight(1f))
                        else BigOutlinedButton("Watch live", { vm.watch(m) }, Modifier.weight(1f), enabled = idle)
                        BigOutlinedButton("Edit", { mapFrom = m }, Modifier.weight(1f))
                        BigOutlinedButton("Delete", { vm.deleteMapping(m) }, Modifier.weight(1f))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    mapFrom?.let { m -> MappingDialog(m, onDismiss = { mapFrom = null }, onSave = { vm.saveMapping(it); mapFrom = null }) }
}

@Composable
private fun RankRow(r: DiffRank, onMap: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onMap).padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text("%.1f".format(Locale.US, r.score), color = Palette.muted, style = MaterialTheme.typography.labelMedium)
        }
        Text(r.summary(), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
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
