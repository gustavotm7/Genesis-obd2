package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.DigitMode
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Virtual
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ToolColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        content()
        Spacer(Modifier.height(12.dp))
    }
}

/** True when connected; otherwise shows a Connect button and returns false. */
@Composable
internal fun connectedOrPrompt(vm: MainViewModel, onConnect: () -> Unit): Boolean {
    val session by vm.session.state.collectAsStateWithLifecycle()
    if (session !is SessionState.Ready) {
        BigButton("Connect", onConnect)
        return false
    }
    return true
}

private fun f1(v: Double) = "%.1f".format(Locale.US, v)

// ------------------------------------------------------------------ link speed

@Composable
fun LinkSpeedScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.linkTest.state.collectAsStateWithLifecycle()
    val tuning by vm.linkTest.tuning.collectAsStateWithLifecycle()
    ToolColumn {
        SectionCard {
            KV("Response digit", tuning.digit.label, mono = false,
                valueColor = when (tuning.digit) { DigitMode.MESSAGES, DigitMode.FRAMES -> Palette.ok; DigitMode.OFF -> Palette.muted; else -> Palette.ink })
            KV("Timeout (ATST)", tuning.st?.let { "%02X · %d ms".format(it, it * 4) } ?: "%02X · %d ms (default)".format(ObdService.DEFAULT_ST, ObdService.DEFAULT_ST * 4))
            KV("ECUs on 0100", vm.linkTest.ecuCount?.toString() ?: "not read yet")
        }
        if (connectedOrPrompt(vm, onConnect)) {
            BigButton(if (st.running) "Testing…" else "Run speed test", vm.linkTest::run, enabled = !st.running)
        }
        st.error?.let { Text(it, color = Palette.bad) }
        if (st.trials.isNotEmpty()) {
            SectionTitle("Results")
            SectionCard {
                val best = st.trials.filter { it.misses == 0 }.maxOfOrNull { it.hz }
                st.trials.forEachIndexed { i, t ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.label, color = Palette.ink)
                            Text(
                                if (t.misses == 0) "no values lost" else "${t.misses} of ${t.rounds} reads lost values",
                                style = MaterialTheme.typography.labelSmall, color = if (t.misses == 0) Palette.muted else Palette.bad,
                            )
                        }
                        Text("${f1(t.hz)} Hz", style = Mono.copy(fontSize = 16.sp), color = if (t.hz == best) Palette.ok else Palette.ink)
                    }
                }
            }
            if (!st.running) Text("Kept: ${tuning.digit.label}, ATST ${tuning.st?.let { "%02X".format(it) } ?: "default"}. Saved for this vehicle.", color = Palette.ok)
        }
        BigOutlinedButton("Reset to defaults", vm.linkTest::reset, enabled = !st.running)
    }
}

// ------------------------------------------------------------------ monitor tests

