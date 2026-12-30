package app.blinkengraphs.core

/** A target the app comes with (spec `check-up.json`). */
data class Preset(val name: String, val ip4: String?, val ip6: String?, private val named: String?) {
    val host: String get() = named ?: ip4!!
    fun isHost(host: String) = host == this.host || host == ip6
}

/** The one host the app measures (spec rules/target.md): what the person typed, reduced to a host and, where they gave one, a port. */
data class ChosenTarget(
    /** As a Probe's URL holds it: lowercased, an IPv6 literal without brackets, or `gateway`. */
    val host: String,
    /** Null unless typed, or at its scheme's default. */
    val port: Int? = null,
    /** What the person's link used, where that isn't what a bare host gets too. */
    val web: Probe.Scheme? = null,
    private val presets: List<Preset> = emptyList(),
) {
    /** The preset whose name this has: at either of its addresses, whatever the port. */
    private val known: Preset? get() = presets.firstOrNull { it.isHost(host) }
    val isPreset: Boolean get() = port == null && web == null && presets.any { it.host == host }

    /** What the app calls it. */
    val name: String get() = known?.name ?: host

    /** What the text box holds: typed again, it gives this target. */
    val text: String
        get() {
            if (isPreset) return name
            val shown = if (port != null || web != null) Probe.bracketed(host) else host
            return (web?.takeIf { it == Probe.Scheme.HTTP || port != null }?.let { "${it.text}://" } ?: "") + shown + (port?.let { ":$it" } ?: "")
        }

    val isGateway: Boolean get() = host == Probe.GATEWAY
    val isName: Boolean get() = !isGateway && IpAddress.canonical(host) == null

    /** On the person's own network, so a fault past the router doesn't explain its silence. */
    val isLocal: Boolean
        get() = when {
            isGateway || LOCAL_ENDINGS.any(host::endsWith) -> true
            isName -> '.' !in host
            else -> IpAddress.isPrivate(host) && !IpAddress.isShared(host)
        }

    /** Its host for one IP version; null when it has none. */
    fun host(version: IpVersion): String? = when {
        isGateway -> host.takeIf { version == IpVersion.IP4 }
        isName || IpVersion.of(host) == version -> host
        version == IpVersion.IP6 -> known?.ip6
        else -> null
    }

    /** Every host it goes by, so it never stands for the internet. */
    val hosts: List<String> get() = listOfNotNull(host, known?.ip4, known?.ip6)

    companion object {
        private val LOCAL_ENDINGS = listOf(".local", ".lan", ".home.arpa")

        fun of(preset: Preset, presets: List<Preset>) = ChosenTarget(preset.host, presets = presets)

        /**
         * A hostname a lookup found. A stranger wrote it, so it is a target only where it reads as that same host:
         * not a wildcard, and not `gateway` or a preset's name, which would lead elsewhere.
         */
        fun hostname(text: String, presets: List<Preset>): ChosenTarget? =
            of(text, presets)?.takeIf { '.' in text && it.isName && it == ChosenTarget(text.lowercase().removeSuffix("."), presets = presets) }

        /** Reads a name, an address, `host:port` or any link; null when no host is in it. */
        fun of(typed: String, presets: List<Preset>): ChosenTarget? {
            val text = typed.trim()
            presets.firstOrNull { it.name.equals(text, ignoreCase = true) }?.let { return of(it, presets) }
            // A bare IPv6 address is all colons, so it is read before a port is looked for.
            IpAddress.canonical(text)?.takeIf(IpAddress::isV6)?.let { return ChosenTarget(it, presets = presets) }
            val scheme = if ("://" in text) text.substringBefore("://").lowercase() else null
            val rest = text.substringAfter("://").takeWhile { it !in "/?#" }.substringAfterLast('@').removeSuffix(".")
            // `tcp` takes a host of any form and keeps every port, so the Probe's rules decide what a host is.
            val hasPort = if (rest.startsWith("[")) !rest.endsWith("]") else ':' in rest
            val probe = Probe.of("tcp://$rest${if (hasPort) "" else ":1"}") ?: return null
            val web = Probe.Scheme.entries.firstOrNull { (it == Probe.Scheme.HTTP || it == Probe.Scheme.HTTPS) && it.text == scheme }
            val port = probe.port.takeIf { hasPort && it != web?.defaultPort }
            return ChosenTarget(probe.host, port, web.takeUnless { it == Probe.Scheme.HTTPS && port == null }, presets)
        }
    }
}

