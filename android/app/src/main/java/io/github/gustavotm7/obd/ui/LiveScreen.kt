package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.LiveController
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.Virtual
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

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

/** Live values. Opening the tab starts reading, leaving it stops. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val st by vm.live.state.collectAsStateWithLifecycle()
    val large by vm.live.large.on.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val shared by remember { vm.wheels.state.map { it.running }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    var picking by remember { mutableStateOf(false) }

    LaunchedEffect(connected) { if (connected) vm.live.start() }
    DisposableEffect(Unit) { onDispose { vm.live.stop() } }

    KeepScreenOn(st.running)

    val (shown, missing) = remember(st.selected, st.supported) { st.selected.partition(vm.live::onThisCar) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(
                    if (st.running) "%.1f Hz".format(Locale.US, st.hz) else "Paused",
                    if (shared) "shared with Wheel speeds" else "tap to graph".takeIf { !large },
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = vm.live::resetStats) { Text("Reset min/max") }
        }
        st.message?.let { Text(it, color = Palette.warn, modifier = Modifier.padding(horizontal = 16.dp)) }

        when {
            large -> LargeValues(st, shown, Modifier.weight(1f))
            // On its side a phone has the width for both, and not the height.
            isLow() -> Row(Modifier.weight(1f).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (st.graphed.isNotEmpty()) Graph(st, Modifier.weight(1f).fillMaxHeight())
                ValueList(vm, st, shown, missing, Modifier.weight(1f))
            }
            else -> Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                if (st.graphed.isNotEmpty()) Graph(st, Modifier.fillMaxWidth().height(170.dp))
                ValueList(vm, st, shown, missing, Modifier.weight(1f))
            }
        }

        ActionBar {
            when {
                !connected -> BarButton("Connect", onConnect, main = true)
                st.running -> BarButton("Pause", vm.live::stop)
                else -> BarButton("Go on", vm.live::start, main = true)
            }
            BarButton("Values", { picking = true })
            BarButton(if (large) "List" else "Large", { vm.live.large.set(!large) })
        }
    }

    if (picking) {
        ModalBottomSheet(
            onDismissRequest = { picking = false },
            sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true), // the replacement API is new; this one is stable
            containerColor = Palette.bg,
        ) { PidPicker(vm, st.selected, onDone = { picking = false }) }
    }
}

@Composable
private fun Graph(st: LiveController.State, modifier: Modifier) =
    MultiChart(st, modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(12.dp)).background(Palette.card).padding(8.dp))

@Composable
private fun ValueList(vm: MainViewModel, st: LiveController.State, shown: List<Int>, missing: List<Int>, modifier: Modifier) {
    LazyColumn(modifier) {
        items(shown) { id ->
            val traceIndex = st.graphed.indexOf(id)
            LiveRow(
                short = Virtual.short(id), name = Virtual.name(id) + vm.customPids.warning(id), unit = Virtual.unit(id),
                value = st.values[id], min = st.min[id], max = st.max[id],
                trace = if (traceIndex >= 0) TRACE[traceIndex] else null,
                onClick = { vm.live.toggleGraph(id) },
            )
            HorizontalDivider(color = Palette.line)
        }
        if (missing.isNotEmpty()) item {
            Text("Not on this car: ${missing.joinToString { Virtual.short(it) }}", Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

private val TILE_GAP = 6.dp

/** Below this height a tile has no room for where the value has been. */
private val WITH_RANGE = 90.dp

/** Narrower tiles cut off names and ranges. */
private val MIN_TILE = 110.dp

/** What a tile needs besides the number: its name, the range and the margins. */
private fun besides(height: Dp) = if (height >= WITH_RANGE) 48.dp else 33.dp

/** Digits are 0.62 wide for a height of 1; five fit: "-0.64", "12.40". */
private fun digits(width: Dp, count: Int = 5) = (width - 20.dp) / (count * 0.62f)

internal class TileFit(val columns: Int, val width: Dp, val height: Dp, val number: Dp)

/** Tiles for [n] values: as many columns as give the largest numbers, with all of them in view if they can still be read then. */
internal fun fitTiles(n: Int, screenWidth: Dp, screenHeight: Dp): TileFit {
    fun rows(columns: Int) = (n.coerceAtLeast(1) + columns - 1) / columns
    fun width(columns: Int) = (screenWidth - TILE_GAP * (columns - 1)) / columns
    return (1..6).filter { it <= 2 || width(it) >= MIN_TILE }.map { columns ->
        val width = width(columns)
        val height = ((screenHeight - TILE_GAP * rows(columns)) / rows(columns)).coerceAtLeast(60.dp)
        val number = minOf(digits(width), (height - besides(height)) / 1.1f)
        TileFit(columns, width, minOf(height, maxOf(number * 1.1f + 64.dp, 60.dp)), number)
    }.maxWith(compareBy({ it.number }, { n - it.columns * rows(it.columns) }, { it.columns }))
}

