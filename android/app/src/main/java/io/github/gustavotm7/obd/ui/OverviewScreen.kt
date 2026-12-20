package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.ObdService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OverviewScreen(
    vm: MainViewModel,
    onConnect: () -> Unit,
    onScan: () -> Unit,
    onCodes: () -> Unit,
    onLive: () -> Unit,
    onWheels: () -> Unit,
) {
    val session by vm.session.state.collectAsStateWithLifecycle()
    val scan by vm.scan.collectAsStateWithLifecycle()
    val engine by vm.engine.collectAsStateWithLifecycle()
    val wheels by vm.wheels.state.collectAsStateWithLifecycle()
    val info = (session as? SessionState.Ready)?.info
    val connected = info != null

    val moduleCodes = scan.modules.sumOf { it.codes?.codes?.size ?: 0 }
    val engineCodes = engine.codes?.let { it.stored.size + it.pending.size + it.permanent.size } ?: 0
    val systemsWithCodes = scan.modules.count { (it.codes?.codes?.size ?: 0) > 0 } + if (engineCodes > 0) 1 else 0
    val readiness = engine.readiness

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!connected) {
            SectionCard {
                Text(
                    when (val s = session) {
                        is SessionState.Failed -> s.message
                        is SessionState.Connecting, is SessionState.Initialising -> "Connecting…"
                        else -> "No adapter connected"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(10.dp))
                BigButton("Connect", onConnect)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                "Check engine", readiness?.let { if (it.milOn) "ON" else "Off" } ?: "—", Modifier.weight(1f),
                color = if (readiness?.milOn == true) Palette.bad else Palette.ink,
            )
            StatTile(
                "Codes", if (scan.scanned || engine.codes != null) "${moduleCodes + engineCodes}" else "—", Modifier.weight(1f),
                color = if (moduleCodes + engineCodes > 0) Palette.bad else Palette.ink,
                sub = if (scan.scanned) "$systemsWithCodes of ${scan.modules.size + 1} systems" else null,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                "Readiness", readiness?.let { "${it.monitors.count { m -> m.complete }}/${it.monitors.size}" } ?: "—", Modifier.weight(1f),
                color = if ((readiness?.incomplete?.size ?: 0) > 0) Palette.warn else Palette.ink,
                sub = readiness?.incomplete?.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Incomplete: $it" },
            )
            StatTile("Battery", info?.voltage?.ifEmpty { "—" } ?: "—", Modifier.weight(1f), sub = info?.protocol?.takeIf { it.isNotBlank() })
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(if (scan.busy != null) "Scanning…" else "Scan all systems", onScan, Modifier.weight(1f), enabled = connected && scan.busy == null)
            BigOutlinedButton("Live data", onLive, Modifier.weight(1f), enabled = connected)
        }
        scan.lastScanMs?.let {
            Text(
                "Last scan ${SimpleDateFormat("HH:mm", Locale.US).format(Date(it))} · ${scan.modules.size} modules + engine",
                style = MaterialTheme.typography.labelMedium, color = Palette.muted,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
        if (moduleCodes + engineCodes > 0) BigOutlinedButton("View ${moduleCodes + engineCodes} code(s)", onCodes)

        val plate by vm.plateVin.collectAsStateWithLifecycle()
        var scanning by remember { mutableStateOf(false) }
        SectionTitle("Vehicle") {
            TextButton(onClick = { scanning = true }, modifier = Modifier.heightIn(min = 40.dp)) { Text("Scan VIN plate") }
        }
        SectionCard {
            KV("Model", vm.profile.displayName, mono = false)
            engine.vin?.let { v ->
                KV("VIN (ECU)", v, copy = v)
                ObdService.modelYear(v)?.let { y -> KV("Year", y.toString()) }
            }
            plate?.let { p ->
                val ecu = engine.vin
                KV(
                    "VIN (plate)",
                    p + when {
                        ecu == null -> ""
                        ecu == p -> "  ✓"
                        else -> "  ≠ ECU"
                    },
                    valueColor = when {
                        ecu == null -> Palette.ink
                        ecu == p -> Palette.ok
                        else -> Palette.bad
                    },
                    copy = p,
                )
            }
            info?.let {
                KV("Protocol", "${it.protocol} (${it.protocolNumber})")
                KV("Adapter", it.version)
                KV("Link", it.transport)
            }
        }

        if (scanning) VinScannerDialog(onDismiss = { scanning = false }, onResult = { vm.setPlateVin(it); scanning = false })

        if (vm.wheels.supported) {
            SectionTitle("Wheel speed monitor")
            SectionCard {
                Text(
                    wheels.report?.verdict() ?: if (wheels.running) wheels.status else "No drive recorded this session",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if ((wheels.report?.faults?.size ?: 0) > 0) Palette.bad else Palette.ink,
                )
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton(if (wheels.running) "Open (running)" else "Open", onWheels)
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
