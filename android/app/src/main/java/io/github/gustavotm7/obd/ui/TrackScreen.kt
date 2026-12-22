package io.github.gustavotm7.obd.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.track.LapSummary
import io.github.gustavotm7.obd.track.lapText
import kotlinx.coroutines.delay
import java.util.Locale

/** Track mode (first steps): GPS rate check, start/finish and sector lines, live laps, log analysis. */
@Composable
fun TrackScreen(vm: MainViewModel) {
    val t = vm.track
    val gps by t.gps.stats.collectAsStateWithLifecycle()
    val st by t.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(gps.running) {
        hostView.keepScreenOn = gps.running
        onDispose { hostView.keepScreenOn = false }
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) t.startGps()
    }
    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) t.startGps()
        else perm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    var name by remember { mutableStateOf("") }
    var minLap by remember { mutableStateOf("20") }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Lap timing from the phone's GPS. Each fix goes into the session log (source GPS), so drives can be timed " +
                "again later. Accuracy depends on the GPS rate: about ±0.1–0.3 s per lap at 1 Hz.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(gps.status, color = if (gps.running) Palette.ok else Palette.muted, fontWeight = FontWeight.SemiBold)
                    if (gps.running) Text("${gps.fixes} fixes logged", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                }
                if (gps.running) TextButton(onClick = t::stopGps) { Text("Stop", color = Palette.bad) } else TextButton(onClick = ::start) { Text("Start GPS") }
            }
            if (gps.running) {
                KV("Fix rate", "%.1f Hz".format(Locale.US, gps.hz), valueColor = if (gps.hz >= 5) Palette.ok else Palette.warn)
                KV("Accuracy", gps.accuracyM?.let { "±%.0f m".format(Locale.US, it) } ?: "–")
                KV("Speed", gps.speedKmh?.let { "%.0f km/h".format(Locale.US, it) } ?: "–")
            }
        }

        // Live laps on the selected track.
        if (st.selected != null) {
            val start = st.lapStartMs
            var now by remember { mutableDoubleStateOf(SystemClock.elapsedRealtimeNanos() / 1e6) }
            LaunchedEffect(start) { while (start != null) { now = SystemClock.elapsedRealtimeNanos() / 1e6; delay(100) } }
            SectionCard {
                Text(st.selected!!, style = MaterialTheme.typography.labelLarge, color = Palette.muted)
                Text(
                    if (start == null) "Cross start/finish to begin" else lapText((now - start) / 1000.0),
                    style = Mono.copy(fontSize = if (start == null) 18.sp else 44.sp), fontWeight = FontWeight.Bold, color = Palette.ink,
                )
                st.lastSplit?.let { Text(it, style = Mono.copy(fontSize = 16.sp), color = Palette.accent) }
                LapTable(LapSummary.of(st.laps))
            }
        }

        SectionTitle("Tracks")
        SectionCard {
            if (st.tracks.isEmpty()) Text("No tracks yet. Start GPS, drive across your start/finish line and tap “Set start/finish here”.", color = Palette.muted)
            st.tracks.forEach { tr ->
                Row(Modifier.fillMaxWidth().clickable { t.select(if (st.selected == tr.name) null else tr.name) }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(st.selected == tr.name, { t.select(tr.name) })
                    Column(Modifier.weight(1f)) {
                        Text(tr.name, color = Palette.ink)
                        Text("${tr.sectors.size} sector line(s) · min lap ${tr.minLapS.toInt()} s", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                    }
                    TextButton(onClick = { t.delete(tr.name) }) { Text("Delete", color = Palette.muted) }
                }
            }
            HorizontalDivider(color = Palette.line)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Track name") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(minLap, { minLap = it.filter(Char::isDigit) }, label = { Text("Min lap s") }, singleLine = true, modifier = Modifier.width(100.dp))
            }
            Spacer(Modifier.height(6.dp))
            BigOutlinedButton("Set start/finish here", { t.setStartFinishHere(name, minLap.toDoubleOrNull() ?: 20.0) }, enabled = gps.running)
            Spacer(Modifier.height(6.dp))
            BigOutlinedButton("Add sector line here", t::addSectorHere, enabled = gps.running && st.selected != null)
            Text(
                "Lines are set across the road at right angles to the way you are driving, 30 m wide. Laps count only in " +
                    "that direction, and crossings sooner than the minimum lap time are ignored.",
                style = MaterialTheme.typography.labelSmall, color = Palette.muted,
            )
        }
        st.message?.let { Text(it, color = Palette.warn, style = MaterialTheme.typography.bodySmall) }

        SectionTitle("Time a recorded drive")
        SectionCard {
            val logs = remember(st.analysedFile, gps.running) { t.logs().take(8) }
            if (st.selected == null) Text("Choose a track above, then a log.", color = Palette.muted)
            logs.forEachIndexed { i, f ->
                if (i > 0) HorizontalDivider(color = Palette.line)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name.removePrefix("OBD_").removeSuffix(".csv"), style = Mono.copy(fontSize = 12.sp), modifier = Modifier.weight(1f))
                    TextButton(onClick = { t.analyse(f) }, enabled = st.selected != null) { Text("Laps") }
                }
            }
            st.analysis?.let { a ->
                Spacer(Modifier.height(6.dp))
                Text("${st.analysedFile} · ${st.fixesInLog} GPS fixes", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                LapTable(a)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun LapTable(s: LapSummary) {
    if (s.laps.isEmpty()) {
        Text("No complete laps yet.", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        return
    }
    s.laps.forEach { l ->
        val best = l == s.best
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text("Lap ${l.number}", Modifier.width(64.dp), color = Palette.muted)
            Text(lapText(l.timeS), Modifier.width(96.dp), style = Mono.copy(fontSize = 15.sp), color = if (best) Palette.ok else Palette.ink, fontWeight = if (best) FontWeight.Bold else null)
            Text(
                l.sectorS.joinToString("  ") { lapText(it) } + (l.maxKmh?.let { "  ·  max %.0f".format(Locale.US, it) } ?: ""),
                style = Mono.copy(fontSize = 12.sp), color = Palette.muted,
            )
        }
    }
    Spacer(Modifier.height(4.dp))
    KV("Best", lapText(s.best?.timeS))
    s.theoreticalBestS?.let { KV("Theoretical best", lapText(it)) }
    s.spreadS?.let { KV("Spread (σ)", "%.2f s".format(Locale.US, it)) }
}
