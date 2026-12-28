package app.blinkengraphs.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/** One Round's result (spec rules/probe-stats.md): [rttMs] is null on a failure. */
data class ProbeResult(val at: Double, val rttMs: Double?)

data class ProbeStats(val loss: Double, val rttMs: Double?, val baselineMs: Double? = null, val jitterMs: Double? = null) {
    companion object {
        /** The stats window, or the latency window: a slow Probe's rests on three Rounds. */
        fun windowSeconds(least: Double, interval: Double) = max(least, 3 * interval)

        /** Null when no result falls in the window, which is measured back from [now] so results from before a Pause age out. */
        fun of(results: List<ProbeResult>, now: Double, windowS: Double, latencyS: Double, rawS: Double): ProbeStats? {
            fun since(seconds: Double) = results.filter { it.at > now - seconds && it.at <= now }
            val window = since(windowS)
            if (window.isEmpty()) return null
            val replies = window.mapNotNull { it.rttMs }
            return ProbeStats(
                loss = 1 - replies.size.toDouble() / window.size,
                rttMs = percentile(since(latencyS).mapNotNull { it.rttMs }, 95),
                baselineMs = percentile(since(rawS).mapNotNull { it.rttMs }, 10),
                jitterMs = if (replies.size < 2) null else replies.zipWithNext { a, b -> abs(b - a) }.average(),
            )
        }
    }
}

/** The one rank every percentile uses: the element at `⌊(n − 1) × p / 100⌋`. */
fun percentile(values: List<Double>, p: Int): Double? = if (values.isEmpty()) null else values.sorted()[(values.size - 1) * p / 100]

object Rtt {
    /** A round trip as recorded: whole milliseconds, so every platform ranks the same numbers. */
    fun recorded(ms: Double): Double = floor(ms + 0.5)
    fun display(ms: Double): String = if (ms < 0.5) "< 1" else recorded(ms).toLong().toString()
}

/** A percentage as every headline shows it: half up, as the vectors have it. */
fun percent(fraction: Double): String = "${Math.round(fraction * 100)}%"
