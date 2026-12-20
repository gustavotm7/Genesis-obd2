package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.Virtual
import java.util.Locale
import kotlin.math.abs

private val TRACE = listOf(Color(0xFF4FC3F7), Color(0xFFFFB020), Color(0xFFB388FF), Color(0xFF9CCC65))

fun fmtLive(v: Double?, unit: String): String {
    if (v == null || v.isNaN()) return "–"
    return when {
        unit == "rpm" || unit == "km/h" || unit == "°C" || unit == "kPa" || unit == "CV" -> "%.0f".format(Locale.US, v)
        unit == "λ" -> "%.3f".format(Locale.US, v)
        unit == "V" || unit == "bar" -> "%.2f".format(Locale.US, v)
        abs(v) >= 100 -> "%.0f".format(Locale.US, v)
        else -> "%.1f".format(Locale.US, v)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.live.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    var picking by remember { mutableStateOf(false) }

    // One tap: opening the tab starts polling, leaving it stops.
    androidx.compose.runtime.LaunchedEffect(connected) { if (connected) vm.startLiveData() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { vm.stopLiveData() } }

    val hostView = LocalView.current
    androidx.compose.runtime.DisposableEffect(st.running) {
        hostView.keepScreenOn = st.running
        onDispose { hostView.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                !connected -> BigButton("Connect", onConnect, Modifier.weight(1f))
                st.running -> BigButton("Stop", vm::stopLiveData, Modifier.weight(1f), color = Palette.bad)
                else -> BigButton("Start", vm::startLiveData, Modifier.weight(1f))
            }
            BigOutlinedButton("PIDs (${st.selected.size})", { picking = true }, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (st.running) "%.1f Hz · tap to graph".format(Locale.US, st.hz) else "Tap a row to graph",
                style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = vm::resetLiveStats, modifier = Modifier.heightIn(min = 40.dp)) { Text("Reset min/max") }
        }
        st.message?.let { Text(it, color = Palette.warn, modifier = Modifier.padding(horizontal = 16.dp)) }

        if (st.graphed.isNotEmpty()) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(Palette.card)) {
                MultiChart(st, Modifier.fillMaxWidth().height(170.dp).padding(8.dp))
            }
        }

        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            items(st.selected) { id ->
                val unsupported = st.supported?.let { sup -> Virtual.needs(id).none { it in sup } } ?: false
                val traceIndex = st.graphed.indexOf(id)
                LiveRow(
                    short = Virtual.short(id),
                    name = Virtual.name(id),
                    unit = Virtual.unit(id),
                    value = st.values[id],
                    min = st.min[id], max = st.max[id],
                    trace = if (traceIndex >= 0) TRACE[traceIndex] else null,
                    unsupported = unsupported,
                    onClick = { vm.toggleGraph(id) },
                )
                HorizontalDivider(color = Palette.line)
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }

    if (picking) {
        ModalBottomSheet(
            onDismissRequest = { picking = false },
            sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true), // the replacement API is new; this one is stable
            containerColor = Palette.bg,
        ) { PidPicker(vm, st.selected, st.supported, onDone = { picking = false }) }
    }
}

@Composable
private fun LiveRow(short: String, name: String, unit: String, value: Double?, min: Double?, max: Double?, trace: Color?, unsupported: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(trace ?: Color.Transparent))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(short, style = Mono.copy(fontSize = 15.sp), fontWeight = FontWeight.Bold, color = if (unsupported) Palette.muted else Palette.ink)
                Spacer(Modifier.width(8.dp))
                Text(name, style = MaterialTheme.typography.labelSmall, color = Palette.muted, maxLines = 1)
            }
            Text(
                if (unsupported) "not supported by this ECU" else "${fmtLive(min, unit)} … ${fmtLive(max, unit)}",
                style = Mono.copy(fontSize = 11.sp), color = Palette.muted,
            )
        }
        Text(fmtLive(value, unit), style = Mono.copy(fontSize = 22.sp), fontWeight = FontWeight.SemiBold)
        Text(" $unit", style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.width(44.dp))
    }
}

/** Up to four traces over the last 60 s, each scaled to its own range (like a scope's channels). */
@Composable
private fun MultiChart(st: MainViewModel.LiveState, modifier: Modifier) {
    val density = LocalDensity.current
    Column(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            st.graphed.forEachIndexed { i, id ->
                val pts = st.series[id].orEmpty()
                val lo = pts.minOfOrNull { it.second }
                val hi = pts.maxOfOrNull { it.second }
                Text(
                    "${Virtual.short(id)} ${fmtLive(lo, Virtual.unit(id))}–${fmtLive(hi, Virtual.unit(id))}",
                    color = TRACE[i], style = Mono.copy(fontSize = 10.sp), maxLines = 1,
                )
            }
        }
        Canvas(Modifier.fillMaxWidth().fillMaxHeight().padding(top = 4.dp)) {
            for (k in 0..3) {
                val y = size.height * k / 3
                drawLine(Palette.line, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }
            st.graphed.forEachIndexed { i, id ->
                val pts = st.series[id].orEmpty()
                if (pts.size < 2) return@forEachIndexed
                var lo = pts.minOf { it.second }
                var hi = pts.maxOf { it.second }
                if (hi - lo < 1e-9) { lo -= 1; hi += 1 }
                val p = Path()
                pts.forEachIndexed { n, (t, v) ->
                    val x = size.width * (1 - (st.nowMs - t) / 60_000f)
                    val y = (size.height * (1 - (v - lo) / (hi - lo))).toFloat()
                    if (n == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                drawPath(p, TRACE[i], style = Stroke(width = with(density) { 1.8.dp.toPx() }))
            }
        }
    }
}

@Composable
private fun PidPicker(vm: MainViewModel, selected: List<Int>, supported: Set<Int>?, onDone: () -> Unit) {
    var sel by remember { mutableStateOf(selected) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Live values", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.setLiveSelection(sel); onDone() }) { Text("Done") }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.livePresets) { (name, ids) ->
                AssistChip(onClick = { sel = ids }, label = { Text(name) }, modifier = Modifier.heightIn(min = 44.dp))
            }
        }
        if (supported == null) Text("Start live data once to see which PIDs this ECU supports.", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
        LazyColumn(Modifier.heightIn(max = 520.dp)) {
            items(vm.livePickable) { id ->
                val ok = supported?.let { sup -> Virtual.needs(id).any { it in sup } } ?: true
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                        sel = if (id in sel) sel - id else sel + id
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = id in sel, onCheckedChange = { sel = if (it) sel + id else sel - id })
                    Text(
                        if (id < 0x100) "%02X".format(id) else "calc",
                        style = Mono.copy(fontSize = 12.sp), color = Palette.muted, modifier = Modifier.width(38.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(Virtual.short(id), style = Mono.copy(fontSize = 14.sp), fontWeight = FontWeight.Bold, color = if (ok) Palette.ink else Palette.muted)
                        Text(Virtual.name(id), style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                    }
                    Text(Virtual.unit(id), color = Palette.muted, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
