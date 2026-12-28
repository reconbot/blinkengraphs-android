package app.blinkengraphs.core

import kotlin.math.floor

enum class LinkKind(val label: String) { WIFI("Wi-Fi"), CELLULAR("Cellular"), ETHERNET("Ethernet"), VPN("VPN"), OTHER("Other network") }

/** One network the device is on, as far as measuring it goes. */
data class Link(
    /** Names the network for as long as it stays connected. */
    val id: String,
    /** What carries the traffic: under a VPN, the network beneath it. */
    val kind: LinkKind,
    val gateway: String? = null,
    val ipv4: Boolean = false,
    val ipv6: Boolean = false,
    val vpn: Boolean = false,
    /** The OS found a sign-in page. */
    val captivePortal: Boolean = false,
    val metered: Boolean = false,
    val addresses: List<String> = emptyList(),
) {
    /** Results from one of these say nothing about another. */
    val key: String get() = "$id $gateway"
    val name: String get() = if (vpn) (if (kind == LinkKind.VPN) "VPN" else "${kind.label}, through a VPN") else kind.label

    /** Whether a Probe over [version] can leave. IPv4 crosses an IPv6-only network through its translator (464XLAT, RFC 6877). */
    fun carries(version: IpVersion?) = when (version) { IpVersion.IP6 -> ipv6; else -> ipv4 || ipv6 }
}

sealed interface Outcome {
    data class Success(val ms: Double, val details: ProbeDetails? = null) : Outcome
    data object Failure : Outcome
    data class Unsent(val why: NotSent) : Outcome
}

/** What the app has measured since it opened, and what that says. One thread at a time. */
class Measurements(private val defaults: Defaults, plan: TargetPlan, private val settleS: Double) {
    private class Track {
        val results = ArrayDeque<ProbeResult>()
        /** The Link and the time from which [results] speak for the current Link. */
        var since = Double.NEGATIVE_INFINITY
        var answered = false
        var notSent: NotSent? = null
        var last: ProbeDetails? = null
    }

    var plan = plan
        private set
    var link: Link? = null
        private set
    private var linkKey: String? = null
    private var viaMissing: String? = null
    private val tracks = mutableMapOf<Probe, Track>()
    private val traces = mutableMapOf<Probe, HopTrace>()
    private val sweeps = mutableMapOf<Probe, HopSweepPlan>()
    private val public = mutableMapOf<IpVersion, PublicAddressReading>()
    private val pauses = mutableListOf<Pause>()
    private var pauseBegan: Double? = Double.NEGATIVE_INFINITY
    private val changes = mutableListOf<Pair<Double, String>>()
    private var evidenceFrom = Double.NEGATIVE_INFINITY
    private val machine = VerdictMachine()
    private val targetJudge = TargetJudge()
    private var findings: List<Finding> = emptyList()
    private var shown: TargetJudge.Shown = TargetJudge.Shown.Network

    /** The target or its options changed. The network's own results stay; a Probe no longer run forgets its. */
    fun setPlan(new: TargetPlan) {
        plan = new
        val running = new.schedule.map { it.probe }.toSet()
        tracks.keys.retainAll(running)
        traces.keys.retainAll(running)
        sweeps.keys.retainAll(running)
    }

    /** The Link the Probes go out on; null with none, [viaMissing] naming the adapter the options ask for and isn't connected. Returns whether results from before now say nothing about it. */
    fun setLink(new: Link?, viaMissing: String?, now: Double): Boolean {
        val returned = new != null && link == null
        link = new
        this.viaMissing = viaMissing
        if (new == null || (new.key == linkKey && !returned)) return false
        evidenceFrom = maxOf(evidenceFrom, now)
        if (new.key == linkKey) return true
        if (linkKey != null) changes += now to new.kind.label
        linkKey = new.key
        for (t in tracks.values) { t.since = floor(now); t.answered = false; t.notSent = null; t.last = null }
        traces.clear()
        sweeps.clear()
        public.clear()
        return true
    }

    fun pause(now: Double) { if (pauseBegan == null) pauseBegan = now }

    /** Measuring starts at [now], and counts once the network has had time to be usable again. */
    fun resume(now: Double) {
        pauses += Pause(pauseBegan ?: now, now + settleS)
        pauseBegan = null
        evidenceFrom = now + settleS
        pauses.removeAll { it.end < now - defaults.rawS }
        changes.removeAll { it.first < now - defaults.rawS }
    }

    private val allPauses get() = pauses + listOfNotNull(pauseBegan?.let { Pause(it, Double.POSITIVE_INFINITY) })
    fun paused(now: Double) = allPauses.any { it.begin <= now && now < it.end }

