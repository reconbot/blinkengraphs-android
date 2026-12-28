package app.blinkengraphs

import android.net.Network
import app.blinkengraphs.core.Defaults
import app.blinkengraphs.core.DnsPacket
import app.blinkengraphs.core.HopName
import app.blinkengraphs.core.HopResult
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.Measurements
import app.blinkengraphs.core.NotSent
import app.blinkengraphs.core.Outcome
import app.blinkengraphs.core.PathSettle
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.PublicAddressReading
import app.blinkengraphs.core.Role
import app.blinkengraphs.core.RoundClock
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.TargetPlan
import app.blinkengraphs.net.Blocking
import app.blinkengraphs.net.Route
import app.blinkengraphs.net.Sockets
import app.blinkengraphs.net.Web
import app.blinkengraphs.net.msSince
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the engine needs of the network, so a test can stand in for it. */
interface Wire {
    suspend fun probe(probe: Probe, address: String, network: Network?, timeoutMs: Int, role: Role?): Outcome
    suspend fun systemDns(network: Network?, timeoutMs: Int): Outcome
    suspend fun sweep(address: String, ttls: IntRange, network: Network?, timeoutMs: Int): List<HopResult>
    suspend fun resolve(name: String, version: IpVersion?, network: Network?): String?
    suspend fun reverse(address: String): String?
    suspend fun publicAddress(version: IpVersion, network: Network?): PublicAddressReading
}

class RealWire(private val defaults: Defaults) : Wire {
    override suspend fun probe(probe: Probe, address: String, network: Network?, timeoutMs: Int, role: Role?) =
        Sockets.run(probe, address, network, timeoutMs, role, defaults.dnsQueryName)
    override suspend fun systemDns(network: Network?, timeoutMs: Int) = Sockets.systemDns(defaults.systemDnsDomain, network, timeoutMs)
    override suspend fun sweep(address: String, ttls: IntRange, network: Network?, timeoutMs: Int) = withContext(Blocking) {
        // An error other than "no route" is a sweep nobody answered.
        runCatching { Sockets.echo(address, ttls.toList(), network, timeoutMs) }.getOrElse { ttls.map { HopResult(it, null, null, false) } }
    }
    override suspend fun resolve(name: String, version: IpVersion?, network: Network?) = withContext(Blocking) { Sockets.resolve(name, version, network) }
    override suspend fun reverse(address: String) = Sockets.reverse(address)

    /** spec rules/public-address.md: a TXT question straight to Cloudflare's name server, and that IP version's page. */
    override suspend fun publicAddress(version: IpVersion, network: Network?) = coroutineScope {
        val txt = async(Blocking) {
            runCatching {
                Sockets.resolve(defaults.whoamiServer, version, network)?.let { Sockets.query(defaults.whoamiName, DnsPacket.TXT, it, 53, network, 3000) }
            }.getOrNull()?.let { b -> DnsPacket.txt(b, (b[0].toInt() and 0xff shl 8) or (b[1].toInt() and 0xff)) }
        }
        val page = async { runCatching { Web.get(defaults.publicUrl(version), network = network, withinMs = 5000).reply }.getOrNull()?.takeIf { it.status == 200 }?.body?.decodeToString() }
        PublicAddressReading.of(version, txt.await(), page.await())
    }
}

