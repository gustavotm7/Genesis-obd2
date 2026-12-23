package io.github.gustavotm7.obd.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.DiagnosticsController
import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.ModuleInfo
import io.github.gustavotm7.obd.diag.NameSource
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.report.InspectionReport
import java.text.SimpleDateFormat
import io.github.gustavotm7.obd.vin.Brand
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/** One code as listed: where it came from and how it was reported. */
private class Row1(val dtc: Dtc, val system: String, val address: String, val kind: String?, val module: ModuleInfo?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodesScreen(vm: MainViewModel, onConnect: () -> Unit) {
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val session by vm.session.state.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val idle = connected && scan.busy == null
    var detail by remember { mutableStateOf<Row1?>(null) }

    val engineRows = engine.codes?.let { c ->
        c.stored.map { Row1(it, "Engine (OBD-II)", "7E0", "Stored", null) } +
            c.pending.map { Row1(it, "Engine (OBD-II)", "7E0", "Pending", null) } +
            c.permanent.map { Row1(it, "Engine (OBD-II)", "7E0", "Permanent", null) }
    } ?: emptyList()
    val total = engineRows.size + (engine.codes?.others?.sumOf { it.stored.size + it.pending.size + it.permanent.size } ?: 0) +
        scan.modules.sumOf { it.codes?.codes?.size ?: 0 }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (connected) {
                    BigButton(if (scan.scanned) "Rescan" else "Scan all systems", { vm.diag.scan() }, Modifier.weight(1f), enabled = idle)
                    BigOutlinedButton("Clear all", vm.diag::askClearAll, Modifier.weight(1f), enabled = idle && total > 0)
                } else {
                    BigButton("Connect", onConnect)
                }
            }
        }
        scan.busy?.let { b ->
            item {
                Column {
                    val p = scan.progress
                    if (p != null && p.total > 0) LinearProgressIndicator(progress = { p.fraction }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(b, style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.weight(1f).padding(top = 4.dp))
                        if (p != null) TextButton(onClick = vm.diag::stopScan, modifier = Modifier.heightIn(min = 40.dp)) { Text("Stop", color = Palette.bad) }
                    }
                    if (p != null) Text(
                        "You can keep using the app; anything that talks to the car waits its turn between batches.",
                        style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                    )
                }
            }
        }
        scan.message?.let { m -> item { Text(m, color = Palette.warn, style = MaterialTheme.typography.bodyMedium) } }
        item {
            val context = LocalContext.current
            val when_ = scan.lastScanMs?.let { SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(it)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        !scan.scanned && engine.codes == null -> "No scan yet"
                        else -> "$total code(s) · ${scan.modules.size} modules + engine" + (when_?.let { " · $it" } ?: "")
                    },
                    style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.weight(1f),
                )
                if (scan.scanned) {
                    val scope = rememberCoroutineScope()
                    TextButton(onClick = {
                        scope.launch { sharePdf(context, vm.reports.writePdf(vm.reports.health())) }
                    }, enabled = scan.busy == null, modifier = Modifier.heightIn(min = 40.dp)) { Text("PDF") }
                    TextButton(onClick = {
                        shareText(context, "Vehicle health report", InspectionReport.text(vm.reports.health()))
                    }, enabled = scan.busy == null, modifier = Modifier.heightIn(min = 40.dp)) { Text("Text") }
                }
            }
        }

        if (connected) item { ModulesCard(vm, scan, idle) }

        // Engine (OBD-II)
        engine.codes?.let { c ->
            item { SystemHeader("Engine (OBD-II)", "7E0/7E8", "OBD", engineRows.size, onRead = vm.diag::readEngine, onClear = vm.diag::askClearEngine, enabled = idle) }
            items(engineRows) { r -> CodeRow(r) { detail = r } }
            when {
                !c.storedRead -> item { Text("Could not be read: this is not the same as no codes. Check the ignition and read again.", color = Palette.warn, style = MaterialTheme.typography.bodySmall) }
                engineRows.isEmpty() -> item { NoCodes() }
            }
            c.notes.forEach { n -> item { Text(n, style = MaterialTheme.typography.labelSmall, color = Palette.muted) } }
            // Other OBD-II ECUs (transmission, hybrid …): read and cleared together with the engine (mode 03/04).
            for (o in c.others) {
                val rows = o.stored.map { Row1(it, "${o.name} (OBD-II)", o.ecu, "Stored", null) } +
                    o.pending.map { Row1(it, "${o.name} (OBD-II)", o.ecu, "Pending", null) } +
                    o.permanent.map { Row1(it, "${o.name} (OBD-II)", o.ecu, "Permanent", null) }
                item { SystemHeader("${o.name} (OBD-II)", o.ecu, "OBD", rows.size, onRead = vm.diag::readEngine, onClear = vm.diag::askClearEngine, enabled = idle) }
                items(rows) { r -> CodeRow(r) { detail = r } }
                if (rows.isEmpty()) item { NoCodes() }
            }
        }

        // Modules: those with codes first
        val sorted = scan.modules.sortedByDescending { it.codes?.codes?.size ?: 0 }
        for (m in sorted) {
            val rows = m.codes?.codes?.map { Row1(it, m.name, m.req, null, m) } ?: emptyList()
            item {
                SystemHeader(
                    m.name + if (m.nameSource == NameSource.LIKELY) " ?" else "",
                    "${m.req}/${m.resp}", m.protocol, rows.size,
                    onRead = { vm.diag.rereadModule(m) }, onClear = { vm.diag.askClearModule(m) }, enabled = idle,
                )
            }
            items(rows) { r -> CodeRow(r) { detail = r } }
            when {
                m.codes == null -> item { Text("Codes not read", color = Palette.muted, style = MaterialTheme.typography.bodySmall) }
                !m.codes.ok -> item { Text(m.codes.message, color = Palette.warn, style = MaterialTheme.typography.bodySmall) }
                rows.isEmpty() -> item { NoCodes() }
            }
        }
        item { CodeListImport(vm) }
        item { Spacer(Modifier.height(12.dp)) }
    }

    detail?.let { r ->
        ModalBottomSheet(
            onDismissRequest = { detail = null },
            sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true), // the replacement API is new; this one is stable
            containerColor = Palette.bg,
        ) { CodeDetail(vm, r, onClose = { detail = null }) }
    }

    if (scan.confirmClearAll) {
        val systems = (if (engineRows.isNotEmpty()) listOf("Engine (mode 04: also resets readiness and freeze frame)") else emptyList()) +
            scan.modules.filter { (it.codes?.codes?.size ?: 0) > 0 }.map { "${it.name} (${it.req})" }
        AlertDialog(
            onDismissRequest = vm.diag::cancelClearAll,
            title = { Text("Clear $total code(s)?") },
            text = { Text("Erases stored codes in:\n" + systems.joinToString("\n") { "• $it" }) },
            confirmButton = { TextButton(onClick = vm.diag::clearAll) { Text("Clear all", color = Palette.bad) } },
            dismissButton = { TextButton(onClick = vm.diag::cancelClearAll) { Text("Cancel") } },
        )
    }
    scan.confirmClear?.let { m ->
        AlertDialog(
            onDismissRequest = vm.diag::cancelClearModule,
            title = { Text("Clear ${m.name} (${m.req})?") },
            text = { Text("KWP 14 FF 00, UDS 14 FF FF FF if refused. Erases this module's stored codes.") },
            confirmButton = { TextButton(onClick = vm.diag::clearModule) { Text("Clear", color = Palette.bad) } },
            dismissButton = { TextButton(onClick = vm.diag::cancelClearModule) { Text("Cancel") } },
        )
    }
    if (engine.confirmClear) {
        AlertDialog(
            onDismissRequest = vm.diag::cancelClearEngine,
            title = { Text("Clear engine codes (mode 04)?") },
            text = { Text("Also erases freeze frame data and resets readiness monitors.") },
            confirmButton = { TextButton(onClick = vm.diag::clearEngine) { Text("Clear", color = Palette.bad) } },
            dismissButton = { TextButton(onClick = vm.diag::cancelClearEngine) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SystemHeader(name: String, address: String, protocol: String?, count: Int, onRead: () -> Unit, onClear: () -> Unit, enabled: Boolean) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (count > 0) Pill("$count", Palette.bad)
            Spacer(Modifier.width(6.dp))
            TextButton(onClick = onRead, enabled = enabled, modifier = Modifier.heightIn(min = 40.dp)) { Text("Read") }
            TextButton(onClick = onClear, enabled = enabled && count > 0, modifier = Modifier.heightIn(min = 40.dp)) { Text("Clear") }
        }
        Text(listOfNotNull(address, protocol).joinToString(" · "), style = Mono.copy(fontSize = 12.sp), color = Palette.muted)
        HorizontalDivider(color = Palette.line, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun NoCodes() {
    Text("No codes", color = Palette.ok, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun CodeRow(r: Row1, onClick: () -> Unit) {
    val d = r.dtc
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(d.code, style = Mono.copy(fontSize = 17.sp), fontWeight = FontWeight.Bold, color = Palette.ink, modifier = Modifier.width(76.dp))
        Column(Modifier.weight(1f)) {
            Text(
                (d.description ?: DtcDescriptions.structure(d.code)) +
                    (DtcDescriptions.failureType(d.failureType)?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                color = if (d.description != null) Palette.ink else Palette.muted,
                maxLines = 2,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 3.dp)) {
                (listOfNotNull(r.kind) + d.chips).forEach { Pill(it, statusColor(it)) }
                if (d.protocol != Dtc.Protocol.OBD) Pill(d.statusHex, Palette.muted)
            }
        }
    }
}

@Composable
private fun CodeDetail(vm: MainViewModel, r: Row1, onClose: () -> Unit) {
    val context = LocalContext.current
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val d = r.dtc
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(d.code, style = Mono.copy(fontSize = 30.sp), fontWeight = FontWeight.Bold)
        Text(d.description ?: "No description in the app's list", style = MaterialTheme.typography.titleMedium)
        Text(DtcDescriptions.structure(d.code), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider(color = Palette.line)
        KV("System", r.system, mono = false)
        KV("Address", r.address)
        r.kind?.let { KV("Type", it, mono = false) }
        if (d.protocol != Dtc.Protocol.OBD) {
            KV("Status", "${d.statusHex} (${d.protocol})")
            if (d.statusText.isNotEmpty()) Text(d.statusText, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            d.failureType?.let { KV("Failure type", "%02X".format(it) + (DtcDescriptions.failureType(it)?.let { t -> " · $t" } ?: "")) }
        }
        r.module?.partNumber?.let { KV("Module part", it) }

        // Freeze frame belongs to the engine's stored code.
        val frames = engine.freezes.filter { it.cause == d.code && it.values.isNotEmpty() }
        if (r.module == null) frames.forEach { ff ->
            Spacer(Modifier.height(6.dp))
            SectionTitle(if (ff.frame == 0) "Freeze frame" else "Freeze frame ${ff.frame}")
            ff.values.forEach { v -> KV(v.short, "${v.text()} ${v.unit}") }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigOutlinedButton("Search web", {
                val car = if (vm.profile.generic) vm.diag.codeListBrand().takeIf { it != Brand.OTHER }?.label.orEmpty() else vm.profile.displayName
                val q = Uri.encode("${d.code} $car".trim())
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
            }, Modifier.weight(1f))
            BigOutlinedButton("Close", onClose, Modifier.weight(1f))
        }
    }
}

/**
 * This car's modules: how they were found, which ones routine scans read (tick boxes), and the
 * full search that finds every module once per car.
 */
@Composable
private fun ModulesCard(vm: MainViewModel, scan: DiagnosticsController.Scan, idle: Boolean) {
    var open by remember { mutableStateOf(false) }
    val car = scan.car
    val summary = scan.summary
    SectionCard {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Modules on this car", color = Palette.ink, fontWeight = FontWeight.SemiBold)
                Text(
                    when {
                        car == null && summary == null -> "Scan to find them"
                        car == null -> "Quick scan · ${summary?.brand?.label ?: ""}".trimEnd(' ', '·')
                        else -> "${car.modules.count { it.selected }} of ${car.modules.size} read in scans" +
                            if (car.fullScanDone) " · full search done" else " · quick scan only"
                    },
                    style = MaterialTheme.typography.labelSmall, color = Palette.muted,
                )
            }
            Text(if (open) "Hide" else "Choose", color = Palette.accent)
        }
        summary?.notes?.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.warn) }
        if (open) {
            car?.modules?.forEach { m ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.diag.setModuleSelected(m.address, !m.selected) }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(m.selected, { vm.diag.setModuleSelected(m.address, it) })
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = Palette.ink)
                        Text("${m.address.req}/${m.address.resp}" + (m.protocol?.let { " · $it" } ?: ""), style = Mono.copy(fontSize = 12.sp), color = Palette.muted)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            BigOutlinedButton(
                if (car?.fullScanDone == true) "Search again for every module" else "Find every module (about 1 min)",
                { vm.diag.scan(full = true) }, enabled = idle,
            )
            TextButton(onClick = { vm.diag.scan(full = true, include29 = true) }, enabled = idle, modifier = Modifier.heightIn(min = 44.dp)) {
                Text("Include 29-bit addresses (about 2 min)")
            }
            Text(
                "The full search probes every diagnostic address once and remembers what answers, by VIN. After that, " +
                    "scans read only the ticked modules. It only sends “tester present”, which changes nothing.",
                style = MaterialTheme.typography.labelSmall, color = Palette.muted,
            )
            if (car != null) TextButton(onClick = vm.diag::forgetModules, enabled = idle, modifier = Modifier.heightIn(min = 44.dp)) {
                Text("Forget this car's module list", color = Palette.muted)
            }
        }
    }
}

/** Imports descriptions for brand-specific codes (P1xxx, B1xxx, C1xxx …) from a CSV list. */
@Composable
private fun CodeListImport(vm: MainViewModel) {
    val context = LocalContext.current
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
                ?.let(vm.diag::importCodeList)
        }
    }
    Column(Modifier.padding(top = 8.dp)) {
        TextButton(onClick = { pick.launch(arrayOf("text/*", "*/*")) }, modifier = Modifier.heightIn(min = 44.dp)) {
            Text("Import code descriptions for ${vm.diag.codeListBrand().label} (CSV)")
        }
        Text(
            "Brand codes (P1xxx, B1xxx, C1xxx, U1xxx) mean different things per maker. A list from a service manual or forum, " +
                "one \"code,description\" per line, names them here. Failure types (the -2F part) are shown in words where common.",
            style = MaterialTheme.typography.labelSmall, color = Palette.muted,
        )
    }
}
