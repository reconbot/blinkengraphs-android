package app.blinkengraphs.ui

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativePaint
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.blinkengraphs.AppModel
import app.blinkengraphs.core.ChartMotion
import app.blinkengraphs.core.Graph
import app.blinkengraphs.core.GraphPoint
import app.blinkengraphs.core.HopRow
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.niceCeiling
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** One Probe's line. */
class Series(val probe: Probe, val color: Color, val label: String, val points: List<GraphPoint>) {
    val runs = Graph.runs(points)

    companion object {
        /** Seconds across a small graph. */
        const val MINUTE = 60.0

        /** The target's checks that have answered over the last [held] seconds, a color each by their place in the plan. */
        fun all(s: Snapshot, held: Double, p: Palette): List<Series> = s.plan.items.mapIndexedNotNull { i, item ->
            Series(item.probe, p.series(i), item.label, s.points(item.probe, held, 3.0)).takeIf { it.runs.isNotEmpty() }
        }

        /** [probe]'s last minute, for a small graph. */
        fun lastMinute(s: Snapshot, probe: Probe, color: Color): Series? =
            // One bucket more, so the line runs off the left edge.
            Series(probe, color, "", s.points(probe, MINUTE + 2, 1.0)).takeIf { it.runs.isNotEmpty() }
    }
}

/** The clock a graph moves by, in seconds, read only while drawing and set every [stepMs]. It stands still at [now] for demo data. */
@Composable
fun clock(live: Boolean, now: Double, stepMs: Long = 25): State<Double> {
    val clock = remember { mutableDoubleStateOf(now) }
    val stamp by rememberUpdatedState(now)
    LaunchedEffect(live) {
        // The default, about thirty times a second, is under a pixel a step at a minute across the screen.
        while (live) { withFrameNanos { }; clock.doubleValue = max(AppModel.now(), stamp); delay(stepMs) }
    }
    if (!live) clock.doubleValue = now
    return clock
}

/** The Style's glow (spec tokens/README.md, "Style"): a halo in the mark's own color, from a tight blur and a wide one. One wide enough to see leaves a thin line's halo too faint. */
private val blurs = listOf(0.5f, 0.2f)

private fun DrawScope.glowing(path: Path, color: Color, width: Float, glow: Float, dash: PathEffect? = null, cap: StrokeCap = StrokeCap.Round) {
    if (glow > 0) drawIntoCanvas { canvas ->
        for (share in blurs) canvas.drawPath(path, Paint().also {
            it.color = color
            it.style = PaintingStyle.Stroke
            it.strokeWidth = width
            it.strokeCap = cap
            it.strokeJoin = StrokeJoin.Round
            it.pathEffect = dash
            it.nativePaint.maskFilter = BlurMaskFilter(glow * share, BlurMaskFilter.Blur.NORMAL)
        })
    }
    drawPath(path, color, style = Stroke(width, cap = cap, join = StrokeJoin.Round, pathEffect = dash))
}

/** A round-cornered shape's halo, behind it. */
@Composable
fun Modifier.glow(color: Color): Modifier {
    val radius = LocalPalette.current.style.glow
    return if (radius <= 0) this else drawBehind {
        val r = radius.dp.toPx()
        drawIntoCanvas { canvas ->
            for (share in blurs) canvas.drawRoundRect(0f, 0f, size.width, size.height, size.minDimension / 2, size.minDimension / 2, Paint().also {
                it.color = color
                it.nativePaint.maskFilter = BlurMaskFilter(r * share, BlurMaskFilter.Blur.NORMAL)
            })
        }
    }
}

/** Everything a chart draws but the time. */
private class ChartFrame(
    val lines: List<Series>, val span: Double, val grid: Color, val weak: Color, val lossColor: Color,
    val width: Dp, val dash: List<Dp>?, val glow: Dp, val fill: Float,
    val markers: List<Pair<Double, String>> = emptyList(),
) {
    val top = Graph.top(lines.flatMap { s -> s.points.mapNotNull { it.value } })

    /** Paused buckets, those side by side as one, so a Pause is one mark. */
    val paused: List<Pair<Double, Double>> = buildList {
        for (p in lines.flatMap { it.points }.filter { it.paused }.distinctBy { it.at }.sortedBy { it.at }) {
            val last = lastOrNull()
            if (last != null && p.at <= last.second) this[lastIndex] = last.first to max(last.second, p.at + p.width) else add(p.at to p.at + p.width)
        }
    }

    /** Each bucket at its worst line's loss. */
    val loss: List<GraphPoint> = lines.flatMap { it.points }.filter { it.loss > 0 }.groupBy { it.at }.map { (_, same) -> same.maxBy { it.loss } }
}

