package app.blinkengraphs.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.blinkengraphs.AppModel
import app.blinkengraphs.LookupStore
import app.blinkengraphs.core.Check
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.LinkKind
import app.blinkengraphs.core.Preset
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.Severity
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.TargetOptions
import app.blinkengraphs.lookups.Zone

/** What is being typed while the person picks another target; [offered] filters nothing until it is changed. */
class TargetSearch(private val offered: String) {
    val field = TextFieldState(offered, TextRange(0, offered.length))
    /** Go was pressed on this, which names no host. */
    private var refusedText by mutableStateOf<String?>(null)
    val text get() = field.text.toString()
    val filter get() = if (text == offered) "" else text
    val refused get() = text == refusedText
    fun refuse() { refusedText = text }

    companion object {
        /** A preset's name isn't text to edit, so its search starts empty. */
        fun from(target: ChosenTarget) = TargetSearch(if (target.isPreset) "" else target.text)
    }
}

private val Palette.boxShape get() = RoundedCornerShape(minOf(cardRadius, 16.dp))

/** The box at the top: the target, and once tapped a text field for any name, address or link. */
@Composable
fun TargetField(model: AppModel, search: TargetSearch?, change: (TargetSearch?) -> Unit, use: (ChosenTarget) -> Unit) {
    val p = LocalPalette.current
    val target = model.target
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        val box = Modifier.weight(1f).clip(p.boxShape).background(p.card).border(if (search == null) 1.dp else 2.dp, if (search == null) p.cardEdge else p.accent, p.boxShape).heightIn(min = 56.dp)
        if (search == null) {
            Row(
                box.clickable(onClickLabel = "Choose another") { change(TargetSearch.from(target)) }.padding(horizontal = 16.dp).semantics(true) { contentDescription = "Target: ${target.name}" },
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                if (target.isPreset) Symbol(target.icon, p.section("network"))
                Words(if (target.isPreset) target.name else target.text, Type.FIELD, modifier = Modifier.weight(1f), weight = FontWeight.SemiBold, lines = 1, overflow = TextOverflow.MiddleEllipsis)
                Symbol(Symbols.more, p.weak)
            }
        } else {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Row(box.padding(start = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Symbol(Symbols.search, p.weak)
                Entry(search.field, "Host, address or link", "Target", KeyboardType.Uri, ImeAction.Go, Modifier.weight(1f).focusRequester(focus), Type.FIELD, FontWeight.SemiBold) {
                    val read = ChosenTarget.of(search.text, model.defaults.presets)
                    if (read != null) use(read) else if (search.text.isBlank()) change(null) else search.refuse()
                }
                if (search.text.isNotEmpty()) Tap(Symbols.close, "Clear") { search.field.clearText() }
            }
            Box(Modifier.clickable { change(null) }.heightIn(min = 48.dp).padding(horizontal = 8.dp), Alignment.Center) { Words("Cancel", Type.BODY, p.section("network")) }
        }
    }
}

/** An icon to press, with room for a finger. */
@Composable
fun Tap(icon: androidx.compose.ui.graphics.vector.ImageVector, says: String, press: () -> Unit) =
    Box(Modifier.size(48.dp).clickable(onClick = press), Alignment.Center) { Symbol(icon, LocalPalette.current.weak, says = says) }

/** Leaves the target, at [from], for a host the app found. */
class Jump(val from: String, val presets: List<Preset>, val go: (ChosenTarget) -> Unit)

val LocalJump = staticCompositionLocalOf<Jump?> { null }

/** Makes a hostname the target. Draws nothing for text that names no other host. */
@Composable
fun JumpButton(host: String) {
    val jump = LocalJump.current ?: return
    val target = remember(host) { ChosenTarget.hostname(host, jump.presets) }?.takeIf { it.host != jump.from } ?: return
    // Room for a finger without a taller row.
    Box(Modifier.layout { measurable, _ ->
        val button = measurable.measure(Constraints.fixed(48.dp.roundToPx(), 48.dp.roundToPx()))
        val (width, height) = 28.dp.roundToPx() to 20.dp.roundToPx()
        layout(width, height) { button.place((width - button.width) / 2, (height - button.height) / 2) }
    }.clickable(role = Role.Button) { jump.go(target) }, Alignment.Center) { Symbol(Symbols.go, LocalPalette.current.section("network"), says = "Check ${target.host}") }
}