    /** One Round's outcome, sent on the Link keyed [on]. A Pause it met, or a Link since left, records nothing. */
    fun commit(probe: Probe, start: Double, end: Double, on: String, outcome: Outcome) {
        if (on != linkKey || plan.schedule.none { it.probe == probe } || Pause.cuts(start, end, allPauses)) return
        val t = tracks.getOrPut(probe) { Track().also { it.since = Double.NEGATIVE_INFINITY } }
        if (outcome is Outcome.Unsent) { t.notSent = outcome.why; return }
        t.notSent = null
        val success = outcome as? Outcome.Success
        success?.details?.let { t.last = it }
        t.answered = t.answered || success != null
        t.results += ProbeResult(floor(start), success?.ms?.let(Rtt::recorded))
        while (t.results.first().at < start - defaults.rawS - 60) t.results.removeFirst()
    }

    fun sweepTtls(probe: Probe, now: Double): IntRange =
        sweeps.getOrPut(probe) { HopSweepPlan(defaults.maxTtl, defaults.fullSweepEveryS) }.ttls(now, traces[probe]?.pathLength)

    fun recordSweep(probe: Probe, start: Double, end: Double, on: String, results: List<HopResult>) {
        commit(probe, start, end, on, if (results.isEmpty()) Outcome.Unsent(NotSent.UNREACHABLE) else HopTrace.roundRtt(results)?.let { Outcome.Success(it) } ?: Outcome.Failure)
        if (on != linkKey || plan.schedule.none { it.probe == probe } || Pause.cuts(start, end, allPauses)) return
        traces.getOrPut(probe) { HopTrace(defaults.hopWindow, defaults.hopLatencyWindow) }.record(results.map { it.copy(rttMs = it.rttMs?.let(Rtt::recorded)) })
    }

    fun setPublicAddress(version: IpVersion, reading: PublicAddressReading, on: String) { if (on == linkKey) public[version] = reading }

    private fun stats(s: TargetPlan.Scheduled, now: Double): ProbeStats? {
        val t = tracks[s.probe] ?: return null
        val interval = s.intervalMs / 1000.0
        return ProbeStats.of(t.results.filter { it.at >= t.since }, now, ProbeStats.windowSeconds(defaults.recentWindowS, interval),
            ProbeStats.windowSeconds(defaults.latencyWindowS, interval), defaults.rawS)
    }

    /** Runs the rules, once per Diagnostics interval. [clock] is seconds that only move forward, so a wall clock set back can't stretch a hold. */
    fun judge(now: Double, clock: Double): Snapshot {
        val stats = plan.schedule.mapNotNull { s -> stats(s, now)?.let { s.probe to it } }.toMap()
        val judged = mutableMapOf<Role, ProbeStats>()
        val members = plan.diagnostics.mapNotNull { (m, standing) ->
            if (m.role == Role.CAPTIVE_PORTAL) return@mapNotNull tracks[standing[0]]?.last?.let { Verdict.Reading(m.role, m.probe, last = it) }
            if (m.role.isPublic) return@mapNotNull null
            val probe = ReferenceHost.judged(standing) { stats[it]?.loss } ?: return@mapNotNull null
            judged[m.role] = stats.getValue(probe)
            Verdict.Reading(m.role, probe.via(Probe.AUTO), stats[probe])
        }
        val link = link
        val input = Verdict.Input(members, viaVpn = link?.vpn == true, captivePortal = link?.captivePortal == true)
        // Set back, the wall clock would put every new Round before it.
        val from = if (evidenceFrom > now + 1 && !paused(now)) Double.NEGATIVE_INFINITY else evidenceFrom
        val speaking = plan.diagnostics.filter { (m, _) -> m.role == Role.GATEWAY || m.role.isInternet }.flatMap { it.second }
        val evidence = link?.captivePortal == true || speaking.isEmpty() || speaking.any { p -> tracks[p]?.let { t -> t.results.any { it.at >= maxOf(from, t.since) } } == true }
        val offline = if (link != null) null else viaMissing?.let { "$it not connected" } ?: "No network connection"
        findings = machine.run(clock, VerdictMachine.Input(paused = paused(now), offline = offline, link = linkKey.orEmpty(), evidence = evidence,
            firing = Verdict.evaluate(input).filter { it.rule != null }), defaults.timing)
        val reading = TargetReading.of(plan, { stats[it] }, { tracks[it]?.notSent }, { tracks[it]?.answered == true })
        shown = targetJudge.judge(reading, machine.state, findings, clock, defaults.timing)
        (shown as? TargetJudge.Shown.Fault)?.let { f -> findings = Verdict.ranked(listOf(f.finding) + findings.filter { it.rule != null }) }
        return Snapshot(
            plan, now, link, viaMissing, machine.state, findings, shown,
            Verdict.walk(input, judged = machine.state.isVerdict && evidence && offline == null), reading, stats, judged,
            tracks.mapNotNull { (p, t) -> t.notSent?.let { p to it } }.toMap(), tracks.mapValues { it.value.results.toList() },
            allPauses, changes.toList(), traces.mapValues { it.value.table }, public.toMap(), input.portalSignal,
        )
    }
}

