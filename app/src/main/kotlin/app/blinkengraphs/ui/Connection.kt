package app.blinkengraphs.ui

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.blinkengraphs.AppModel
import app.blinkengraphs.LookupStore
import app.blinkengraphs.SpeedTest
import app.blinkengraphs.core.Check
import app.blinkengraphs.core.FaultDomain
import app.blinkengraphs.core.HopMotion
import app.blinkengraphs.core.HopRow
import app.blinkengraphs.core.HopTrace
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.NotSent
import app.blinkengraphs.core.PathLine
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.ProbeStats
import app.blinkengraphs.core.Role
import app.blinkengraphs.core.Severity
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.SpeedGrade
import app.blinkengraphs.core.TargetReading
import app.blinkengraphs.core.VerdictRow
import app.blinkengraphs.core.percent
import app.blinkengraphs.lookups.OwnerReading

// The Verdict

/** The Verdict as a headline beside a bar in its color. Tapped, it lists every step it was reached by. */
@Composable
fun VerdictHeadline(model: AppModel, s: Snapshot, opened: Boolean = false) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(opened) }
    val tint = s.severity?.let(p::severity) ?: p.weak
    val canOpen = s.walk.isNotEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(canOpen, if (expanded) "Hide the steps" else "Show every step the Verdict was reached by") { expanded = !expanded },
            Arrangement.spacedBy(8.dp),
        ) {
            Barred(tint, Modifier.weight(1f)) {
                // Paused, Checking and Waiting judge nothing, so they take no severity color.
                SteadyWords(s.title, Type.TITLE, if (s.severity == null) p.text else tint, FontWeight.Bold)
                Words(s.note)
                for (f in s.findings.drop(1)) Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
                    Symbol(if (f.severity == Severity.CRIT) Symbols.fault else if (f.severity == Severity.WARN) Symbols.warning else Symbols.check, p.severity(f.severity))
                    Words(f.headline, color = p.severity(f.severity))
                }
            }
            Turning(expanded && canOpen, p.weak)
        }
        if (s.findings.any { it.domain == FaultDomain.CAPTIVE_PORTAL }) {
            // In the browser, where the portal answers the plain-HTTP request with its page.
            Button({ context.browse(model.defaults.signInUrl) }, colors = ButtonDefaults.buttonColors(containerColor = tint, contentColor = p.background)) {
                Symbol(Symbols.open, p.background, Modifier.padding(end = 8.dp))
                Words("Sign in", Type.BODY, p.background, weight = FontWeight.SemiBold)
            }
        }
        AnimatedVisibility(expanded && canOpen) { VerdictSteps(s.steps(model.defaults)) }
    }
}

/** A chevron that points up while what it opens is open. */
@Composable
fun Turning(open: Boolean, color: Color) {
    val angle by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    Symbol(Symbols.more, color, Modifier.padding(top = 4.dp).rotate(angle), 20.sp)
}

/** Everything the Verdict asked, what came of it, and the numbers it read. */
@Composable
private fun VerdictSteps(rows: List<VerdictRow>) {
    val p = LocalPalette.current
    Card("How the Verdict was reached", p.section("latency"), gap = 12) {
        for (row in rows) {
            val mark = row.mark
            val (icon, color) = when (mark) {
                VerdictRow.Mark.Passed -> Symbols.check to p.severity(Severity.OK)
                is VerdictRow.Mark.Fault -> (if (mark.severity == Severity.CRIT) Symbols.fault else Symbols.problem) to p.severity(mark.severity)
                VerdictRow.Mark.Pending -> Symbols.clock to p.weak
                VerdictRow.Mark.Waiting -> Symbols.waiting to p.weak
                VerdictRow.Mark.Skipped -> Symbols.none to p.weak
            }
            Row(Modifier.fillMaxWidth().semantics(true) {}, Arrangement.spacedBy(10.dp)) {
                Symbol(icon, color)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val strong = mark is VerdictRow.Mark.Fault
                    Words(row.check, color = if (strong) color else p.text, weight = if (strong) FontWeight.Bold else FontWeight.Medium)
                    Note(row.detail)
                }
            }
        }
    }
}

