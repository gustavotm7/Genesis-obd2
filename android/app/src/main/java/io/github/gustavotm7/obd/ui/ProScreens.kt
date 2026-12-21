package io.github.gustavotm7.obd.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.obd.DigitMode
import io.github.gustavotm7.obd.obd.MonitorTests
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.obd.Virtual
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
private fun ToolColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        content()
        Spacer(Modifier.height(12.dp))
    }
}

/** True when connected; otherwise shows a Connect button and returns false. */
@Composable
private fun connectedOrPrompt(vm: MainViewModel, onConnect: () -> Unit): Boolean {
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
    val st by vm.pro.link.collectAsStateWithLifecycle()
    val tuning by vm.pro.tuning.collectAsStateWithLifecycle()
    ToolColumn {
        SectionCard {
            KV("Response digit", tuning.digit.label, mono = false,
                valueColor = when (tuning.digit) { DigitMode.MESSAGES, DigitMode.FRAMES -> Palette.ok; DigitMode.OFF -> Palette.muted; else -> Palette.ink })
            KV("Timeout (ATST)", tuning.st?.let { "%02X · %d ms".format(it, it * 4) } ?: "%02X · %d ms (default)".format(ObdService.DEFAULT_ST, ObdService.DEFAULT_ST * 4))
            KV("ECUs on 0100", vm.pro.ecuCount?.toString() ?: "not read yet")
        }
        Text(
            "With one ECU answering, each request says how many replies to expect, so the adapter stops waiting " +
                "for more. The app checks this against a plain request first and switches it off by itself if replies " +
                "go missing. The test below also tries shorter timeouts and keeps the fastest setting that never lost a value. " +
                "Read-only; run it with the engine idling.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
        if (connectedOrPrompt(vm, onConnect)) {
            BigButton(if (st.running) "Testing…" else "Run speed test", vm.pro::runLinkTest, enabled = !st.running)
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
        BigOutlinedButton("Reset to defaults", vm.pro::resetLink, enabled = !st.running)
    }
}

// ------------------------------------------------------------------ monitor tests

@Composable
fun MonitorTestsScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.pro.monitors.collectAsStateWithLifecycle()
    ToolColumn {
        Text(
            "The engine ECU's own test results with its pass limits (Mode 06), O2 sensor tests on older protocols " +
                "(Mode 05), and calibration and monitor counts (Mode 09). Read-only.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
        if (connectedOrPrompt(vm, onConnect)) {
            BigButton(st.busy ?: if (st.report == null) "Read monitor tests" else "Read again", vm.pro::readMonitors, enabled = st.busy == null)
        }
        st.error?.let { Text(it, color = Palette.bad) }
        val r = st.report ?: return@ToolColumn
        SectionCard {
            val fails = r.failed.size
            val close = r.close.size
            Text(
                when {
                    fails > 0 -> "$fails test(s) failing"
                    close > 0 -> "All passing, $close close to a limit"
                    r.tests.isEmpty() && r.o2.isEmpty() -> "No test results"
                    else -> "All ${r.tests.size + r.o2.size} results within limits"
                },
                color = when { fails > 0 -> Palette.bad; close > 0 -> Palette.warn; else -> Palette.ok },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            )
            (r.failed + r.close).forEach { t ->
                Text(
                    "${if (t.passed) "Near limit" else "Fail"}: ${t.midName} · ${t.tidName}",
                    color = if (t.passed) Palette.warn else Palette.bad, style = MaterialTheme.typography.bodySmall,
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
            Text(
                "The calibration ID names the ECU software; the CVN is its checksum. A CVN that differs from another car " +
                    "with the same calibration ID points to modified (tuned) software.",
                style = MaterialTheme.typography.labelSmall, color = Palette.muted,
            )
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
    val color = when {
        !t.passed -> Palette.bad
        !t.informational && (t.margin ?: 1.0) < 0.10 -> Palette.warn
        else -> Palette.ok
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.tidName, Modifier.weight(1f), color = Palette.ink, style = MaterialTheme.typography.bodyMedium)
            Pill(if (t.passed) "PASS" else "FAIL", if (t.passed) Palette.ok else Palette.bad)
        }
        Text(
            "${t.fmt(t.value)} ${t.unit}".trim() + "   limits ${t.fmt(t.min)} – ${t.fmt(t.max)}" +
                if (t.scaling == null) "  (unit %02X)".format(t.uasid) else "",
            style = Mono.copy(fontSize = 13.sp), color = Palette.muted,
        )
        val m = t.margin
        if (m != null && !t.informational) {
            Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Palette.line)) {
                Box(Modifier.fillMaxWidth((m.coerceIn(0.0, 0.5) * 2).toFloat().coerceAtLeast(0.02f)).height(4.dp).background(color))
            }
        }
    }
}

// ------------------------------------------------------------------ custom PIDs

@Composable
fun CustomPidsScreen(vm: MainViewModel) {
    val st by vm.pro.custom.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<CustomPid?>(null) }
    var adding by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            if (text != null) vm.pro.importCustom(text)
        }
    }
    ToolColumn {
        Text(
            "Enhanced values from any module: a read-only request (services 01, 21, 22, 1A) and a formula over the reply " +
                "bytes A, B, C … Custom PIDs show up in Live data and Triggered capture.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Add PID", { adding = true }, Modifier.weight(1f))
            BigOutlinedButton("Import CSV", { pick.launch(arrayOf("text/*", "*/*")) }, Modifier.weight(1f))
        }
        st.message?.let { Text(it, color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
        if (st.pids.isEmpty()) {
            Text("No custom PIDs for ${vm.profile.displayName} yet.", color = Palette.muted)
        } else {
            SectionCard {
                st.pids.forEachIndexed { i, p ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    Row(
                        Modifier.fillMaxWidth().clickable { editing = p }.heightIn(min = 56.dp).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, color = Palette.ink)
                            Text(
                                "${p.header.ifEmpty { "default" }} · ${p.request} · ${p.formula}" + if (p.unit.isNotEmpty()) " ${p.unit}" else "",
                                style = Mono.copy(fontSize = 12.sp), color = Palette.muted,
                            )
                            st.tested[p.id]?.let { Text(it, style = Mono.copy(fontSize = 13.sp), color = Palette.accent) }
                        }
                        TextButton(onClick = { vm.pro.testCustom(p) }, enabled = st.testing == null) {
                            Text(if (st.testing == p.id) "…" else "Test")
                        }
                    }
                }
            }
        }
        Text(
            "CSV import uses Torque's layout: Name, ShortName, ModeAndPID, Equation, Min, Max, Units, Header. " +
                "Lines with requests that write or are not allowed are skipped.",
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
    }
    if (adding || editing != null) {
        CustomPidDialog(vm, editing, onDone = { adding = false; editing = null })
    }
}

