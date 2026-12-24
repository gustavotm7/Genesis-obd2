package io.github.gustavotm7.obd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.control.DiagnosticsController
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class CarPage { CAR, DETAILS, REPORT }

/** The car: how it stands, its ECUs, their codes, and what to do about them. The first thing the app shows. */
@Composable
fun CarTab(vm: MainViewModel, onConnect: () -> Unit, onTool: (Tool) -> Unit) {
    var page by rememberSaveable { mutableStateOf(CarPage.CAR) }
    val back = { page = CarPage.CAR }
    BackHandler(enabled = page != CarPage.CAR, onBack = back)
    when (page) {
        CarPage.CAR -> CarScreen(vm, onConnect, onDetails = { page = CarPage.DETAILS }, onReport = { page = CarPage.REPORT }, onTool = onTool)
        CarPage.DETAILS -> CarDetailsScreen(vm, back)
        CarPage.REPORT -> ReportScreen(vm, back)
    }
}

private fun clock(ms: Long): String {
    val today = SimpleDateFormat("yyyyMMdd", Locale.US).let { it.format(Date(ms)) == it.format(Date()) }
    return SimpleDateFormat(if (today) "HH:mm" else "d MMM HH:mm", Locale.US).format(Date(ms))
}

@Composable
private fun CarScreen(vm: MainViewModel, onConnect: () -> Unit, onDetails: () -> Unit, onReport: () -> Unit, onTool: (Tool) -> Unit) {
    val session by vm.session.state.collectAsStateWithLifecycle()
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val last by vm.connection.last.collectAsStateWithLifecycle()
    val crashed by vm.crashed.collectAsStateWithLifecycle()
    val connected = session is SessionState.Ready
    val info = (session as? SessionState.Ready)?.info
    val ecus = remember(engine, scan) { vm.diag.ecus(engine, scan) }
    val firstRun = session == SessionState.Disconnected && last == null && !scan.scanned
    // The page is about the chosen ECUs, or about all of them.
    val shown = if (scan.picked.isEmpty()) ecus else ecus.filter { it.key in scan.picked }
    var detail by remember { mutableStateOf<Pair<Ecu, Ecu.Found>?>(null) }
    val use = { t: Tool -> if (t.test != null && !connected) onConnect() else onTool(t) }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            if (crashed) item { CrashCard(vm) }
            if (firstRun) item { FirstRunCard(onConnect, onDemo = { vm.connection.connectDemo(DemoCar.VW_11BIT) }) }
            (session as? SessionState.Failed)?.let { item { Text(it.message, Modifier.padding(bottom = 6.dp), color = Palette.warn, style = MaterialTheme.typography.bodyMedium) } }
            if (info?.simulated == true) item { Text("Demo data: not a real car", Modifier.padding(bottom = 4.dp), color = Palette.warn, style = MaterialTheme.typography.labelMedium) }
            // The adapter works but the car is silent: the one thing people hit first.
            if (info != null && !info.vehicleResponds && !info.simulated && engine.codes?.storedRead != true && scan.busy == null) item { SilentCar(info.voltage, vm.connection::connectLast) }

            if (connected || scan.scanned) {
                item { StatusStrip(engine, scan, onDetails) }
                item { VinRow(vm, engine.vin, onDetails) }
                item { ProfileHint(vm, engine.vin) }
                item {
                    TileHeader(scan, ecus, onNone = vm.diag::pickNone)
                    EcuTiles(ecus, scan.picked, scan.reading, enabled = connected, onPick = vm.diag::pick, onRead = vm.diag::readNow)
                }
                (listOfNotNull(scan.message?.let { it to Palette.warn }) + scan.summary?.notes.orEmpty().map { it to Palette.muted }).forEach { (text, color) ->
                    item { Text(text, Modifier.padding(top = 8.dp), color = color, style = MaterialTheme.typography.bodyMedium) }
                }
                item { SinceClearing(scan, ecus, onForget = vm.diag::forgetCleared) }
                item { NotRead(shown, scan, onRead = if (connected) { keys -> vm.diag.scanOnly(keys) } else null) }
                for (e in shown.filter { it.codes.isNotEmpty() }) {
                    item(key = e.key) { EcuHeader(e, onClear = { vm.diag.askClear(setOf(e.key)) }.takeIf { connected }) }
                    items(e.codes, key = { e.key + it.dtc.code }) { f -> CodeRow(f, vm.toolFor(f.dtc.code), use) { detail = e to f } }
                }
                item { NoCodes(shown, scan) }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
        if (!firstRun) CarBar(vm, session, scan, shown, onConnect, onReport)
    }

    detail?.let { (e, f) -> CodeSheet(vm, e, f) { detail = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CodeSheet(vm: MainViewModel, e: Ecu, f: Ecu.Found, onClose: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true), // the replacement API is new; this one is stable
        containerColor = Palette.bg,
    ) { CodeDetail(vm, e, f, onClose) }
}

/** Scan, clear, report: always in the same place, and about the chosen ECUs if there are any. */
@Composable
private fun CarBar(vm: MainViewModel, session: SessionState, scan: DiagnosticsController.Scan, shown: List<Ecu>, onConnect: () -> Unit, onReport: () -> Unit) {
    val connected = session is SessionState.Ready
    val picked = shown.filter { it.key in scan.picked }
    // A permanent code cannot be cleared, so it does not count here.
    val clearable = shown.sumOf { it.clearable }
    ActionBar {
        when {
            session is SessionState.Connecting || session is SessionState.Initialising -> BarButton("Connecting…", onConnect, 1.4f, main = true)
            !connected -> BarButton("Connect", onConnect, 1.4f, main = true)
            scan.busy != null && (picked.isEmpty() || scan.picked == scan.asked) -> BarButton("Stop", vm.diag::stopScan, 1.4f, main = true, color = Palette.line)
            picked.isEmpty() -> BarButton("Scan all", { vm.diag.scan() }, 1.4f, main = true)
            else -> BarButton("Scan " + (picked.singleOrNull()?.label ?: plural(picked.size, "ECU")), { vm.diag.scanOnly(scan.picked) }, 1.4f, main = true)
        }
        BarButton(
            if (clearable > 0) "Clear $clearable" else "Clear", { vm.diag.askClear(shown.filter { it.clearable > 0 }.map { it.key }.toSet()) },
            enabled = connected && clearable > 0, color = Palette.bad,
        )
        BarButton("Report", onReport, enabled = connected || scan.scanned)
    }
}

@Composable
private fun StatusStrip(engine: DiagnosticsController.Engine, scan: DiagnosticsController.Scan, onDetails: () -> Unit) {
    val r = engine.readiness
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.card).clickable(onClickLabel = "Car details", onClick = onDetails).padding(vertical = 8.dp)) {
        Fact("Engine light", r?.let { if (it.milOn) "On" else "Off" }, if (r?.milOn == true) Palette.bad else Palette.ink)
        Fact("Readiness", r?.let { "${it.monitors.count { m -> m.complete }}/${it.monitors.size}" }, if (r?.incomplete?.isNotEmpty() == true) Palette.warn else Palette.ink)
        Fact("Scanned", scan.lastScanMs?.let(::clock), Palette.ink)
    }
}