// The Path

private class Stop(
    val name: String, val detail: String, val value: String, val loss: Double?, val color: Color,
    val probe: Probe? = null, val hop: HopRow? = null,
)

/** The Path down the screen (spec rules/path.md), each segment in the color of the stop it reaches. A stop with nothing measured yet keeps its row, and every row its two lines, so what is below never moves. */
@Composable
fun PathCard(model: AppModel, s: Snapshot) {
    val p = LocalPalette.current
    val stops = stops(model, s, p)
    Card("Path", p.section("network"), gap = 0) {
        stops.forEachIndexed { i, stop ->
            Row(Modifier.height(IntrinsicSize.Min).semantics(true) {}, Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxHeight().padding(top = 2.dp), Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally) {
                    Box(Modifier.size(18.dp).glow(stop.color).background(stop.color, CircleShape))
                    if (i < stops.lastIndex) Box(Modifier.width(3.dp).weight(1f).background(stops[i + 1].color, CircleShape))
                }
                PathRow(model, s, stop, Modifier.weight(1f).padding(bottom = if (i == stops.lastIndex) 0.dp else 16.dp))
            }
        }
    }
}

/** At the largest text sizes a row's name needs the width; Latency still draws every line. */
@Composable
private fun hasRoomForGraphs() = LocalDensity.current.fontScale < 1.5f

