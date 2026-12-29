package app.blinkengraphs.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.blinkengraphs.core.Rtt
import app.blinkengraphs.core.Severity
import app.blinkengraphs.lookups.Headline
import app.blinkengraphs.lookups.printable
import kotlinx.coroutines.delay

/** The sizes text comes in. */
enum class Type(val size: TextUnit, val line: TextUnit) {
    TITLE(22.sp, 28.sp), FIELD(19.sp, 24.sp), BODY(16.sp, 22.sp), ROW(14.sp, 20.sp), SMALL(12.sp, 16.sp), TINY(11.sp, 14.sp)
}

/** Text in the Theme's font, with its `text-glow`: each run glows in its own color. */
@Composable
fun Words(
    text: String, type: Type = Type.ROW, color: Color = LocalPalette.current.text, modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal, lines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Ellipsis,
    align: TextAlign? = null, mono: Boolean = false, anywhere: Boolean = false,
) {
    val p = LocalPalette.current
    val glow = with(LocalDensity.current) { p.style.textGlow.dp.toPx() }
    Text(
        text, modifier, maxLines = lines, overflow = overflow, textAlign = align,
        style = TextStyle(
            color = color, fontSize = type.size, lineHeight = type.line, fontWeight = weight, fontFamily = if (mono) FontFamily.Monospace else p.font,
            // Digits as wide as each other, so a changing number doesn't move what follows it.
            fontFeatureSettings = "tnum", shadow = if (glow > 0) Shadow(color, Offset.Zero, glow) else null,
            // A record is one long word: broken where it must be, never hyphenated, since a hyphen would read as part of it.
            lineBreak = if (anywhere) LineBreak.Simple else LineBreak.Unspecified,
        ),
    )
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier) = Words(text, Type.SMALL, LocalPalette.current.weak, modifier)

/** Text whose live numbers don't change how many lines it takes. "9 ms" becoming "12 ms" would wrap a sentence that just fit, and move everything below it; this holds the room three digits need. */
@Composable
fun SteadyWords(text: String, type: Type, color: Color, weight: FontWeight = FontWeight.Normal) {
    Box {
        // The copy that holds the room is clear and says nothing.
        Words(remember(text) { Regex("\\b\\d+").replace(text) { "0".repeat(maxOf(3, it.value.length)) } }, type, Color.Transparent, Modifier.clearAndSetSemantics {}, weight)
        Words(text, type, color, weight = weight)
    }
}

@Composable
fun Symbol(icon: ImageVector, color: Color, modifier: Modifier = Modifier, size: TextUnit = 18.sp, says: String? = null) =
    Icon(icon, says, modifier.size(with(LocalDensity.current) { size.toDp() }), tint = color)

/** A card with the desktop Panel's accent tick beside its title. */
@Composable
fun Card(title: String, accent: Color, trailing: @Composable RowScope.() -> Unit = {}, gap: Int = 10, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.surface().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(3.dp, 14.dp).background(accent, RoundedCornerShape(2.dp)))
            Words(title, Type.ROW, p.text, Modifier.weight(1f).semantics { heading() }, FontWeight.SemiBold, 1, TextOverflow.MiddleEllipsis)
            trailing()
        }
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap.dp), content = content)
    }
}

/** The Theme's card: its corner radius and border, where a width of 0 draws none (spec tokens/README.md, "Style"). */
@Composable
fun Modifier.surface(): Modifier {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(p.cardRadius)
    return fillMaxWidth().clip(shape).background(p.card).then(if (p.borderWidth > 0.dp) Modifier.border(p.borderWidth, p.cardEdge, shape) else Modifier)
}

@Composable
fun Line() = HorizontalDivider(color = LocalPalette.current.cardEdge)

/** What a tap copies, confirmed in place for a moment. */
@Composable
fun Copies(text: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    Box(modifier.clickable(onClickLabel = "Copy") { context.copy(text); copied = true }) {
        // Over the words rather than in their place, so nothing around them moves.
        Box(Modifier.alpha(if (copied) 0f else 1f)) { content() }
        if (copied) Words("Copied", lines = 1)
    }
}

