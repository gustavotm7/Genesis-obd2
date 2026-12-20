package io.github.gustavotm7.obd.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.wheels.EventType
import io.github.gustavotm7.obd.wheels.HistPoint
import io.github.gustavotm7.obd.wheels.RL
import io.github.gustavotm7.obd.wheels.WHEELS
import io.github.gustavotm7.obd.wheels.WheelState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

val WHEEL_COLORS = listOf(Palette.fl, Palette.fr, Palette.rl, Palette.rr)

private enum class WheelView { LIVE, REPORT, CALIBRATE }

@Composable
fun WheelsScreen(vm: MainViewModel, onGoConnect: () -> Unit) {
    val st by vm.wheels.state.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(WheelView.LIVE) }

    // Keep the screen on while monitoring, for a passenger watching the numbers.
    val hostView = LocalView.current
    DisposableEffect(st.running) {
        hostView.keepScreenOn = st.running
        onDispose { hostView.keepScreenOn = false }
    }

    if (!vm.wheels.supported) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            SectionCard {
                Text("No wheel-speed mapping for ${vm.profile.displayName}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "The wheel monitor needs the CAN ID and bytes of the wheel counters. Find them with Tools → CAN explorer " +
                        "(capture parked vs rolling); this vehicle may only offer engine data (Diag tab).",
                    color = Palette.muted,
                )
            }
        }
        return
    }
    BackHandler(enabled = view != WheelView.LIVE) { view = WheelView.LIVE }
    when (view) {
        WheelView.LIVE -> LiveView(
            vm, st, connected = session is SessionState.Ready, onGoConnect,
            onReport = { view = WheelView.REPORT }, onCalibrate = { view = WheelView.CALIBRATE },
        )
        WheelView.REPORT -> ReportView(st, onBack = { view = WheelView.LIVE })
        WheelView.CALIBRATE -> CalibrationView(vm, st, onBack = { view = WheelView.LIVE })
    }
}

@Composable
private fun LiveView(
    vm: MainViewModel,
    st: WheelState,
    connected: Boolean,
    onGoConnect: () -> Unit,
    onReport: () -> Unit,
    onCalibrate: () -> Unit,
) {
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.startWheels() // runs either way; without the permission the notification is just hidden
    }
    fun start() {
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.startWheels()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        when {
            st.running -> BigButton(if (st.stopping) "Stopping…" else "Stop", vm::stopWheels, enabled = !st.stopping, color = Palette.bad)
            connected -> BigButton("Start wheel monitor", ::start)
            else -> SectionCard {
                Text("Not connected", style = MaterialTheme.typography.titleMedium)
                Text("Connect to the Veepeak (or the demo adapter) first.", color = Palette.muted)
                Spacer(Modifier.height(12.dp))
                BigButton("Go to Connect", onGoConnect)
            }
        }
        Text(
            st.error?.let { "⚠ $it" } ?: st.status,
            color = if (st.error != null) Palette.bad else Palette.muted,
            style = MaterialTheme.typography.bodyMedium,
        )

        st.promptAbs?.let { FaultBanner(vm, it.message) }

        WheelGrid(st)

        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Last 30 s (km/h)")
                Spacer(Modifier.weight(1f))
                WHEELS.forEachIndexed { i, w ->
                    Box(Modifier.size(10.dp).clip(CircleShape).background(WHEEL_COLORS[i]))
                    Text(" $w  ", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                }
            }
            Spacer(Modifier.height(8.dp))
            SpeedChart(st.history, st.nowMs, Modifier.fillMaxWidth().height(200.dp))
        }

        SectionCard {
            Label("Events")
            if (st.events.isEmpty()) {
                Text("None", color = Palette.muted)
            } else {
                val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                st.events.take(10).forEach { e ->
                    Text(
                        "${fmt.format(Date(e.wallMs))}  ${e.message}",
                        style = Mono,
                        color = when (e.type) {
                            EventType.FAULT_ONSET -> Palette.bad
                            EventType.STALL, EventType.DEVIATION -> Palette.warn
                            EventType.RESUMED -> Palette.ok
                        },
                    )
                }
            }
        }

        AbsCard(vm)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigOutlinedButton("Report", onReport, Modifier.weight(1f), enabled = st.report != null)
            BigOutlinedButton("Calibrate", onCalibrate, Modifier.weight(1f))
        }
        Text(
            "Circumference %.3f m · 92 / 94 pulses per rev (2 per tooth) · ${st.windows} windows".format(Locale.US, st.circumferenceM),
            color = Palette.muted, style = MaterialTheme.typography.labelMedium,
        )
        Spacer(Modifier.height(12.dp))
    }
}

/** Four tiles laid out like the car seen from above; RL always outlined. */
@Composable
private fun WheelGrid(st: WheelState) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in listOf(listOf(0, 1), listOf(2, 3))) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (i in row) WheelTile(i, st, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun WheelTile(i: Int, st: WheelState, modifier: Modifier) {
    val latched = st.latched[i]
    val alarm = latched || (i == RL && st.deviating)
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (alarm) Color(0xFF4A1A1F) else Palette.card,
            contentColor = Palette.ink,
        ),
        border = when {
            alarm -> BorderStroke(2.dp, Palette.bad)
            i == RL -> BorderStroke(2.dp, Palette.rl)
            else -> null
        },
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(WHEELS[i], color = WHEEL_COLORS[i], fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            if (latched) {
                Text("LATCHED", fontSize = 30.sp, fontWeight = FontWeight.Bold, lineHeight = 44.sp, color = Palette.bad)
                Text("frozen by ABS module", style = MaterialTheme.typography.labelSmall, color = Palette.bad)
            } else {
                Text(
                    st.speeds?.let { "%.1f".format(Locale.US, it[i]) } ?: "–",
                    fontSize = 40.sp, fontWeight = FontWeight.SemiBold, lineHeight = 44.sp,
                )
                Text(
                    "km/h · ${st.onsets[i]} fault · ${st.stalls[i]} stall",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (st.onsets[i] + st.stalls[i] > 0) Palette.bad else Palette.muted,
                )
            }
        }
    }
}

