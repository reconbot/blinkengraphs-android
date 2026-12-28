package app.blinkengraphs.core

import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Masks what identifies a person: their public addresses and the names of their routers. Targets and private addresses identify nobody, so they stay. */
class Redactor(private val targets: Set<String>) {
    fun address(a: String): String = when {
        a in targets || IpAddress.isPrivate(a) || IpAddress.isLoopback(a) || IpAddress.isShared(a) || a.startsWith("192.0.0.") -> a
        // An ISP is allocated the /32; a household's /48 or /56 identifies it.
        IpAddress.isV6(a) -> a.split(':').take(2).joinToString(":") + "::x"
        IpAddress.parse(a) != null -> a.substringBeforeLast('.') + ".x"
        else -> "x"
    }

    fun name(name: String, address: String) = name.takeIf { address in targets }
}

/** A plain-text snapshot of what the app measured, laid out like `mtr -r`, for a bug report. */
data class Report(
    val at: Instant, val header: List<String>, val verdict: List<Finding>,
    val connection: List<Pair<String, String>>,
    /** In the order they are listed. */
    val probes: List<Row>,
    val hops: List<Pair<Probe, List<HopRow>>>, val names: Map<String, String>,
    /** The address-literal hosts of the Probes, which a redacted report keeps. */
    val targets: Set<String>,
) {
    data class Row(val probe: Probe, val stats: ProbeStats?, val notSent: NotSent?)

    fun text(redact: Boolean): String {
        val red = Redactor(targets)
        fun addr(a: String) = if (redact) red.address(a) else a
        fun host(a: String): String = names[a]?.let { if (redact) red.name(it, a) else it }?.let { "$it (${addr(a)})" } ?: addr(a)
        fun ms(v: Double?) = v?.let(Rtt::display) ?: "-"
        return buildList {
            add("blinkengraphs report ${at.truncatedTo(ChronoUnit.SECONDS)}")
            add(header.joinToString(" · "))
            if (redact) add("redacted: public addresses masked, names hidden except Targets")
            add(""); add("Verdict")
            verdict.forEach { add("  ${it.severity.text}  ${it.domain.text}  ${it.headline}") }
            add(""); add("Connection")
            connection.forEach { (label, value) -> add("  ${label.padEnd(14)}${if (IpAddress.canonical(value) != null) addr(value) else value}") }
            add(""); add("Probes  (window: loss, rtt, baseline, jitter in ms)")
            val rows = probes.filter { it.stats != null || it.notSent != null }
            if (rows.isEmpty()) add("  paused: no network path")
            val width = (rows.maxOfOrNull { it.probe.url.length } ?: 0) + 2
            for ((probe, s, why) in rows) {
                add("  ${probe.url.padEnd(width)}" + (s?.let { "${percent(it.loss).padEnd(6)}${ms(it.rttMs).padEnd(8)}${ms(it.baselineMs).padEnd(8)}${ms(it.jitterMs)}" } ?: why!!.text))
            }
            for ((probe, table) in hops) {
                // Sized to the longest host, so a long name never runs into the loss column.
                val w = maxOf(6, (table.maxOfOrNull { r -> r.addr?.let(::host)?.length ?: 1 } ?: 0) + 2)
                add(""); add("Hop Trace to ${probe.host}${probe.via?.let { " via $it" } ?: ""}")
                add("   #  ${"host".padEnd(w)}loss   last    avg   best  worst")
                for (line in HopTrace.folded(table)) when (line) {
                    is HopTrace.Line.Silent -> add("  hops ${line.from}–${line.to} · no reply")
                    is HopTrace.Line.One -> line.row.let { h ->
                        add("  ${String.format(Locale.ROOT, "%2d", h.ttl)}  ${(h.addr?.let(::host) ?: "*").padEnd(w)}${percent(h.loss).padEnd(5)}" +
                            listOf(h.lastMs, h.avgMs, h.bestMs, h.worstMs).joinToString(" ") { ms(it).padStart(6) })
                    }
                }
            }
        }.joinToString("\n", postfix = "\n")
    }
}