@Composable
fun MonitorTestsScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.monitors.state.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    // Read each time the page opens: a drive changes the results, and a code clear starts them over.
    LaunchedEffect(connected) { if (connected) vm.monitors.read() }
    DisposableEffect(Unit) { onDispose { vm.monitors.stop() } }
    Column(Modifier.fillMaxSize()) {
        ToolColumn(Modifier.weight(1f)) {
            st.busy?.let {
                Text(it, color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            st.error?.let { Text(it, color = Palette.bad) }
            st.report?.let { MonitorResults(it) }
        }
        ActionBar {
            if (connected) BarButton("Read again", vm.monitors::read, enabled = st.busy == null) else BarButton("Connect", onConnect, main = true)
        }
    }
}

@Composable
private fun MonitorResults(r: MonitorTests.Report) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionCard {
            val ran = r.tests.count { it.ran }
            val notRun = r.notRun.size
            Text(
                when {
                    r.failed.isNotEmpty() -> "${plural(r.failed.size, "test")} failing"
                    r.close.isNotEmpty() -> "None failing, ${r.close.size} close to a limit"
                    r.tests.isEmpty() && r.o2.isEmpty() -> "No test results"
                    ran == 0 && r.o2.isEmpty() -> "No test has run since the last code clear"
                    else -> "All ${ran + r.o2.size} results within their limits"
                },
                color = when { r.failed.isNotEmpty() -> Palette.bad; r.close.isNotEmpty() || (ran == 0 && r.o2.isEmpty()) -> Palette.warn; else -> Palette.ok },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            )
            if (notRun > 0 && ran > 0) Text("$notRun not run since the last code clear", color = Palette.warn, style = MaterialTheme.typography.bodySmall)
            (r.failed + r.close).forEach { t ->
                Text(
                    "${if (t.failed) "Fail" else "Near limit"}: ${t.midName} · ${t.tidName}",
                    color = if (t.failed) Palette.bad else Palette.warn, style = MaterialTheme.typography.bodySmall,
                )
            }
            r.notes.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.muted) }
        }
        for ((mid, tests) in MonitorTests.byMonitor(r.tests)) {
            SectionTitle(MonitorTests.midName(mid))
            SectionCard {
                tests.forEachIndexed { i, t ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    TestRow(t)
                }
            }
        }
        if (r.o2.isNotEmpty()) {
            SectionTitle("O2 sensor tests (Mode 05)")
            SectionCard {
                r.o2.forEachIndexed { i, t ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    val lim = if (t.min != null && t.max != null && (t.min != 0 || t.max != 0)) {
                        "limits %.3f – %.3f".format(Locale.US, t.scaledLimit(t.min), t.scaledLimit(t.max))
                    } else "no limits"
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${t.sensorName} · ${MonitorTests.tidName(1, t.tid)}", color = Palette.ink)
                            Text(lim, style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                        }
                        Text("%.3f %s".format(Locale.US, t.scaled, t.unit), style = Mono.copy(fontSize = 14.sp),
                            color = when (t.passed) { true -> Palette.ok; false -> Palette.bad; null -> Palette.ink })
                    }
                }
            }
        }
        SectionTitle("Vehicle information (Mode 09)")
        SectionCard {
            r.ecuName?.let { KV("ECU", it) }
            r.calIds.forEachIndexed { i, c -> KV(if (r.calIds.size > 1) "Cal ID ${i + 1}" else "Cal ID", c, copy = c) }
            r.cvns.forEachIndexed { i, c -> KV(if (r.cvns.size > 1) "CVN ${i + 1}" else "CVN", c, copy = c) }
            if (r.calIds.isEmpty() && r.cvns.isEmpty() && r.ecuName == null) Text("Not reported", color = Palette.muted)
        }
        r.iupr?.let { iu ->
            SectionTitle("Monitor run counts (in-use performance)")
            SectionCard {
                KV("Ignition cycles", iu.ignitions.toString())
                KV("OBD drive cycles", iu.obdCond.toString())
                iu.ratios.forEach { ra ->
                    KV(ra.name, "${ra.completions} / ${ra.conditions}" + (ra.ratio?.let { "  (%.2f)".format(Locale.US, it) } ?: ""))
                }
                Text(
                    if (iu.ignitions < 50) "Very low counts: the counters were reset recently (codes cleared, battery or ECU change)."
                    else "Completions / opportunities per monitor. Ratios under about 0.1 mean a monitor rarely gets to run.",
                    style = MaterialTheme.typography.labelSmall, color = if (iu.ignitions < 50) Palette.warn else Palette.muted,
                )
            }
        }
    }
}

@Composable
private fun TestRow(t: MonitorTests.Test) {
    val color = when { !t.ran -> Palette.muted; t.failed -> Palette.bad; t.close -> Palette.warn; else -> Palette.ok }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.tidName, Modifier.weight(1f), color = Palette.ink, style = MaterialTheme.typography.bodyMedium)
            Pill(if (!t.ran) "NOT RUN" else if (t.passed) "PASS" else "FAIL", if (!t.ran) Palette.muted else if (t.passed) Palette.ok else Palette.bad)
        }
        if (t.ran) Text(
            "${t.fmt(t.value)} ${t.shownUnit}".trim() + "   limits ${t.fmt(t.min)} – ${t.fmt(t.max)}" +
                if (t.scaling == null) "  (unit %02X)".format(t.uasid) else "",
            style = Mono.copy(fontSize = 13.sp), color = Palette.muted,
        )
        val m = t.margin
        if (t.ran && m != null && !t.informational) {
            Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.line)) {
                Box(Modifier.fillMaxWidth((m.coerceIn(0.0, 0.5) * 2).toFloat().coerceAtLeast(0.02f)).height(4.dp).background(color))
            }
        }
    }
}

