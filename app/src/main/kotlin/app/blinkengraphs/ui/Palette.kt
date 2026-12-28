package app.blinkengraphs.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.blinkengraphs.AppModel
import app.blinkengraphs.Appearance
import app.blinkengraphs.core.Severity
import app.blinkengraphs.core.Theme

/** The colors and Style drawn now: those of the Light Theme in the light Appearance, of the Dark Theme in the dark one (spec tokens/README.md, "Themes"). */
@Immutable
class Palette(theme: Theme, isDark: Boolean) {
    val style = theme.style
    private val tokens = theme.colors(isDark)
    /** Whether what is drawn is dark, whatever was asked for: a Theme can have only one color set. */
    val isDark = theme.drawsDark(isDark)

    fun color(path: String): Color = tokens.color(path)?.let(::Color) ?: Color.Gray
    fun section(name: String) = color("color.section.$name")
    fun severity(s: Severity) = color("color.severity.${s.text.lowercase()}")

    val background = color("color.surface.background")
    val card = color("color.surface.card")
    val cardEdge = color("color.surface.card-edge")
    val text = color("color.surface.text")
    val weak = color("color.surface.text-weak")
    /** What is chosen, with [accentText] on it. */
    val accent = color("color.surface.accent")
    val accentText = color("color.surface.accent-text")
    val loss = color("color.loss")

    /** One color per check, borrowed from the Section colors. Past the six come halfway blends of two. */
    fun series(index: Int): Color {
        val i = index % (sections.size + blends.size)
        if (i < sections.size) return section(sections[i])
        val (a, b) = blends[i - sections.size]
        return lerp(section(a), section(b), 0.5f)
    }

    /** The spec's corner radius is sized for the desktop Panel's small cards; these are three times as wide. */
    val cardRadius: Dp = minOf(style.cornerRadius * 3, 28.0).dp
    val borderWidth: Dp = style.borderWidth.dp
    /** A third wider than on the desktop for the same reason. */
    val lineWidth: Dp = (style.lineWidth * 4 / 3).dp
    val font: FontFamily = if (style.monospace) FontFamily.Monospace else FontFamily.Default

    /** The dash pattern of a Section's graph line, in dp; null for a solid one. */
    fun dash(section: String): List<Dp>? = when (style.stroke(section)) {
        Theme.Stroke.SOLID -> null
        Theme.Stroke.DASHED -> listOf(6.dp, 4.dp)
        Theme.Stroke.DOTTED -> listOf(1.dp, 4.dp)
    }

    private companion object {
        val sections = listOf("network", "latency", "upload", "memory", "disk", "cpu")
        val blends = listOf("upload" to "disk", "cpu" to "cpu", "latency" to "upload", "memory" to "cpu", "network" to "memory", "latency" to "memory")
    }
}

val LocalPalette = staticCompositionLocalOf<Palette> { error("not inside Themed") }

/** Draws its content in the chosen Theme. */
@Composable
fun Themed(model: AppModel, content: @Composable (Palette) -> Unit) {
    val isDark = when (model.appearance) { Appearance.SYSTEM -> isSystemInDarkTheme(); Appearance.LIGHT -> false; Appearance.DARK -> true }
    val theme = model.theme(isDark)
    val p = remember(theme, isDark) { Palette(theme, isDark) }
    // For the few Material parts: dialogs, menus, switches and the pull to refresh.
    val scheme = (if (p.isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.accent, onPrimary = p.accentText, secondary = p.accent, onSecondary = p.accentText,
        background = p.background, onBackground = p.text, surface = p.card, onSurface = p.text, onSurfaceVariant = p.weak,
        surfaceContainer = p.card, surfaceContainerLow = p.card, surfaceContainerHigh = p.card, surfaceContainerHighest = p.cardEdge,
        outline = p.weak, outlineVariant = p.cardEdge, error = p.severity(Severity.CRIT),
    )
    MaterialTheme(colorScheme = scheme) { CompositionLocalProvider(LocalPalette provides p) { content(p) } }
}