@Composable
private fun RowScope.Fact(label: String, value: String?, color: Color) {
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        FitText(label, 12.sp, color = Palette.muted)
        FitText(value ?: "–", 18.sp, color = if (value == null) Palette.muted else color, weight = FontWeight.SemiBold)
    }
}

@Composable
private fun VinRow(vm: MainViewModel, vin: String?, onDetails: () -> Unit) {
    val context = LocalContext.current
    val plate by vm.diag.plateVin.collectAsStateWithLifecycle()
    Row(Modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            val v = vin ?: plate
            FitText(v ?: "VIN not read", 13.sp, Modifier.weight(1f, fill = false), if (v == null) Palette.muted else Palette.ink, FontWeight.Normal, Mono.fontFamily)
            if (v != null) IconButton(onClick = { copyToClipboard(context, "VIN", v) }, Modifier.size(44.dp)) { Icon(Symbols.copy, "Copy VIN", Modifier.size(18.dp), tint = Palette.accent) }
            if (vin != null && plate != null) Text(if (vin == plate) "✓ plate" else "≠ plate", color = if (vin == plate) Palette.ok else Palette.bad, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
        TextButton(onClick = onDetails, contentPadding = PaddingValues(start = 12.dp, end = 4.dp)) { Text("Car details", maxLines = 1) }
    }
}

/** What is going on above the tiles, and the way back from a choice. */
@Composable
private fun TileHeader(scan: DiagnosticsController.Scan, ecus: List<Ecu>, onNone: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
        val picked = ecus.count { it.key in scan.picked }
        val reading = ecus.firstOrNull { it.key == scan.reading }?.label
        Text(
            when {
                scan.busy != null -> if (reading != null) scan.busy.replace("codes", reading) else scan.busy
                picked > 0 -> "$picked of ${ecus.size} ECUs chosen"
                else -> "ECUs"
            },
            style = MaterialTheme.typography.labelLarge, color = Palette.muted, maxLines = 1, modifier = Modifier.weight(1f),
        )
        if (picked > 0) TextButton(onClick = onNone, contentPadding = PaddingValues(start = 12.dp)) { Text("Show all") }
        else if (scan.busy == null) Text("Tap: choose · Hold: read", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
    }
}

/** What came back since codes were cleared: only about ECUs that were read again. */
@Composable
private fun SinceClearing(scan: DiagnosticsController.Scan, ecus: List<Ecu>, onForget: () -> Unit) {
    val c = scan.cleared ?: return
    val r = remember(c, ecus) { c.compare(ecus) }
    fun list(m: Map<String, Set<String>>) = m.entries.joinToString { (ecu, codes) -> "${codes.joinToString()} ($ecu)" }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).background(Palette.card).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(
                "Cleared ${clock(c.timeMs)}: " + when {
                    r.back.isNotEmpty() -> "${list(r.back)} came back"
                    r.checkedAt == null -> "not read since"
                    else -> "nothing came back so far"
                },
                color = if (r.back.isNotEmpty()) Palette.bad else if (r.checkedAt == null) Palette.warn else Palette.ok, style = MaterialTheme.typography.bodyMedium,
            )
            if (r.new.isNotEmpty()) Text("New: ${list(r.new)}", color = Palette.warn, style = MaterialTheme.typography.bodySmall)
            if (r.unread.isNotEmpty() && r.checkedAt != null) Text("Not read since: ${r.unread.joinToString()}", color = Palette.warn, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = onForget) { Text("✕", color = Palette.muted) }
    }
}

