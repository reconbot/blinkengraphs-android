package app.blinkengraphs.core

import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Test


class MeasureVectorTest {
    private fun assertStats(name: String, want: JsonElement?, got: ProbeStats?) {
        assertEquals(name, want == null, got == null)
        if (want == null || got == null) return
        assertNear(name, want["loss"], got.loss); assertNear(name, want["rtt_ms"], got.rttMs)
        assertNear(name, want["baseline_ms"], got.baselineMs); assertNear(name, want["jitter_ms"], got.jitterMs)
    }

    /** The vectors round to two places. */
    private fun assertNear(name: String, want: JsonElement?, got: Double?, within: Double = 0.005) {
        assertEquals("$name: $want, not $got", want.double == null, got == null)
        want.double?.let { assertEquals(name, it, got!!, within) }
    }

    private fun hop(j: JsonElement) = HopRow(j["ttl"].int!!, j["addr"].string, 1, j["loss"].double ?: 0.0, null, null, null, j["p95_ms"].double, null)
    private fun sweep(j: JsonElement) = j.items.map { HopResult(it["ttl"].int!!, it["addr"].string, it["rtt_ms"].double, it["reached"].bool!!) }

    @Test fun probeStats() = Spec.each("probe-stats") { name, j ->
        val interval = j["interval_s"].double!!
        val results = j["results"].items.map { ProbeResult(it["at"].double!!, it["rtt_ms"].double) }
        val got = ProbeStats.of(results, j["now"].double!!, ProbeStats.windowSeconds(j["recent_window_s"].double!!, interval),
            ProbeStats.windowSeconds(j["latency_window_s"].double!!, interval), j["raw_s"].double!!)
        assertStats(name, j["expected"], got)
    }

    @Test fun rtt() = Spec.cases("rtt/whole-ms.json") { name, c -> assertEquals(name, c["rtt_ms"].double!!, Rtt.recorded(c["measured_ms"].double!!), 0.0) }

    @Test fun probeUrl() = Spec.cases("probe-url/normalize.json") { name, c ->
        assertEquals(name, c["expected"].string, Probe.of(c["url"].string!!, Spec.defaults.dnsQueryName)?.url)
    }

    @Test fun hopTrace() = Spec.each("hop-trace") { name, j ->
        val trace = HopTrace(j["hop_window"].int!!, j["latency_window"].int!!)
        j["ticks"].items.forEach { trace.record(sweep(it)) }
        val want = j["expected"].items
        assertEquals(name, want.map { it["ttl"].int to it["addr"].string }, trace.table.map { it.ttl to it.addr })
        want.zip(trace.table).forEach { (w, g) ->
            assertEquals(name, w["sent"].int, g.sent)
            assertNear(name, w["loss"], g.loss); assertNear(name, w["last_ms"], g.lastMs); assertNear(name, w["best_ms"], g.bestMs)
            assertNear(name, w["avg_ms"], g.avgMs); assertNear(name, w["p95_ms"], g.p95Ms); assertNear(name, w["worst_ms"], g.worstMs)
        }
    }

    @Test fun hopLatency() = Spec.each("hop-latency") { name, j ->
        val trace = HopTrace(j["hop_window"].int!!, 10)
        j["ticks"].items.forEach { trace.record(sweep(it)) }
        assertEquals(name, j["expected"].items.map { it["ttl"].int to it["rtts"].items.map { r -> r.double } }, trace.table.map { it.ttl to it.rtts })
        j["top"].double?.let { assertEquals(name, it, HopTrace.latencyTop(trace.table), 0.0) }
    }

    @Test fun hopDisplay() = Spec.each("hop-display") { name, j ->
        val got = HopTrace.folded(j["hops"].items.map(::hop)).map { if (it is HopTrace.Line.One) listOf(it.row.ttl) else (it as HopTrace.Line.Silent).let { s -> listOf(s.from, s.to) } }
        val want = j["expected"].items.map { e -> e["ttl"].int?.let { listOf(it) } ?: e["silent"].items.mapNotNull { it.int }.ifEmpty { listOf(e["from"].int!!, e["to"].int!!) } }
        assertEquals(name, want, got)
    }

