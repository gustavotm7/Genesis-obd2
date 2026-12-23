package io.github.gustavotm7.obd.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Small building blocks for dense, pro-style screens. */

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = Palette.muted, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** Label on the left, value on the right; values in monospace. */
@Composable
fun KV(
    label: String,
    value: String,
    valueColor: Color = Palette.ink,
    mono: Boolean = true,
    /** When set, tapping the row copies this text (the row gets a COPY tag and a 48 dp target). */
    copy: String? = null,
) {
    val context = LocalContext.current
    val base = Modifier.fillMaxWidth()
    val row = if (copy == null) base.padding(vertical = 3.dp) else base
        .clip(RoundedCornerShape(8.dp))
        .clickable(onClickLabel = "Copy $label") { copyToClipboard(context, label, copy) }
        .heightIn(min = 48.dp)
    Row(row, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(110.dp))
        Text(
            value, color = valueColor, style = if (mono) Mono.copy(fontSize = 14.sp) else MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (copy != null) Pill("COPY", Palette.accent)
    }
}

/** A tight label pill, e.g. "Active", "Lamp", "KWP". */
@Composable
fun Pill(text: String, color: Color = Palette.muted) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text, color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

/** A compact stat tile: label, big value, optional sub line. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier, color: Color = Palette.ink, sub: String? = null, onClick: (() -> Unit)? = null) {
    Column(
        modifier.fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(Palette.card).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 76.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(if (onClick != null) "$label  ›" else label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        sub?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.muted) }
    }
}

fun statusColor(chip: String) = when (chip) {
    "Active", "Lamp", "Stored", "Confirmed" -> Palette.bad
    "Pending" -> Palette.warn
    "Permanent" -> Palette.warn
    else -> Palette.muted
}