/** One of a few, side by side. Names too wide for equal shares get a share each by its width, then all shrink together, so none is cut. */
@Composable
fun <T> Choice(values: List<T>, chosen: T, name: (T) -> String, modifier: Modifier = Modifier, role: Role = Role.RadioButton, choose: (T) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(minOf(p.cardRadius.value, 12f).dp)
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = Type.ROW.size, fontWeight = FontWeight.SemiBold, fontFamily = p.font)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val padding = with(density) { 14.dp.toPx() }
        val widths = values.map { measurer.measure(name(it), style, softWrap = false, maxLines = 1).size.width + 1f }
        val isEven = widths.max() + padding <= constraints.maxWidth / values.size
        val scale = if (isEven) 1f else ((constraints.maxWidth - padding * values.size) / widths.sum()).coerceIn(0.4f, 1f)
        // By way of pixels: Android enlarges small text more than large, so half the sp isn't half the size.
        val size = with(density) { (style.fontSize.toPx() * scale).toSp() }
        Row(Modifier.fillMaxWidth().clip(shape).background(p.card).border(1.dp, p.cardEdge, shape).selectableGroup()) {
            for ((v, width) in values zip widths) {
                val on = v == chosen
                Box(
                    Modifier.weight(if (isEven) 1f else width * scale + padding).heightIn(min = 48.dp).selectable(on, role = role) { choose(v) }.padding(4.dp)
                        .clip(shape).background(if (on) p.accent else Color.Transparent).heightIn(min = 40.dp).padding(horizontal = 2.dp),
                    Alignment.Center,
                ) {
                    Text(
                        name(v), maxLines = 1, softWrap = false, textAlign = TextAlign.Center, color = if (on) p.accentText else p.text,
                        style = style.copy(fontSize = size, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal),
                    )
                }
            }
        }
    }
}

@Composable
fun WideButton(text: String, enabled: Boolean = true, icon: ImageVector? = null, click: () -> Unit) {
    val p = LocalPalette.current
    OutlinedButton(click, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled, border = BorderStroke(1.dp, p.cardEdge), colors = ButtonDefaults.outlinedButtonColors(contentColor = p.text)) {
        if (icon != null) Symbol(icon, p.text, Modifier.padding(end = 8.dp))
        Words(text, Type.ROW, if (enabled) p.text else p.weak, weight = FontWeight.SemiBold)
    }
}

/** A line to type in. [go] is what the keyboard's own button does. */
@Composable
fun Entry(state: TextFieldState, hint: String, says: String, keyboard: KeyboardType, action: ImeAction, modifier: Modifier = Modifier, type: Type = Type.ROW, weight: FontWeight = FontWeight.Normal, align: TextAlign = TextAlign.Start, transform: InputTransformation? = null, go: () -> Unit) {
    val p = LocalPalette.current
    BasicTextField(
        state, modifier.fillMaxWidth().semantics { contentDescription = says }, inputTransformation = transform,
        textStyle = TextStyle(color = p.text, fontSize = type.size, lineHeight = type.line, fontWeight = weight, fontFamily = p.font, textAlign = align),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard, imeAction = action),
        onKeyboardAction = { go() }, lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(p.accent),
        decorator = { field -> Box { if (state.text.isEmpty()) Words(hint, type, p.weak, Modifier.fillMaxWidth(), lines = 1, align = align); field() } },
    )
}

// Lookups

val Headline.Level.symbol: ImageVector
    get() = when (this) { Headline.Level.FINE -> Symbols.check; Headline.Level.UNKNOWN -> Symbols.none; Headline.Level.WARN -> Symbols.problem; Headline.Level.BAD -> Symbols.fault }

@Composable
fun Headline.Level.color(): Color = LocalPalette.current.let { p ->
    when (this) { Headline.Level.FINE -> p.severity(Severity.OK); Headline.Level.UNKNOWN -> p.weak; Headline.Level.WARN -> p.severity(Severity.WARN); Headline.Level.BAD -> p.severity(Severity.CRIT) }
}

/** An answer beside a bar in its color. */
@Composable
fun Barred(color: Color, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Row(modifier.height(IntrinsicSize.Min)) {
        Box(Modifier.width(4.dp).fillMaxHeight().glow(color).background(color, RoundedCornerShape(2.dp)))
        Column(Modifier.padding(start = 12.dp).weight(1f), Arrangement.spacedBy(3.dp), content = content)
    }
}

/** A lookup view's answer, in the Verdict's shape; null while asking. */
@Composable
fun LookupHeadline(headline: Headline?, waiting: String = "Looking up…") {
    val p = LocalPalette.current
    Barred(headline?.level?.color() ?: p.weak, Modifier.semantics(true) {}) {
        Words((headline?.title ?: waiting).printable(300), Type.TITLE, if (headline == null || headline.level == Headline.Level.UNKNOWN) p.text else headline.level.color(), weight = FontWeight.Bold)
        headline?.note?.let { Words(it.printable(600)) }
    }
}

