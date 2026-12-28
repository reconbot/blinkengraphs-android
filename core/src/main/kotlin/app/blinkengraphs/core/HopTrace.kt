package app.blinkengraphs.core

data class HopResult(val ttl: Int, val addr: String?, val rttMs: Double?, val reached: Boolean)

data class HopRow(
    val ttl: Int, val addr: String?, val sent: Int, val loss: Double, val lastMs: Double?, val bestMs: Double?,
    val avgMs: Double?, val p95Ms: Double?, val worstMs: Double?,
    /** One entry per sweep, oldest first, null where this Hop timed out or wasn't sent to, so every row's entries line up. */
    val rtts: List<Double?> = emptyList(),
) {
    /** The sweep under [x] of a graph [width] wide with room for [window] of them, counted back from the newest; null left of the oldest. */
    fun age(x: Float, width: Float, window: Int): Int? {
        if (width <= 0 || window < 2) return null
        return maxOf(0, Math.round((width - x) / width * (window - 1))).takeIf { it < rtts.size }
    }

    companion object {
        /** What a line joins: sweeps by index with their RTT, broken where this Hop didn't answer. */
        fun runs(rtts: List<Double?>): List<List<Pair<Int, Double>>> = buildList<MutableList<Pair<Int, Double>>> {
            var broken = true
            rtts.forEachIndexed { i, rtt ->
                if (rtt == null) { broken = true; return@forEachIndexed }
                if (broken) add(mutableListOf())
                last() += i to rtt
                broken = false
            }
        }
    }
}

/** Recording half of a Hop Trace (spec rules/hop-trace.md). Sending the sweeps is the app's. */
class HopTrace(private val hopWindow: Int, private val latencyWindow: Int) {
    private class Hop {
        var addr: String? = null
        val results = ArrayDeque<Pair<Int, HopResult>>()
    }

    private val hops = sortedMapOf<Int, Hop>()
    private var sweeps = 0

    /** The lowest TTL at which the host answered, once known. */
    val pathLength: Int? get() = hops.entries.firstOrNull { e -> e.value.results.any { it.second.reached } }?.key

    /** One sweep's results, in any order. An empty sweep sent nothing and isn't counted. */
    fun record(sweep: List<HopResult>) {
        if (sweep.isEmpty()) return
        sweeps++
        // Highest TTL first: past the host every TTL is reached, and the lowest, recorded last, drops the rows above it.
        for (r in sweep.sortedByDescending { it.ttl }) {
            val hop = hops.getOrPut(r.ttl) { Hop() }
            r.addr?.let { hop.addr = it }
            hop.results += sweeps to r
            while (hop.results.size > hopWindow) hop.results.removeFirst()
            if (r.reached) hops.tailMap(r.ttl + 1).clear()
        }
    }

    val table: List<HopRow>
        get() {
            val drawn = minOf(sweeps, hopWindow)
            return hops.map { (ttl, hop) ->
                val replies = hop.results.mapNotNull { it.second.rttMs }
                val rtts = arrayOfNulls<Double>(drawn)
                for ((sweep, r) in hop.results) if (sweep > sweeps - drawn) rtts[sweep - (sweeps - drawn) - 1] = r.rttMs
                HopRow(
                    ttl, hop.addr, hop.results.size, 1 - replies.size.toDouble() / hop.results.size,
                    hop.results.last().second.rttMs, replies.minOrNull(), if (replies.isEmpty()) null else replies.average(),
                    percentile(hop.results.takeLast(latencyWindow).mapNotNull { it.second.rttMs }, 95), replies.maxOrNull(), rtts.asList(),
                )
            }
        }

    /** A row as shown: a Hop, or a run of silent ones folded into one. */
    sealed interface Line {
        data class One(val row: HopRow) : Line
        data class Silent(val from: Int, val to: Int) : Line
    }

    companion object {
        /** A sweep as its Probe's Round: the host's RTT, null when it didn't answer. */
        fun roundRtt(sweep: List<HopResult>): Double? = sweep.filter { it.reached }.minByOrNull { it.ttl }?.rttMs

        fun folded(rows: List<HopRow>): List<Line> = buildList {
            var i = 0
            while (i < rows.size) {
                var j = i
                while (rows[i].addr == null && j + 1 < rows.size && rows[j + 1].addr == null && rows[j + 1].ttl == rows[j].ttl + 1) j++
                add(if (j > i) Line.Silent(rows[i].ttl, rows[j].ttl) else Line.One(rows[i]))
                i = j + 1
            }
        }

        /** The top of the one scale every graph in the table shares. */
        fun latencyTop(rows: List<HopRow>): Double = niceCeiling(maxOf(rows.flatMap { it.rtts }.filterNotNull().maxOrNull() ?: 1.0, 1.0))
    }
}

/** Which TTLs the next sweep sends: up to the known path length, and all of them now and then in case the path grew. */
class HopSweepPlan(private val maxTtl: Int, private val fullEveryS: Double) {
    private var lastFull: Double? = null

    fun ttls(now: Double, pathLength: Int?): IntRange {
        val last = lastFull
        if (pathLength != null && last != null && now - last < fullEveryS) return 1..minOf(pathLength, maxTtl)
        lastFull = now
        return 1..maxTtl
    }
}

/** The smallest of 1, 1.5, 2, 2.5, 5 or 7.5 times a power of ten that is at least [value], so a scale changes only at round numbers. */
fun niceCeiling(value: Double): Double {
    if (value <= 0) return 1.0
    var magnitude = 1.0
    while (magnitude * 10 <= value) magnitude *= 10
    while (magnitude > value) magnitude /= 10
    return listOf(1.0, 1.5, 2.0, 2.5, 5.0, 7.5, 10.0).first { it * magnitude >= value } * magnitude
}