/** Everything the Connection view shows, at one moment. */
data class Snapshot(
    val plan: TargetPlan, val now: Double, val link: Link?, val viaMissing: String?,
    val state: VerdictState, val findings: List<Finding>, val shown: TargetJudge.Shown,
    val walk: List<Verdict.Checked>, val reading: TargetReading,
    val stats: Map<Probe, ProbeStats>,
    /** What the Verdict read for each role. */
    val judged: Map<Role, ProbeStats>,
    val notSent: Map<Probe, NotSent>,
    val results: Map<Probe, List<ProbeResult>>,
    val pauses: List<Pause>,
    /** When the Link changed, and to what. */
    val changes: List<Pair<Double, String>>,
    val hops: Map<Probe, List<HopRow>>,
    val public: Map<IpVersion, PublicAddressReading>,
    val portal: Boolean,
) {
    val target: ChosenTarget get() = plan.target

    /** What colors the Verdict: null while it judges nothing, so taking measurements never looks like "All clear". */
    val severity: Severity? get() = if (state.isVerdict && shown != TargetJudge.Shown.Waiting) findings.minOfOrNull { it.severity } else null

    val title: String
        get() = when {
            shown != TargetJudge.Shown.Waiting -> findings.firstOrNull()?.headline ?: "Taking measurements"
            reading.rows.isNotEmpty() && reading.rows.all { it.state == TargetReading.State.Unsent(NotSent.UNRESOLVED) } -> "No address found for ${target.name}"
            else -> "No answer from ${target.name} yet"
        }

    val note: String
        get() {
            val network = if (target.isLocal) "Your network is fine" else "Your internet is fine"
            return when (val s = shown) {
                TargetJudge.Shown.Waiting -> "$network. Every check keeps trying."
                is TargetJudge.Shown.Fault -> reading.oneVersionNote(s.finding) ?: "$network, so the problem is at ${target.name}."
                else -> if (link == null) "The checks start again when a network is back." else "${link.name} to ${target.name}"
            }
        }

    fun steps(defaults: Defaults): List<VerdictRow> = VerdictRow.list(
        walk, state, findings, link?.name, reading, shown,
        plan.diagnostics.filter { it.first.role.isInternet }.flatMap { it.second }.map { p -> defaults.referenceHosts.firstOrNull { p.host == it.ip4 || p.host == it.ip6 }?.name ?: p.host }.distinct(),
        defaults.timing, judged::get,
    )

    /** The trace the Path reads: the one over the lead's own IP version, or whichever there is. */
    val trace: Probe?
        get() = plan.traces.filter { hops[it]?.isNotEmpty() == true }.let { all -> all.firstOrNull { it.family == reading.lead?.item?.probe?.family } ?: all.firstOrNull() }

    /** The router's and the provider's stops stay while nothing is measured, so what is below doesn't jump when they arrive. */
    val path: PathLine?
        get() {
            val lead = reading.lead ?: return null
            val table = trace?.let(hops::getValue)
            // The line blames the way there for the target's loss, so with the network fine it is told of none.
            val stats = lead.stats!!.let { if (shown == TargetJudge.Shown.Network) it else it.copy(loss = 0.0) }
            return PathLine.of(judged[Role.GATEWAY], stats, table, target.isLocal)
        }

    /** The public address card's line for one IP version. */
    fun address(version: IpVersion): AddressLine = AddressLine.of(
        public[version], if (version == IpVersion.IP4) link?.ipv4 != false else link?.ipv6 == true,
        when {
            link == null -> AddressLine.Blocked.OFFLINE
            plan.options.via != Probe.AUTO -> AddressLine.Blocked.PINNED
            portal -> AddressLine.Blocked.SIGN_IN
            else -> null
        },
    )

    /** A Probe's graph points over the last [span] seconds, on every Link it was measured on. */
    fun points(probe: Probe, span: Double, width: Double): List<GraphPoint> {
        val results = results[probe] ?: return emptyList()
        val first = results.firstOrNull()?.at ?: return emptyList()
        // Pauses are the app's: a new target would otherwise show those from before it was picked.
        return Graph.points(results, pauses, now, span, width).filter { !it.paused || it.at > first }
    }
}