/** One thing that was tested, and what came of it. [copies] is what a tap copies: a server's name, which can also be made the target, or the finding where it holds values. */
@Composable
fun CheckRow(level: Headline.Level, name: String, detail: String, value: String = "", copies: String? = null) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().semantics(true) {}, Arrangement.spacedBy(10.dp)) {
        Symbol(level.symbol, level.color(), says = when (level) { Headline.Level.FINE -> "Fine"; Headline.Level.UNKNOWN -> null; Headline.Level.WARN -> "Warning"; Headline.Level.BAD -> "Problem" })
        val words = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Words(name.printable(300), weight = FontWeight.Medium)
                Note(detail.printable(1500))
            }
        }
        if (copies != null) Copies(copies.printable(1500), Modifier.weight(1f), words) else Box(Modifier.weight(1f)) { words() }
        if (value.isNotEmpty()) Words(value, lines = 1, color = p.text)
        if (copies == name) JumpButton(name)
    }
}

/** Rows drawn of one list. Each is laid out whether or not it is on screen, and a domain can have thousands. */
const val MOST_ROWS = 24

/** How many rows of a list aren't drawn. */
@Composable
fun More(count: Int) { if (count > MOST_ROWS) Note("and ${count - MOST_ROWS} more") }

/** A name beside its values. */
@Composable
private fun Named(name: String, content: @Composable ColumnScope.() -> Unit) {
    val width = with(LocalDensity.current) { 92.sp.toDp() }
    Row(Modifier.fillMaxWidth().semantics(true) {}, Arrangement.spacedBy(10.dp)) {
        Words(name, color = LocalPalette.current.weak, modifier = Modifier.width(width))
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp), content = content)
    }
}

/** A name and its value, or several under one name. A tap copies a value; [copies] is false where they only say that there are none. [jumps]: a value that is a hostname can be made the target. */
@Composable
fun FactRow(name: String, values: List<String>, copies: Boolean = true, jumps: Boolean = false) = Named(name) {
    for (v in values.take(MOST_ROWS)) {
        val shown = v.printable(1500)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (copies) Copies(shown, Modifier.weight(1f, fill = false)) { Words(shown) } else Words(shown)
            if (jumps) JumpButton(v)
        }
    }
    More(values.size)
}

@Composable
fun FactRow(name: String, value: String, copies: Boolean = true, jumps: Boolean = false) = FactRow(name, listOf(value), copies, jumps)

/** A finding, and what it was told from. [value] is null while asking; [copies] is false inside a button of its own. */
@Composable
fun EvidenceRow(name: String, value: String?, evidence: String? = null, copies: Boolean = true) = Named(name) {
    val p = LocalPalette.current
    val said = (value ?: "Looking up…").printable(600)
    val line = @Composable { Words(said, color = if (value == null) p.weak else p.text, weight = if (value == null) FontWeight.Normal else FontWeight.Medium) }
    if (copies && value != null) Copies(said, content = line) else line()
    evidence?.printable(600)?.let { e -> if (copies) Copies(e) { Note(e) } else Note(e) }
}

@Composable
fun Waiting(text: String = "Looking up…") = Words(text, color = LocalPalette.current.weak)

/** A DNS record as it is; a tap copies it. */
@Composable
fun Raw(record: String) {
    val shown = record.printable(4096, lines = 1)
    Copies(shown, Modifier.padding(start = 28.dp)) { Words(shown, Type.TINY, LocalPalette.current.weak, mono = true, anywhere = true) }
}

/** What copies a whole list, in a card's title. [isCut]: there are more than the app has. */
@Composable
fun CopyAll(count: Int, isCut: Boolean = false, text: () -> String) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    Words(if (isCut) "first $count" else "$count", Type.SMALL, p.weak)
    Box(Modifier.clickable(onClickLabel = "Copy all") { context.copy(text()); copied = true }.padding(horizontal = 6.dp, vertical = 8.dp)) {
        Words(if (copied) "Copied" else "Copy all", Type.SMALL, p.text, weight = FontWeight.SemiBold)
    }
}

/** Shows more of a long list; [left] is what isn't drawn yet. */
@Composable
fun ShowMore(step: Int, left: Int, more: () -> Unit) {
    if (left > 0) Box(Modifier.clickable(onClick = more).heightIn(min = 48.dp), Alignment.CenterStart) { Words("Show ${minOf(step, left)} more", weight = FontWeight.SemiBold) }
}

/** spec rules/probe-stats.md: displays show whole milliseconds. */
fun ms(v: Double?): String = v?.let(Rtt::display) ?: "—"
fun figure(v: Double?): String = v?.let { "${Rtt.display(it)} ms" } ?: "—"
