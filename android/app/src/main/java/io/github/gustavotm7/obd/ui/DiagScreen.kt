package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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

/** Engine (standard OBD-II) and ABS module diagnostics. */
@Composable
fun DiagScreen(vm: MainViewModel, onGoConnect: () -> Unit) {
    val e by vm.engine.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val idle = connected && e.busy == null

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(4.dp))
        if (!connected) {
            SectionCard {
                Text("Not connected", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                BigButton("Go to Connect", onGoConnect)
            }
        }
        e.busy?.let { Text(it, color = Palette.muted) }
        e.message?.let { Text(it, color = Palette.warn) }

        // Live data
        SectionCard {
            Label("Engine live data")
            Spacer(Modifier.height(8.dp))
            if (e.live) BigButton("Stop live data", vm::stopLive, color = Palette.bad)
            else BigButton("Start live data", vm::startLive, enabled = connected)
            if (e.values.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                LiveGrid(e.values)
            }
            e.supported?.let { sup ->
                Spacer(Modifier.height(8.dp))
                Text(
                    "${sup.size} PIDs supported. Boost = manifold pressure − barometric.",
                    style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                )
            }
        }

        // Codes and readiness
        SectionCard {
            Label("Engine codes and readiness")
            val c = e.codes
            if (c == null) {
                Text("Not read yet", color = Palette.muted)
            } else {
                CodeList("Stored (03)", c.stored)
                CodeList("Pending (07)", c.pending)
                CodeList("Permanent (0A)", c.permanent)
                c.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
            }
            e.readiness?.let { r ->
                Spacer(Modifier.height(8.dp))
                Text(
                    "Check-engine light ${if (r.milOn) "ON" else "off"} · ${r.dtcCount} code(s) reported",
                    color = if (r.milOn) Palette.bad else Palette.ink,
                )
                r.monitors.forEach { m ->
                    Text(
                        (if (m.complete) "✓ " else "… ") + m.name + if (m.complete) "" else " (not complete)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (m.complete) Palette.ok else Palette.warn,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigOutlinedButton("Read", vm::readEngineCodes, Modifier.weight(1f), enabled = idle)
                BigOutlinedButton("Clear (04)", vm::askClearEngine, Modifier.weight(1f), enabled = idle)
            }
        }

        // Freeze frame
        SectionCard {
            Label("Freeze frame (02)")
            val f = e.freeze
            when {
                f == null -> Text("Not read yet", color = Palette.muted)
                f.cause == null -> Text("No freeze frame stored")
                else -> {
                    Text("Stored by ${f.cause}", style = MaterialTheme.typography.titleMedium)
                    f.values.forEach { v -> ValueRow(v) }
                }
            }
            Spacer(Modifier.height(12.dp))
            BigOutlinedButton("Read freeze frame", vm::readFreezeFrame, enabled = idle)
        }

        // VIN
        SectionCard {
            Label("Vehicle identification (09 02)")
            val v = e.vin
            if (v == null) {
                Text("Not read yet", color = Palette.muted)
            } else {
                Text(v, style = Mono.copy(fontSize = 20.sp), fontWeight = FontWeight.SemiBold)
                Text(
                    listOfNotNull(ObdService.maker(v), ObdService.modelYear(v)?.let { "model year $it" }).joinToString(" · "),
                    color = Palette.muted,
                )
            }
            Spacer(Modifier.height(12.dp))
            BigOutlinedButton("Read VIN", vm::readVin, enabled = idle)
        }

        AbsCard(vm)
        Spacer(Modifier.height(12.dp))
    }

    if (e.confirmClear) {
        AlertDialog(
            onDismissRequest = vm::cancelClearEngine,
            title = { Text("Clear engine codes?") },
            text = {
                Text(
                    "Mode 04 erases engine fault codes, freeze frame data and readiness monitors. " +
                        "Readiness will show 'not complete' until the car has done its drive cycles. " +
                        "Read and note the codes first.",
                )
            },
            confirmButton = { TextButton(onClick = vm::clearEngine) { Text("Clear", color = Palette.bad) } },
            dismissButton = { TextButton(onClick = vm::cancelClearEngine) { Text("Cancel") } },
        )
    }
}

@Composable
private fun LiveGrid(values: Map<Int, PidValue>) {
    val items = mutableListOf<Triple<String, String, String>>()
    fun add(pid: Int, label: String) = values[pid]?.let { items += Triple(label, it.text(), it.unit) }
    add(0x0C, "RPM")
    add(0x0D, "Speed")
    val map = values[0x0B]?.value
    val baro = values[0x33]?.value
    if (map != null && baro != null) {
        val boost = map - baro
        items += Triple("Boost", "%.2f".format(Locale.US, boost / 100), "bar")
    }
    add(0x0B, "MAP")
    add(0x05, "Coolant")
    add(0x0F, "Intake air")
    add(0x0E, "Timing")
    add(0x11, "Throttle")
    add(0x04, "Load")
    add(0x06, "STFT")
    add(0x07, "LTFT")
    add(0x24, "Lambda")
    add(0x34, "Lambda")
    add(0x44, "Cmd lambda")
    add(0x42, "Voltage")
    add(0x5C, "Oil")
    add(0x33, "Baro")
    items.chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 5.dp)) {
            row.forEach { (label, value, unit) ->
                Card(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = Palette.bg, contentColor = Palette.ink),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                        Text("$value $unit", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun CodeList(title: String, codes: List<Dtc>) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(title, Modifier.width(140.dp), color = Palette.muted)
        Text(if (codes.isEmpty()) "none" else codes.joinToString("  ") { it.code }, color = if (codes.isEmpty()) Palette.ok else Palette.bad)
    }
}

@Composable
private fun ValueRow(v: PidValue) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(v.name, Modifier.width(180.dp), color = Palette.muted, style = MaterialTheme.typography.bodyMedium)
        Text("${v.text()} ${v.unit}", style = MaterialTheme.typography.bodyMedium)
    }
}
