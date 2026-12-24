package io.github.gustavotm7.obd.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.bt.BtPermissions
import io.github.gustavotm7.obd.bt.CompanionPairing
import io.github.gustavotm7.obd.bt.FoundDevice
import io.github.gustavotm7.obd.elm.AdapterInfo
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.WifiTransport
import io.github.gustavotm7.obd.util.Units
import io.github.gustavotm7.obd.vehicles.Vehicles

@Composable
fun ConnectScreen(vm: MainViewModel, onConnected: () -> Unit = {}) {
    val state by vm.session.state.collectAsStateWithLifecycle()
    when (val s = state) {
        is SessionState.Ready -> ConnectedView(vm, s.info, onDisconnect = vm.connection::disconnect)
        is SessionState.Connecting -> BusyView("Connecting to ${s.label}…", onCancel = vm.connection::disconnect)
        is SessionState.Initialising -> BusyView(s.step + "…", onCancel = vm.connection::disconnect)
        is SessionState.Failed -> PickerView(vm, error = s.message)
        SessionState.Disconnected -> PickerView(vm, error = null)
    }
}

@Composable
private fun BusyView(text: String, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(20.dp))
        Text(text, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(32.dp))
        BigOutlinedButton("Cancel", onCancel)
    }
}

@Composable
private fun ConnectedView(vm: MainViewModel, info: AdapterInfo, onDisconnect: () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SectionCard {
                KV("Adapter", info.version)
                info.stn?.let { KV("STN chip", it) }
                KV("Battery", info.voltage)
                KV("Protocol", "${info.protocol} (${info.protocolNumber})")
                KV("ECU (0100)", if (info.vehicleResponds) "responds" else "${info.vehicleReply} (ignition on?)")
                KV("Link", info.transport)
                Text(info.transportDetails, style = Mono.copy(fontSize = 12.sp), color = Palette.muted)
                if (info.initProblems.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Init warnings", color = Palette.warn, fontWeight = FontWeight.SemiBold)
                    info.initProblems.forEach { Text(it, style = Mono) }
                }
                if (info.drainedOnConnect.isNotBlank() && info.drainedOnConnect != ">") {
                    Spacer(Modifier.height(6.dp))
                    Text("Stopped a running monitor on connect", color = Palette.muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        item { BigOutlinedButton("Disconnect", onDisconnect) }
        item { WorkflowCard(vm) }
        item { VehicleCard(vm) }
        item { HelpCard(vm) }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun PickerView(vm: MainViewModel, error: String?) {
    val context = LocalContext.current
    val devices by vm.scanner.devices.collectAsStateWithLifecycle()
    val scanning by vm.scanner.scanning.collectAsStateWithLifecycle()
    val scanError by vm.scanner.error.collectAsStateWithLifecycle()
    val last by vm.connection.last.collectAsStateWithLifecycle()

    // Bumped after permission or enable results so the checks below re-run.
    var recheck by remember { mutableIntStateOf(0) }
    val permitted = remember(recheck) { BtPermissions.granted(context) }
    val enabled = remember(recheck) { vm.scanner.isEnabled }

    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { recheck++ }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { recheck++ }
    // Fails on a device without Bluetooth; Wi-Fi adapters still work there.
    val turnOn = { runCatching { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }; Unit }
    // Whoever opens this wants to connect: Android's own questions come at once, each only once, and the search starts by itself.
    var askedPermission by rememberSaveable { mutableStateOf(false) }
    var askedToTurnOn by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(recheck) {
        when {
            !permitted -> if (!askedPermission) { askedPermission = true; permLauncher.launch(BtPermissions.required) }
            !enabled -> if (!askedToTurnOn) { askedToTurnOn = true; turnOn() }
            else -> vm.connection.startScan()
        }
    }

    DisposableEffect(Unit) { onDispose { vm.connection.stopScan() } }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (error != null) item {
            Text("Not connected: $error", color = Palette.bad, style = MaterialTheme.typography.bodyMedium)
        }
        last?.takeIf { permitted && enabled || it.kind == FoundDevice.Kind.WIFI }?.let { l ->
            item { BigButton("Reconnect ${l.name} (${l.kind.short})", vm.connection::connectLast) }
        }
        when {
            !permitted -> item {
                SectionCard {
                    Text("Without the Bluetooth permission the app cannot find the adapter.")
                    Spacer(Modifier.height(10.dp))
                    BigButton("Allow Bluetooth", { permLauncher.launch(BtPermissions.required) })
                    // Android stops asking after two refusals; then only the settings page helps.
                    TextButton(onClick = { openAppSettings(context) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Nothing happens? Open the app's settings") }
                }
            }
            !enabled -> item {
                SectionCard {
                    Text("Bluetooth is off", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    BigButton("Turn on Bluetooth", turnOn)
                }
            }
            else -> item {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (scanning) "Looking for adapters…" else "Adapters", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = Palette.muted)
                        if (!scanning) TextButton(onClick = vm.connection::startScan) { Text("Search again") }
                    }
                    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    scanError?.let { Text(it, color = Palette.bad) }
                    devices.forEachIndexed { i, d ->
                        if (i > 0) HorizontalDivider(color = Palette.line)
                        DeviceRow(d) { vm.connection.connect(d) }
                    }
                    if (devices.isEmpty()) Text(
                        "Adapter in the OBD port, ignition on. It is called something like OBDBLE, VEEPEAK, vLinker or OBDII." +
                            if (Build.VERSION.SDK_INT < 31) " On this Android version, Location must be on." else "",
                        color = Palette.muted, style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        item { Fold("Wi-Fi adapter") { WifiForm(vm) } }
        if (permitted && enabled && CompanionPairing.available(context)) item { Fold("Connect when in range") { SystemPairing(vm) } }
        item { Fold("Without a car: demo, records, recorded drives") { WithoutCar(vm) } }
        item { WorkflowCard(vm) }
        item { VehicleCard(vm) }
        item { HelpCard(vm) }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

/** One line that opens: for what most people never need. */
@Composable
private fun Fold(title: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f))
            Text(if (open) "⌃" else "⌄", color = Palette.muted)
        }
        if (open) {
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun WithoutCar(vm: MainViewModel) {
    val replayError by vm.connection.replayError.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.connection.replay(uri) }
    val pickRecord = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.connection.openRecord(uri) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BigOutlinedButton(if (vm.profile.generic) "Demo: Genesis Coupe" else "Demo car", { vm.connection.connectDemo() })
        if (vm.profile.generic) {
            BigOutlinedButton("Demo: VW-style car (11-bit)", { vm.connection.connectDemo(DemoCar.VW_11BIT) })
            BigOutlinedButton("Demo: Honda-style car (29-bit)", { vm.connection.connectDemo(DemoCar.HONDA_29BIT) })
        }
        BigOutlinedButton("Open a car record", { pickRecord.launch(arrayOf("text/*", "*/*")) })
        // Recorded drives are wheel-counter logs, for cars that have those mapped.
        if (vm.profile.wheels != null) {
            BigOutlinedButton("Replay a log file", { pick.launch(arrayOf("text/*", "application/octet-stream", "*/*")) })
            BigOutlinedButton("Highway: 3 RL faults (~6 min)", { vm.connection.replayBundled("genesis_4b1_highway_faults.csv", "highway log") })
            BigOutlinedButton("City: no faults (~6 min)", { vm.connection.replayBundled("genesis_4b1_city_clean.csv", "city log") })
        }
        replayError?.let { Text(it, color = Palette.bad) }
    }
}

@Composable
private fun DeviceRow(d: FoundDevice, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                d.name,
                style = MaterialTheme.typography.titleMedium,
                color = if (d.looksLikeObd) Palette.ink else Palette.muted,
                fontWeight = if (d.looksLikeObd) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(d.address, style = Mono, color = Palette.muted)
            if (!d.paired) Text("Asks for a PIN, usually 1234 or 0000", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                d.kind.short + if (d.kind == FoundDevice.Kind.CLASSIC && d.paired) " · paired" else "",
                color = if (d.kind == FoundDevice.Kind.BLE) Palette.fl else Palette.fr,
                style = MaterialTheme.typography.labelLarge,
            )
            d.rssi?.let { Text("$it dBm", style = MaterialTheme.typography.labelSmall, color = Palette.muted) }
        }
    }
}

@Composable
private fun VehicleCard(vm: MainViewModel) {
    val context = LocalContext.current
    var picking by remember { mutableIntStateOf(0) }
    SectionCard {
        Label("Vehicle")
        Text(vm.profile.displayName, style = MaterialTheme.typography.titleMedium)
        Text(vm.profile.notes, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        Spacer(Modifier.height(8.dp))
        BigOutlinedButton("Change vehicle", { picking = 1 })
    }
    if (picking == 1) {
        AlertDialog(
            onDismissRequest = { picking = 0 },
            title = { Text("Vehicle") },
            text = {
                Column {
                    Text(
                        "Changing vehicle starts a new session file named after it; the app restarts.",
                        style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                    )
                    Vehicles.all.forEach { v ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                                picking = 0
                                vm.selectVehicle(v.id) { restartApp(context) }
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (if (v.id == vm.profile.id) "● " else "○ ") + v.displayName,
                                fontWeight = if (v.id == vm.profile.id) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = 0 }) { Text("Close") } },
        )
    }
}

@Composable
private fun WorkflowCard(vm: MainViewModel) {
    val auto by vm.connection.autoConnect.on.collectAsStateWithLifecycle()
    val scan by vm.diag.autoScan.on.collectAsStateWithLifecycle()
    SectionCard {
        SwitchRow("Connect when the app starts", auto) { vm.connection.autoConnect.set(it) }
        SwitchRow("Scan when connected", scan) { vm.diag.autoScan.set(it) }
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Units", Modifier.weight(1f))
            Text(Units.current.says, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Units.entries.forEachIndexed { i, u ->
                SegmentedButton(Units.current == u, { vm.useUnits(u) }, SegmentedButtonDefaults.itemShape(i, Units.entries.size), icon = {}) { Text(u.label) }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

/** Wi-Fi ELM327 adapters: join the adapter's network in Android settings, then connect here. */
@Composable
private fun WifiForm(vm: MainViewModel) = Column {
    var address by rememberSaveable { mutableStateOf("${WifiTransport.DEFAULT_HOST}:${WifiTransport.DEFAULT_PORT}") }
    var bad by rememberSaveable { mutableStateOf(false) }
    Text(
        "Join the adapter's Wi-Fi network in Android settings first (it has no Internet; keep it connected when asked).",
        style = MaterialTheme.typography.bodySmall, color = Palette.muted,
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        address, { address = it.trim(); bad = false },
        label = { Text("Address") }, singleLine = true, textStyle = Mono,
        isError = bad, modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    BigOutlinedButton("Connect over Wi-Fi", { bad = !vm.connection.connectWifi(address) })
}

/** Pairing through the system picker: no location permission, and reconnects when in range. */
@Composable
private fun SystemPairing(vm: MainViewModel) = Column {
    val context = LocalContext.current
    val paired by vm.connection.companion.collectAsStateWithLifecycle()
    val inRange by vm.connection.connectInRange.on.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val r = CompanionPairing.result(res.data)
        if (r != null) vm.connection.pairedWithSystem(r.first, r.second) else if (res.resultCode != Activity.RESULT_CANCELED) error = "No adapter chosen"
    }
    Text(
        paired?.let { "Paired: $it." } ?: "Pick the adapter once in Android's own dialog. The app is then told when it comes in range, also when it is closed.",
        style = MaterialTheme.typography.bodySmall, color = Palette.muted,
    )
    Spacer(Modifier.height(8.dp))
    BigOutlinedButton(if (paired == null) "Pick the adapter" else "Pick another adapter", {
        error = null
        CompanionPairing.start(
            context,
            onChooser = { launcher.launch(IntentSenderRequest.Builder(it).build()) },
            onError = { error = it },
        )
    })
    if (paired != null && Build.VERSION.SDK_INT >= 31) SwitchRow("Connect when it comes in range", inRange) { vm.connection.connectInRange.set(it) }
    error?.let { Text(it, color = Palette.bad) }
}