/** The one graph of the target's checks: [shown] seconds across, the rest of [held] a scroll back. The clock moves its right edge, so every point scrolls at one speed however often data arrives. */
@Composable
fun LatencyChart(series: List<Series>, s: Snapshot, shown: Double, held: Double, live: Boolean, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val frame = remember(series, s.changes, shown, p) {
        // Several fills would hide each other.
        ChartFrame(series, shown, p.cardEdge, p.weak, p.loss, p.lineWidth, p.dash("latency"), p.style.glow.dp, if (series.size == 1) p.style.fillOpacity.toFloat() else 0f, s.changes)
    }
    val clock = clock(live, s.now)
    val top by animateFloatAsState(frame.top.toFloat(), tween(400), label = "scale")
    val measurer = rememberTextMeasurer()
    var width by remember { mutableIntStateOf(1) }
    var back by remember { mutableDoubleStateOf(0.0) }
    val scroll = rememberScrollableState { dx ->
        val before = back
        back = (back + dx / width * shown).coerceIn(0.0, held - shown)
        ((back - before) / shown * width).toFloat()
    }
    val small = TextStyle(color = p.weak, fontSize = Type.TINY.size, fontFamily = p.font, fontFeatureSettings = "tnum")
    // A layer of its own, so a frame redraws the graph and not the screen around it.
    Canvas(modifier.graphicsLayer().onSizeChanged { width = max(1, it.width) }.scrollable(scroll, Orientation.Horizontal).semantics { contentDescription = "Latency over the last ${(held / 60).toInt()} minutes" }) {
        draw(frame, clock.value, top.toDouble(), back, measurer, small)
    }
}

private fun DrawScope.draw(f: ChartFrame, now: Double, top: Double, back: Double, measurer: TextMeasurer, small: TextStyle) {
    fun label(text: String) = measurer.measure(text, small)
    val step = niceCeiling(f.top / 4)
    val levels = generateSequence(0.0) { it + step }.takeWhile { it <= f.top + 0.001 }.map { it to label(if (it % 1.0 == 0.0) "${it.toLong()}" else "$it") }.toList()
    val leading = max(30.dp.toPx(), 6.dp.toPx() + (levels.maxOfOrNull { it.second.size.width } ?: 0))
    val above = (levels.firstOrNull()?.second?.size?.height ?: 0) / 2f
    val below = 4.dp.toPx() + above * 2
    val plot = Rect(leading, above, size.width, max(above + 1, size.height - below))
    val hair = max(1f, 0.5.dp.toPx())

    for ((v, text) in levels) if (v <= top * 1.001) {
        val y = plot.bottom - (v / top).toFloat() * plot.height
        drawLine(f.grid, Offset(plot.left, y), Offset(plot.right, y), hair)
        drawText(text, topLeft = Offset(plot.left - 4.dp.toPx() - text.size.width, y - text.size.height / 2f))
    }
    // Ages are measured back from the clock, so their lines hold still while data scrolls.
    var age = ceil(back / 20) * 20
    val dots = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))
    while (age <= back + f.span + 0.001) {
        val x = plot.right - ((age - back) / f.span).toFloat() * plot.width
        drawLine(f.grid, Offset(x, plot.top), Offset(x, plot.bottom), hair, pathEffect = dots)
        val text = label(age(age))
        drawText(text, topLeft = Offset((x - text.size.width / 2f).coerceIn(plot.left, max(plot.left, plot.right - text.size.width)), plot.bottom + 3.dp.toPx()))
        age += 20
    }
    val edge = now - back
    fun x(t: Double) = plot.right - ((edge - t) / f.span).toFloat() * plot.width
    clipRect(plot.left, plot.top, plot.right, plot.bottom) {
        // Paused is not measuring, never loss: only a hairline on the floor.
        for ((from, to) in f.paused) drawRoundRect(f.weak, Offset(x(from), plot.bottom - 2.dp.toPx()), Size(max(2.dp.toPx(), x(to) - x(from)), 2.dp.toPx()), CornerRadius(1.dp.toPx()), alpha = 0.45f)
        var next = Float.POSITIVE_INFINITY
        for ((at, to) in f.markers.sortedByDescending { it.first }) {
            val mx = x(at)
            drawLine(f.weak, Offset(mx, plot.top), Offset(mx, plot.bottom), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())))
            // Close switches would print over each other; the last one's name says where it ended up.
            if (mx < plot.left || mx > plot.right || next - mx < 56.dp.toPx()) continue
            next = mx
            val text = label(to)
            drawText(text, topLeft = Offset(if (mx + 3.dp.toPx() + text.size.width < plot.right) mx + 3.dp.toPx() else mx - 3.dp.toPx() - text.size.width, plot.top + 1))
        }
        for (l in f.loss) drawRect(f.lossColor, Offset(x(l.at), plot.bottom - plot.height * 0.06f), Size(max(1f, x(l.at + l.width) - x(l.at)), plot.height * 0.06f), alpha = 0.25f + 0.75f * minOf(1f, l.loss.toFloat() * 2.5f))
        lines(f, plot, top, edge, now, ::x)
    }
}

