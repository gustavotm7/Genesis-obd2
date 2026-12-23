package io.github.gustavotm7.obd.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.CustomPidController
import io.github.gustavotm7.obd.control.ValueFinderController
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.CustomPid
import io.github.gustavotm7.obd.util.hex
import java.util.Locale

@Composable
fun CustomPidsScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.customPids.state.collectAsStateWithLifecycle()
    st.candidates?.let { return CandidatesScreen(vm, it, st.busy, st.message, onConnect) }
    var editing by remember { mutableStateOf<CustomPid?>(null) }
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
            if (text != null) vm.customPids.import(text)
        }
    }
    ToolColumn {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Add PID", { editing = blankPid(vm) }, Modifier.weight(1f))
            BigOutlinedButton("Import file", { pick.launch(arrayOf("*/*")) }, Modifier.weight(1f))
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
                            Text(
                                p.trustLabel(vm.customPids.car), style = MaterialTheme.typography.labelSmall,
                                color = if (p.confirmedOn(vm.customPids.car)) Palette.ok else Palette.warn,
                            )
                            st.tested[p.id]?.let { Text(it, style = Mono.copy(fontSize = 13.sp), color = Palette.accent) }
                        }
                        TextButton(onClick = { vm.customPids.test(p) }, enabled = st.testing == null) {
                            Text(if (st.testing == p.id) "…" else "Test")
                        }
                    }
                }
            }
        }
        Text(
            "Values from any module, for Live data and Triggered capture: a read-only request (services 01, 21, 22, 1A) and a formula. " +
                "Import a Torque CSV (Name, ShortName, ModeAndPID, Equation, Min, Max, Units, Header) or an OBDb " +
                "signal set (github.com/OBDb, file signalsets/v3/default.json).",
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
    }
    editing?.let { CustomPidDialog(vm, it, onDone = { editing = null }) }
}

private fun blankPid(vm: MainViewModel) = CustomPid(0, "", "", "", if (vm.profile.can) "7E0" else "", "", "A")

/** An OBDb file: which of its values does this car really answer? */
@Composable
private fun CandidatesScreen(vm: MainViewModel, c: CustomPidController.Candidates, busy: String?, message: String?, onConnect: () -> Unit) {
    BackHandler(enabled = busy == null) { vm.customPids.closeCandidates() }
    var year by remember { mutableStateOf(c.year?.toString().orEmpty()) }
    ToolColumn {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                year,
                { v ->
                    year = v.filter(Char::isDigit).take(4)
                    if (year.isEmpty() || year.length == 4) vm.customPids.setYear(year.toIntOrNull())
                },
                label = { Text("Model year") }, singleLine = true, enabled = busy == null, modifier = Modifier.width(120.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Text(
                "${c.set.signals} values in ${c.set.commands.size} requests" + (if (c.set.unconfirmed > 0) ", ${c.set.unconfirmed} marked unconfirmed" else "") +
                    if (c.set.skipped > 0) ", ${c.set.skipped} not usable" else "",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Palette.muted,
            )
        }
        (busy ?: message)?.let { Text(it, color = if (busy != null) Palette.muted else Palette.warn) }
        if (connectedOrPrompt(vm, onConnect)) {
            val ticked = c.found.count { it.ticked }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (c.tried) {
                    BigButton("Save $ticked ticked", vm.customPids::saveTicked, Modifier.weight(1f), enabled = busy == null && ticked > 0)
                    BigOutlinedButton("Try again", vm.customPids::tryCandidates, Modifier.weight(1f), enabled = busy == null)
                } else {
                    BigButton("Try on this car", vm.customPids::tryCandidates, Modifier.weight(1f), enabled = busy == null && c.set.commands.isNotEmpty())
                }
            }
        }
        if (c.tried) {
            Text(
                "${c.answered} of the requests answered" + if (c.implausible > 0) ". ${c.implausible} values out of range left out." else ".",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            if (c.found.isNotEmpty()) SectionCard {
                c.found.forEachIndexed { i, f ->
                    if (i > 0) HorizontalDivider(color = Palette.line)
                    Row(Modifier.fillMaxWidth().clickable { vm.customPids.tick(i) }.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = f.ticked, onCheckedChange = { vm.customPids.tick(i) })
                        Column(Modifier.weight(1f)) {
                            Text(f.signal.pid.name)
                            Text(
                                "${f.signal.pid.header} ${f.signal.pid.request}" + if (f.signal.unconfirmed) " · unconfirmed in file" else "",
                                style = Mono.copy(fontSize = 11.sp), color = Palette.muted,
                            )
                        }
                        Text("%.4g %s".format(Locale.US, f.value, f.signal.pid.unit).trim(), style = Mono)
                    }
                }
            }
        }
        Text(
            "Reported by owners of other cars, so a value can answer and still be wrong here. Read-only, car standing still. " +
                "Data: OBDb, CC BY-SA 4.0.",
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
        TextButton(onClick = vm.customPids::closeCandidates, enabled = busy == null) { Text("Close file") }
    }
}

