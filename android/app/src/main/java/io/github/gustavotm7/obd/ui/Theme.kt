package io.github.gustavotm7.obd.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/** Same palette as the web tool. */
object Palette {
    val bg = Color(0xFF0B0E17)
    val card = Color(0xFF151A28)
    val ink = Color(0xFFECEEF5)
    val muted = Color(0xFF9299AD)
    val line = Color(0xFF262E44)
    val accent = Color(0xFF3D6BFF)

    /** What is chosen among others: the accent, dimmed. */
    val chosen = Color(0xFF233673)
    val ok = Color(0xFF3FCF86)
    val bad = Color(0xFFFF5A5F)
    val warn = Color(0xFFFFB020)
    val fl = Color(0xFF4FC3F7)
    val fr = Color(0xFFB388FF)
    val rl = Color(0xFFFF7043)
    val rr = Color(0xFF9CCC65)
}

val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 17.sp)

@Composable
fun ObdTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.accent,
            onPrimary = Color.White,
            secondary = Palette.ok,
            secondaryContainer = Palette.chosen,
            onSecondaryContainer = Palette.ink,
            background = Palette.bg,
            onBackground = Palette.ink,
            surface = Palette.bg,
            onSurface = Palette.ink,
            surfaceVariant = Palette.card,
            onSurfaceVariant = Palette.muted,
            surfaceContainer = Palette.card,
            surfaceContainerHigh = Palette.card,
            outline = Palette.line,
            outlineVariant = Palette.line,
            error = Palette.bad,
        ),
        content = content,
    )
}
