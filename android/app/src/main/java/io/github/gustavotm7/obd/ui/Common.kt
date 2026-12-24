package io.github.gustavotm7.obd.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Puts [text] on the clipboard. Android 13+ shows its own "Copied" confirmation, so the toast is
 * only for older versions.
 */
fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }
}

/** Full-width 48 dp+ primary button. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color? = null) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        colors = if (color != null) ButtonDefaults.buttonColors(containerColor = color) else ButtonDefaults.buttonColors(),
    ) { Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
}

@Composable
fun BigOutlinedButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
}

/**
 * One line, as large as fits: for names on tiles and values in narrow places. The smallest size does
 * not grow with the phone's font setting, so that nothing is cut off.
 */
@Composable
fun FitText(text: String, size: TextUnit, modifier: Modifier = Modifier, color: Color = Palette.ink, weight: FontWeight = FontWeight.Medium, family: FontFamily? = null) {
    val min = with(LocalDensity.current) { 10.dp.toSp() }.let { if (it.value < size.value) it else size }
    Text(
        text, modifier, color, fontWeight = weight, fontFamily = family, lineHeight = 1.2.em, maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = min, maxFontSize = size, stepSize = 0.5.sp),
    )
}

/** How many tiles of at least [width] fit side by side in [space]; fewer when the phone uses large text. */
@Composable
fun tileColumns(space: Dp, width: Dp, atLeast: Int, atMost: Int): Int {
    val scale = LocalDensity.current.fontScale
    val large = scale >= 1.2f
    return (space / (width * scale.coerceIn(1f, 1.5f))).toInt().coerceIn(if (large) atLeast - 1 else atLeast, atMost)
}

/** What to do on this page: a row of buttons at the bottom, in reach of the thumb and never scrolled away. */
@Composable
fun ActionBar(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = Palette.line)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** A button in an [ActionBar]. Its text shrinks before it breaks, so the bar keeps its height. */
@Composable
fun RowScope.BarButton(text: String, onClick: () -> Unit, weight: Float = 1f, main: Boolean = false, enabled: Boolean = true, color: Color? = null) {
    val m = Modifier.weight(weight).height(50.dp)
    val shape = RoundedCornerShape(12.dp)
    val padding = PaddingValues(horizontal = 6.dp)
    val label = @Composable {
        Text(text, style = MaterialTheme.typography.titleSmall, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.sp, stepSize = 0.5.sp))
    }
    if (main) Button(onClick, m, enabled, shape, contentPadding = padding, colors = if (color != null) ButtonDefaults.buttonColors(containerColor = color) else ButtonDefaults.buttonColors()) { label() }
    else OutlinedButton(onClick, m, enabled, shape, contentPadding = padding, colors = ButtonDefaults.outlinedButtonColors(contentColor = color ?: Palette.ink)) { label() }
}

/** The way back, the page's name, and a "?" with the explanation for whoever wants one. */
@Composable
fun BackRow(back: String, title: String, help: String? = null, onBack: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            back, color = Palette.accent, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            modifier = Modifier.clickable(onClick = onBack).padding(vertical = 12.dp).padding(end = 12.dp),
        )
        Text(title, style = MaterialTheme.typography.titleSmall, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (help != null) TextButton(onClick = { open = true }, modifier = Modifier.size(44.dp), contentPadding = PaddingValues(0.dp)) {
            Text("?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { contentDescription = "Help" })
        }
    }
    if (open && help != null) AlertDialog(
        onDismissRequest = { open = false }, containerColor = Palette.card, title = { Text(title) }, text = { Text(help) },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
    )
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        // contentColor is explicit: Palette.card is also the theme's surfaceVariant, whose
        // default text colour is the muted one.
        colors = CardDefaults.cardColors(containerColor = Palette.card, contentColor = Palette.ink),
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
}