@Composable
fun SpeedChart(history: List<HistPoint>, nowMs: Long, modifier: Modifier) {
    val density = LocalDensity.current
    val labelPaint = android.graphics.Paint().apply {
        color = Palette.muted.toArgb()
        textSize = with(density) { 11.sp.toPx() }
        isAntiAlias = true
    }
    Canvas(modifier) {
        val left = with(density) { 30.dp.toPx() }
        val bottom = size.height - with(density) { 4.dp.toPx() }
        val top = with(density) { 6.dp.toPx() }
        var max = 10.0
        for (h in history) for (v in h.kmh) if (v > max) max = v
        max = ceil(max / 20) * 20 // quarter lines on multiples of 5
        for (k in 0..4) {
            val y = bottom - (bottom - top) * k / 4
            drawLine(Palette.line, Offset(left, y), Offset(size.width, y), strokeWidth = 1f)
            drawContext.canvas.nativeCanvas.drawText("${(max * k / 4).toInt()}", 0f, y + 4f, labelPaint)
        }
        if (history.size < 2) return@Canvas
        // Draw RL last so it sits on top.
        for (i in listOf(0, 1, 3, 2)) {
            val p = Path()
            history.forEachIndexed { n, h ->
                val x = left + (size.width - left) * (1 - (nowMs - h.tMs) / 30_000f)
                val y = bottom - ((bottom - top) * (h.kmh[i] / max)).toFloat()
                if (n == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            drawPath(p, WHEEL_COLORS[i], style = Stroke(width = with(density) { (if (i == RL) 3.dp else 1.5.dp).toPx() }))
        }
    }
}

@Composable
private fun ReportView(st: WheelState, onBack: () -> Unit) {
    val context = LocalContext.current
    val r = st.report
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        BigOutlinedButton("Back", onBack)
        if (r == null) {
            Text("No drive yet.", color = Palette.muted)
            return@Column
        }
        SectionCard {
            Label(if (st.running) "Drive report (live)" else "Drive report")
            Text(r.verdict(), style = MaterialTheme.typography.titleMedium)
        }
        SectionCard {
            r.lines().forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(k, Modifier.width(150.dp), color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
                    Text(v, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(
            "Straight / turn: FL and FR over 2 s at ≥ 20 km/h; within 1 % is a straight. " +
                "Ratios are pulse sums (same tooth count per axle), leaving out frames while a wheel is in dropout. " +
                "The full frames are in the session CSV.",
            color = Palette.muted, style = MaterialTheme.typography.labelMedium,
        )
        BigButton("Share report", {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Wheel speed report")
                putExtra(Intent.EXTRA_TEXT, r.verdict() + "\n\n" + r.toText())
            }
            context.startActivity(Intent.createChooser(send, "Share report"))
        })
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun FaultBanner(vm: MainViewModel, message: String) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF4A1A1F), contentColor = Palette.ink),
        border = BorderStroke(2.dp, Palette.bad),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Wheel sensor fault", color = Palette.bad, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(message)
            Text(
                "The ABS module keeps this counter frozen until its code is cleared or the ignition is cycled.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Read codes", vm::readAbs, Modifier.weight(1f))
                BigButton("Clear codes", vm::askClearAbs, Modifier.weight(1f), color = Palette.bad)
            }
            Spacer(Modifier.height(8.dp))
            BigOutlinedButton("Dismiss", vm.wheels::dismissPrompt)
        }
    }
}

/** Read and clear codes on the ABS/ESC module (7D1/7D9), KWP first, UDS fallback. */
@Composable
fun AbsCard(vm: MainViewModel) {
    val result by vm.absResult.collectAsStateWithLifecycle()
    val busy by vm.absBusy.collectAsStateWithLifecycle()
    val confirm by vm.absConfirm.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready

    if (!vm.absSupported) {
        SectionCard {
            Label("ABS / ESC module")
            Text("No ABS module address for ${vm.profile.displayName} yet.", color = Palette.muted)
        }
        return
    }
    SectionCard {
        Label("ABS / ESC module codes (${vm.profile.absRequestId})")
        when {
            busy != null -> Text(busy!!, color = Palette.muted)
            result == null -> Text("Not read yet", color = Palette.muted)
            else -> {
                val r = result!!
                Text(
                    r.message + (r.protocol?.let { " · $it" } ?: ""),
                    color = if (r.ok) Palette.ink else Palette.bad,
                )
                r.codes.forEach { c ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${c.code}  status ${c.statusHex}",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (c.code == "C1206") Palette.bad else Palette.warn,
                    )
                    Text(c.description ?: "No description stored for this code", style = MaterialTheme.typography.bodyMedium)
                    Text(c.statusText, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigOutlinedButton("Read", vm::readAbs, Modifier.weight(1f), enabled = connected && busy == null)
            BigOutlinedButton("Clear", vm::askClearAbs, Modifier.weight(1f), enabled = connected && busy == null)
        }
    }

    if (confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::cancelClearAbs,
            title = { Text("Clear ABS codes?") },
            text = {
                Text(
                    "Sends KWP 14 FF 00 to the ABS/ESC module (UDS 14 FF FF FF if KWP is refused). " +
                        "This erases its stored codes and releases a latched wheel counter. " +
                        "Read and note the codes first.",
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = vm::clearAbs) { Text("Clear", color = Palette.bad) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = vm::cancelClearAbs) { Text("Cancel") }
            },
        )
    }
}
