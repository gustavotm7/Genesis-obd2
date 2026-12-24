package io.github.gustavotm7.obd.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.util.distanceShown
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.vin.Brand
import io.github.gustavotm7.obd.vin.Makes

private const val HELP = "Everything known about the car and its ECUs.\n\nThe scan that starts by itself reads the ticked ECUs; “Scan all” reads every one. “Search the whole car” tries every diagnostic address once " +
    "and remembers, by VIN, what answers. It only sends “tester present”, which changes nothing.\n\nA “?” after a name means that it was guessed from the address or the part number."

/** All about the car: identity, readiness, its ECUs with part numbers, and what is read automatically. */
@Composable
fun CarDetailsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val plate by vm.diag.plateVin.collectAsStateWithLifecycle()
    val info = (session as? SessionState.Ready)?.info
    var camera by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        BackRow("‹ Car", "Car details", HELP, onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionCard {
                KV("Profile", vm.profile.displayName, mono = false)
                engine.vin?.let { v ->
                    KV("VIN (ECU)", v, copy = v)
                    Makes.brand(v).takeIf { it != Brand.OTHER }?.let { KV("Make", it.label, mono = false) }
                    ObdService.modelYear(v)?.let { KV("Year", it.toString()) }
                }
                plate?.let { p ->
                    val ecu = engine.vin
                    KV(
                        "VIN (plate)", p + when (ecu) { null -> ""; p -> "  ✓"; else -> "  ≠ ECU" },
                        valueColor = when (ecu) { null -> Palette.ink; p -> Palette.ok; else -> Palette.bad }, copy = p,
                    )
                }
                engine.info?.let { i ->
                    i.odometerKm?.let { KV("Odometer", "${distanceShown(it)} (ECU)") }
                    i.obdStandard?.let { KV("OBD standard", it, mono = false) }
                    i.fuelType?.let { KV("Fuel", it, mono = false) }
                }
                info?.let {
                    KV("Protocol", vm.diag.detectedProtocol() ?: "${it.protocol} (${it.protocolNumber})", mono = false)
                    KV("Adapter", "${it.version} · ${it.transport}", mono = false)
                }
                Row {
                    TextButton(onClick = { camera = true }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Scan VIN plate") }
                    (engine.vin ?: plate)?.let { VinLookup(vm, it) }
                }
            }
            engine.readiness?.let { r ->
                SectionTitle("Readiness: ${r.monitors.count { it.complete }} of ${r.monitors.size} complete")
                SectionCard {
                    r.monitors.sortedBy { it.complete }.forEach { m ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text(m.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text(if (m.complete) "✓" else "not complete", color = if (m.complete) Palette.ok else Palette.warn, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            EcuList(vm, scan.busy == null && info != null)
            CodeListImport(vm)
            Spacer(Modifier.height(8.dp))
        }
    }
    if (camera) VinScannerDialog(onDismiss = { camera = false }, onResult = { vm.diag.setPlateVin(it); camera = false })
}

/** Each ECU with its part number; the tick says whether automatic scans read it. */
@Composable
private fun EcuList(vm: MainViewModel, idle: Boolean) {
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val ecus = remember(engine, scan) { vm.diag.ecus(engine, scan).filter { it.address != null || it.key == Ecus.ENGINE } }
    val saved = scan.car?.modules.orEmpty().associateBy { it.address }
    SectionTitle(plural(ecus.size, "ECU"))
    SectionCard {
        ecus.forEachIndexed { i, e ->
            if (i > 0) HorizontalDivider(color = Palette.line)
            val s = e.address?.let { saved[it] }?.takeIf { e.key != Ecus.ENGINE }
            val toggle = { if (s != null) vm.diag.setModuleSelected(s.address, !s.selected) }
            Row(Modifier.fillMaxWidth().clickable(enabled = s != null, onClick = toggle).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(e.kind.symbol, null, Modifier.size(24.dp), tint = Palette.ink)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.name + if (e.unsure) " ?" else "")
                    val facts = listOfNotNull(e.address?.let { "${it.req}/${it.resp}" }, e.module?.protocol ?: s?.protocol, e.module?.partNumber)
                    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = Mono.copy(fontSize = 12.sp), color = Palette.muted)
                    if (e.state == Ecu.State.UNREAD) Text("Not read: ${e.problem ?: "no reply"}", style = MaterialTheme.typography.bodySmall, color = Palette.warn)
                }
                Checkbox(s?.selected ?: true, { toggle() }, enabled = s != null)
            }
        }
        Spacer(Modifier.height(8.dp))
        BigOutlinedButton("Search the whole car (about 1 min)", { vm.diag.scan(full = true) }, enabled = idle)
        Row {
            TextButton(onClick = { vm.diag.scan(full = true, include29 = true) }, enabled = idle, modifier = Modifier.heightIn(min = 44.dp)) { Text("With 29-bit (2 min)") }
            Spacer(Modifier.weight(1f))
            if (scan.car != null) TextButton(onClick = vm.diag::forgetModules, enabled = idle, modifier = Modifier.heightIn(min = 44.dp)) { Text("Forget the list", color = Palette.muted) }
        }
    }
}

/** Imports descriptions for brand-specific codes (P1xxx, B1xxx, C1xxx …) from a CSV list. */
@Composable
private fun CodeListImport(vm: MainViewModel) {
    val context = LocalContext.current
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
                ?.let(vm.diag::importCodeList)
        }
    }
    SectionTitle("Code descriptions")
    SectionCard {
        Text(
            "Names for ${vm.diag.codeListBrand().label} codes (P1xxx, B1xxx, C1xxx, U1xxx) from a list, one “code,description” per line.",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted,
        )
        if (scan.descriptions > 0) scan.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        TextButton(onClick = { pick.launch(arrayOf("text/*", "*/*")) }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Import a list (CSV)") }
    }
}

