package io.github.gustavotm7.obd.ui

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.bt.BtPermissions
import io.github.gustavotm7.obd.bt.FoundDevice
import io.github.gustavotm7.obd.elm.AdapterInfo
import io.github.gustavotm7.obd.elm.SessionState

@Composable
fun ConnectScreen(vm: MainViewModel, onConnected: () -> Unit = {}) {
    val state by vm.session.state.collectAsStateWithLifecycle()
    when (val s = state) {
        is SessionState.Ready -> ConnectedView(s.info, onDisconnect = vm::disconnect, onWheels = onConnected)
        is SessionState.Connecting -> BusyView("Connecting to ${s.label}…", onCancel = vm::disconnect)
        is SessionState.Initialising -> BusyView(s.step + "…", onCancel = vm::disconnect)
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
private fun ConnectedView(info: AdapterInfo, onDisconnect: () -> Unit, onWheels: () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }
        item {
            SectionCard {
                Text("Connected", style = MaterialTheme.typography.titleLarge, color = Palette.ok)
                Spacer(Modifier.height(12.dp))
                InfoRow("Adapter", info.version)
                InfoRow("Description", info.description)
                InfoRow("Battery", info.voltage)
                InfoRow("Protocol", "${info.protocol} (${info.protocolNumber})")
                InfoRow(
                    "Car (0100)",
                    if (info.vehicleResponds) "responds" else "${info.vehicleReply} (ignition on?)",
                )
            }
        }
        item {
            SectionCard {
                Label("Link")
                Text(info.transport, style = MaterialTheme.typography.bodyMedium)
                Text(info.transportDetails, style = Mono, color = Palette.muted)
            }
        }
        if (info.initProblems.isNotEmpty()) {
            item {
                SectionCard {
                    Text("Init warnings", color = Palette.warn, fontWeight = FontWeight.SemiBold)
                    info.initProblems.forEach { Text(it, style = Mono) }
                }
            }
        }
        if (info.drainedOnConnect.isNotBlank() && info.drainedOnConnect != ">") {
            item {
                SectionCard {
                    Label("Stopped on connect (adapter was still sending)")
                    Text(info.drainedOnConnect.take(400), style = Mono, color = Palette.muted)
                }
            }
        }
        item { BigButton("Open wheel monitor", onWheels) }
        item { BigOutlinedButton("Disconnect", onDisconnect) }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, Modifier.width(110.dp), color = Palette.muted)
        Text(value.ifEmpty { "—" }, style = MaterialTheme.typography.bodyLarge)
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun PickerView(vm: MainViewModel, error: String?) {
    val context = LocalContext.current
    val devices by vm.scanner.devices.collectAsStateWithLifecycle()
    val scanning by vm.scanner.scanning.collectAsStateWithLifecycle()
    val scanError by vm.scanner.error.collectAsStateWithLifecycle()
    val last by vm.lastDevice.collectAsStateWithLifecycle()

    // Bumped after permission or enable results so the checks below re-run.
    var recheck by remember { mutableIntStateOf(0) }
    val permitted = remember(recheck) { BtPermissions.granted(context) }
    val enabled = remember(recheck) { vm.scanner.isEnabled }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        recheck++
        if (BtPermissions.granted(context) && vm.scanner.isEnabled) vm.startScan()
    }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        recheck++
    }

    DisposableEffect(Unit) { onDispose { vm.stopScan() } }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(4.dp)) }
        item { VehicleCard(vm) }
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
                        BigButton("Reconnect ${l.name} (${if (l.kind == FoundDevice.Kind.BLE) "BLE" else "SPP"})", vm::connectLast)
                    }
                }
                item {
                    if (scanning) {
                        Column {
                            BigOutlinedButton("Stop scanning", vm::stopScan)
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    } else {
                        BigButton(if (devices.isEmpty()) "Scan for adapters" else "Scan again", vm::startScan)
                    }
                }
                scanError?.let { e -> item { Text(e, color = Palette.bad) } }
                if (devices.isEmpty() && !scanning) {
                    item {
                        Text(
                            "Plug the Veepeak into the OBD port, switch the ignition on, then scan. " +
                                "It usually shows up as VEEPEAK or OBDBLE." +
                                if (android.os.Build.VERSION.SDK_INT < 31) " On this Android version, Location must be on for scanning." else "",
                            color = Palette.muted,
                        )
                    }
                }
                if (devices.isNotEmpty()) {
                    item {
                        SectionCard {
                            devices.forEachIndexed { i, d ->
                                if (i > 0) HorizontalDivider(color = Palette.line)
                                DeviceRow(d) { vm.connect(d) }
                            }
                        }
                    }
                }
            }
        }
        item {
            val replayError by vm.replayError.collectAsStateWithLifecycle()
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) vm.connectReplay(uri)
            }
            SectionCard {
                Text("No car nearby?", style = MaterialTheme.typography.titleMedium)
                Text(
                    "The demo adapter simulates the Veepeak and a Genesis lap, with an RL fault at 105 km/h " +
                        "that the ABS module latches until you clear the codes. " +
                        "Or replay a recorded log (this app's or the web tool's CSV) through the same adapter.",
                    color = Palette.muted,
                )
                Spacer(Modifier.height(12.dp))
                BigOutlinedButton("Use demo adapter", vm::connectDemo)
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton("Replay a log file", { pick.launch(arrayOf("text/*", "application/octet-stream", "*/*")) })
                Spacer(Modifier.height(16.dp))
                Label("Recorded on the Genesis (from /testdata)")
                Spacer(Modifier.height(6.dp))
                BigOutlinedButton("Highway: 3 RL faults (~6 min)", {
                    vm.connectBundled("genesis_4b1_highway_faults.csv", "highway log")
                })
                Spacer(Modifier.height(8.dp))
                BigOutlinedButton("City: no faults (~6 min)", {
                    vm.connectBundled("genesis_4b1_city_clean.csv", "city log")
                })
                replayError?.let { Text(it, color = Palette.bad) }
            }
        }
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
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { picking = 0 },
            title = { Text("Vehicle") },
            text = {
                Column {
                    Text(
                        "Changing vehicle starts a new session file named after it; the app restarts.",
                        style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                    )
                    io.github.gustavotm7.obd.vehicles.Vehicles.all.forEach { v ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable {
                                picking = 0
                                vm.selectVehicle(v.id) {
                                    val i = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                    context.startActivity(i)
                                    Runtime.getRuntime().exit(0)
                                }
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
            confirmButton = { androidx.compose.material3.TextButton(onClick = { picking = 0 }) { Text("Close") } },
        )
    }
}