/** From a subdomain to its domain, under the target box in every view. */
@Composable
fun AboveButton(model: AppModel, target: ChosenTarget) {
    val p = LocalPalette.current
    val jump = LocalJump.current ?: return
    val host = LookupStore.name(target)?.takeIf { !target.isPreset && Zone.canHaveAbove(it) } ?: return
    val above = model.lookups.above?.takeIf { it.host == host }
    val to = above?.domain?.let { ChosenTarget.hostname(it, jump.presets) }
    // Its room is held while asking, so the page doesn't move when the answer comes.
    if (to == null) { if (model.live && above?.isAsking != false) Box(Modifier.height(48.dp)); return }
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Leave $host for its domain", role = Role.Button) { jump.go(to) }.height(48.dp).padding(horizontal = 16.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Symbol(Symbols.up, p.section("network"))
        Words("Check ${to.host}", weight = FontWeight.Medium, lines = 1, overflow = TextOverflow.MiddleEllipsis)
    }
}

/** A preset's mark, so it reads as the app's own and not as something typed. */
private val ChosenTarget.icon get() = if (isGateway) Symbols.router else if (name == "Cloudflare") Symbols.cloud else Symbols.globe

/** The list that drops from the box: what was typed, the presets as tiles, then recent targets. */
@Composable
fun TargetPicker(model: AppModel, search: TargetSearch, use: (ChosenTarget) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(p.cardRadius)
    Column(
        Modifier.fillMaxWidth().shadow(18.dp, shape).background(p.card, shape).border(1.dp, p.cardEdge, shape).padding(14.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        if (search.filter.isNotEmpty()) {
            val read = ChosenTarget.of(search.text, model.defaults.presets)
            if (read != null) Row(Modifier.fillMaxWidth().clickable { use(read) }.heightIn(min = 48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Symbol(Symbols.go, p.section("network"))
                Words("Check ${if (read.isPreset) read.name else read.text}", Type.BODY, lines = 1, overflow = TextOverflow.MiddleEllipsis)
            } else if (search.refused) Words("That isn't a name, an address or a link.", color = p.severity(Severity.WARN))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (preset in model.defaults.presets) Tile(ChosenTarget.of(preset, model.defaults.presets), preset, Modifier.weight(1f), use) }
        val recent = model.recents.matching(search.filter)
        if (recent.isNotEmpty()) Column {
            Words("Recent", Type.SMALL, p.weak, weight = FontWeight.SemiBold)
            recent.forEachIndexed { i, target ->
                if (i > 0) Line()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable { use(target) }.heightIn(min = 48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Symbol(Symbols.clock, p.weak)
                        Words(target.text, Type.BODY, lines = 1, overflow = TextOverflow.MiddleEllipsis)
                    }
                    Tap(Symbols.close, "Remove ${target.text}") { model.forget(target) }
                }
            }
        }
    }
}

@Composable
private fun Tile(target: ChosenTarget, preset: Preset, modifier: Modifier, use: (ChosenTarget) -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(minOf(p.cardRadius, 12.dp))
    Column(
        modifier.clip(shape).background(p.section("network").copy(alpha = 0.14f)).clickable { use(target) }.heightIn(min = 84.dp).padding(horizontal = 4.dp, vertical = 10.dp),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Symbol(target.icon, p.section("network"))
        Words(target.name, weight = FontWeight.SemiBold, lines = 1)
        Words(if (target.isGateway) "this network" else preset.host, Type.TINY, p.weak, lines = 1)
    }
}

/** Everything about how the target is checked, closed until asked for. */
@Composable
fun Advanced(model: AppModel, s: Snapshot, opened: Boolean = false) {
    val p = LocalPalette.current
    val options = model.options
    val plan = model.plan
    var open by rememberSaveable { mutableStateOf(opened) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp).padding(horizontal = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Words("Advanced", color = p.section("network"))
            val summary = listOf(if (options.via == Probe.AUTO) "Automatic" else options.via, "every ${seconds(options.intervalMs)}", options.version?.label ?: "IPv4 + IPv6").joinToString()
            Words(if (open) "" else summary, Type.SMALL, p.weak, Modifier.weight(1f), lines = 1, align = TextAlign.End)
            Turning(open, p.section("network"))
        }
        if (!open) return@Column
        Column(Modifier.surface().padding(16.dp), Arrangement.spacedBy(14.dp)) {
            val connections = listOf(Probe.AUTO) + (model.kinds.map { it.label } + options.via.takeIf { it != Probe.AUTO }).filterNotNull().distinct()
            Titled("Connection") { Choice(connections, options.via, { if (it == Probe.AUTO) "Automatic" else it }) { model.set(options.copy(via = it)) } }
            if (options.via == LinkKind.CELLULAR.label) Note("Uses your data plan, even while on Wi-Fi.")
            Titled("Check every") { Choice(model.defaults.intervalsMs, options.intervalMs, ::seconds) { model.set(options.copy(intervalMs = it)) } }
            Titled("IP version") { Choice(listOf(null) + IpVersion.entries, options.version, { it?.label ?: "Both" }) { model.set(options.copy(version = it)) } }
            Line()
            for (check in listOf(Check.PING, Check.WEB, Check.DNS)) {
                val on = check !in options.off
                Flip(
                    when (check) { Check.PING -> "Ping"; Check.WEB -> if (plan.target.web == Probe.Scheme.HTTP) "HTTP" else "HTTPS"; else -> "DNS" }, on,
                    // With no check left there would be nothing to measure.
                    enabled = !on || !plan.items.all { it.check == check },
                    listOfNotNull(if (check == Check.DNS) "Asks it to look up a name, as a DNS server would" else null, state(check, options, s)),
                ) { model.set(options.copy(off = if (it) options.off - check else options.off + check)) }
            }
            PortField(options) { model.set(options.copy(port = it)) }
        }
    }
}

