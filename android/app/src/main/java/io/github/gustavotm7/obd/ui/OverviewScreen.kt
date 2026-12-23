package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes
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
    onPrePurchase: () -> Unit,
) {
    val session by vm.session.state.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val wheels by vm.wheels.state.collectAsStateWithLifecycle()
    val info = (session as? SessionState.Ready)?.info
    val connected = info != null

    val moduleCodes = scan.modules.sumOf { it.codes?.codes?.size ?: 0 }
    val engineCodes = engine.codes?.all?.size ?: 0
    val systemsWithCodes = scan.modules.count { (it.codes?.codes?.size ?: 0) > 0 } + if (engineCodes > 0) 1 else 0
    val codeCount = moduleCodes + engineCodes
    // "ISO 15765-4 CAN (11-bit, 500 kbps)" is too long for a tile; the name is enough.
    val protocol = (vm.diag.detectedProtocol() ?: info?.protocol)?.removePrefix("AUTO, ")?.substringBefore(" (")?.takeIf { it.isNotBlank() && it != "AUTO" }
    val readiness = engine.readiness
    val unread = (if (engine.codes?.storedRead == false) 1 else 0) + scan.modules.count { it.codes?.ok != true && !it.obdEcu }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val crashed by vm.crashed.collectAsStateWithLifecycle()
        if (crashed) CrashCard(vm)
        val last by vm.connection.last.collectAsStateWithLifecycle()
        val firstRun = session == SessionState.Disconnected && last == null && !scan.scanned
        if (firstRun) {
            FirstRunCard(onConnect, onDemo = { vm.connection.connectDemo(DemoCar.VW_11BIT) })
        } else if (!connected) {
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
        if (info != null && info.simulated) Text("Demo data: not a real car", color = Palette.warn, style = MaterialTheme.typography.labelMedium)
        // The adapter works but the car is silent: the one thing people hit first.
        if (info != null && !info.vehicleResponds && engine.codes == null && scan.busy == null && !info.simulated) {
            SectionCard {
                Text("The car does not answer", style = MaterialTheme.typography.titleMedium, color = Palette.warn)
                Text(
                    "The adapter is connected (${info.voltage}). Switch the ignition on (engine can stay off), check the plug is fully in, then try again.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                BigButton("Try again", vm.connection::connectLast)
            }
        }

        if (!firstRun) {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    "Check engine", readiness?.let { if (it.milOn) "ON" else "Off" } ?: "—", Modifier.weight(1f),
                    color = if (readiness?.milOn == true) Palette.bad else Palette.ink,
                )
                StatTile(
                    "Codes", if (scan.scanned || engine.codes != null) "$codeCount" else "—", Modifier.weight(1f),
                    color = if (codeCount > 0) Palette.bad else Palette.ink,
                    sub = when {
                        unread > 0 && scan.busy == null -> "$unread system(s) not read"
                        scan.scanned -> "$systemsWithCodes of ${scan.modules.size + 1} systems"
                        else -> null
                    },
                    onClick = onCodes,
                )
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(
                    "Readiness", readiness?.let { "${it.monitors.count { m -> m.complete }}/${it.monitors.size}" } ?: "—", Modifier.weight(1f),
                    color = if ((readiness?.incomplete?.size ?: 0) > 0) Palette.warn else Palette.ink,
                    sub = readiness?.incomplete?.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "Incomplete: $it" },
                )
                StatTile("Battery", info?.voltage?.ifEmpty { "—" } ?: "—", Modifier.weight(1f), sub = protocol)
            }
            BigButton(if (scan.busy != null) "Scanning…" else "Scan all systems", onScan, enabled = connected && scan.busy == null)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigOutlinedButton("Pre-purchase", onPrePurchase, Modifier.weight(1f), enabled = connected)
                BigOutlinedButton("Live data", onLive, Modifier.weight(1f), enabled = connected)
            }
            scan.lastScanMs?.let {
                Text(
                    "Last scan ${SimpleDateFormat("HH:mm", Locale.US).format(Date(it))} · ${scan.modules.size} modules + engine",
                    style = MaterialTheme.typography.labelMedium, color = Palette.muted,
                    modifier = Modifier.padding(start = 2.dp),
                )
            }
        }

        val plate by vm.diag.plateVin.collectAsStateWithLifecycle()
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
            engine.vin?.let { v ->
                Makes.brand(v).takeIf { it != Brand.OTHER }?.let { KV("Make", it.label, mono = false) }
            }
            engine.info?.let { i ->
                i.odometerKm?.let { KV("Odometer", "%,.0f km (ECU)".format(Locale.US, it)) }
                i.obdStandard?.let { KV("OBD standard", it, mono = false) }
                i.fuelType?.let { KV("Fuel", it, mono = false) }
            }
            ProfileHint(vm, engine.vin)
            (engine.vin ?: plate)?.let { v -> VinLookup(vm, v) }
            info?.let {
                KV("Protocol", vm.diag.detectedProtocol() ?: "${it.protocol} (${it.protocolNumber})")
                KV("Adapter", it.version)
                KV("Link", it.transport)
            }
        }

        if (scanning) VinScannerDialog(onDismiss = { scanning = false }, onResult = { vm.diag.setPlateVin(it); scanning = false })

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