@Composable
private fun PathRow(model: AppModel, s: Snapshot, stop: Stop, modifier: Modifier) {
    val p = LocalPalette.current
    Row(modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(stop.name, Type.BODY, weight = FontWeight.SemiBold, lines = 1, overflow = TextOverflow.MiddleEllipsis)
            Words(stop.detail, Type.SMALL, p.weak, lines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        // Without a graph its room goes to the text: a Wi-Fi name and an address need it.
        if (hasRoomForGraphs() && (stop.probe != null || stop.hop != null)) Box(Modifier.size(76.dp, 26.dp)) {
            val series = stop.probe?.let { Series.lastMinute(s, it, stop.color) }
            if (series != null) Sparkline(series, s.now, model.live, Modifier.matchParentSize())
            if (stop.hop != null) SweepGraph(model, s, stop.hop, stop.color, Modifier.matchParentSize())
        }
        Figures(stop.value, p.text, stop.loss, Type.BODY)
    }
}

/** A value over its loss, at the right edge. */
@Composable
private fun Figures(value: String, color: Color, loss: Double?, type: Type) {
    val p = LocalPalette.current
    Column(Modifier.widthIn(min = 78.sp.dp()), horizontalAlignment = Alignment.End) {
        Words(value, type, color, lines = 1)
        Words(if (loss == null) "" else "${percent(loss)} loss", Type.SMALL, if ((loss ?: 0.0) > 0) p.loss else p.weak, lines = 1)
    }
}

@Composable
fun TextUnit.dp() = with(LocalDensity.current) { this@dp.toDp() }

private fun stops(model: AppModel, s: Snapshot, p: Palette): List<Stop> {
    val link = s.link
    val up = link != null
    fun said(address: String?) = address?.let { model.names[it] ?: it }.orEmpty()
    val lead = s.reading.lead
    val line = s.path?.stops.orEmpty()
    return buildList {
        add(Stop("This device", listOfNotNull(model.wifiName, link?.addresses?.firstOrNull()).joinToString(" · "), link?.name ?: "Offline", null, p.severity(if (up) Severity.OK else Severity.CRIT)))
        val gateway = s.plan.diagnostics.firstOrNull { it.first.role == Role.GATEWAY }?.second?.firstOrNull()
        val stats = s.judged[Role.GATEWAY]
        if (!s.target.isGateway && gateway != null && stats != null) {
            val stop = line.firstOrNull { it.kind == PathLine.Kind.GATEWAY }
            val ignores = stop != null && stop.loss == null
            val color = p.severity(stop?.severity ?: PathLine.severity(stats.loss))
            // One that only ignores its own pings has no loss to show.
            add(Stop("Router", said(link?.gateway), if (ignores && stats.rttMs == null) "ignores pings" else figure(stats.rttMs), if (ignores) null else stats.loss, color, gateway))
        } else if (!s.target.isGateway && (!up || link.gateway != null)) {
            add(Stop("Router", said(link?.gateway), if (up) "waiting" else "—", null, p.weak))
        }
        val provider = model.provider
        val isp = line.firstOrNull { it.kind == PathLine.Kind.ISP }
        if (isp?.hop != null) {
            add(Stop(provider ?: "Provider", if (provider != null) "Provider" else said(isp.hop!!.addr), figure(isp.rttMs), isp.loss, p.severity(isp.severity), hop = isp.hop))
        } else if (!s.target.isLocal) {
            // A finished trace with no router past the home network has none to show.
            add(Stop(provider ?: "Provider", if (provider != null) "Provider" else "", if (up && s.trace == null) "waiting" else "—", null, p.weak))
        }
        val target = s.target
        val detail = if (target.isGateway) link?.gateway.orEmpty() else if (target.name == target.host) "" else target.host
        val own = lead?.stats
        if (own != null) add(Stop(target.name, detail, if (own.loss >= 1) "no answer" else figure(own.rttMs), own.loss, p.severity(PathLine.severity(own.loss)), lead.item.probe))
        else add(Stop(target.name, detail, if (up) "waiting" else "—", null, p.weak))
    }
}

/** The provider's latency by sweep, sliding as the Hop Trace's graphs do. */
@Composable
private fun SweepGraph(model: AppModel, s: Snapshot, hop: HopRow, color: Color, modifier: Modifier) {
    val motion = motion(model, s, s.trace, listOf(hop))
    val clock = clock(model.live, s.now)
    HopGraph(motion.rtts[hop.ttl] ?: hop.rtts, HopTrace.latencyTop(listOf(hop)), model.defaults.hopWindow, color, modifier, filled = false) { if (model.live) motion.lag(clock.value) else 0.0 }
}

/** The graphs' way to slide as sweeps arrive, shared by every row of a table. */
@Composable
private fun motion(model: AppModel, s: Snapshot, trace: Probe?, rows: List<HopRow>): HopMotion {
    val motion = remember(trace) { HopMotion() }
    val period = (s.plan.schedule.firstOrNull { it.probe == trace }?.intervalMs ?: 1000) / 1000.0
    motion.update(rows.associate { it.ttl to it.rtts }, s.now, period, model.defaults.hopWindow)
    return motion
}

// The target's checks

@Composable
fun LatencyCard(model: AppModel, s: Snapshot, series: List<Series>) {
    val p = LocalPalette.current
    Card("Latency", s.severity?.let(p::severity) ?: p.section("latency"), { Note("last minute") }) {
        Box(contentAlignment = Alignment.Center) {
            LatencyChart(series, s, model.defaults.graphWindowS, model.defaults.graphHistoryS, model.live, Modifier.fillMaxWidth().height(190.dp))
            if (series.isEmpty()) Note(if (s.link == null) "Paused: no network" else "Waiting for the first answer")
        }
    }
}

/** Every check of the target, the ones that haven't answered included. */
@Composable
fun ChecksCard(model: AppModel, s: Snapshot, series: List<Series>) {
    val p = LocalPalette.current
    Card(s.target.name, p.section("network"), { Note("p95 of the last ${ProbeStats.windowSeconds(model.defaults.latencyWindowS, s.plan.options.intervalMs / 1000.0).toInt()} s") }) {
        for (row in s.reading.rows) CheckLine(model, s, row, series.firstOrNull { it.probe == row.item.probe })
        if (s.reading.rows.any { it.state == TargetReading.State.Unsent(NotSent.DENIED) } || s.notSent.containsValue(NotSent.DENIED)) LocalNetwork(model)
    }
}

/** Asked for here, once a check has needed it, and not at the start, where it says nothing of why. */
@Composable
private fun LocalNetwork(model: AppModel) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        // Refused twice, Android asks no more, and only its settings can turn it on.
        if (granted.values.any { it }) model.permissionChanged() else context.appSettings()
    }
    Note("Android keeps apps away from your router and other devices at home until you allow it.")
    WideButton("Allow the local network") { ask.launch(model.lanRequest) }
}