/** Find an undocumented value: blocks of one module, state A, state B, what changed. */
@Composable
fun ValueFinderScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.finder.state.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    var saving by remember { mutableStateOf<CustomPid?>(null) }
    ToolColumn {
        if (!connectedOrPrompt(vm, onConnect)) return@ToolColumn
        (st.busy ?: scan.busy)?.let { Text(it, color = Palette.muted) }
        st.message?.let { Text(it, color = Palette.warn) }
        val idle = st.busy == null && scan.busy == null
        if (scan.modules.isEmpty()) {
            Text("Scan all systems first: the list of modules comes from there.", color = Palette.muted)
            BigButton("Scan all systems", { vm.diag.scan() }, enabled = idle)
            return@ToolColumn
        }
        SectionCard {
            Label("1 · Module and blocks")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                scan.modules.forEach { m -> FilterChip(st.module?.req == m.req, { vm.finder.choose(m) }, { Text(m.name) }, enabled = idle) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ValueFinderController.RANGES.forEach { r -> FilterChip(st.range == r, { vm.finder.choose(r) }, { Text(r.label) }, enabled = idle) }
            }
            if (st.busy != null) {
                BigOutlinedButton("Stop", vm.finder::stop)
            } else {
                BigButton("Read blocks", vm.finder::sweep, enabled = idle && st.module != null)
            }
            st.blocks.entries.take(MAX_BLOCKS).forEach { (request, data) ->
                Text("$request  ${data.hex()}", style = Mono.copy(fontSize = 11.sp), color = Palette.muted, maxLines = 2)
            }
            if (st.blocks.size > MAX_BLOCKS) Text("… ${st.blocks.size} blocks", color = Palette.muted, style = MaterialTheme.typography.labelSmall)
        }
        if (st.blocks.isNotEmpty() && st.swept) SectionCard {
            Label("2 · Two states of the car")
            Text(
                "Change one thing only: brake pressed, wheel turned, engine warmer. Car standing still.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(if (st.a != null) "A ✓" else "Read A", { vm.finder.capture(true) }, Modifier.weight(1f), enabled = idle)
                BigButton(if (st.b != null) "B ✓" else "Read B", { vm.finder.capture(false) }, Modifier.weight(1f), enabled = idle)
            }
        }
        if (st.a != null && st.b != null) SectionCard {
            Label("3 · What changed: tap to save")
            if (st.rows.isEmpty()) Text("Nothing changed in these blocks.", color = Palette.muted)
            st.rows.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider(color = Palette.line)
                RankRow(r.diff, r.hint?.toString()) { saving = vm.finder.pid(r) }
            }
        }
    }
    saving?.let { CustomPidDialog(vm, it, onDone = { saving = null }) }
}

private const val MAX_BLOCKS = 12

/** Adds [pid] (ID 0) or edits it. */
@Composable
private fun CustomPidDialog(vm: MainViewModel, pid: CustomPid, onDone: () -> Unit) {
    val session by vm.session.state.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(pid.name) }
    var short by remember { mutableStateOf(pid.short) }
    var unit by remember { mutableStateOf(pid.unit) }
    var header by remember { mutableStateOf(pid.header) }
    var request by remember { mutableStateOf(pid.request) }
    var formula by remember { mutableStateOf(pid.formula) }
    var confirmed by remember { mutableStateOf(pid.confirmedOn(vm.customPids.car)) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = Palette.card,
        title = { Text(if (pid.id == 0) "Add PID" else "Edit PID") },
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
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = session is SessionState.Ready) { confirmed = !confirmed }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = confirmed, onCheckedChange = { confirmed = it }, enabled = session is SessionState.Ready)
                    Text("I compared it with a known value on this car")
                }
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
                problem = vm.customPids.save(pid.copy(name = name, short = short, unit = unit, header = header, request = request, formula = formula), confirmed)
                if (problem == null) onDone()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (pid.id != 0) TextButton(onClick = { vm.customPids.delete(pid); onDone() }) { Text("Delete", color = Palette.bad) }
                TextButton(onClick = onDone) { Text("Cancel") }
            }
        },
    )
}
