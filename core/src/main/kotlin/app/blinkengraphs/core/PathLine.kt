package app.blinkengraphs.core

/** spec rules/path.md: this device, the Gateway, the provider and the target in one line, each in the color of its loss. */
data class PathLine(val stops: List<Stop>) {
    enum class Kind { DEVICE, GATEWAY, ISP, TARGET }

    data class Stop(val kind: Kind, val severity: Severity, val rttMs: Double? = null, val loss: Double? = null, val hop: HopRow? = null)

    companion object {
        /** [local] is whether the target is on the person's own network, so the way there needn't pass the Gateway. */
        fun of(gateway: ProbeStats?, target: ProbeStats, hops: List<HopRow>?, local: Boolean = false) = PathLine(buildList {
            add(Stop(Kind.DEVICE, Severity.OK))
            if (gateway != null) {
                // What reaches the target has passed the Gateway, so it only ignores its own pings.
                val ignoresPing = !local && (if (gateway.loss >= 1) target.loss < 0.5 else target.loss < minOf(0.05, gateway.loss / 2))
                add(Stop(Kind.GATEWAY, if (ignoresPing) Severity.OK else severity(gateway.loss), gateway.rttMs, gateway.loss.takeUnless { ignoresPing }))
            }
            ispHop(hops.orEmpty(), target.loss > 0)?.let {
                // Loss the target doesn't share is a router rate-limiting replies to traces.
                val loss = if (target.loss > 0) it.loss else 0.0
                add(Stop(Kind.ISP, severity(loss), it.p95Ms, loss, it))
            }
            add(Stop(Kind.TARGET, severity(target.loss), target.rttMs, target.loss))
        })

        fun severity(loss: Double) = if (loss >= 0.2) Severity.CRIT else if (loss > 0) Severity.WARN else Severity.OK

        /** The first Hop past the home network, or while the target loses, the first from there on that loses too. */
        private fun ispHop(hops: List<HopRow>, targetLosing: Boolean): HopRow? {
            val out = hops.dropLast(1).dropWhile { it.addr == null || IpAddress.isPrivate(it.addr) || IpAddress.isLoopback(it.addr) }
            return out.firstOrNull { targetLosing && it.addr != null && it.loss > 0 } ?: out.firstOrNull()
        }

        /** The Diagnostics choice of inputs, for an app without a target of its own (`vectors/path-inputs`). */
        fun ofDiagnostics(members: List<Pair<Role?, Pair<Probe, ProbeStats?>>>, hops: Map<Probe, List<HopRow>>): Pair<Probe, PathLine>? {
            val (probe, stats) = Role.entries.filter { it.isInternet }.firstNotNullOfOrNull { r ->
                members.firstOrNull { it.first == r && it.second.second != null }?.second
            } ?: return null
            val table = listOf(Role.TRACE_IP4, Role.TRACE_IP6).firstNotNullOfOrNull { r ->
                members.firstOrNull { it.first == r }?.let { hops[it.second.first] }?.takeIf { it.isNotEmpty() }
            }
            return probe to of(members.firstOrNull { it.first == Role.GATEWAY }?.second?.second, stats ?: return null, table)
        }
    }
}