@Composable
private fun CheckLine(model: AppModel, s: Snapshot, row: TargetReading.Row, line: Series?) {
    val p = LocalPalette.current
    val color = line?.color ?: p.weak
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).semantics(true) {}, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).background(if (row.stats == null) Color.Transparent else color, CircleShape).border(1.5.dp, color, CircleShape))
        Column(Modifier.weight(1f)) {
            Words(row.item.label, color = if (row.stats == null) p.weak else p.text, lines = 1, overflow = TextOverflow.MiddleEllipsis)
            // Not the DNS server this device uses: the target, asked as if it were one.
            if (row.item.check == Check.DNS) Words("asked at ${row.item.probe.host}", Type.SMALL, p.weak, lines = 1, overflow = TextOverflow.MiddleEllipsis)
        }
        val recent = if (line == null || !hasRoomForGraphs()) null else Series.lastMinute(s, row.item.probe, line.color)
        if (recent != null) Sparkline(recent, s.now, model.live, Modifier.size(84.dp, 26.dp))
        when (val state = row.state) {
            is TargetReading.State.Measured -> Figures(if (state.stats.loss >= 1) "no answer" else figure(state.stats.rttMs), p.text, state.stats.loss, Type.ROW)
            TargetReading.State.Waiting -> Words(if (s.link == null) "paused" else if (line != null) "—" else "no answer yet", color = p.weak)
            is TargetReading.State.Unsent -> when (state.why) {
                NotSent.DENIED -> Words("not allowed", color = p.severity(Severity.WARN))
                NotSent.UNRESOLVED -> Words("no address", color = p.weak)
                NotSent.UNREACHABLE -> Words(s.viaMissing?.let { "$it is off" } ?: "no route", color = p.weak)
            }
        }
    }
}

// What the target's name leads to

@Composable
fun ForwardCard(model: AppModel, s: Snapshot) {
    val target = s.target
    if (target.isLocal) return
    val p = LocalPalette.current
    LaunchedEffect(target) { if (model.live) model.lookups.loadAddress(target.host, target.isPreset) }
    val found = model.lookups.address
    val forward = found?.forward
    val addresses = if (forward == null) emptyList() else if (forward.addresses.isEmpty() && LookupStore.name(target) == null) listOf(target.host) else forward.addresses
    Card("Target address", p.section("network"), { if (addresses.size > 1) Note("${addresses.size} addresses") }) {
        if (found == null) return@Card Waiting()
        if (forward == null) return@Card Waiting("The lookup went unanswered.")
        if (forward.chain.size > 1) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Note("${forward.chain[0]} is an alias of")
            for (alias in forward.chain.drop(1).take(MOST_ROWS)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Copies(alias, Modifier.weight(1f, fill = false)) { Words(alias) }
                JumpButton(alias)
            }
        }
        if (addresses.isEmpty()) Waiting("This name has no address.")
        for (a in addresses.take(MOST_ROWS)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Copies(a) { Words(a, weight = FontWeight.Medium, lines = 1, overflow = TextOverflow.MiddleEllipsis) }
                val name = found.names[a]
                if (name.isNullOrEmpty()) Note(if (name == null) "…" else "No reverse name") else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Copies(name, Modifier.weight(1f, fill = false)) { Words(name, Type.SMALL, p.weak, lines = 1, overflow = TextOverflow.MiddleEllipsis) }
                    JumpButton(name)
                }
            }
            // With one address there is nothing to tell apart.
            if (addresses.size > 1 && a in model.addresses) Words("testing this one", Type.SMALL, p.severity(Severity.OK), weight = FontWeight.Medium)
        }
        More(addresses.size)
        forward.ttl?.let { Note("Can be cached for $it s") }
        (found.owner as? OwnerReading.Found)?.let { Note(if (addresses.size > 1) "${addresses[0]} is run by ${it.owner.name}" else "Run by ${it.owner.name}") }
    }
}

// How this network reaches the internet