/** The same values as large as the screen allows: to be read at a glance, by a passenger or from beside the car. */
@Composable
private fun LargeValues(st: LiveController.State, ids: List<Int>, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val fit = fitTiles(ids.size, maxWidth, maxHeight)
        LazyVerticalGrid(
            GridCells.Fixed(fit.columns), Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(TILE_GAP), verticalArrangement = Arrangement.spacedBy(TILE_GAP),
        ) {
            items(ids) { id -> LargeValue(id, st.values[id], st.min[id], st.max[id], fit) }
        }
    }
}

@Composable
private fun LargeValue(id: Int, value: Double?, min: Double?, max: Double?, fit: TileFit) {
    val unit = Virtual.unit(id)
    val text = fmtLive(value, unit)
    // One size for all, and for every value: a number that changes its size with every digit cannot be read.
    val size = if (text.length <= 5) fit.number else minOf(fit.number, digits(fit.width, text.length))
    Column(Modifier.height(fit.height).clip(RoundedCornerShape(12.dp)).background(Palette.card).padding(horizontal = 10.dp, vertical = 7.dp)) {
        Row {
            Text(Virtual.short(id), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge.copy(lineHeight = 18.sp), color = Palette.muted, maxLines = 1)
            Text(unit, style = MaterialTheme.typography.labelLarge.copy(lineHeight = 18.sp), color = Palette.muted, maxLines = 1)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(
                text, style = Mono.copy(fontSize = with(LocalDensity.current) { size.toSp() }, lineHeight = 1.1.em), fontWeight = FontWeight.SemiBold, maxLines = 1,
                color = if (id == Virtual.BOOST && (value ?: 0.0) > 0) Palette.warn else Palette.ink,
            )
        }
        if (fit.height >= WITH_RANGE) {
            Text("${fmtLive(min, unit)} … ${fmtLive(max, unit)}", style = Mono.copy(fontSize = 11.sp, lineHeight = 14.sp), color = Palette.muted, maxLines = 1)
        }
    }
}

@Composable
private fun LiveRow(short: String, name: String, unit: String, value: Double?, min: Double?, max: Double?, trace: Color?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(trace ?: Color.Transparent))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(short, style = Mono.copy(fontSize = 15.sp), fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text(name, style = MaterialTheme.typography.labelSmall, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("${fmtLive(min, unit)} … ${fmtLive(max, unit)}", style = Mono.copy(fontSize = 11.sp), color = Palette.muted)
        }
        Text(fmtLive(value, unit), style = Mono.copy(fontSize = 22.sp), fontWeight = FontWeight.SemiBold)
        Text(" $unit", style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.width(44.dp))
    }
}

/** Up to four traces over the last 60 s, each scaled to its own range (like a scope's channels). */
@Composable
private fun MultiChart(st: LiveController.State, modifier: Modifier) {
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

/** Which values to show. A preset is one tap; ticks are applied with Done, or by closing the sheet. */
@Composable
private fun PidPicker(vm: MainViewModel, selected: List<Int>, onDone: () -> Unit) {
    var sel by remember { mutableStateOf(selected) }
    val ids = remember { vm.live.pickable() }
    DisposableEffect(Unit) { onDispose { if (sel != selected && sel.isNotEmpty()) vm.live.select(sel) } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Values", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onDone) { Text("Done") }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.live.presets) { (name, preset) ->
                AssistChip(onClick = { sel = preset; onDone() }, label = { Text(name) }, modifier = Modifier.heightIn(min = 44.dp))
            }
        }
        LazyColumn(Modifier.heightIn(max = 520.dp)) {
            items(ids) { id ->
                val toggle = { sel = if (id in sel) sel - id else sel + id }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = id in sel, onCheckedChange = { toggle() })
                    Text(
                        if (id < 0x100) "%02X".format(id) else "calc",
                        style = Mono.copy(fontSize = 12.sp), color = Palette.muted, modifier = Modifier.width(38.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(Virtual.short(id), style = Mono.copy(fontSize = 14.sp), fontWeight = FontWeight.Bold)
                        Text(Virtual.name(id), style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                    }
                    Text(Virtual.unit(id), color = Palette.muted, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
