package app.blinkengraphs.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** What the Verdict reads a Diagnostics member as (spec rules/probe-group.md), in the order that breaks its ties. */
enum class Role(val text: String, val version: IpVersion? = null) {
    GATEWAY("gateway"),
    ICMP_IP4("icmp-ip4", IpVersion.IP4), ICMP_IP6("icmp-ip6", IpVersion.IP6),
    HTTPS_IP4("https-ip4", IpVersion.IP4), HTTPS_IP6("https-ip6", IpVersion.IP6),
    TRACE_IP4("trace-ip4", IpVersion.IP4), TRACE_IP6("trace-ip6", IpVersion.IP6),
    SYSTEM_DNS("system-dns"), DIRECT_DNS("direct-dns"), CAPTIVE_PORTAL("captive-portal"),
    PUBLIC_IP4("public-ip4", IpVersion.IP4), PUBLIC_IP6("public-ip6", IpVersion.IP6),
    CPU("cpu"), MEMORY("memory"), DISK("disk"), NET("net");

    val isIcmp: Boolean get() = this == ICMP_IP4 || this == ICMP_IP6
    val isInternet: Boolean get() = isIcmp || this == HTTPS_IP4 || this == HTTPS_IP6
    val isTrace: Boolean get() = this == TRACE_IP4 || this == TRACE_IP6
    val isPublic: Boolean get() = this == PUBLIC_IP4 || this == PUBLIC_IP6

    companion object {
        fun named(text: String?) = entries.firstOrNull { it.text == text }
    }
}

/** A Diagnostics member as it is configured. */
data class Member(val role: Role, val probe: Probe, val label: String, val intervalMs: Int? = null, val enabled: Boolean = true)

/** A host known to answer, which shows whether the internet works (spec rules/probe-group.md, "Reference Hosts"). */
data class ReferenceHost(val name: String, val ip4: String, val ip6: String) {
    fun address(version: IpVersion) = if (version == IpVersion.IP4) ip4 else ip6

    companion object {
        /** Two, so one host's outage is not the internet's. */
        private const val COUNT = 2

        /** Who stands for an Internet member: its own URL, then [hosts]. [chosen] are the target's addresses or name, whose silence can't say whose fault it is. */
        fun standing(role: Role, own: Probe, hosts: List<ReferenceHost>, chosen: Collection<String> = emptyList()): List<Probe> {
            val version = role.version ?: return listOf(own)
            // A target is out at any of its addresses.
            val out = chosen.toSet() + hosts.filter { it.ip4 in chosen || it.ip6 in chosen }.flatMap { listOf(it.ip4, it.ip6) }
            val first = listOf(own).filter { own.host !in out }
            val others = hosts.map { it.address(version) }.filter { it !in out && (first.isEmpty() || it != own.host) }
                .mapNotNull { Probe.of("${own.scheme.text}://${Probe.bracketed(it)}") }
            return (first + others).take(COUNT)
        }

        /** The one the Verdict reads: it loses least, the first of equals. Null where none has stats. */
        fun <T> judged(standing: List<T>, loss: (T) -> Double?): T? = standing.filter { loss(it) != null }.minByOrNull { loss(it)!! }
    }
}

/** `defaults.json` and `check-up.json`: only what a phone or tablet reads of them. */
class Defaults(defaults: JsonElement, checkUp: JsonElement) {
    data class Speed(
        val downUrl: String, val upUrl: String, val seconds: Double, val downBytes: Long, val upBytes: Long,
        val rampS: Double, val hdMbps: Double, val uhdMbps: Double, val answersForS: Double, val answerHeldS: Double,
    )

    private val diagnostics = defaults["diagnostics"]
    val members: List<Member> = diagnostics["members"].items.mapNotNull { m ->
        val role = Role.named(m["role"].string) ?: return@mapNotNull null
        val probe = Probe.of(m["url"].string ?: return@mapNotNull null) ?: return@mapNotNull null
        Member(role, probe, m["label"].string ?: probe.host, m["interval_ms"].int, m["enabled"].bool ?: true)
    }
    /** Where Sign in sends the browser: plain web, which a Captive Portal answers with its own page (spec rules/verdict.md). */
    val signInUrl = members.first { it.role == Role.CAPTIVE_PORTAL }.probe.url
    val referenceHosts = diagnostics["reference_hosts"].items.map { ReferenceHost(it["name"].string!!, it["ip4"].string!!, it["ip6"].string!!) }
    val dnsQueryName = defaults["dns_query_name"].string!!
    val systemDnsDomain = defaults["system_dns_domain"].string!!
    val maxTimeoutMs = defaults["max_timeout_ms"].int!!
    val latencyWindowS = defaults["history"]["latency_window_s"].double!!
    val recentWindowS = defaults["history"]["recent_window_s"].double!!
    val rawS = defaults["history"]["raw_minutes"].double!! * 60
    val maxTtl = defaults["hop_trace"]["max_ttl"].int!!
    val hopWindow = defaults["hop_trace"]["hop_window"].int!!
    val hopLatencyWindow = defaults["hop_trace"]["latency_window"].int!!
    val fullSweepEveryS = defaults["hop_trace"]["full_sweep_every_s"].double!!
    val whoamiName = defaults["public_address"]["dns_name"].string!!
    val whoamiServer = defaults["public_address"]["dns_server"].string!!
    private val publicUrls = IpVersion.entries.associateWith { defaults["public_address"]["https_url_ipv${it.text.last()}"].string!! }
    val timing = SettlingTiming(defaults["verdict"]["sustain_s"].double!!, defaults["verdict"]["hold_s"].double!!)
    val lightTheme = defaults["theme"]["light"].string!!
    val darkTheme = defaults["theme"]["dark"].string!!

    val presets: List<Preset> = checkUp["presets"].items.map { Preset(it["name"].string!!, it["host"].string!!, it["ip4"].string, it["ip6"].string) }
    val intervalsMs = checkUp["options"]["intervals_ms"].items.mapNotNull { it.int }
    val recentTargets = checkUp["recent_targets"].int!!
    val graphWindowS = checkUp["graph_window_s"].double!!
    val graphHistoryS = checkUp["graph_history_s"].double!!
    val speed = checkUp["speed_test"].let {
        Speed(
            it["down_url"].string!!, it["up_url"].string!!, it["seconds"].double!!, it["down_bytes"].double!!.toLong(), it["up_bytes"].double!!.toLong(),
            it["ramp_s"].double!!, it["hd_mbps"].double!!, it["uhd_mbps"].double!!, it["answers_for_s"].double!!, it["answer_held_s"].double!!,
        )
    }

    fun publicUrl(version: IpVersion): String = publicUrls.getValue(version)
    fun member(role: Role): Member? = members.firstOrNull { it.role == role }

    companion object {
        /** spec rules/defaults.md: objects merge key by key, null removes a key, anything else replaces. */
        fun merge(base: JsonElement?, over: JsonElement): JsonElement {
            if (over !is JsonObject) return over
            val out = (base as? JsonObject).orEmpty().toMutableMap()
            for ((k, v) in over) if (v is JsonNull) out -= k else out[k] = merge(out[k], v)
            return JsonObject(out)
        }
    }
}
