package dm32.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** A warm neutral palette with one red accent, in light and dark. */
private class Palette(
    val bg: Color, val fg: Color, val muted: Color, val line: Color, val card: Color,
    val red: Color, val onRed: Color, val bad: Color, val code: Color,
)

private val Light = Palette(
    bg = Color(0xFFFBFAF8), fg = Color(0xFF1D1B1A), muted = Color(0xFF6B6560), line = Color(0xFFDDD7D0),
    card = Color(0xFFFFFFFF), red = Color(0xFFC8001E), onRed = Color(0xFFFFFFFF), bad = Color(0xFFB00020),
    code = Color(0xFFF3EFEA),
)

private val Dark = Palette(
    bg = Color(0xFF161413), fg = Color(0xFFEFE9E3), muted = Color(0xFFA39B93), line = Color(0xFF3A3532),
    card = Color(0xFF1E1B1A), red = Color(0xFFFF4A5F), onRed = Color(0xFF1A0508), bad = Color(0xFFFF8A9A),
    code = Color(0xFF12100F),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val colors = base.copy(
        primary = p.red, onPrimary = p.onRed,
        primaryContainer = p.red, onPrimaryContainer = p.onRed,
        secondary = p.red, onSecondary = p.onRed,
        secondaryContainer = p.red, onSecondaryContainer = p.onRed,      // selected tab and chips
        background = p.bg, onBackground = p.fg,
        surface = p.bg, onSurface = p.fg,
        surfaceVariant = p.code, onSurfaceVariant = p.muted,
        surfaceContainerLowest = p.card, surfaceContainerLow = p.card, surfaceContainer = p.card,
        surfaceContainerHigh = p.card, surfaceContainerHighest = p.card,
        outline = p.line, outlineVariant = p.line,
        error = p.bad,
    )
    val type = Typography()
    MaterialTheme(
        colorScheme = colors,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(10.dp), large = RoundedCornerShape(10.dp),
        ),
        typography = type.copy(
            titleLarge = type.titleLarge.copy(fontWeight = FontWeight.Bold),
            titleMedium = type.titleMedium.copy(fontWeight = FontWeight.Bold),
        ),
        content = content,
    )
}
