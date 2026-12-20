package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.PidValue
import java.util.Locale

/** Dashboard, and engine (standard OBD-II) plus ABS diagnostics. */
@Composable
fun DiagScreen(vm: MainViewModel, onGoConnect: () -> Unit) {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            listOf("Dashboard", "Engine", "Modules").forEachIndexed { i, label ->
                SegmentedButton(
                    selected = sub == i,
                    onClick = { sub = i },
                    shape = SegmentedButtonDefaults.itemShape(i, 3),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(label, maxLines = 1) }
            }
        }
        when (sub) {
            0 -> DashboardView(vm, onGoConnect)
            1 -> DiagnosticsView(vm, onGoConnect)
            else -> ModulesView(vm, onGoConnect)
        }
    }
}

@Composable
private fun DashboardView(vm: MainViewModel, onGoConnect: () -> Unit) {
    val e by vm.engine.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val v = e.values
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(e.live) {
        hostView.keepScreenOn = e.live
        onDispose { hostView.keepScreenOn = false }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!connected) {
            BigButton("Go to Connect", onGoConnect)
        } else if (e.live) {
            BigButton("Stop", vm::stopLive, color = Palette.bad)
        } else {
            BigButton("Start dashboard", { vm.startLive(dash = true) })
        }
        e.message?.let { Text(it, color = Palette.warn) }
        val map = v[0x0B]?.value
        val baro = v[0x33]?.value
        val boost = if (map != null && baro != null) (map - baro) / 100 else null
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Gauge("Boost", boost?.let { "%+.2f".format(Locale.US, it) }, "bar", Modifier.weight(1f), big = true,
                color = if ((boost ?: 0.0) > 0) Palette.warn else Palette.ink,
                sub = e.peakBoostBar?.let { "peak %+.2f".format(Locale.US, it) })
            Gauge("Power ≈", e.power?.let { "%.0f".format(Locale.US, it.cv) }, "CV", Modifier.weight(1f), big = true,
                sub = listOfNotNull(e.peakCv?.let { "peak %.0f".format(Locale.US, it) }, e.power?.torqueNm?.let { "%.0f N·m".format(Locale.US, it) }).joinToString(" · ").ifEmpty { null })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Gauge("RPM", v[0x0C]?.text(), "", Modifier.weight(1f))
            Gauge("Timing", v[0x0E]?.let { "%.1f".format(Locale.US, it.value) }, "°", Modifier.weight(1f),
                sub = e.minTiming?.let { "min %.1f".format(Locale.US, it) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Gauge("Intake air", v[0x0F]?.text(), "°C", Modifier.weight(1f))
            val lam = v[0x24] ?: v[0x34]
            Gauge("Lambda", lam?.text(), "", Modifier.weight(1f),
                color = when { lam == null -> Palette.ink; lam.value < 0.75 -> Palette.warn; lam.value > 1.05 -> Palette.bad; else -> Palette.ink })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Gauge("Throttle", v[0x11]?.text(), "%", Modifier.weight(1f))
            Gauge("Coolant", v[0x05]?.text(), "°C", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Gauge("MAP", map?.let { "%.0f".format(Locale.US, it) }, "kPa", Modifier.weight(1f))
            Gauge("Speed", v[0x0D]?.text(), "km/h", Modifier.weight(1f))
        }
        BigOutlinedButton("Reset peaks", vm::resetPeaks)
        Text(
            "Boost = manifold pressure − barometric. Power is an estimate from air flow" +
                (e.power?.let { " (${it.method})" } ?: "") + ", assuming 30 % thermal efficiency: " +
                "useful for comparing runs, not a dyno figure. 1 CV = 735.5 W.",
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Gauge(label: String, value: String?, unit: String, modifier: Modifier, big: Boolean = false, color: androidx.compose.ui.graphics.Color = Palette.ink, sub: String? = null) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Palette.card, contentColor = Palette.ink),
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = Palette.muted)
            Row(verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                Text(value ?: "–", fontSize = if (big) 40.sp else 30.sp, fontWeight = FontWeight.SemiBold, color = color)
                if (unit.isNotEmpty()) Text(" $unit", color = Palette.muted, modifier = Modifier.padding(bottom = 6.dp))
            }
            sub?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.muted) }
        }
    }
}

