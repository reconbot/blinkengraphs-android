package app.blinkengraphs.core

import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Test

class TargetVectorTest {
    private val defaults = Spec.defaults
    private fun target(text: String) = ChosenTarget.of(text, defaults.presets)
    private fun options(j: JsonElement?) = TargetOptions(
        j["via"].string ?: "auto", j["interval_ms"].int ?: 1000, j["ip_version"].string?.let(IpVersion::named),
        j["off"].strings.map { t -> Check.entries.first { it.text == t } }.toSet(), j["port"].int,
    )

    @Test fun read() = Spec.cases("target/read.json") { name, c ->
        val got = target(c["text"].string!!)?.let { listOf(it.host, it.port, it.web?.text, it.name, it.text, it.isLocal) }
        assertEquals(name, c["expected"]?.let { listOf(it["host"].string, it["port"].int, it["scheme"].string, it["name"].string, it["text"].string, it["local"].bool) }, got)
    }

    @Test fun textReadsBack() = Spec.cases("target/read.json") { name, c -> target(c["text"].string!!)?.let { assertEquals(name, it, target(it.text)) } }

    @Test fun aFoundHostnameIsATargetOnlyAsThatSameHost() {
        for ((text, host) in listOf("Mail.example.com" to "mail.example.com", "ns1.example.net." to "ns1.example.net", "nas.local" to "nas.local"))
            assertEquals(text, host, ChosenTarget.hostname(text, defaults.presets)?.text)
        for (text in listOf("*.example.com", "gateway", "google", "Example Hosting, Inc.", "192.0.2.1", "1.1.1.1", "2001:db8::1", "example.com:25", "https://example.com", "user@example.com", "example.com/path", "localhost", ".", ""))
            assertEquals(text, null, ChosenTarget.hostname(text, defaults.presets))
    }

    @Test fun checks() = Spec.each("target-checks") { name, j ->
        val plan = TargetPlan(target(j["target"].string!!)!!, options(j["options"]), defaults)
        val want = j["expected"]
        assertEquals(name, want["checks"].items.map { it["label"].string to it["url"].string }, plan.items.map { it.label to it.probe.url })
        assertEquals(name, want["traces"].strings, plan.traces.map { it.url })
        val via = want["diagnostics_via"].string!!
        assertEquals(name, want["reference_hosts"].fields.mapValues { e -> e.value.strings.map { Probe.of(it)!!.via(via).url } }.toSortedMap(),
            plan.diagnostics.filter { it.first.role.isInternet }.associate { (m, probes) -> m.role.text to probes.map { it.url } }.toSortedMap())
    }

    @Test fun verdict() = Spec.each("target-verdict") { name, j ->
        val judge = TargetJudge()
        val timing = SettlingTiming(j["sustain_s"].double!!, j["hold_s"].double!!)
        for (s in j["steps"].items) {
            val plan = TargetPlan(target(s["target"].string ?: j["target"].string!!)!!, options(j["options"]), defaults)
            val checks = s["checks"]
            val by = plan.items.associate { it.probe to checks[it.label] }
            assertEquals(name, checks.fields.keys, plan.items.map { it.label }.toSet())
            val reading = TargetReading.of(plan, { stats(by[it]) }, { p -> NotSent.entries.firstOrNull { it.text == by[p].string } }, { stats(by[it]) != null })
            val state = when (s["state"].string ?: "Judged") {
                "Off" -> VerdictState.Off; "Paused" -> VerdictState.Paused; "Offline" -> VerdictState.Offline("No network connection")
                "Checking" -> VerdictState.Checking; else -> VerdictState.Judged
            }
            val got = judge.judge(reading, state, findings(s["network"]), s["at"].double!!, timing)
            val want = s["expected"]
            assertEquals("$name at ${s["at"]}", want["shows"].string, if (got is TargetJudge.Shown.Fault) "fault" else got.toString().lowercase())
            if (got is TargetJudge.Shown.Fault) assertEquals(name, finding(want["finding"]!!), got.finding.copy(rule = null))
        }
    }

    @Test fun referenceHosts() = Spec.cases("reference-hosts/hosts.json") { name, c ->
        val got = ReferenceHost.standing(Role.named(c["role"].string)!!, Probe.of(c["url"].string!!)!!, defaults.referenceHosts, c["chosen_target"].strings)
        assertEquals(name, c["expected"].strings, got.map { it.url })
    }

    @Test fun referenceJudged() = Spec.cases("reference-hosts/judged.json") { name, c ->
        assertEquals(name, c["expected"].string, ReferenceHost.judged(c["hosts"].items) { it["stat"]["loss"].double }["url"].string)
    }

    @Test fun speedRate() = Spec.cases("speed-test/rate.json") { name, c ->
        val meter = SpeedMeter(defaults.speed.rampS)
        c["samples"].items.forEach { meter.add(it.items[0].double!!, it.items[1].double!!.toLong()) }
        assertEquals(name, c["expected"].double ?: -1.0, meter.mbps ?: -1.0, 0.01)
    }

    @Test fun speedGrade() = Spec.cases("speed-test/grade.json") { name, c ->
        val g = SpeedGrade(c["down_mbps"].double!!, defaults.speed.hdMbps, defaults.speed.uhdMbps)
        assertEquals(name, Triple(c["expected"]["grade"].string, c["expected"]["text"].string, c["expected"]["slow"].bool), Triple(g.grade, g.text, g.isSlow))
    }
}
