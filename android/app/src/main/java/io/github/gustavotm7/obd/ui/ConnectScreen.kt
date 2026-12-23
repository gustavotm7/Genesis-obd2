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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        recheck++
        if (BtPermissions.granted(context) && vm.scanner.isEnabled) vm.connection.startScan()
    }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        recheck++
    }

    DisposableEffect(Unit) { onDispose { vm.connection.stopScan() } }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }
        if (error != null) {
            item {
                SectionCard {
                    Text("Connection failed", color = Palette.bad, fontWeight = FontWeight.SemiBold)
                    Text(error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        when {
            !permitted -> item {
                SectionCard {
                    Text("Bluetooth permission needed", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "The app needs permission to find and connect to the OBD adapter.",
                        color = Palette.muted,
                    )
                    Spacer(Modifier.height(12.dp))
                    BigButton("Allow Bluetooth", { permLauncher.launch(BtPermissions.required) })
                    // Android stops asking after two refusals; then only the settings page helps.
                    TextButton(onClick = { openAppSettings(context) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Nothing happens? Open the app's settings") }
                }
            }
            !enabled -> item {
                SectionCard {
                    Text("Bluetooth is off", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    BigButton("Turn on Bluetooth", {
                        enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    })
                }
            }
            else -> {
                last?.let { l ->
                    item {
                        BigButton("Reconnect ${l.name} (${l.kind.short})", vm.connection::connectLast)
                    }
                }
                item {
                    if (scanning) {
                        Column {
                            BigOutlinedButton("Stop scanning", vm.connection::stopScan)
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    } else {
                        BigButton(if (devices.isEmpty()) "Scan for adapters" else "Scan again", vm.connection::startScan)
                    }
                }
                if (CompanionPairing.available(context)) {
                    item { SystemPairCard(vm) }
                }
                scanError?.let { e -> item { Text(e, color = Palette.bad) } }
                if (devices.isEmpty() && !scanning) {
                    item {
                        Text(
                            "Plug the adapter into the OBD port (under the dashboard), switch the ignition on, then scan. " +
                                "Names like OBDBLE, VEEPEAK, vLinker or OBDII are listed first." +
                                if (Build.VERSION.SDK_INT < 31) " On this Android version, Location must be on for scanning." else "",
                            color = Palette.muted,
                        )
                    }
                }
                if (devices.isNotEmpty()) {
                    item {
                        SectionCard {
                            devices.forEachIndexed { i, d ->
                                if (i > 0) HorizontalDivider(color = Palette.line)
                                DeviceRow(d) { vm.connection.connect(d) }
                            }
                        }
                    }
                }
            }
        }
        item { WifiCard(vm) }
        item {
            val replayError by vm.connection.replayError.collectAsStateWithLifecycle()
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.connection.replay(uri)
            }
            val pickRecord = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.connection.openRecord(uri)
            }
            SectionCard {
                Label("Without a car")
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton(if (vm.profile.generic) "Demo: Genesis Coupe" else "Demo car", { vm.connection.connectDemo() })
                if (vm.profile.generic) {
                    Spacer(Modifier.height(8.dp))
                    BigOutlinedButton("Demo: VW-style car (11-bit)", { vm.connection.connectDemo(DemoCar.VW_11BIT) })
                    Spacer(Modifier.height(8.dp))
                    BigOutlinedButton("Demo: Honda-style car (29-bit)", { vm.connection.connectDemo(DemoCar.HONDA_29BIT) })
                }
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton("Open a car record", { pickRecord.launch(arrayOf("text/*", "*/*")) })
                // Recorded drives are wheel-counter logs, for cars that have those mapped.
                if (vm.profile.wheels == null) return@SectionCard
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton("Replay a log file", { pick.launch(arrayOf("text/*", "application/octet-stream", "*/*")) })
                Spacer(Modifier.height(16.dp))
                Label("Recorded drives")
                Spacer(Modifier.height(6.dp))
                BigOutlinedButton("Highway: 3 RL faults (~6 min)", {
                    vm.connection.replayBundled("genesis_4b1_highway_faults.csv", "highway log")
                })
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton("City: no faults (~6 min)", {
                    vm.connection.replayBundled("genesis_4b1_city_clean.csv", "city log")
                })
                replayError?.let { Text(it, color = Palette.bad) }
            }
        }
        item { WorkflowCard(vm) }
        item { VehicleCard(vm) }
        item { HelpCard(vm) }
        item { Spacer(Modifier.height(12.dp)) }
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
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                if (d.kind == FoundDevice.Kind.BLE) "BLE" else "SPP · paired",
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
        SwitchRow("Reconnect to the last adapter at launch", auto) { vm.connection.autoConnect.set(it) }
        SwitchRow("Scan all systems when connected", scan) { vm.diag.autoScan.set(it) }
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
private fun WifiCard(vm: MainViewModel) {
    var address by rememberSaveable {
        mutableStateOf("${WifiTransport.DEFAULT_HOST}:${WifiTransport.DEFAULT_PORT}")
    }
    var bad by rememberSaveable { mutableStateOf(false) }
    SectionCard {
        Label("Wi-Fi adapter")
        Spacer(Modifier.height(4.dp))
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
}

/** Pairing through the system picker: no location permission, and reconnects when in range. */
@Composable
private fun SystemPairCard(vm: MainViewModel) {
    val context = LocalContext.current
    val paired by vm.connection.companion.collectAsStateWithLifecycle()
    val inRange by vm.connection.connectInRange.on.collectAsStateWithLifecycle()
    var error by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val r = CompanionPairing.result(res.data)
        if (r != null) vm.connection.pairedWithSystem(r.first, r.second) else if (res.resultCode != Activity.RESULT_CANCELED) error = "No adapter chosen"
    }
    SectionCard {
        Label("System pairing")
        Spacer(Modifier.height(4.dp))
        Text(
            paired?.let { "Paired: $it." } ?: "Pick the adapter in Android's own dialog. The app is then told when it comes in range.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
        Spacer(Modifier.height(8.dp))
        BigOutlinedButton(if (paired == null) "Pair with system picker" else "Pair another adapter", {
            error = null
            CompanionPairing.start(
                context,
                onChooser = { launcher.launch(IntentSenderRequest.Builder(it).build()) },
                onError = { error = it },
            )
        })
        if (paired != null && Build.VERSION.SDK_INT >= 31) {
            Row(
                Modifier.fillMaxWidth().clickable { vm.connection.connectInRange.set(!inRange) }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Connect when it comes in range", Modifier.weight(1f), color = Palette.ink)
                Switch(inRange, { vm.connection.connectInRange.set(it) })
            }
        }
        error?.let { Text(it, color = Palette.bad) }
    }
}