/** The provider, and the addresses the internet sees on the connection named beside them, each with why it is missing. */
@Composable
fun AddressCard(model: AppModel, s: Snapshot) {
    val p = LocalPalette.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.permissionChanged() }
    Card("Public Address", p.section("upload"), { Words(s.link?.name ?: "Offline", Type.SMALL, p.weak, lines = 1) }) {
        model.provider?.let { Labelled("Provider") { Words(it, Type.BODY, lines = 2) } }
        for (version in IpVersion.entries) {
            val line = s.address(version)
            Labelled(version.label) {
                if (line.isAddress) Copies(line.text) { Words(line.text, Type.BODY) } else Words(line.text, Type.BODY)
                line.note?.let { Note(it) }
            }
        }
        if (model.canAskWifiName) {
            WideButton("Show the network's name") { ask.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) }
            Note("Android asks for your precise location first. The app doesn't read it.")
        }
    }
}

@Composable
private fun Labelled(name: String, content: @Composable () -> Unit) = Column(Modifier.semantics(true) {}, Arrangement.spacedBy(2.dp)) { Note(name); content() }

/** A download and an upload, each a rate, run only when asked for. */
@Composable
fun SpeedCard(model: AppModel, s: Snapshot) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val test = model.speed
    var asking by remember { mutableStateOf(false) }
    val state = test.state
    // An hour later, or on another connection, a rate says little.
    val done = (state as? SpeedTest.State.Done)?.result
    Card("Speed", p.section("network"), {
        Note(done?.let { r ->
            val minutes = ((s.now - r.at) / 60).toInt()
            val age = if (minutes < 1) "just now" else if (minutes < 60) "$minutes min ago" else "${minutes / 60} h ago"
            if (r.linkKey == s.link?.key) age else "$age, on ${r.linkName}"
        } ?: "with Cloudflare")
    }) {
        Column(Modifier.semantics(true) {}, Arrangement.spacedBy(4.dp)) {
            when (state) {
                is SpeedTest.State.Running -> {
                    val down = state.direction == SpeedTest.Direction.DOWN
                    Rates(state.down?.let(SpeedGrade::text) ?: "…", state.up?.let(SpeedGrade::text) ?: if (down) "—" else "…", p.text)
                    Note("${if (down) "Downloading" else "Uploading"}. The test takes up to ${(model.defaults.speed.seconds * 2).toInt()} seconds.")
                }
                is SpeedTest.State.Failed -> { Words("No result", Type.TITLE, weight = FontWeight.Bold); Note(state.why) }
                is SpeedTest.State.Done -> {
                    Rates(state.result.down.text, state.result.up?.let(SpeedGrade::text) ?: "No result", if (state.result.down.isSlow) p.severity(Severity.WARN) else p.text)
                    Note(state.result.down.grade)
                    state.result.router?.let { (before, during) -> Note("Router: ${figure(before)} before, ${figure(during)} during the test") }
                }
                SpeedTest.State.Idle -> Note("Not tested. It uses up to ${test.megabytes} MB.")
            }
        }
        WideButton(if (test.isRunning) "Stop" else "Test speed", s.link != null || test.isRunning) { if (test.isRunning) test.cancel() else if (s.link?.metered == true) asking = true else model.testSpeed() }
    }
    if (asking) AlertDialog(
        { asking = false }, { TextButton({ asking = false; model.testSpeed() }) { Words("Test speed", color = p.accent) } },
        dismissButton = { TextButton({ asking = false }) { Words("Cancel", color = p.accent) } },
        title = { Words("Use mobile data?", Type.FIELD, weight = FontWeight.SemiBold) },
        text = { Words("This connection is metered. The test can use up to ${Formatter.formatShortFileSize(context, test.megabytes * 1_000_000L)}.") },
        containerColor = p.card,
    )
}

@Composable
private fun Rates(down: String, up: String, color: Color) {
    val half = @Composable { name: String, icon: ImageVector, value: String, tint: Color, modifier: Modifier ->
        Column(modifier) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { Symbol(icon, LocalPalette.current.weak, size = 13.sp); Note(name) }
            Words(value, Type.TITLE, tint, weight = FontWeight.Bold, lines = 1)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        half("Download", Symbols.down, down, color, Modifier.weight(1f))
        half("Upload", Symbols.up, up, LocalPalette.current.text, Modifier.weight(1f))
    }
}