/** The targets the person typed, the last used first. Presets are listed apart from them. */
data class Recents(val typed: List<ChosenTarget> = emptyList(), private val limit: Int) {
    fun using(target: ChosenTarget) = if (target.isPreset) this else copy(typed = (listOf(target) + (typed - target)).take(limit))
    fun without(target: ChosenTarget) = copy(typed = typed - target)
    fun matching(text: String) = typed.filter { it.text.contains(text.trim(), ignoreCase = true) }
}

/** A way of reaching the target, in the order the app lists them. */
enum class Check(val text: String) { PING("ping"), WEB("web"), DNS("dns"), PORT("port") }

/** What Options sets. */
data class TargetOptions(
    val via: String = Probe.AUTO,
    val intervalMs: Int = 1000,
    /** Null for both. */
    val version: IpVersion? = null,
    val off: Set<Check> = emptySet(),
    val port: Int? = null,
)

/** The Probes one target takes, beside the Diagnostics that go on judging the network. */
class TargetPlan(val target: ChosenTarget, val options: TargetOptions, defaults: Defaults) {
    data class Item(
        val check: Check, val probe: Probe,
        /** "Ping IPv4"; the IP version only where the target is checked over both. */
        val label: String,
    )

    /** One Probe the engine runs. */
    data class Scheduled(val probe: Probe, val intervalMs: Int)

    val versions = IpVersion.entries.filter { target.host(it) != null && (options.version == null || options.version == it) }
    val items: List<Item>
    val traces: List<Probe>

    /** Diagnostics members in role order, each with the hosts that stand for it. */
    val diagnostics: List<Pair<Member, List<Probe>>>

    init {
        fun probe(scheme: Probe.Scheme, version: IpVersion, tail: String = ""): Probe? {
            val made = Probe.of("${scheme.text}://${Probe.bracketed(target.host(version) ?: return null)}$tail")
            // Without a family the router's ping is Diagnostics' own Gateway Probe, and runs once.
            return (if (target.isGateway) made else made?.over(version))?.via(options.via)
        }
        val port = target.port.takeIf { target.web == null } ?: options.port
        val web = target.web ?: Probe.Scheme.HTTPS
        items = Check.entries.filter { it !in options.off }.flatMap { check ->
            val once = check == Check.DNS || check == Check.PORT
            (if (once) versions.take(1) else versions).mapNotNull { v ->
                val (made, name) = when (check) {
                    Check.PING -> probe(Probe.Scheme.ICMP, v) to "Ping"
                    Check.WEB -> probe(web, v, target.port?.takeIf { target.web != null }?.let { ":$it" } ?: "") to web.text.uppercase()
                    Check.DNS -> probe(Probe.Scheme.DNS, v) to "DNS"
                    Check.PORT -> port?.let { probe(Probe.Scheme.TCP, v, ":$it") } to "TCP $port"
                }
                made?.let { Item(check, it, if (once || versions.size == 1) name else "$name ${v.label}") }
            }
        }
        // The router is the first hop, so a trace to it says nothing.
        traces = if (target.isGateway) emptyList() else versions.mapNotNull { probe(Probe.Scheme.TRACE, it) }
        diagnostics = defaults.members.filter { m ->
            // Only the target is traced, and both public addresses are shown whichever version is checked.
            m.enabled && !m.probe.scheme.isLocal && !m.role.isTrace &&
                (m.role.isPublic || options.version == null || m.role.version == null || m.role.version == options.version)
        }.map { m ->
            val own = m.copy(intervalMs = maxOf(m.intervalMs ?: 0, options.intervalMs))
            own to ReferenceHost.standing(m.role, m.probe, if (m.role.isInternet) defaults.referenceHosts else emptyList(), if (m.role.isInternet) target.hosts else emptyList())
                .map { it.via(options.via) }
        }
    }

    /** The Verdict still runs each second, or at the interval if that is shorter. */
    val judgeEveryMs: Int = minOf(options.intervalMs, 1000)

    /** Every Probe, once, at the shortest interval anything asks of it. */
    val schedule: List<Scheduled> =
        (diagnostics.flatMap { (m, probes) -> probes.map { Scheduled(it, m.intervalMs!!) } } +
            (items.map { it.probe } + traces).map { Scheduled(it, options.intervalMs) })
            .groupBy { it.probe }.map { (_, same) -> same.minBy { it.intervalMs } }
}
