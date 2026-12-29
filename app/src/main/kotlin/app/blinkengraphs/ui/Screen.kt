package app.blinkengraphs.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.blinkengraphs.AppModel
import app.blinkengraphs.BuildConfig
import app.blinkengraphs.TargetView
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.Probe
import kotlinx.coroutines.launch

/** What a screenshot opens with, since it has no finger. */
class Opened(val steps: Boolean = false, val advanced: Boolean = false, val settings: Boolean = false, val search: TargetSearch? = null, val scroll: ScrollState = ScrollState(0))

@Composable
fun AppScreen(model: AppModel, opened: Opened = Opened()) = Themed(model) { p ->
    var settings by rememberSaveable { mutableStateOf(opened.settings) }
    Box(Modifier.fillMaxSize().background(p.background)) {
        if (settings) { BackHandler { settings = false }; SettingsScreen(model) { settings = false } } else Dashboard(model, opened) { settings = true }
    }
}

/** One screen around one target: the target, the Verdict, the Path to it, its checks, then how this network reaches the internet. */
@Composable
private fun Dashboard(model: AppModel, opened: Opened, settings: () -> Unit) {
    val p = LocalPalette.current
    val scope = rememberCoroutineScope()
    var search by remember { mutableStateOf(opened.search) }
    var refreshing by remember { mutableStateOf(false) }
    val use = { target: ChosenTarget -> model.use(target); search = null }
    // The button can be far down a page that is about to be another target's.
    val jump = Jump(model.target.host, model.defaults.presets) { target -> use(target); scope.launch { opened.scroll.animateScrollTo(0) } }
    LaunchedEffect(model.target) { if (model.live) model.lookups.loadAbove(model.target) }
    BackHandler(search != null) { search = null }
    PullToRefreshBox(refreshing, { scope.launch { refreshing = true; try { model.reload() } finally { refreshing = false } } }, Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Box(Modifier.fillMaxSize().verticalScroll(opened.scroll), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(16.dp, 8.dp, 16.dp, 84.dp), Arrangement.spacedBy(14.dp)) {
                TargetField(model, search, { search = it }, use)
                Box {
                    val picking = search
                    Column(if (picking == null) Modifier else Modifier.alpha(0.25f).heightIn(min = 700.dp).semantics { hideFromAccessibility() }, Arrangement.spacedBy(14.dp)) {
                        CompositionLocalProvider(LocalJump provides jump) { Contents(model, opened) }
                    }
                    if (picking != null) {
                        // A tap beside the list is a way out, as Cancel is.
                        Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, null) { search = null })
                        TargetPicker(model, picking, use)
                    }
                }
            }
        }
        if (search == null) Box(
            Modifier.align(Alignment.BottomEnd).padding(20.dp, 12.dp).shadow(8.dp, CircleShape).background(p.card, CircleShape).size(56.dp).clickable(role = Role.Button, onClick = settings),
            Alignment.Center,
        ) { Symbol(Symbols.settings, p.text, size = 24.sp, says = "Settings") }
    }
}

@Composable
private fun Contents(model: AppModel, opened: Opened) {
    val p = LocalPalette.current
    val s = model.snapshot
    AboveButton(model, s.target)
    Choice(TargetView.entries, model.view, TargetView::label, role = Role.Tab) { model.view = it }
    when (model.view) {
        TargetView.CONNECTION -> {
            val series = remember(s, p) { Series.all(s, model.defaults.graphHistoryS, p) }
            Advanced(model, s, opened.advanced)
            VerdictHeadline(model, s, opened.steps)
            PathCard(model, s)
            LatencyCard(model, s, series)
            if (s.reading.rows.isNotEmpty()) ChecksCard(model, s, series)
            ForwardCard(model, s)
            AddressCard(model, s)
            SpeedCard(model, s)
            for (trace in s.plan.traces) HopTraceCard(model, s, trace)
        }
        TargetView.DOMAIN -> DomainView(model, s)
        TargetView.EMAIL -> EmailView(model, s)
        TargetView.SERVICES -> ServicesView(model, s)
    }
    Words("app ${BuildConfig.VERSION_NAME} · spec ${BuildConfig.SPEC}", Type.TINY, p.weak, Modifier.fillMaxWidth(), align = TextAlign.Center)
}