@Composable
private fun DiagnosticsView(vm: MainViewModel, onGoConnect: () -> Unit) {
    val e by vm.engine.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val idle = connected && e.busy == null

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        if (!connected) {
            SectionCard {
                Text("Not connected", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                BigButton("Go to Connect", onGoConnect)
            }
        }
        e.busy?.let { Text(it, color = Palette.muted) }
        e.message?.let { Text(it, color = Palette.warn) }

        // Live data
        SectionCard {
            Label("Engine live data")
            Spacer(Modifier.height(8.dp))
            if (e.live) BigButton("Stop live data", vm::stopLive, color = Palette.bad)
            else BigButton("Start live data", { vm.startLive() }, enabled = connected)
            if (e.values.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                LiveGrid(e.values)
            }
            e.supported?.let { sup ->
                Spacer(Modifier.height(8.dp))
                Text(
                    "${sup.size} PIDs supported. Boost = manifold pressure − barometric.",
                    style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                )
            }
        }

        // Codes and readiness
        SectionCard {
            Label("Engine codes and readiness")
            val c = e.codes
            if (c == null) {
                Text("Not read yet", color = Palette.muted)
            } else {
                CodeList("Stored (03)", c.stored)
                CodeList("Pending (07)", c.pending)
                CodeList("Permanent (0A)", c.permanent)
                c.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
            }
            e.readiness?.let { r ->
                Spacer(Modifier.height(8.dp))
                Text(
                    "Check-engine light ${if (r.milOn) "ON" else "off"} · ${r.dtcCount} code(s) reported",
                    color = if (r.milOn) Palette.bad else Palette.ink,
                )
                r.monitors.forEach { m ->
                    Text(
                        (if (m.complete) "✓ " else "… ") + m.name + if (m.complete) "" else " (not complete)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (m.complete) Palette.ok else Palette.warn,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigOutlinedButton("Read", vm::readEngineCodes, Modifier.weight(1f), enabled = idle)
                BigOutlinedButton("Clear (04)", vm::askClearEngine, Modifier.weight(1f), enabled = idle)
            }
        }

        // Freeze frame
        SectionCard {
            Label("Freeze frame (02)")
            val f = e.freeze
            when {
                f == null -> Text("Not read yet", color = Palette.muted)
                f.cause == null -> Text("No freeze frame stored")
                else -> {
                    Text("Stored by ${f.cause}", style = MaterialTheme.typography.titleMedium)
                    f.values.forEach { v -> ValueRow(v) }
                }
            }
            Spacer(Modifier.height(12.dp))
            BigOutlinedButton("Read freeze frame", vm::readFreezeFrame, enabled = idle)
        }

        // VIN
        SectionCard {
            Label("Vehicle identification (09 02)")
            val v = e.vin
            if (v == null) {
                Text("Not read yet", color = Palette.muted)
            } else {
                Text(v, style = Mono.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold)
                Text(
                    listOfNotNull(ObdService.maker(v), ObdService.modelYear(v)?.let { "model year $it" }).joinToString(" · "),
                    color = Palette.muted,
                )
            }
            Spacer(Modifier.height(12.dp))
            BigOutlinedButton("Read VIN", vm::readVin, enabled = idle)
        }

        AbsCard(vm)
        Spacer(Modifier.height(12.dp))
    }

    if (e.confirmClear) {
        AlertDialog(
            onDismissRequest = vm::cancelClearEngine,
            title = { Text("Clear engine codes?") },
            text = {
                Text(
                    "Mode 04 erases engine fault codes, freeze frame data and readiness monitors. " +
                        "Readiness will show 'not complete' until the car has done its drive cycles. " +
                        "Read and note the codes first.",
                )
            },
            confirmButton = { TextButton(onClick = vm::clearEngine) { Text("Clear", color = Palette.bad) } },
            dismissButton = { TextButton(onClick = vm::cancelClearEngine) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LiveGrid(values: Map<Int, PidValue>) {
    val items = mutableListOf<Triple<String, String, String>>()
    fun add(pid: Int, label: String) = values[pid]?.let { items += Triple(label, it.text(), it.unit) }
    add(0x0C, "RPM")
    add(0x0D, "Speed")
    val map = values[0x0B]?.value
    val baro = values[0x33]?.value
    if (map != null && baro != null) {
        val boost = map - baro
        items += Triple("Boost", "%.2f".format(Locale.US, boost / 100), "bar")
    }
    add(0x0B, "MAP")
    add(0x05, "Coolant")
    add(0x0F, "Intake air")
    add(0x0E, "Timing")
    add(0x11, "Throttle")
    add(0x04, "Load")
    add(0x06, "STFT")
    add(0x07, "LTFT")
    add(0x24, "Lambda")
    add(0x34, "Lambda")
    add(0x44, "Cmd lambda")
    add(0x42, "Voltage")
    add(0x5C, "Oil")
    add(0x33, "Baro")
    items.chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 5.dp)) {
            row.forEach { (label, value, unit) ->
                Card(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Palette.bg, contentColor = Palette.ink),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                        Text("$value $unit", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun CodeList(title: String, codes: List<Dtc>) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(title, Modifier.width(140.dp), color = Palette.muted)
        Text(if (codes.isEmpty()) "none" else codes.joinToString("  ") { it.code }, color = if (codes.isEmpty()) Palette.ok else Palette.bad)
    }
}

@Composable
private fun ValueRow(v: PidValue) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(v.name, Modifier.width(180.dp), color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
        Text("${v.text()} ${v.unit}", style = MaterialTheme.typography.bodyMedium)
    }
}

/** All-module scan: every module found, its identification and codes, and the health report. */
@Composable
private fun ModulesView(vm: MainViewModel, onGoConnect: () -> Unit) {
    val st by vm.scan.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val idle = connected && st.busy == null
    val context = androidx.compose.ui.platform.LocalContext.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!connected) BigButton("Go to Connect", onGoConnect)
        SectionCard {
            Label("All-module scan (read-only)")
            Text(
                "Sends 'tester present' (3E 00, changes nothing) to each likely diagnostic address, then reads " +
                    "identification and stored codes from every module that answers. About 15 s.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            BigButton(if (st.scanned) "Scan again" else "Scan all modules", vm::scanModules, enabled = idle)
            st.busy?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Palette.muted) }
            st.message?.let { Spacer(Modifier.height(6.dp)); Text(it, color = Palette.warn) }
        }

        if (st.scanned && st.modules.isEmpty()) {
            Text("No module answered. Is the ignition on?", color = Palette.warn)
        }
        st.modules.forEach { m -> ModuleCard(m, idle, onRead = { vm.rereadModule(m) }, onClear = { vm.askClearModule(m) }) }

        if (st.scanned) {
            BigButton("Share health report", {
                val text = vm.healthReport()
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, "Vehicle health report")
                    putExtra(android.content.Intent.EXTRA_TEXT, text)
                }
                context.startActivity(android.content.Intent.createChooser(send, "Share health report"))
            })
        }
        Spacer(Modifier.height(12.dp))
    }

    st.confirmClear?.let { m ->
        AlertDialog(
            onDismissRequest = vm::cancelClearModule,
            title = { Text("Clear codes: ${m.name}?") },
            text = {
                Text(
                    "Sends KWP 14 FF 00 to ${m.req} (UDS 14 FF FF FF if KWP is refused). This erases the module's " +
                        "stored codes. Note or share them first.",
                )
            },
            confirmButton = { TextButton(onClick = vm::clearModule) { Text("Clear", color = Palette.bad) } },
            dismissButton = { TextButton(onClick = vm::cancelClearModule) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ModuleCard(m: io.github.gustavotm7.obd.diag.ModuleInfo, enabled: Boolean, onRead: () -> Unit, onClear: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(m.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("${m.req}/${m.resp}", style = Mono, color = Palette.muted)
        }
        Text(
            listOfNotNull(
                when (m.nameSource) {
                    io.github.gustavotm7.obd.diag.NameSource.CONFIRMED -> "confirmed on this car"
                    io.github.gustavotm7.obd.diag.NameSource.STANDARD -> "standard OBD address"
                    io.github.gustavotm7.obd.diag.NameSource.LIKELY -> "likely, from the part number"
                    io.github.gustavotm7.obd.diag.NameSource.UNKNOWN -> "not identified"
                },
                m.protocol,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
        m.ident.forEach { Text("${it.label}: ${it.text}", style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(6.dp))
        val c = m.codes
        when {
            c == null -> Text("Codes not read", color = Palette.muted)
            !c.ok -> Text(c.message, color = Palette.warn, style = MaterialTheme.typography.bodySmall)
            c.codes.isEmpty() -> Text("No codes stored", color = Palette.ok)
            else -> c.codes.forEach { d ->
                Text("${d.code}  status ${d.statusHex}", style = MaterialTheme.typography.titleSmall, color = Palette.bad)
                Text(d.description ?: "No description stored for this code", style = MaterialTheme.typography.bodySmall)
                if (d.statusText.isNotEmpty()) Text(d.statusText, style = MaterialTheme.typography.labelSmall, color = Palette.muted)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigOutlinedButton("Read", onRead, Modifier.weight(1f), enabled = enabled)
            BigOutlinedButton("Clear", onClear, Modifier.weight(1f), enabled = enabled && c?.ok == true)
        }
    }
}
