package io.github.gustavotm7.obd.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.gustavotm7.obd.diag.Dtc
import io.github.gustavotm7.obd.diag.DtcDescriptions
import io.github.gustavotm7.obd.diag.Ecu
import io.github.gustavotm7.obd.diag.EcuKind
import io.github.gustavotm7.obd.diag.Ecus
import io.github.gustavotm7.obd.util.plural
import io.github.gustavotm7.obd.util.shown
import io.github.gustavotm7.obd.vin.Brand

val EcuKind.symbol: ImageVector
    get() = when (this) {
        EcuKind.ENGINE -> Symbols.engine
        EcuKind.GEARBOX -> Symbols.gearbox
        EcuKind.BRAKES -> Symbols.brakes
        EcuKind.AIRBAG -> Symbols.airbag
        EcuKind.STEERING -> Symbols.steering
        EcuKind.BODY -> Symbols.body
        EcuKind.CLUSTER -> Symbols.cluster
        EcuKind.CLIMATE -> Symbols.climate
        EcuKind.KEY -> Symbols.key
        EcuKind.TYRES -> Symbols.tyres
        EcuKind.AWD -> Symbols.awd
        EcuKind.ASSIST -> Symbols.assist
        EcuKind.LIGHTS -> Symbols.lights
        EcuKind.HYBRID -> Symbols.hybrid
        EcuKind.AUDIO -> Symbols.audio
        EcuKind.GATEWAY -> Symbols.gateway
        EcuKind.OTHER -> Symbols.chip
    }

/** The colour that goes with how an ECU's codes stand. */
private fun Ecu.color(): Color = when {
    codes.isNotEmpty() -> Palette.bad
    state == Ecu.State.UNREAD -> Palette.warn
    state == Ecu.State.READ -> Palette.ink
    else -> Palette.muted
}

/** In words, for screen readers; the tile itself shows a number, a tick or a question mark. */
private fun Ecu.says(): String = when {
    codes.isNotEmpty() -> plural(codes.size, "code")
    state == Ecu.State.READ -> "no codes"
    state == Ecu.State.UNREAD -> "could not be read"
    state == Ecu.State.ABSENT -> "not found"
    else -> "not read yet"
}