/** ECUs without an answer about codes. They are always named, and come before everything else. */
@Composable
private fun NotRead(shown: List<Ecu>, scan: DiagnosticsController.Scan, onRead: ((Set<String>) -> Unit)?) {
    val unread = shown.filter { it.state == Ecu.State.UNREAD }
    val absent = shown.filter { it.state == Ecu.State.ABSENT }
    if (unread.isNotEmpty()) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Could not be read: ${unread.joinToString { it.label }}", Modifier.weight(1f), color = Palette.warn, style = MaterialTheme.typography.bodyMedium)
        if (onRead != null && scan.busy == null) TextButton(onClick = { onRead(unread.map { it.key }.toSet()) }) { Text("Try again") }
    }
    if (absent.isNotEmpty()) Text(
        "Not at the usual place: ${absent.joinToString { it.label }}. “Scan all” searches the car.",
        Modifier.padding(top = 8.dp), color = Palette.muted, style = MaterialTheme.typography.bodyMedium,
    )
}

/** Said only when none of the shown ECUs has a code; otherwise their ticks say it. */
@Composable
private fun NoCodes(shown: List<Ecu>, scan: DiagnosticsController.Scan) {
    val clean = shown.filter { it.state == Ecu.State.READ }
    if (clean.isEmpty() || shown.any { it.codes.isNotEmpty() } || scan.busy != null) return
    Text(
        "No codes in " + if (clean.size <= 3) clean.joinToString { it.label } else plural(clean.size, "ECU"),
        Modifier.padding(top = 12.dp), color = if (shown.any { it.state == Ecu.State.UNREAD }) Palette.muted else Palette.ok, style = MaterialTheme.typography.titleMedium,
    )
}

/** A code, how it is stored, and the test that fits it. */
@Composable
private fun CodeRow(f: Ecu.Found, tool: Tool?, onTool: (Tool) -> Unit, onClick: () -> Unit) {
    val d = f.dtc
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(d.code, style = Mono.copy(fontSize = 16.sp), fontWeight = FontWeight.Bold, modifier = Modifier.width(64.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                (d.description ?: DtcDescriptions.structure(d.code)) + (DtcDescriptions.failureType(d.failureType)?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodyMedium, color = if (d.description != null) Palette.ink else Palette.muted, maxLines = 2,
            )
            if (f.tags.isNotEmpty()) Text(
                f.tags.joinToString(" · "), style = MaterialTheme.typography.labelMedium,
                color = f.tags.map(::statusColor).let { c -> c.firstOrNull { it == Palette.bad } ?: c.first() },
            )
        }
        tool?.let { t ->
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Palette.accent.copy(alpha = 0.22f)).clickable { onTool(t) }.height(48.dp).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(t.symbol, null, Modifier.size(20.dp), tint = Palette.ink)
                Spacer(Modifier.width(6.dp))
                Text(t.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SilentCar(voltage: String, onRetry: () -> Unit) {
    SectionCard {
        Text("The car does not answer", style = MaterialTheme.typography.titleMedium, color = Palette.warn)
        Text("The adapter is connected ($voltage). Switch the ignition on (the engine can stay off) and check that the plug is fully in.", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        BigButton("Try again", onRetry)
    }
}

/**
 * Suggests the car's own profile when "any car" is connected to a car the app knows (wheel
 * monitor, ABS address), and warns when a car-specific profile is used on a different car.
 */
@Composable
private fun ProfileHint(vm: MainViewModel, vin: String?) {
    vin ?: return
    val context = LocalContext.current
    val match = Vehicles.forVin(vin)
    val restart = { restartApp(context) }
    val (text, target, color) = when {
        vm.profile.generic && match != null -> Triple("This car has its own profile: more tools", match.id, Palette.accent)
        !vm.profile.generic && vm.profile.vinPrefixes.isNotEmpty() && match?.id != vm.profile.id ->
            Triple("Not a ${vm.profile.displayName}. Use the profile for any car", Vehicles.AnyCar.id, Palette.warn)
        else -> return
    }
    Text(
        "$text ›", color = color, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth().clickable { vm.selectVehicle(target, restart) }.heightIn(min = 44.dp).padding(vertical = 12.dp),
    )
}
