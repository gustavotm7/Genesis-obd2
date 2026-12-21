package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.gustavotm7.obd.log.LogReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One row of a session CSV. */
private class Row7(val t: Long?, val source: String, val id: String, val name: String, val raw: String, val value: String, val unit: String)

/**
 * Shows a session CSV, filtered by source (CAN, ELM, FAULT, ALARM, REPORT, DIAG …). CAN frames are
 * hidden by default because there are ~50 a second; everything else is shown in full.
 */
@Composable
fun LogViewer(file: File, onBack: () -> Unit) {
    if (file.name.startsWith("CAPTURE_")) return CaptureViewer(file, onBack)
    var rows by remember { mutableStateOf<List<Row7>?>(null) }
    var hidden by remember { mutableStateOf(setOf("CAN", "CALC")) }
    LaunchedEffect(file) {
        rows = withContext(Dispatchers.IO) {
            runCatching {
                file.readLines().drop(1).mapNotNull { l ->
                    val f = LogReader.splitCsv(l)
                    if (f.size < 7) null else Row7(f[0].toLongOrNull(), f[1], f[2], f[3], f[4], f[5], f[6])
                }
            }.getOrDefault(emptyList())
        }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            BigOutlinedButton("Back", onBack)
            Text(file.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        }
        val all = rows
        if (all == null) {
            Text("Reading…", Modifier.padding(16.dp), color = Palette.muted)
            return@Column
        }
        val counts = all.groupingBy { it.source }.eachCount().toSortedMap()
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(counts.entries.toList()) { (src, n) ->
                FilterChip(
                    selected = src !in hidden,
                    onClick = { hidden = if (src in hidden) hidden - src else hidden + src },
                    label = { Text("$src $n") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        val shown = all.filter { it.source !in hidden }
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        Text("${shown.size} of ${all.size} rows", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = Palette.muted, style = MaterialTheme.typography.labelMedium)
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            items(shown) { r ->
                Column(Modifier.padding(vertical = 3.dp)) {
                    Row {
                        Text(r.t?.let { fmt.format(Date(it)) } ?: "", style = Mono, color = Palette.muted)
                        Text("  ${r.source}", style = Mono, color = when (r.source) {
                            "FAULT", "ALARM" -> Palette.bad
                            "REPORT", "DIAG" -> Palette.warn
                            "ELM", "TX", "RX" -> Palette.fl
                            else -> Palette.muted
                        })
                        Text("  ${r.id} ${r.name}", style = Mono)
                    }
                    val detail = listOf(r.raw, listOf(r.value, r.unit).filter { it.isNotEmpty() }.joinToString(" ")).filter { it.isNotEmpty() }.joinToString("  →  ")
                    if (detail.isNotEmpty()) Text(detail, style = Mono, color = Palette.ink)
                }
            }
        }
    }
}

/** A triggered capture: a plain table, time from the trigger then one column per value. */
@Composable
private fun CaptureViewer(file: File, onBack: () -> Unit) {
    var lines by remember { mutableStateOf<List<List<String>>?>(null) }
    LaunchedEffect(file) {
        lines = withContext(Dispatchers.IO) { runCatching { file.readLines().map { LogReader.splitCsv(it) } }.getOrDefault(emptyList()) }
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            BigOutlinedButton("Back", onBack)
            Text(file.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        }
        val all = lines ?: return@Column Text("Reading…", Modifier.padding(16.dp), color = Palette.muted)
        val header = all.firstOrNull().orEmpty()
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)) {
            items(all.drop(1)) { r ->
                val t = r.firstOrNull()?.toLongOrNull()
                Column(Modifier.padding(vertical = 3.dp)) {
                    Text(
                        t?.let { "%+.2f s".format(Locale.US, it / 1000.0) } ?: "",
                        style = Mono, color = if (t != null && t >= 0 && t < 200) Palette.warn else Palette.muted,
                    )
                    Text(
                        header.drop(1).zip(r.drop(1)).filter { it.second.isNotEmpty() }.joinToString("  ") { (h, v) -> "${h.substringBefore(" (")}=$v" },
                        style = Mono, color = Palette.ink,
                    )
                }
            }
        }
    }
}