private fun state(check: Check, options: TargetOptions, s: Snapshot): String {
    if (check in options.off) return "Off"
    val rows = s.reading.rows.filter { it.item.check == check }
    return if (rows.any { it.stats != null }) "Answered" else if (rows.isEmpty()) "Not for this target" else "No answer yet"
}

@Composable
private fun Titled(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { Note(title); content() }

/** A switch and what it switches, one target for the finger. */
@Composable
fun Flip(title: String, on: Boolean, enabled: Boolean = true, notes: List<String> = emptyList(), change: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = change).heightIn(min = 48.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Words(title); for (n in notes) Note(n) }
        Switch(on, null, enabled = enabled, colors = SwitchDefaults.colors(
            checkedThumbColor = p.accentText, checkedTrackColor = p.accent, uncheckedThumbColor = p.weak, uncheckedTrackColor = p.card, uncheckedBorderColor = p.weak,
        ))
    }
}

@Composable
private fun PortField(options: TargetOptions, change: (Int?) -> Unit) {
    val p = LocalPalette.current
    val focus = LocalFocusManager.current
    val field = remember(options.port) { TextFieldState(options.port?.toString().orEmpty()) }
    var focused by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Words("TCP port", modifier = Modifier.weight(1f))
        Box(Modifier.width(110.dp).border(1.dp, if (focused) p.accent else p.cardEdge, p.boxShape).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Entry(field, "None", "TCP port", KeyboardType.Number, ImeAction.Done, Modifier.onFocusChanged {
                if (focused && !it.isFocused) {
                    val port = field.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }
                    if (port == null) field.clearText()
                    if (port != options.port) change(port)
                }
                focused = it.isFocused
            }, align = TextAlign.End, transform = { if (!asCharSequence().all { it in '0'..'9' } || length > 5) revertAllChanges() }) { focus.clearFocus() }
        }
    }
}

private fun seconds(ms: Int) = if (ms % 1000 == 0) "${ms / 1000} s" else "${ms / 1000.0} s"
