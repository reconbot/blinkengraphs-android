package app.blinkengraphs.core

import java.util.Locale

enum class FaultDomain(val text: String) {
    LOCAL_LOAD("LocalLoad"), LAN("Lan"), ISP("Isp"), INTERNET("Internet"), DNS("Dns"), REMOTE("Remote"), ICMP_FILTERING("IcmpFiltering"),
    SELF_SATURATION("SelfSaturation"), OFFLINE("Offline"), VPN("Vpn"), CAPTIVE_PORTAL("CaptivePortal"),
    CLEAR("Clear"), PAUSED("Paused"), CHECKING("Checking"),
}

/** Most severe first, so sorting puts the worst on top. */
enum class Severity(val text: String) { CRIT("Crit"), WARN("Warn"), OK("Ok") }

/** The rule a Finding came from, by its Settling id, or the state it speaks for: the first three. In the order ties follow. */
enum class Rule(val id: String, val step: Step) {
    OFFLINE("offline", Step.CONNECTION), RESUMING("resuming", Step.MEASURING), CHECKING("checking", Step.MEASURING),
    GATEWAY_UNREACHABLE("gateway-unreachable", Step.GATEWAY), LAN_UNSTABLE("lan-unstable", Step.LAN),
    CAPTIVE_PORTAL("captive-portal", Step.SIGN_IN),
    IPV6_BROKEN("ipv6-broken", Step.VERSIONS), IPV4_BROKEN("ipv4-broken", Step.VERSIONS),
    INTERNET_UNREACHABLE("internet-unreachable", Step.INTERNET), ICMP_FILTERED("icmp-filtered", Step.PING),
    ISP_LOSS("isp-loss", Step.ISP), REMOTE_LOSS("remote-loss", Step.HOSTS), UPLOAD_SATURATED("upload-saturated", Step.UPLOAD),
    DNS("dns", Step.DNS),
    CPU_PINNED("cpu-pinned", Step.LOCAL), MEMORY_EXHAUSTED("memory-exhausted", Step.LOCAL), PAGING("paging", Step.LOCAL),
    DISK_SATURATED("disk-saturated", Step.LOCAL);

    /** Whether it judges this machine rather than the network. */
    val isLocal: Boolean get() = this >= CPU_PINNED

    /** The rules this one, showing, keeps from running. */
    val stops: Set<Rule>
        get() = when (this) {
            GATEWAY_UNREACHABLE -> setOf(LAN_UNSTABLE, CAPTIVE_PORTAL) + CAPTIVE_PORTAL.stops
            CAPTIVE_PORTAL -> entries.filter { it in IPV6_BROKEN..DNS }.toSet()
            else -> emptySet()
        }