/**
 * Decodes the VIN and lists recalls through NHTSA. It is the only thing in the app that sends data
 * to the Internet, so it asks the first time, and only then.
 */
@Composable
private fun VinLookup(vm: MainViewModel, vin: String) {
    val st by vm.vinLookup.state.collectAsStateWithLifecycle()
    val agreed by vm.vinLookup.agreed.on.collectAsStateWithLifecycle()
    var ask by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf(false) }
    val look = { show = true; if (st.vin != vin || (st.decoded == null && !st.busy)) vm.vinLookup.lookup(vin) }
    TextButton(onClick = { if (agreed) look() else ask = true }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Recalls online") }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false }, containerColor = Palette.card,
        title = { Text("Send VINs to NHTSA?") },
        text = {
            Text(
                "Sends the VIN to the US road safety agency (vpic.nhtsa.dot.gov, then make, model and year to api.nhtsa.gov) to decode it and list recalls. Nothing else " +
                    "leaves the phone, and only when you tap here. Recall data covers US-market cars. The app does not ask again.",
            )
        },
        confirmButton = { TextButton(onClick = { ask = false; vm.vinLookup.agreed.set(true); look() }) { Text("Send") } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
    )
    if (show) AlertDialog(
        onDismissRequest = { show = false }, containerColor = Palette.card,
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
                    SectionTitle(if (rs.isEmpty()) "No recalls listed" else plural(rs.size, "recall"))
                    rs.forEach { r ->
                        Text("${r.campaign} · ${r.component}", color = Palette.warn, style = MaterialTheme.typography.labelLarge)
                        Text(r.summary, style = MaterialTheme.typography.bodySmall)
                        if (r.remedy.isNotEmpty()) Text("Remedy: ${r.remedy}", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                        Spacer(Modifier.height(6.dp))
                    }
                    if (rs.isNotEmpty()) Text(
                        "Listed by make, model and year: a dealer can say whether this VIN still needs one.",
                        style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                    )
                }
                st.recallNote?.let { Text(it, color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = { show = false }) { Text("Close") } },
    )
}
