package app.blinkengraphs.core

import kotlin.math.floor
import kotlin.math.max

/** One graph bucket `[at, at + width)` (spec rules/history.md, "Drawing"). [value] is null where every result was lost, or nothing was measured. */
data class GraphPoint(val at: Double, val width: Double, val paused: Boolean, val value: Double?, val loss: Double)

object Graph {
    /** The p95 of each [width]-second bucket that ends after `now - span`. A bucket without results has no point. */
    fun points(results: List<ProbeResult>, pauses: List<Pause>, now: Double, span: Double, width: Double): List<GraphPoint> {
        val from = floor((now - span) / width) * width
        val byBucket = results.filter { it.at >= from && it.at <= now }.groupBy { floor(it.at / width) * width }
        return generateSequence(from) { it + width }.takeWhile { it <= now }.mapNotNull { at ->
            val paused = pauses.sumOf { max(0.0, minOf(it.end, at + width) - max(it.begin, at)) }
            if (paused > width / 2) return@mapNotNull GraphPoint(at, width, true, null, 0.0)
            val all = byBucket[at] ?: return@mapNotNull null
            val replies = all.mapNotNull { it.rttMs }
            GraphPoint(at, width, false, percentile(replies, 95), 1 - replies.size.toDouble() / all.size)
        }.toList()
    }

    /** The points a line joins. A run breaks where a bucket is missing, was not measured or lost everything, so an outage is a gap. */
    fun runs(points: List<GraphPoint>): List<List<Pair<Double, Double>>> {
        val runs = mutableListOf<MutableList<Pair<Double, Double>>>()
        var end = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (p.value == null) { end = Double.NEGATIVE_INFINITY; continue }
            if (p.at > end) runs += mutableListOf<Pair<Double, Double>>()
            runs.last() += p.at to p.value
            end = p.at + p.width
        }
        return runs
    }

    /** Room above the busiest line, ignoring its rarest spikes; a round number, so the scale changes only when the data crosses one. */
    fun top(values: List<Double>): Double =
        if (values.isEmpty()) 50.0 else niceCeiling(max(10.0, values.sorted()[((values.size - 1) * 0.98).toInt()] * 1.15))
}

/** How a graph moves with the clock. */
object ChartMotion {
    /** The line's end stays this far behind the clock: up to 1 s into the bucket for the Round, 1 s to the next Round and 1 s to the next refresh. By then the next point is known, so the line extends without a jump. */
    const val HOLD = 3.0

    /** [run] up to [head], ending on the line between the points either side of it. */
    fun cut(run: List<Pair<Double, Double>>, head: Double): List<Pair<Double, Double>> {
        val next = run.indexOfFirst { it.first > head }
        if (next < 0) return run
        if (next == 0) return emptyList()
        val (a, b) = run[next - 1] to run[next]
        if (head <= a.first) return run.take(next)
        return run.take(next) + (head to a.second + (b.second - a.second) * (head - a.first) / (b.first - a.first))
    }
}

/**
 * Slides a Hop Trace's graphs as sweeps arrive. A hop table has no times, only its last sweeps in order, so this finds how many
 * are new, starts the graphs that far back, and lets them catch up at the pace sweeps come in. Every row shares it, so they stay lined up.
 */
class HopMotion {
    /** Each row's RTTs by TTL, oldest first, [SPARE] more than the table has. */
    var rtts: Map<Int, List<Double?>> = emptyMap()
        private set
    private var latest: Map<Int, List<Double?>> = emptyMap()
    private var behind = 0.0
    private var since = 0.0
    private var speed = 0.0

    /** Sweeps the graphs trail the newest one by, at [t]. */
    fun lag(t: Double) = max(0.0, behind - max(0.0, t - since) * speed)

    fun update(new: Map<Int, List<Double?>>, t: Double, period: Double, window: Int) {
        if (new == latest) return
        val added = added(latest, new)
        latest = new
        // Another trace, or too long since the last one to join up.
        if (added == null) { rtts = new; behind = 0.0; return }
        val length = rtts.values.firstOrNull()?.size ?: 0
        rtts = new.mapValues { (ttl, row) -> ((rtts[ttl] ?: List(length) { null }) + row.takeLast(added)).takeLast(window + SPARE) }
        behind = minOf(lag(t) + added, SPARE - 1.0)
        since = t
        speed = behind / (LEAD * max(period, 0.1))
    }

    companion object {
        /** Sweeps to catch up in, so a late one doesn't stop the graphs. */
        private const val LEAD = 2.0
        /** Sweeps kept past the left edge, for the line to run off it while the graph trails. */
        const val SPARE = 4

        /** How many sweeps [new] has after the ones in [old]; null when they don't join up. */
        fun added(old: Map<Int, List<Double?>>, new: Map<Int, List<Double?>>): Int? {
            val shared = old.keys.filter { it in new }
            val was = old[shared.firstOrNull() ?: return null]!!.size
            val now = new.getValue(shared.first()).size
            val least = max(0, now - was)
            return (least..least + SPARE).firstOrNull { k ->
                val dropped = was + k - now
                k <= now && dropped <= was && shared.all { old.getValue(it).drop(dropped) == new.getValue(it).dropLast(k) }
            }
        }
    }
}