private fun DrawScope.lines(f: ChartFrame, plot: Rect, top: Double, edge: Double, now: Double, x: (Double) -> Float) {
    fun y(v: Double) = plot.bottom - (minOf(v, top) / top).toFloat() * plot.height
    val dash = f.dash?.map { it.toPx() }?.toFloatArray()?.let { PathEffect.dashPathEffect(it) }
    for (line in f.lines) for (whole in line.runs) {
        // Only what can be seen, and a point either side of it.
        if (whole.last().first < edge - f.span - 6 || whole.first().first > edge) continue
        val run = ChartMotion.cut(whole, now - ChartMotion.HOLD)
        if (run.isEmpty()) continue
        if (run.size == 1) { drawCircle(line.color, 2.dp.toPx(), Offset(x(run[0].first), y(run[0].second))); continue }
        val path = Path()
        run.forEachIndexed { i, (t, v) -> if (i == 0) path.moveTo(x(t), y(v)) else path.lineTo(x(t), y(v)) }
        if (f.fill > 0) {
            val area = Path().apply { addPath(path); lineTo(x(run.last().first), plot.bottom); lineTo(x(run.first().first), plot.bottom); close() }
            drawPath(area, Brush.verticalGradient(listOf(line.color.copy(alpha = f.fill), line.color.copy(alpha = 0f)), plot.top, plot.bottom))
        }
        glowing(path, line.color, f.width.toPx(), f.glow.toPx(), dash)
    }
}

private fun age(seconds: Double): String {
    val s = seconds.roundToInt()
    return if (s == 0) "now" else if (s < 60) "-${s}s" else if (s % 60 == 0) "-${s / 60}m" else "-${s / 60}:${"%02d".format(s % 60)}"
}

/** A small graph with no scale of its own drawn; the row's numbers say it in words. */
@Composable
fun Sparkline(series: Series, now: Double, live: Boolean, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val frame = remember(series, p) {
        ChartFrame(listOf(series), Series.MINUTE, p.cardEdge, p.weak, p.loss, p.style.lineWidth.dp, p.dash("latency"), p.style.glow.dp, minOf(1f, p.style.fillOpacity.toFloat() * 2))
    }
    val highest = series.runs.maxOf { run -> run.maxOf { it.second } }
    val top by animateFloatAsState(niceCeiling(max(highest, 1.0) * 1.1).toFloat(), tween(400), label = "scale")
    // Narrow, so ten times a second is still under a pixel a step.
    val clock = clock(live, now, 100)
    Canvas(modifier.graphicsLayer()) {
        val t = clock.value
        val w = p.style.lineWidth.dp.toPx()
        clipRect { lines(frame, Rect(0f, w, size.width, size.height - w), top.toDouble(), t, t) { size.width - ((t - it) / frame.span).toFloat() * size.width } }
    }
}

/**
 * A Hop's latency over the last sweeps (spec rules/hop-trace.md, "Latency graph"): the same sweep sits at the same x, and the same RTT at the
 * same height, in every row of the table. [lag] is how many sweeps the graph trails the newest by; [age] is the sweep being read, counted back from it.
 */
@Composable
fun HopGraph(rtts: List<Double?>, top: Double, window: Int, color: Color, modifier: Modifier = Modifier, filled: Boolean = true, age: Int? = null, lag: () -> Double = { 0.0 }) {
    val p = LocalPalette.current
    val scale by animateFloatAsState(top.toFloat(), tween(400), label = "scale")
    Canvas(modifier.graphicsLayer().clipToBounds()) {
        val w = minOf(p.style.lineWidth, 1.5).dp.toPx()
        val behind = lag()
        // Half a line in from each edge, so a peak and the newest dot aren't cut.
        val step = (size.width - w) / max(window - 1, 1)
        fun point(i: Int, ms: Double) = Offset(size.width - w / 2 - ((rtts.size - 1 - i) - behind).toFloat() * step, size.height - w / 2 - (size.height - w) * minOf(ms / scale, 1.0).toFloat())
        for (run in HopRow.runs(rtts)) {
            val points = run.map { (i, ms) -> point(i, ms) }
            if (points.size == 1) { drawCircle(color, w, points[0]); continue }
            val path = Path().apply { points.forEachIndexed { i, o -> if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
            if (filled && p.style.fillOpacity > 0) {
                drawPath(Path().apply { addPath(path); lineTo(points.last().x, size.height); lineTo(points.first().x, size.height); close() }, color, p.style.fillOpacity.toFloat())
            }
            glowing(path, color, w, p.style.glow.dp.toPx())
        }
        if (age != null && age < rtts.size) {
            val i = rtts.size - 1 - age
            val x = point(i, 0.0).x
            drawLine(p.weak, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            rtts[i]?.let { drawCircle(color, 3.dp.toPx(), point(i, it)) }
        }
    }
}