    private fun assertPath(name: String, want: JsonElement?, got: PathLine?) {
        assertEquals(name, want.items.map { Triple(it["stop"].string, it["severity"].string, it["ttl"].int) },
            got?.stops.orEmpty().map { Triple(it.kind.name.lowercase(), it.severity.text.lowercase(), it.hop?.ttl) })
        want.items.zip(got?.stops.orEmpty()).forEach { (w, g) -> assertNear(name, w["rtt_ms"], g.rttMs); assertNear(name, w["loss"], g.loss) }
    }

    @Test fun path() = Spec.each("path") { name, j ->
        assertPath(name, j["expected"], PathLine.of(stats(j["gateway"]), stats(j["target"])!!, j["hops"]?.items?.map(::hop), j["local"].bool ?: j["target_local"].bool ?: false))
    }

    @Test fun pathInputs() = Spec.each("path-inputs") { name, j ->
        val got = PathLine.ofDiagnostics(
            j["probes"].items.map { Role.named(it["role"].string) to (Probe.of(it["url"].string!!)!! to stats(it["stat"])) },
            j["hops"].fields.entries.associate { Probe.of(it.key)!! to it.value.items.map(::hop) },
        )
        assertEquals(name, j["expected"]["target"].string, got?.first?.url)
        assertPath(name, j["expected"]["stops"], got?.second)
    }

    @Test fun publicAddress() = Spec.each("public-address") { name, j ->
        val i = j["input"]
        val got = PublicAddressReading.of(if (i["family"].string == "ipv6") IpVersion.IP6 else IpVersion.IP4, i["dns_txt"]?.strings, i["https_body"].string)
        val want = j["expected"]
        assertEquals(name, listOf(want["state"].string, want["address"].string, want["dns"].string, want["https"].string, want["source"].string, want["asn"].string),
            listOf(got.state.name.lowercase(), got.address, got.dns, got.https, got.source?.name?.lowercase(), got.asn))
    }

    @Test fun addressLine() = Spec.cases("address-line/lines.json") { name, c ->
        val reading = c["reading"]?.let {
            PublicAddressReading(PublicAddressReading.State.valueOf(it["state"].string!!.uppercase()), it["address"].string, it["dns"].string, it["https"].string)
        }
        val blocked = c["blocked"].string?.let { AddressLine.Blocked.valueOf(it.uppercase().replace('-', '_')) }
        val got = AddressLine.of(reading, c["supported"].bool!!, blocked)
        assertEquals(name, c["expected"]["text"].string to c["expected"]["note"].string, got.text to got.note)
    }

    @Test fun timing() = Spec.cases("history/timing.json") { name, c ->
        val clock = RoundClock(c["start"].double!!, c["interval_s"].double!!)
        for ((took, want) in c["durations_s"].items.zip(c["expected"].items)) {
            assertEquals(name, want["start"].double!!, clock.start, 1e-5)
            assertEquals(name, want["at"].double!!, clock.at, 0.0)
            clock.finished(clock.start + took.double!!)
        }
    }

    private fun kept(c: JsonElement, pauses: List<Pause>) = c["rounds"].items.map { it["start"].double!! to it["end"].double!! }
        .filterNot { (s, e) -> Pause.cuts(s, e, pauses) }.map { kotlin.math.floor(it.first) }

    @Test fun rounds() = Spec.cases("history/rounds.json") { name, c ->
        assertEquals(name, c["expected"].items.map { it.double }, kept(c, c["pauses"].items.map { Pause(it["begin"].double!!, it["end"].double!!) }))
    }

    @Test fun linkSettle() = Spec.cases("history/link-settle.json") { name, c ->
        assertEquals(name, c["expected"].items.map { it.double }, kept(c, c["changes"].items.map { Pause(it.double!!, it.double!! + c["settle_s"].double!!) }))
    }

    @Test fun defaultsMerge() = Spec.cases("defaults/merge.json") { name, c -> assertEquals(name, c["expected"], Defaults.merge(c["base"], c["override"]!!)) }
}