    companion object {
        fun named(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/** What the rules check, in order. */
enum class Step { MEASURING, CONNECTION, GATEWAY, LAN, SIGN_IN, VERSIONS, INTERNET, PING, ISP, HOSTS, UPLOAD, DNS, LOCAL }

/** [rule] is null only for All clear. */
data class Finding(val rule: Rule?, val domain: FaultDomain, val severity: Severity, val headline: String) {
    /** All clear counts as local: it names no network fault. */
    val isLocal: Boolean get() = rule?.isLocal ?: true

    companion object {
        val ALL_CLEAR = Finding(null, FaultDomain.CLEAR, Severity.OK, "All clear")
    }
}

/** The details of a Probe's last successful result that the Verdict reads (spec rules/probe.md, "Schemes"). */
data class ProbeDetails(
    val httpStatus: Int? = null, val bodyBytes: Int? = null, val busy: Double? = null, val pressure: String? = null,
    val pageIns: Double? = null, val disks: List<Disk> = emptyList(), val up: Double? = null,
) {
    data class Disk(val busy: Double, val responseMs: Double)
}

/** spec rules/verdict.md: the rules, judging one moment. They assume a network path and measurements: [VerdictMachine] decides whether there is a network to judge. */
object Verdict {
    /** One Diagnostics member with what it measured. One that is off, or has no stats, is absent. */
    data class Reading(val role: Role, val probe: Probe, val stat: ProbeStats? = null, val last: ProbeDetails? = null)

    data class Input(
        /** In role order, which ties follow. */
        val diagnostics: List<Reading>,
        val uploadPeakBps: Double = 0.0,
        val viaVpn: Boolean = false,
        /** The OS reports a captive network. */
        val captivePortal: Boolean = false,
    ) {
        fun last(role: Role) = diagnostics.firstOrNull { it.role == role }?.last

        /** Nothing but the OS or a page that isn't an empty 204 implies a portal: failing HTTPS doesn't. */
        val portalSignal: Boolean
            get() = captivePortal || last(Role.CAPTIVE_PORTAL)?.let { (it.httpStatus ?: 204) != 204 || (it.bodyBytes ?: 0) != 0 } == true
    }

    enum class Outcome {
        PASSED, FIRED,

        /** What it reads wasn't measured. */
        UNMEASURED,

        /** A step above decided. */
        DECIDED,
    }

    /** [told] is the loss its headline tells, which a list of the steps repeats. */
    data class Checked(val step: Step, val outcome: Outcome, val finding: Finding? = null, val note: Note? = null, val told: Double? = null)

    enum class Note { GATEWAY_IGNORES_PING }

    /** The rules' Findings, most severe first; never empty. */
    fun evaluate(input: Input): List<Finding> = ranked(walk(input).mapNotNull { it.finding })

    /** Sorting is stable, so ties keep rule order. */
    fun ranked(findings: List<Finding>): List<Finding> = findings.sortedBy { it.severity }.ifEmpty { listOf(Finding.ALL_CLEAR) }

    /** Every step with its outcome. With [judged] false the network's steps are left undecided, as before there is evidence. */
    fun walk(input: Input, judged: Boolean = true): List<Checked> = Walk(input).run(judged)

    private class Walk(private val input: Input) {
        /** A Gateway or Internet member only counts once it has a baseline or has recorded loss. */
        private fun counted(keep: (Role) -> Boolean) = input.diagnostics.filter { r -> keep(r.role) && r.stat?.let { it.baselineMs != null || it.loss > 0 } == true }

        private val gateway = counted { it == Role.GATEWAY }
        private var internet = counted { it.isInternet }
        private val gatewayLoss = gateway.maxOfOrNull { it.loss } ?: 0.0
        private val gatewayIgnoresPing = ignoresPing()
        private val lanUnstable = gatewayLoss >= 0.05 && !gatewayIgnoresPing
        private val vpn = input.viaVpn
        private val blame = if (vpn) FaultDomain.VPN else FaultDomain.ISP

        private val Reading.loss get() = stat!!.loss

        /** Loss as shown, so a fraction can't flip which member a headline names. */
        private val Reading.shown get() = Math.round(loss * 100)
        private val best get() = internet.minBy { it.shown }
        private val worst get() = internet.maxBy { it.shown }

        /** Loss on the local network then looks the same as the provider's. */
        private val gatewayUnseen get() = gateway.isEmpty() || gatewayLoss >= 1

        /** Whose loss is told: the worst ping's, since one late packet fails a whole HTTPS check (spec "Whose loss rule 5 tells"). */
        private fun toldLoss(): Reading {
            val (icmp, https) = internet.partition { it.role.isIcmp }
            return (if (icmp.any { it.loss < 0.5 }) icmp else https.ifEmpty { icmp }).maxBy { it.shown }
        }

        /** What the local network loses, everything past the Gateway loses too (spec "Loss past the Gateway"). */
        private fun past(m: Reading) = if (lanUnstable && gatewayLoss < 1) maxOf(0.0, 1 - (1 - m.loss) / (1 - gatewayLoss)) else m.loss
        private fun least(ms: List<Reading>) = ms.minOfOrNull { it.loss } ?: 1.0

        private fun ignoresPing(): Boolean {
            if (gatewayLoss >= 1 && internet.any { it.loss < 0.5 }) return true
            val (icmp, https) = internet.partition { it.role.isIcmp }
            // HTTPS resends what is lost, so it speaks only where ping can't.
            val filtered = icmp.all { it.loss >= 0.5 } && https.any { it.loss < 0.05 }
            val far = (if (icmp.isEmpty() || filtered) https else icmp).minOfOrNull { it.loss } ?: return false
            return far < minOf(0.05, gatewayLoss / 2)
        }

        private val out = mutableListOf<Checked>()
        private fun pass(step: Step, note: Note? = null) { out += Checked(step, Outcome.PASSED, note = note) }
        private fun skip(step: Step) { out += Checked(step, Outcome.UNMEASURED) }
        private fun fire(step: Step, rule: Rule, domain: FaultDomain, severity: Severity, headline: String, told: Double? = null) {
            out += Checked(step, Outcome.FIRED, Finding(rule, domain, severity, headline), told = told)
        }

        fun run(judged: Boolean): List<Checked> {
            if (judged) { if (lan()) { internet(); dns() } }
            for (s in Step.GATEWAY..Step.DNS) if (out.none { it.step == s }) out += Checked(s, Outcome.DECIDED)
            local()
            return out.sortedBy { it.step }
        }

        private operator fun Step.rangeTo(end: Step) = Step.entries.subList(ordinal, end.ordinal + 1)

        /** False when it ends the walk: nothing more about the network can be judged. */
        private fun lan(): Boolean {
            if (gateway.isEmpty()) { skip(Step.GATEWAY); skip(Step.LAN) } else {
                if (gatewayLoss >= 0.5 && least(internet) >= 0.5) {
                    fire(Step.GATEWAY, Rule.GATEWAY_UNREACHABLE, FaultDomain.LAN, Severity.CRIT, "Your router isn't answering")
                    return false
                }
                pass(Step.GATEWAY)
                if (!lanUnstable) pass(Step.LAN, Note.GATEWAY_IGNORES_PING.takeIf { gatewayLoss >= 0.05 }) else {
                    val explains = gatewayLoss >= 0.2 && gatewayLoss < 1 && internet.isNotEmpty() && internet.all { it.loss >= 0.05 } &&
                        worst.loss >= 0.2 && past(best) <= gatewayLoss
                    fire(Step.LAN, Rule.LAN_UNSTABLE, FaultDomain.LAN, if (explains) Severity.CRIT else Severity.WARN,
                        "Losing ${percent(gatewayLoss)} of packets on the way to your router")
                }
            }
            if (input.portalSignal) {
                fire(Step.SIGN_IN, Rule.CAPTIVE_PORTAL, FaultDomain.CAPTIVE_PORTAL, Severity.WARN, "This network wants you to sign in")
                return false
            }
            if (input.last(Role.CAPTIVE_PORTAL) == null) skip(Step.SIGN_IN) else pass(Step.SIGN_IN)

            val (v4, v6) = internet.partition { it.role.version == IpVersion.IP4 }
            fun works(ms: List<Reading>) = ms.any { it.loss < 0.05 }
            when {
                v4.isEmpty() || v6.isEmpty() -> skip(Step.VERSIONS)
                least(v6) >= 0.5 && works(v4) -> {
                    // Judge only the working version, so a broken one never reads as a remote host's problem.
                    internet = v4
                    fire(Step.VERSIONS, Rule.IPV6_BROKEN, blame, Severity.WARN, if (vpn) "Your VPN doesn't carry IPv6; IPv4 works" else "IPv6 is broken here; IPv4 works")
                }
                least(v4) >= 0.5 && works(v6) -> {
                    internet = v6
                    fire(Step.VERSIONS, Rule.IPV4_BROKEN, blame, Severity.CRIT, if (vpn) "Your VPN doesn't carry IPv4; IPv6 works" else "IPv4 is broken here; IPv6 works")
                }
                else -> pass(Step.VERSIONS)
            }
            return true
        }

        /** Exclusive: the first to fire decides. */
        private fun internet() {
            if (internet.isEmpty()) return listOf(Step.INTERNET, Step.PING, Step.ISP, Step.HOSTS, Step.UPLOAD).forEach(::skip)
            if (past(best) >= 0.5) return fire(Step.INTERNET, Rule.INTERNET_UNREACHABLE, blame, Severity.CRIT, if (vpn) "No internet through your VPN" else "No internet from your provider")
            pass(Step.INTERNET)
            val (icmp, https) = internet.partition { it.role.isIcmp }
            if (icmp.isEmpty() || https.isEmpty()) skip(Step.PING)
            else if (icmp.all { it.loss >= 0.5 } && https.any { it.loss < 0.05 }) {
                return fire(Step.PING, Rule.ICMP_FILTERED, if (vpn) FaultDomain.VPN else FaultDomain.ICMP_FILTERING, Severity.WARN, "${if (vpn) "Your VPN" else "This network"} blocks ping; the web works")
            } else pass(Step.PING)
            if (internet.all { past(it) >= 0.05 }) {
                val told = toldLoss()
                val severity = if (past(told) >= 0.2) Severity.CRIT else Severity.WARN
                val loss = percent(told.loss)
                return if (gatewayUnseen && !vpn) fire(Step.ISP, Rule.ISP_LOSS, FaultDomain.INTERNET, severity, "Losing $loss of packets on the way to the internet", told.loss)
                else fire(Step.ISP, Rule.ISP_LOSS, blame, severity, "Your ${if (vpn) "VPN" else "provider"} is losing $loss of packets", told.loss)
            }
            pass(Step.ISP)
            val worst = worst
            // Hosts, not members: ping lost to a host whose HTTPS is fine is not that host's problem.
            val good = internet.firstOrNull { it.loss < 0.05 && it.probe.host != worst.probe.host }
            if (past(worst) >= 0.05 && good != null) {
                return fire(Step.HOSTS, Rule.REMOTE_LOSS, FaultDomain.REMOTE, Severity.WARN, "${worst.probe.host} is losing ${percent(worst.loss)}; ${good.probe.host} is fine")
            }
            pass(Step.HOSTS)
            val up = input.last(Role.NET)?.up ?: return skip(Step.UPLOAD)
            val slowed = internet.firstOrNull { m ->
                val rtt = m.stat!!.rttMs; val base = m.stat.baselineMs
                rtt != null && base != null && rtt > 3 * base && rtt - base > 30
            }
            if (up > 1_000_000 && up >= 0.8 * input.uploadPeakBps && slowed != null) {
                fire(Step.UPLOAD, Rule.UPLOAD_SATURATED, FaultDomain.SELF_SATURATION, Severity.WARN,
                    "Upload saturated (${bytes(up)}/s): ${whole(slowed.stat!!.rttMs!!)} ms vs ${whole(slowed.stat.baselineMs!!)} ms normal")
            } else pass(Step.UPLOAD)
        }

        private fun dns() {
            val s = input.diagnostics.firstOrNull { it.role == Role.SYSTEM_DNS }?.stat ?: return skip(Step.DNS)
            val slow = (s.rttMs ?: 0.0) > 250
            if (s.loss < 0.3 && !slow) return pass(Step.DNS)
            fire(Step.DNS, Rule.DNS, FaultDomain.DNS, Severity.WARN,
                if (s.loss >= 0.3) "Your DNS server is losing ${percent(s.loss)}" else "Your DNS server is slow (${whole(s.rttMs!!)} ms)")
        }

        /** Android shows an app none of these, so only the vectors reach them. */
        private fun local() {
            input.last(Role.CPU)?.busy?.let { if (it >= 90) fire(Step.LOCAL, Rule.CPU_PINNED, FaultDomain.LOCAL_LOAD, Severity.CRIT, "CPU pinned at ${whole(it)}%") }
            input.last(Role.MEMORY)?.let { m ->
                if (m.pressure == "critical") fire(Step.LOCAL, Rule.MEMORY_EXHAUSTED, FaultDomain.LOCAL_LOAD, Severity.CRIT, "Memory nearly exhausted")
                else if ((m.pageIns ?: 0.0) >= 4_096_000) fire(Step.LOCAL, Rule.PAGING, FaultDomain.LOCAL_LOAD, Severity.WARN, "Paging heavily: ${bytes(m.pageIns!!)}/s from disk")
            }
            input.last(Role.DISK)?.disks?.filter { it.busy >= 90 && it.responseMs >= 50 }?.maxByOrNull { it.busy }?.let {
                fire(Step.LOCAL, Rule.DISK_SATURATED, FaultDomain.LOCAL_LOAD, Severity.WARN, "Disk saturated: ${whole(it.busy)}% busy, ${whole(it.responseMs)} ms response")
            }
        }
    }

    private fun whole(x: Double) = Math.round(x).toString()
    private fun bytes(b: Double): String = when {
        b >= 1e9 -> String.format(Locale.ROOT, "%.1f GB", b / 1e9)
        b >= 1e6 -> String.format(Locale.ROOT, "%.1f MB", b / 1e6)
        b >= 1e3 -> "${whole(b / 1e3)} kB"
        else -> "${whole(b)} B"
    }
}