// ------------------------------------------------------------------ triggered capture

@Composable
fun CaptureScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.capture.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    KeepScreenOn(st.armed)
    ToolColumn {
        SectionCard {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !st.armed) { choosing = true }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("When", Modifier.width(80.dp), color = Palette.muted)
                Text(Virtual.name(st.channel), Modifier.weight(1f), color = Palette.ink)
                if (!st.armed) Text("Change", color = Palette.accent)
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(st.above, { vm.capture.set { it.copy(above = true) } }, SegmentedButtonDefaults.itemShape(0, 2), enabled = !st.armed) { Text("goes above") }
                SegmentedButton(!st.above, { vm.capture.set { it.copy(above = false) } }, SegmentedButtonDefaults.itemShape(1, 2), enabled = !st.armed) { Text("goes below") }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                st.threshold, { v -> vm.capture.set { it.copy(threshold = v) } },
                label = { Text("Threshold (${unitShown(Virtual.unit(st.channel))})") }, singleLine = true, enabled = !st.armed,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(st.preS.toString(), { v -> v.toIntOrNull()?.let { n -> vm.capture.set { it.copy(preS = n.coerceIn(1, 60)) } } },
                    label = { Text("Seconds before") }, singleLine = true, enabled = !st.armed, modifier = Modifier.weight(1f))
                OutlinedTextField(st.postS.toString(), { v -> v.toIntOrNull()?.let { n -> vm.capture.set { it.copy(postS = n.coerceIn(1, 120)) } } },
                    label = { Text("Seconds after") }, singleLine = true, enabled = !st.armed, modifier = Modifier.weight(1f))
            }
        }
        if (connectedOrPrompt(vm, onConnect)) {
            if (st.armed) BigButton("Disarm", vm.capture::disarm, color = Palette.bad) else BigButton("Arm", vm.capture::arm)
        }
        st.error?.let { Text(it, color = Palette.bad) }
        if (st.armed) {
            SectionCard {
                Text(
                    if (st.triggered) "TRIGGERED — recording" else "Armed — waiting",
                    color = if (st.triggered) Palette.warn else Palette.ok, fontWeight = FontWeight.SemiBold,
                )
                KV(Virtual.short(st.channel), shown(st.current, Virtual.unit(st.channel), 2))
                KV("Rate", "${f1(st.hz)} Hz")
            }
        }
        if (st.saved.isNotEmpty()) {
            SectionTitle("Captures")
            SectionCard {
                val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                st.saved.forEachIndexed { i, c ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${fmt.format(Date(c.wall))} · ${Virtual.short(c.channel)} peak ${shown(c.peak, Virtual.unit(c.channel), 2)}", color = Palette.ink)
                            Text(c.file.name, style = Mono.copy(fontSize = 11.sp), color = Palette.muted)
                        }
                        TextButton(onClick = { shareCsv(context, c.file) }) { Text("Share") }
                    }
                }
            }
        }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            containerColor = Palette.card,
            title = { Text("Trigger on") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    vm.live.pickable().forEach { id ->
                        Text(
                            "${Virtual.name(id)} (${unitShown(Virtual.unit(id)).ifEmpty { "—" }})",
                            Modifier.fillMaxWidth().clickable {
                                vm.capture.set { if (it.channel == id) it else it.copy(channel = id, threshold = "") }
                                choosing = false
                            }.heightIn(min = 44.dp).padding(vertical = 10.dp),
                            color = if (id == st.channel) Palette.accent else Palette.ink,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Close") } },
        )
    }
}