/** The car's ECUs, four or more to a row. A tap chooses one; holding it reads it at once. */
@Composable
fun EcuTiles(ecus: List<Ecu>, picked: Set<String>, reading: String?, enabled: Boolean, onPick: (String) -> Unit, onRead: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = tileColumns(maxWidth, 92.dp, atLeast = 4, atMost = 8)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ecus.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { e -> EcuTile(e, e.key in picked, e.key == reading, enabled, { onPick(e.key) }, { onRead(e.key) }, Modifier.weight(1f)) }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EcuTile(e: Ecu, picked: Boolean, reading: Boolean, enabled: Boolean, onClick: () -> Unit, onHold: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.heightIn(min = 60.dp).clip(shape)
            .background(if (picked) Palette.accent.copy(alpha = 0.26f) else Palette.card)
            .border(BorderStroke(if (picked) 1.5.dp else 0.dp, if (picked) Palette.accent else Color.Transparent), shape)
            .combinedClickable(enabled = enabled, onClickLabel = if (picked) "Leave out" else "Choose", onLongClickLabel = "Read now", onLongClick = onHold, onClick = onClick)
            .semantics { selected = picked; stateDescription = e.says() },
    ) {
        Column(
            Modifier.fillMaxWidth().align(Alignment.Center).padding(horizontal = 3.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(e.kind.symbol, null, Modifier.size(27.dp), tint = e.color())
            FitText(e.label, 13.sp, color = if (e.state == Ecu.State.UNKNOWN || e.state == Ecu.State.ABSENT) Palette.muted else Palette.ink)
        }
        Box(Modifier.align(Alignment.TopEnd).padding(5.dp)) {
            when {
                reading -> CircularProgressIndicator(Modifier.size(13.dp), color = Palette.accent, strokeWidth = 2.dp)
                e.codes.isNotEmpty() -> Badge("${e.codes.size}", Palette.bad)
                e.state == Ecu.State.UNREAD -> Badge("?", Palette.warn)
                e.state == Ecu.State.READ -> Text("✓", color = Palette.ok, fontSize = 12.sp, fontWeight = FontWeight.Bold, lineHeight = 13.sp)
                e.state == Ecu.State.ABSENT -> Text("–", color = Palette.muted, fontSize = 12.sp, lineHeight = 13.sp)
            }
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Box(Modifier.clip(CircleShape).background(color).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text(text, color = Palette.bg, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/** The one question before codes are cleared, wherever it was asked for. */
@Composable
fun ClearDialog(vm: MainViewModel) {
    val scan by vm.diag.scan.collectAsStateWithLifecycle()
    val keys = scan.confirm ?: return
    val ecus = vm.diag.ecus(s = scan).filter { it.key in keys }
    val n = ecus.sumOf { it.clearable }
    val what = if (n > 0) plural(n, "code") else "codes"
    AlertDialog(
        onDismissRequest = vm.diag::cancelClear,
        containerColor = Palette.card,
        title = { Text("Clear $what?") },
        text = {
            Text(
                ecus.joinToString { it.name } + "." + (if (ecus.any { it.key == Ecus.ENGINE }) " Readiness starts again from zero." else "") +
                    "\n\nThe codes" + (if (ecus.any { it.key == Ecus.ENGINE }) " and the freeze frame" else "") + " are saved in the log first.",
            )
        },
        confirmButton = { TextButton(onClick = vm.diag::clear) { Text("Clear $what", color = Palette.bad) } },
        dismissButton = { TextButton(onClick = vm.diag::cancelClear) { Text("Keep") } },
    )
}

/** Everything about one code. */
@Composable
fun CodeDetail(vm: MainViewModel, ecu: Ecu, found: Ecu.Found, onClose: () -> Unit) {
    val context = LocalContext.current
    val engine by vm.diag.engine.collectAsStateWithLifecycle()
    val d = found.dtc
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(d.code, style = Mono.copy(fontSize = 30.sp, lineHeight = 36.sp), fontWeight = FontWeight.Bold)
        Text(d.description ?: "No description in the app's list", style = MaterialTheme.typography.titleMedium)
        Text(DtcDescriptions.structure(d.code), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider(color = Palette.line)
        KV("ECU", ecu.name, mono = false)
        ecu.address?.let { KV("Address", "${it.req} / ${it.resp}") }
        KV("Status", found.tags.joinToString().ifEmpty { "–" } + if (d.protocol != Dtc.Protocol.OBD) "  ${d.statusHex} (${d.protocol})" else "", mono = false)
        if (d.statusText.isNotEmpty()) Text(d.statusText, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        d.failureType?.let { KV("Failure type", "%02X".format(it) + (DtcDescriptions.failureType(it)?.let { t -> " · $t" } ?: "")) }
        ecu.module?.partNumber?.let { KV("Part number", it) }
        if (Ecu.PERMANENT in found.tags) {
            Text("Permanent codes cannot be cleared. They go when the car's own test has passed.", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        }
        // A freeze frame belongs to the engine's stored code.
        if (ecu.key == Ecus.ENGINE) engine.freezes.filter { it.cause == d.code && it.values.isNotEmpty() }.forEach { ff ->
            Spacer(Modifier.height(6.dp))
            SectionTitle(if (ff.frame == 0) "Freeze frame" else "Freeze frame ${ff.frame}")
            ff.values.forEach { v -> KV(v.short, shown(v.value, v.unit)) }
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

/** Above an ECU's codes: its symbol and name, and a small button to clear just this one. */
@Composable
fun EcuHeader(e: Ecu, onClear: (() -> Unit)?) {
    Column {
        Row(Modifier.height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(e.kind.symbol, null, Modifier.size(20.dp), tint = Palette.muted)
            Spacer(Modifier.width(8.dp))
            Text(e.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Spacer(Modifier.width(8.dp))
            Text(e.address?.req.orEmpty(), style = Mono.copy(fontSize = 12.sp), color = Palette.muted, modifier = Modifier.weight(1f))
            if (onClear != null && e.clearable > 0) TextButton(onClick = onClear, Modifier.height(48.dp), contentPadding = PaddingValues(start = 20.dp, end = 4.dp)) { Text("Clear", color = Palette.bad) }
        }
        HorizontalDivider(color = Palette.line)
    }
}
