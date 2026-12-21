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

/** Performance gauges for the turbo engine: boost, power estimate, timing, IAT, lambda. */
@Composable
fun PerformanceScreen(vm: MainViewModel, onGoConnect: () -> Unit) {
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
        if (e.live && e.hz > 0) {
            Text("%.1f updates/s".format(Locale.US, e.hz), style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        }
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

