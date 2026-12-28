package app.blinkengraphs.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.blinkengraphs.AppModel
import app.blinkengraphs.Appearance
import app.blinkengraphs.BuildConfig
import app.blinkengraphs.core.Severity
import app.blinkengraphs.core.Theme
import java.io.IOException
import java.io.InputStream

/** `readNBytes`, which came with Android 13. */
private fun InputStream.upTo(limit: Int): ByteArray {
    val buffer = ByteArray(limit)
    var size = 0
    while (size < limit) { val n = read(buffer, size, limit - size); if (n < 0) break; size += n }
    return buffer.copyOf(size)
}

@Composable
fun SettingsScreen(model: AppModel, done: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var licences by rememberSaveable { mutableStateOf(false) }
    if (licences) { BackHandler { licences = false }; return Licences(model.licences) { licences = false } }
    var refusal by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            // One byte past the limit, so a file too large is refused and not cut.
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.upTo(Theme.MAX_BYTES + 1) } ?: throw IOException()
            model.addTheme(bytes.decodeToString())
        } catch (e: Theme.Refused) { refusal = e.message } catch (_: Exception) { refusal = "The file couldn't be read." }
    }
    Page("Settings", done) {
        Card("Look", p.section("network")) {
            Choice(Appearance.entries, model.appearance, Appearance::label) { model.set(it) }
            ThemeRow(model, "Light Theme", isDark = false)
            ThemeRow(model, "Dark Theme", isDark = true)
            for (t in model.themes.added) Row(verticalAlignment = Alignment.CenterVertically) {
                Words(t.name, modifier = Modifier.weight(1f))
                Note("Added")
                Tap(Symbols.close, "Remove ${t.name}") { model.removeTheme(t.id) }
            }
            // Files apps differ on what type a Theme file is.
            WideButton("Add Theme…") { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        }
        Card("Debug", p.section("latency")) {
            var redact by rememberSaveable { mutableStateOf(false) }
            Flip("Hide addresses and names", redact) { redact = it }
            WideButton("Share debug report") { context.share(model.report(redact), "blinkengraphs report") }
            Note("Send this when something is wrong. It holds what the app measured, what each view shows, every lookup${if (redact) "" else " with its reply"}, and why the app last stopped if that was a fault.")
        }
        Card("App", p.section("upload")) {
            FactRow("Version", BuildConfig.VERSION_NAME)
            FactRow("Spec", BuildConfig.SPEC)
            Link("Privacy Policy") { context.browse(AppModel.PRIVACY) }
            Link("Licenses") { licences = true }
            Box(Modifier.fillMaxWidth().clickable(!model.isDefault) { model.reset() }.heightIn(min = 48.dp), Alignment.CenterStart) {
                Words("Reset target, recents and Advanced", color = if (model.isDefault) p.weak else p.severity(Severity.CRIT))
            }
        }
    }
    refusal?.let { why ->
        AlertDialog({ refusal = null }, { TextButton({ refusal = null }) { Words("OK", color = p.accent) } }, title = { Words("Theme not added", Type.FIELD, weight = FontWeight.SemiBold) }, text = { Words(why) }, containerColor = p.card)
    }
}

@Composable
private fun Link(text: String, click: () -> Unit) = Box(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 48.dp), Alignment.CenterStart) { Words(text, color = LocalPalette.current.section("network")) }

@Composable
private fun Page(title: String, back: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(16.dp, 8.dp, 16.dp, 24.dp), Arrangement.spacedBy(14.dp)) { Title(title, back); content() }
    }
}

@Composable
private fun Title(title: String, back: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Tap(Symbols.back, "Back", back)
    Words(title, Type.TITLE, modifier = Modifier.semantics { heading() }, weight = FontWeight.Bold)
}

/** The licences run to a thousand lines, so only those in view are laid out. */
@Composable
private fun Licences(text: String, back: () -> Unit) {
    val parts = remember(text) { text.split("\n\n") }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Title("Licenses", back) }
            items(parts.size) { Words(parts[it], Type.SMALL) }
        }
    }
}

/** The Theme for one Appearance, and the ones to pick from. */
@Composable
private fun ThemeRow(model: AppModel, title: String, isDark: Boolean) {
    val p = LocalPalette.current
    var open by remember { mutableStateOf(false) }
    val chosen = model.theme(isDark)
    Box {
        Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Words(title, modifier = Modifier.weight(1f))
            Swatches(remember(chosen, isDark) { Palette(chosen, isDark) })
            Words(chosen.name, color = p.weak, lines = 1)
            Symbol(Symbols.more, p.weak)
        }
        DropdownMenu(open, { open = false }, containerColor = p.card) {
            for (t in model.themes.offered(isDark)) DropdownMenuItem(
                { Words(t.name, weight = if (t.id == chosen.id) FontWeight.SemiBold else FontWeight.Normal) }, { model.choose(t.id, isDark); open = false },
                leadingIcon = { Swatches(remember(t, isDark) { Palette(t, isDark) }) },
            )
        }
    }
}

/** A Theme's colors at a glance. */
@Composable
private fun Swatches(of: Palette) {
    val shape = RoundedCornerShape(3.dp)
    Row(Modifier.clip(shape).border(0.5.dp, LocalPalette.current.weak.copy(alpha = 0.4f), shape)) {
        for (c in listOf(of.background, of.accent) + listOf("cpu", "memory", "network", "latency").map(of::section)) Box(Modifier.size(9.dp, 14.dp).background(c))
    }
}
