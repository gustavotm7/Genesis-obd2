package io.github.gustavotm7.obd.ui

import android.Manifest
import android.graphics.Paint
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.util.numberShown
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.util.unitShown
import io.github.gustavotm7.obd.util.valueShown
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
    KeepScreenOn(st.running)

    if (!vm.wheels.supported) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            SectionCard {
                Text("No wheel-speed mapping for ${vm.profile.displayName}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "The wheel monitor needs the CAN ID and bytes of the wheel counters. The CAN explorer finds them (parked against rolling).",
                    color = Palette.muted,
                )
            }
        }
        return
    }

    // It runs whatever the answer is; without the permission only the notification is hidden.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun start() {
        vm.startWheels()
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    // Runs while the page is open, also with the screen off; leaving the page ends it, unless a drive
    // is being recorded. A finished drive stays on the page until a new one is started by hand.
    val connected = session is SessionState.Ready
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connected) {
        if (!connected || opened) return@LaunchedEffect
        vm.wheels.awaitStopped()
        opened = true
        if (!vm.wheels.isRunning && vm.wheels.state.value.report?.worthKeeping != true) start()
    }

    BackHandler(enabled = view != WheelView.LIVE) { view = WheelView.LIVE }
    when (view) {
        WheelView.LIVE -> LiveView(
            vm, st, connected, onGoConnect, onStart = ::start,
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
    onStart: () -> Unit,
    onReport: () -> Unit,
    onCalibrate: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                st.error?.let { "⚠ $it" } ?: st.status,
                color = if (st.error != null) Palette.bad else Palette.muted,
                style = MaterialTheme.typography.bodyMedium,
            )

            st.promptAbs?.let { FaultBanner(vm, it.message) }

            WheelGrid(st)

            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("Last 30 s (${unitShown("km/h")})")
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

            Text(
                "Circumference %.3f m · 92 / 94 pulses per rev (2 per tooth) · ${st.windows} windows".format(Locale.US, st.circumferenceM),
                color = Palette.muted, style = MaterialTheme.typography.labelMedium,
            )
            Spacer(Modifier.height(12.dp))
        }
        ActionBar {
            when {
                st.running -> BarButton(if (st.stopping) "Stopping…" else "Stop", vm.wheels::stop, main = true, enabled = !st.stopping, color = Palette.line)
                connected -> BarButton("Start", onStart, main = true)
                else -> BarButton("Connect", onGoConnect, main = true)
            }
            BarButton("Report", onReport, enabled = st.report != null)
            BarButton("Calibrate", onCalibrate)
        }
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
                    numberShown(st.speeds?.get(i), "km/h", 1),
                    fontSize = 40.sp, fontWeight = FontWeight.SemiBold, lineHeight = 44.sp,
                )
                Text(
                    "${unitShown("km/h")} · ${st.onsets[i]} fault · ${st.stalls[i]} stall",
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
    val labelPaint = Paint().apply {
        color = Palette.muted.toArgb()
        textSize = with(density) { 11.sp.toPx() }
        isAntiAlias = true
    }
    Canvas(modifier) {
        val left = with(density) { 30.dp.toPx() }
        val bottom = size.height - with(density) { 4.dp.toPx() }
        val top = with(density) { 6.dp.toPx() }
        var max = 10.0
        fun shownSpeed(kmh: Double) = valueShown(kmh, "km/h")
        for (h in history) for (v in h.kmh) max = maxOf(max, shownSpeed(v))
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
                val y = bottom - ((bottom - top) * (shownSpeed(h.kmh[i]) / max)).toFloat()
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
            "Straight / turn: FL and FR over 2 s at ≥ ${shown(20.0, "km/h")}; within 1 % is a straight. " +
                "Ratios are pulse sums (same tooth count per axle), leaving out frames while a wheel is in dropout. " +
                "The full frames are in the session CSV.",
            color = Palette.muted, style = MaterialTheme.typography.labelMedium,
        )
        BigButton("Share report", { shareText(context, "Wheel speed report", r.verdict() + "\n\n" + r.toText()) })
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
                val abs = setOfNotNull(vm.diag.absKey)
                BigButton("Read codes", { vm.diag.scanOnly(abs) }, Modifier.weight(1f))
                BigButton("Clear codes", { vm.diag.askClear(abs) }, Modifier.weight(1f), color = Palette.bad)
            }
            Spacer(Modifier.height(8.dp))
            BigOutlinedButton("Dismiss", vm.wheels::dismissPrompt)
        }
    }
}

/** The ABS/ESC codes: the same ones as on the car page. */
@Composable
private fun AbsCard(vm: MainViewModel) {
    val key = vm.diag.absKey ?: return
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val idle = session is SessionState.Ready && scan.busy == null
    val e = remember(engine, scan) { vm.diag.ecus(engine, scan).firstOrNull { it.key == key } } ?: return
    SectionCard {
        // A latched wheel counter is released by clearing, also when no code was read.
        EcuHeader(e, onClear = { vm.diag.askClear(setOf(key)) }.takeIf { idle })
        Spacer(Modifier.height(6.dp))
        when {
            scan.busy != null -> Text(scan.busy!!, color = Palette.muted)
            e.codes.isNotEmpty() -> e.codes.forEach { c ->
                Text("${c.dtc.code}  ${c.tags.joinToString()}", style = MaterialTheme.typography.titleMedium, color = Palette.bad)
                Text(c.dtc.description ?: "No description stored for this code", style = MaterialTheme.typography.bodyMedium)
            }
            e.state == Ecu.State.READ -> Text("No codes", color = Palette.ok)
            e.state == Ecu.State.UNREAD -> Text("Could not be read: ${e.problem ?: "no reply"}", color = Palette.warn)
            else -> Text("Not read yet", color = Palette.muted)
        }
        scan.message?.let { Text(it, color = Palette.warn, style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(10.dp))
        BigOutlinedButton("Read codes", { vm.diag.scanOnly(setOf(key)) }, enabled = idle)
    }
}