/**
 * "Look up online": decodes the VIN and lists recalls through NHTSA. Asks first, because it is
 * the only thing in the app that sends data to the Internet.
 */
@androidx.compose.runtime.Composable
private fun VinLookup(vm: MainViewModel, vin: String) {
    val st by vm.vinLookup.state.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { if (st.vin == vin && (st.decoded != null || st.busy)) show = true else confirm = true }, modifier = Modifier.heightIn(min = 44.dp)) {
        Text(if (st.vin == vin && st.decoded != null) "Online decode and recalls" else "Look up online (NHTSA)")
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            containerColor = Palette.card,
            title = { Text("Send the VIN to NHTSA?") },
            text = {
                Text(
                    "This sends $vin to the US NHTSA's public services (vpic.nhtsa.dot.gov, then make, model and year to " +
                        "api.nhtsa.gov) to decode it and list safety recalls. Nothing else leaves the phone. Needs Internet; " +
                        "recall data covers US-market vehicles.",
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; show = true; vm.vinLookup.lookup(vin) }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            containerColor = Palette.card,
            title = { Text(vin, style = Mono) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (st.busy) Text("Looking up…", color = Palette.muted)
                    st.error?.let { Text(it, color = Palette.bad) }
                    st.decoded?.let { d ->
                        d.error?.let { Text("NHTSA: $it", color = Palette.warn, style = MaterialTheme.typography.bodySmall) }
                        d.fields.forEach { (k, v) -> KV(k, v, mono = false) }
                    }
                    st.recalls?.let { rs ->
                        Spacer(Modifier.height(6.dp))
                        SectionTitle(if (rs.isEmpty()) "No recalls listed" else "${rs.size} recall(s)")
                        rs.forEach { r ->
                            Text("${r.campaign} · ${r.component}", color = Palette.warn, style = MaterialTheme.typography.labelLarge)
                            Text(r.summary, style = MaterialTheme.typography.bodySmall)
                            if (r.remedy.isNotEmpty()) Text("Remedy: ${r.remedy}", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                            Spacer(Modifier.height(6.dp))
                        }
                        if (rs.isNotEmpty()) {
                            Text(
                                "Recalls are listed by make, model and year: check with a dealer whether this VIN still needs one.",
                                style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                            )
                        }
                    }
                    st.recallNote?.let { Text(it, color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { show = false }) { Text("Close") } },
        )
    }
}

/**
 * Suggests the car's own profile when "any car" is connected to a car the app knows (wheel
 * monitor, ABS address), and warns when a car-specific profile is used on a different car.
 */
@androidx.compose.runtime.Composable
private fun ProfileHint(vm: MainViewModel, vin: String?) {
    vin ?: return
    val context = LocalContext.current
    val match = Vehicles.forVin(vin)
    val restart = { restartApp(context) }
    when {
        vm.profile.generic && match != null -> {
            Text("This is a ${match.displayName}: its profile adds the car's own tools.", color = Palette.accent, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { vm.selectVehicle(match.id, restart) }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Use the ${match.displayName} profile") }
        }
        !vm.profile.generic && vm.profile.vinPrefixes.isNotEmpty() && match?.id != vm.profile.id -> {
            Text("The VIN does not match ${vm.profile.displayName}.", color = Palette.warn, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { vm.selectVehicle(Vehicles.AnyCar.id, restart) }, modifier = Modifier.heightIn(min = 44.dp)) {
                Text("Switch to Any OBD-II car")
            }
        }
    }
}
