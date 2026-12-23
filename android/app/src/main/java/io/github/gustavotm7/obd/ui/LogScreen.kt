package io.github.gustavotm7.obd.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import io.github.gustavotm7.obd.support.Support
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun LogScreen(vm: MainViewModel) {
    var viewing by remember { mutableStateOf<File?>(null) }
    BackHandler(enabled = viewing != null) { viewing = null }
    viewing?.let { f ->
        LogViewer(f, onBack = { viewing = null })
        return
    }
    LogList(vm, onView = { vm.logger.flush(); viewing = it })
}

@Composable
private fun LogList(vm: MainViewModel, onView: (File) -> Unit) {
    val context = LocalContext.current
    val current = vm.logger.file
    var rows by remember { mutableLongStateOf(vm.logger.rowCount) }
    var tail by remember { mutableStateOf<List<String>>(emptyList()) }
    var older by remember { mutableStateOf<List<File>>(emptyList()) }

    var deleting by remember { mutableStateOf<List<File>>(emptyList()) }
    if (deleting.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { deleting = emptyList() },
            containerColor = Palette.card,
            title = { Text(if (deleting.size == 1) "Delete this log?" else "Delete ${deleting.size} logs?") },
            text = { Text(if (deleting.size == 1) deleting.first().name else "Every earlier session and capture on this phone. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting.forEach { it.delete() }
                    older = older - deleting.toSet()
                    deleting = emptyList()
                }) { Text("Delete", color = Palette.bad) }
            },
            dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("Cancel") } },
        )
    }

    LaunchedEffect(Unit) {
        while (true) {
            rows = vm.logger.rowCount
            tail = withContext(Dispatchers.IO) { runCatching { Support.tail(current, 8_000).takeLast(25) }.getOrDefault(emptyList()) }
            older = withContext(Dispatchers.IO) {
                vm.logDir.listFiles { f -> f.name.endsWith(".csv") && f != current }
                    ?.sortedByDescending { it.name }.orEmpty()
            }
            delay(1500)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }
        item {
            SectionCard {
                Label("This session")
                Text(current.name, style = MaterialTheme.typography.titleMedium)
                Text("$rows rows · ${current.length() / 1024} KB", color = Palette.muted)
                Spacer(Modifier.height(12.dp))
                BigButton("Share CSV", { vm.logger.flush(); shareCsv(context, current) })
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigOutlinedButton("View", { onView(current) }, Modifier.weight(1f))
                    if (vm.logAnalysis.supported) BigOutlinedButton("Analyse", { vm.logAnalysis.analyse(current) }, Modifier.weight(1f))
                }
            }
        }
        item {
            SectionCard {
                Label("Latest rows")
                Spacer(Modifier.height(6.dp))
                tail.forEach { Text(it, style = Mono, color = Palette.muted, maxLines = 2) }
            }
        }
        if (vm.logAnalysis.supported) item { AnalyseCard(vm) }
        if (older.isNotEmpty()) {
            item {
                SectionCard {
                    Label("Earlier sessions and captures")
                    older.forEachIndexed { i, f ->
                        if (i > 0) HorizontalDivider(color = Palette.line)
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium)
                                    Text("${f.length() / 1024} KB", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                                }
                                TextButton(onClick = { deleting = listOf(f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete", color = Palette.bad) }
                            }
                            Row {
                                TextButton(onClick = { onView(f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("View") }
                                // Triggered captures are value tables, not session logs: nothing to analyse or replay.
                                if (vm.logAnalysis.supported && !f.name.startsWith("CAPTURE_")) {
                                    TextButton(onClick = { vm.logAnalysis.analyse(f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Analyse") }
                                    TextButton(onClick = { vm.connection.replay(f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Replay") }
                                }
                                TextButton(onClick = { shareCsv(context, f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Share") }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Logs hold the VIN and, in track mode, GPS positions. They stay on this phone unless you share them.", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                    Spacer(Modifier.height(8.dp))
                    BigOutlinedButton("Delete all earlier", { deleting = older })
                    Spacer(Modifier.height(8.dp))
                    BigOutlinedButton("Share all sessions", { vm.logger.flush(); shareFiles(context, listOf(current) + older, "text/csv") })
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

/** Runs a recorded log through the wheel analysis and shows the report. */
@Composable
private fun AnalyseCard(vm: MainViewModel) {
    val st by vm.logAnalysis.state.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.logAnalysis.analyse(uri)
    }
    SectionCard {
        Label("Analyse a recorded drive")
        Text(
            "Pick a session CSV (this app's or the web tool's). The 4B1 frames go through the same fault " +
                "detection and report as the live monitor.",
            color = Palette.muted,
        )
        Spacer(Modifier.height(12.dp))
        BigButton(if (st.busy) "Analysing…" else "Analyse a log file", { pick.launch(arrayOf("text/*", "application/octet-stream", "*/*")) }, enabled = !st.busy)
        st.last?.let { an ->
            Spacer(Modifier.height(12.dp))
            Text(an.name, style = MaterialTheme.typography.titleSmall)
            an.error?.let { Text(it, color = Palette.bad) }
            an.result?.let { r ->
                Text("${an.frames} frames", color = Palette.muted)
                Spacer(Modifier.height(6.dp))
                Text(r.report.verdict(), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                r.report.lines().forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(k, Modifier.width(150.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                        Text(v, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