@Composable
private fun CustomPidDialog(vm: MainViewModel, pid: CustomPid?, onDone: () -> Unit) {
    var name by remember { mutableStateOf(pid?.name ?: "") }
    var short by remember { mutableStateOf(pid?.short ?: "") }
    var unit by remember { mutableStateOf(pid?.unit ?: "") }
    var header by remember { mutableStateOf(pid?.header ?: if (vm.profile.can) "7E0" else "") }
    var request by remember { mutableStateOf(pid?.request ?: "") }
    var formula by remember { mutableStateOf(pid?.formula ?: "A") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = Palette.card,
        title = { Text(if (pid == null) "Add PID" else "Edit PID") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(short, { short = it }, label = { Text("Short") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(unit, { unit = it }, label = { Text("Unit") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(header, { header = it.uppercase() }, label = { Text("Header") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(request, { request = it.uppercase() }, label = { Text("Request") }, singleLine = true, modifier = Modifier.weight(1.4f))
                }
                OutlinedTextField(formula, { formula = it }, label = { Text("Formula") }, singleLine = true, textStyle = Mono)
                Text(
                    "Header: 7E0 engine, 7D1 ESC (BK2), empty = default. Formula: A, B … are the bytes after the reply's echo, " +
                        "e.g. (A*256+B)/4, signed(A), {A:3} for bit 3.",
                    style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                )
                problem?.let { Text(it, color = Palette.bad) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                problem = vm.pro.saveCustom(pid?.id, name, short, unit, header, request, formula)
                if (problem == null) onDone()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (pid != null) TextButton(onClick = { vm.pro.deleteCustom(pid); onDone() }) { Text("Delete", color = Palette.bad) }
                TextButton(onClick = onDone) { Text("Cancel") }
            }
        },
    )
}

// ------------------------------------------------------------------ triggered capture

@Composable
fun CaptureScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.pro.capture.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var choosing by remember { mutableStateOf(false) }
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(st.armed) {
        hostView.keepScreenOn = st.armed
        onDispose { hostView.keepScreenOn = false }
    }
    ToolColumn {
        Text(
            "Polls your Live data selection and saves a CSV of the seconds before and after the condition — for faults " +
                "that only show now and then. It re-arms once the value is back on the other side.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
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
                SegmentedButton(st.above, { vm.pro.setCapture { it.copy(above = true) } }, SegmentedButtonDefaults.itemShape(0, 2), enabled = !st.armed) { Text("goes above") }
                SegmentedButton(!st.above, { vm.pro.setCapture { it.copy(above = false) } }, SegmentedButtonDefaults.itemShape(1, 2), enabled = !st.armed) { Text("goes below") }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                st.threshold, { v -> vm.pro.setCapture { it.copy(threshold = v) } },
                label = { Text("Threshold (${Virtual.unit(st.channel)})") }, singleLine = true, enabled = !st.armed,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(st.preS.toString(), { v -> v.toIntOrNull()?.let { n -> vm.pro.setCapture { it.copy(preS = n.coerceIn(1, 60)) } } },
                    label = { Text("Seconds before") }, singleLine = true, enabled = !st.armed, modifier = Modifier.weight(1f))
                OutlinedTextField(st.postS.toString(), { v -> v.toIntOrNull()?.let { n -> vm.pro.setCapture { it.copy(postS = n.coerceIn(1, 120)) } } },
                    label = { Text("Seconds after") }, singleLine = true, enabled = !st.armed, modifier = Modifier.weight(1f))
            }
        }
        if (connectedOrPrompt(vm, onConnect)) {
            if (st.armed) BigButton("Disarm", vm.pro::disarm, color = Palette.bad) else BigButton("Arm", vm.pro::arm)
        }
        st.error?.let { Text(it, color = Palette.bad) }
        if (st.armed) {
            SectionCard {
                Text(
                    if (st.triggered) "TRIGGERED — recording" else "Armed — waiting",
                    color = if (st.triggered) Palette.warn else Palette.ok, fontWeight = FontWeight.SemiBold,
                )
                KV(Virtual.short(st.channel), st.current?.let { "%.2f %s".format(Locale.US, it, Virtual.unit(st.channel)) } ?: "–")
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
                            Text("${fmt.format(Date(c.wall))} · ${Virtual.short(c.channel)} peak %.2f".format(Locale.US, c.peak), color = Palette.ink)
                            Text(c.file.name, style = Mono.copy(fontSize = 11.sp), color = Palette.muted)
                        }
                        TextButton(onClick = {
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", c.file)
                            val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            context.startActivity(Intent.createChooser(send, c.file.name))
                        }) { Text("Share") }
                    }
                }
            }
        }
        Text(
            "Values polled: the trigger plus your Live data selection. Fewer values give a faster rate.",
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            containerColor = Palette.card,
            title = { Text("Trigger on") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    vm.livePickable.forEach { id ->
                        Text(
                            "${Virtual.name(id)} (${Virtual.unit(id).ifEmpty { "—" }})",
                            Modifier.fillMaxWidth().clickable {
                                vm.pro.setCapture { it.copy(channel = id) }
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