// Hop Trace

/** One trace as a table with a latency graph in every row. A finger drawn sideways over any row reads the same sweep in all of them. */
@Composable
fun HopTraceCard(model: AppModel, s: Snapshot, trace: Probe) {
    val p = LocalPalette.current
    val rows = s.hops[trace].orEmpty()
    val window = model.defaults.hopWindow
    val top = HopTrace.latencyTop(rows)
    val motion = motion(model, s, trace, rows)
    val clock = clock(model.live, s.now)
    var age by remember { mutableStateOf<Int?>(null) }
    val label = trace.family?.let { "to ${s.target.name} over ${it.label}" } ?: "to ${s.target.name}"
    Card("Hop Trace", p.section("network"), { Words(label, Type.SMALL, p.weak, lines = 1, overflow = TextOverflow.MiddleEllipsis) }, gap = 8) {
        if (s.viaMissing != null) return@Card Note("${s.viaMissing} isn't connected.")
        if (rows.isEmpty()) return@Card Note(if (s.link == null) "Paused: no network" else "Waiting for the first sweep")
        HopCells("#", { Words("Host", Type.TINY, p.weak, weight = FontWeight.SemiBold) }, listOf("Loss", "Avg", "Best", "Wrst"), Type.TINY, p.weak, p.weak)
        for (line in HopTrace.folded(rows)) when (line) {
            is HopTrace.Line.Silent -> HopCells("${line.from}–${line.to}", { Words("no reply", Type.SMALL, p.weak) }, listOf("", "", "", ""), Type.SMALL, p.weak, p.weak)
            is HopTrace.Line.One -> {
                val row = line.row
                val read = age
                HopCells("${row.ttl}", {
                    Column(
                        Modifier.fillMaxWidth().pointerInput(row.ttl, window) {
                            detectHorizontalDragGestures({ age = row.age(it.x, size.width.toFloat(), window) }, { age = null }, { age = null }) { change, _ -> age = row.age(change.position.x, size.width.toFloat(), window) }
                        },
                        Arrangement.spacedBy(2.dp),
                    ) {
                        val name = row.addr?.let { model.names[it] }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Words(name ?: row.addr ?: "no reply", Type.SMALL, if (row.addr == null) p.weak else p.text, Modifier.weight(1f), lines = 1, overflow = TextOverflow.MiddleEllipsis)
                            if (read != null && row.addr != null) Words(figure(row.rtts.getOrNull(row.rtts.size - 1 - read)), Type.SMALL, weight = FontWeight.SemiBold)
                        }
                        if (name != null) Words(row.addr!!, Type.TINY, p.weak, lines = 1, overflow = TextOverflow.MiddleEllipsis)
                        // While reading, the table's own, so the guide marks a sweep where it is.
                        if (row.addr != null) HopGraph(
                            if (read == null) motion.rtts[row.ttl] ?: row.rtts else row.rtts, top, window, if (row.loss > 0) p.loss else p.section("network"),
                            Modifier.fillMaxWidth().height(16.dp), age = read,
                        ) { if (model.live && read == null) motion.lag(clock.value) else 0.0 }
                    }
                }, listOf(if (row.addr == null) "" else percent(row.loss), ms(row.avgMs), ms(row.bestMs), ms(row.worstMs)), Type.SMALL, p.text, if (row.loss > 0) p.loss else p.weak)
            }
        }
    }
}

@Composable
private fun HopCells(number: String, host: @Composable () -> Unit, values: List<String>, type: Type, color: Color, lossColor: Color) {
    Row(Modifier.fillMaxWidth().semantics(true) {}, Arrangement.spacedBy(6.dp)) {
        Words(number, type, LocalPalette.current.weak, Modifier.widthIn(min = 18.sp.dp()), lines = 1, align = TextAlign.End)
        Box(Modifier.weight(1f)) { host() }
        values.forEachIndexed { i, v -> Words(v, type, if (i == 0) lossColor else color, Modifier.width(34.sp.dp()), lines = 1, overflow = TextOverflow.Visible, align = TextAlign.End) }
    }
}