/** Runs the Probes of one [TargetPlan] in Rounds and publishes what they say, once a second at most. */
class Engine(
    private val defaults: Defaults,
    private val wire: Wire,
    plan: TargetPlan,
    /** Where a Probe set to an adapter goes out; null when it isn't connected. */
    private val route: (via: String) -> Route?,
    /** Whether the OS lets the app reach the local network. */
    private val lanAllowed: () -> Boolean,
    private val clock: () -> Double = { System.currentTimeMillis() / 1000.0 },
) {
    // One at a time: everything below is touched on it alone.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val measurements = Measurements(defaults, plan, SETTLE_S)
    private val settle = PathSettle<String>(QUIET_S)
    private var plan = plan
    private var on: Route? = null
    private var running: Job? = null
    private val resolved = mutableMapOf<Pair<String, IpVersion?>, Pair<String?, Double>>()
    private val named = mutableSetOf<String>()

    private val _snapshot = MutableStateFlow(measurements.judge(clock(), monotonic()))
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()
    private val _names = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Hop names by address, from reverse DNS. */
    val names: StateFlow<Map<String, String>> = _names.asStateFlow()
    private val _addresses = MutableStateFlow<Set<String>>(emptySet())
    /** The addresses the target's checks are sent to now. */
    val addresses: StateFlow<Set<String>> = _addresses.asStateFlow()

    private fun monotonic() = System.nanoTime() / 1e9

    fun start() { scope.launch { if (running == null) { measurements.resume(clock()); follow(); run() } } }

    fun stop() {
        scope.launch {
            running?.cancel()
            running = null
            settle.report(null, clock())
            measurements.pause(clock())
            publish()
        }
    }

    /** The target or its options changed: measure the new schedule from the next Round. */
    fun setPlan(new: TargetPlan) {
        scope.launch {
            plan = new
            measurements.setPlan(new)
            follow()
            if (running != null) { running?.cancel(); run() }
            publish()
        }
    }

    /** The device's networks changed. */
    fun linksChanged() { scope.launch { if (running != null) follow() } }

    private fun follow() {
        val via = plan.options.via
        val new = route(via)
        on = new
        settle.report(new?.link?.let { "${it.key} ${it.ipv4} ${it.ipv6}" }, clock())
        val changed = measurements.setLink(new?.link, via.takeIf { new == null && it != Probe.AUTO }, clock())
        if (changed || new == null) resolved.clear()
        // A portal or a new Public Address shows now, not at the slow Probes' next Round.
        if (changed) running?.let { job -> CoroutineScope(scope.coroutineContext + job).launch { slow() } }
        publish()
    }

    private fun publish() {
        _snapshot.value = measurements.judge(clock(), monotonic())
        _addresses.value = plan.items.mapNotNull { address(it.probe) }.toSet()
    }

    private fun run() {
        running = scope.launch {
            val timed = plan.schedule.filter { it.probe.scheme != Probe.Scheme.TRACE && it.probe.scheme != Probe.Scheme.PUBLIC }
            for ((interval, probes) in timed.groupBy { it.intervalMs }) launch { rounds(interval) { round(probes, it) } }
            for (s in plan.schedule - timed.toSet()) launch { rounds(s.intervalMs) { if (s.probe.scheme == Probe.Scheme.TRACE) sweep(s, it) else lookUpPublicAddress(s) } }
            launch { while (true) { delay(plan.judgeEveryMs.toLong()); publish() } }
        }
    }

    private suspend fun slow() {
        val slow = plan.schedule.filter { it.intervalMs >= SLOW_MS }
        round(slow.filter { it.probe.scheme != Probe.Scheme.TRACE && it.probe.scheme != Probe.Scheme.PUBLIC }, clock())
        for (s in slow.filter { it.probe.scheme == Probe.Scheme.PUBLIC }) lookUpPublicAddress(s)
    }

    private suspend fun rounds(everyMs: Int, work: suspend (start: Double) -> Unit) {
        val rounds = RoundClock(clock(), everyMs / 1000.0)
        while (true) {
            work(rounds.start)
            rounds.finished(clock())
            delay(((rounds.start - clock()) * 1000).toLong().coerceAtLeast(0))
        }
    }

    /** A slow Probe's next Round is far off, so it waits for the Link to settle and the Pause to end. */
    private suspend fun settled(): Boolean {
        repeat(60) { if (settle.ready(clock()) && !measurements.paused(clock())) return true; delay(250) }
        return false
    }

    private suspend fun round(probes: List<TargetPlan.Scheduled>, due: Double) {
        if (probes.isEmpty()) return
        var start = due
        if (probes.any { it.intervalMs >= SLOW_MS }) { if (!settled()) return; start = maxOf(due, clock()) }
        else if (!settle.ready(clock())) return
        val on = on ?: return
        refreshNames(probes.map { it.probe }, on)
        val outcomes = coroutineScope { probes.map { s -> async { s.probe to send(s, on) } }.awaitAll() }
        for ((probe, outcome) in outcomes) if (stands(on)) measurements.commit(probe, start, clock(), on.link.key, outcome)
    }

    /** Results stand only for the Link they were sent on, while it hasn't changed. */
    private fun stands(sentOn: Route) = on?.link?.key == sentOn.link.key && settle.ready(clock())

    private suspend fun refreshNames(probes: List<Probe>, on: Route) = coroutineScope {
        probes.filter { it.needsLookup }.map { it.host to it.family }.distinct().filter { clock() - (resolved[it]?.second ?: Double.NEGATIVE_INFINITY) >= NAMES_S }
            .map { key -> async { key to wire.resolve(key.first, key.second, on.network) } }.awaitAll()
            .forEach { (key, address) -> resolved[key] = address to clock() }
    }

    private fun address(probe: Probe): String? = if (probe.literalFamily != null) probe.host else resolved[probe.host to probe.family]?.first

    private suspend fun send(s: TargetPlan.Scheduled, on: Route): Outcome {
        val probe = s.probe
        val timeout = minOf(s.intervalMs, defaults.maxTimeoutMs)
        if (probe.isSystemDns) return wire.systemDns(on.network, timeout)
        // Under a VPN the Gateway is the carrying network's, which the tunnel may not lead to.
        val address = if (probe.isGateway) on.link.gateway ?: return Outcome.Unsent(NotSent.UNREACHABLE)
            else address(probe) ?: return Outcome.Unsent(NotSent.UNRESOLVED)
        if (!probe.isGateway && !on.link.carries(IpVersion.of(address)) && !IpAddress.isPrivate(address)) return Outcome.Unsent(NotSent.UNREACHABLE)
        val role = plan.diagnostics.firstOrNull { (_, standing) -> probe in standing }?.first?.role
        val outcome = wire.probe(probe, address, if (probe.isGateway) on.carrier ?: on.network else on.network, timeout, role)
        // Without the permission a packet to the local network just goes missing.
        return if (outcome == Outcome.Failure && IpAddress.isPrivate(address) && !lanAllowed()) Outcome.Unsent(NotSent.DENIED) else outcome
    }

    private suspend fun lookUpPublicAddress(s: TargetPlan.Scheduled) {
        if (!settled()) return
        val on = on ?: return
        val version = s.probe.family ?: return
        val start = clock()
        val began = System.nanoTime()
        val reading = if (on.link.carries(version)) wire.publicAddress(version, on.network) else null
        if (!stands(on)) return
        measurements.setPublicAddress(version, reading ?: PublicAddressReading(PublicAddressReading.State.NONE), on.link.key)
        measurements.commit(s.probe, start, clock(), on.link.key, when {
            reading == null -> Outcome.Unsent(NotSent.UNREACHABLE)
            reading.state == PublicAddressReading.State.NONE -> Outcome.Failure
            else -> Outcome.Success(msSince(began))
        })
        publish()
    }

    private suspend fun sweep(s: TargetPlan.Scheduled, start: Double) {
        if (!settle.ready(clock())) return
        val on = on ?: return
        refreshNames(listOf(s.probe), on)
        val address = address(s.probe) ?: return measurements.commit(s.probe, start, clock(), on.link.key, Outcome.Unsent(NotSent.UNRESOLVED))
        // Only over a version the path carries itself: through a translator the routers before it can't answer.
        val carried = if (IpAddress.isV6(address)) on.link.ipv6 else on.link.ipv4
        val hops = if (carried) wire.sweep(address, measurements.sweepTtls(s.probe, clock()), on.network, minOf(s.intervalMs, defaults.maxTimeoutMs)) else emptyList()
        if (!stands(on)) return
        measurements.recordSweep(s.probe, start, clock(), on.link.key, hops)
        for (a in hops.mapNotNull { it.addr }) if (named.size < HopName.MAX_LOOKUPS && named.add(a)) scope.launch { wire.reverse(a)?.let { _names.value += a to it } }
    }

    companion object {
        /** After the app returns, how long the network is given to be usable again. */
        const val SETTLE_S = 2.0
        /** How long a new Link must hold still. */
        const val QUIET_S = 1.0
        /** Names are looked up again after this. */
        const val NAMES_S = 60.0
        const val SLOW_MS = 10_000
    }
}
