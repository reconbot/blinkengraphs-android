package app.blinkengraphs.core

/** Why a Probe sent nothing (spec rules/probe.md, "Results"). It is no loss. */
enum class NotSent(val text: String) {
    /** The OS refused it: no permission for the local network. */
    DENIED("denied"),
    UNRESOLVED("unresolved"),
    /** No route, no Gateway, or no such adapter. */
    UNREACHABLE("unreachable"),
}

/** How the target's checks stand on one Link. */
data class TargetReading(val target: ChosenTarget, val rows: List<Row>) {
    sealed interface State {
        /** It has never answered here. It keeps trying, and counts for nothing until it does. */
        data object Waiting : State
        data class Unsent(val why: NotSent) : State
        data class Measured(val stats: ProbeStats) : State
    }

    data class Row(val item: TargetPlan.Item, val state: State) {
        val stats: ProbeStats? get() = (state as? State.Measured)?.stats
    }

    private val counted get() = rows.filter { it.stats != null }

    /** The row that speaks for the target on the Path: the first that answers, or else has answered. */
    val lead: Row? get() = counted.firstOrNull { it.stats!!.loss < 0.5 } ?: counted.firstOrNull()

    /** The target's own fault as this moment has it, the network aside. */
    val fault: Finding?
        get() {
            fun finding(severity: Severity, headline: String) = Finding(Rule.REMOTE_LOSS, FaultDomain.REMOTE, severity, headline)
            val worst = counted.maxByOrNull { it.stats!!.loss } ?: return null
            val most = worst.stats!!.loss
            if (most < 0.05) return null
            val down = counted.filter { it.stats!!.loss >= 0.5 }
            val name = target.name
            return when {
                counted.all { it.stats!!.loss >= 1 } -> finding(Severity.CRIT, "$name stopped answering")
                down.size == counted.size -> finding(Severity.CRIT, "$name is losing ${percent(most)}")
                down.isNotEmpty() -> finding(Severity.WARN, "$name stopped answering ${down.joinToString { it.item.label }}")
                else -> losingVersion?.let { finding(Severity.WARN, "${it.label} to $name is losing ${percent(most)}; ${other(it).label} is fine") }
                    ?: finding(Severity.WARN, "$name is losing ${percent(most)} of ${worst.item.label}")
            }
        }

    /** The one IP version that loses while the other is fine. Only ping and web run over both, so a loss in any other check doesn't compare them. */
    val losingVersion: IpVersion?
        get() {
            fun compares(r: Row) = r.item.check == Check.PING || r.item.check == Check.WEB
            val losing = counted.filter { it.stats!!.loss >= 0.05 }
            val version = losing.firstOrNull()?.item?.probe?.family ?: return null
            return version.takeIf { losing.all { r -> compares(r) && r.item.probe.family == it } && counted.any { r -> compares(r) && r.item.probe.family != it } }
        }

    /** Under a fault on one IP version alone: the checks can't tell whether the loss is at the target or on the way (spec rules/plain-words.md). */
    fun oneVersionNote(fault: Finding): String? {
        val bad = IpVersion.entries.firstOrNull { fault.headline.endsWith("; ${other(it).label} is fine") } ?: return null
        return "${other(bad).label} works, so you may not notice. The loss could be at ${target.name} or in your " +
            "${if (target.isLocal) "network" else "provider"}'s ${bad.label}."
    }

    companion object {
        private fun other(v: IpVersion) = if (v == IpVersion.IP4) IpVersion.IP6 else IpVersion.IP4

        /** [answered] says whether a Probe has had a reply on this Link since the app opened. */
        fun of(plan: TargetPlan, stats: (Probe) -> ProbeStats?, notSent: (Probe) -> NotSent?, answered: (Probe) -> Boolean) =
            TargetReading(plan.target, plan.items.map { item ->
                val s = stats(item.probe)
                val why = notSent(item.probe)
                Row(item, if (why != null) State.Unsent(why) else if (s != null && answered(item.probe)) State.Measured(s) else State.Waiting)
            })
    }
}

/** Puts the target beside the network's Verdict: a target's silence is its own fault only while the network is fine. */
class TargetJudge {
    sealed interface Shown {
        /** The network's Verdict is the answer. */
        data object Network : Shown
        /** The network is fine and nothing at the target has answered. */
        data object Waiting : Shown
        data object Fine : Shown
        data class Fault(val finding: Finding) : Shown
    }

    private val settler = Settler()
    private var target: ChosenTarget? = null

    /** Once per refresh. [findings] are the network's, as shown; [clock] is seconds that only move forward. */
    fun judge(reading: TargetReading, state: VerdictState, findings: List<Finding>, clock: Double, timing: SettlingTiming): Shown {
        if (target != reading.target) { settler.reset(); target = reading.target }
        if (state != VerdictState.Judged || findings.any { explains(it, reading.target) }) {
            settler.reset()
            return Shown.Network
        }
        settler.settle(clock, listOfNotNull(reading.fault), timing).firstOrNull { it.rule != null }?.let { return Shown.Fault(it) }
        return if (reading.rows.any { it.stats != null }) Shown.Fine else Shown.Waiting
    }

    /** Whether a network fault would silence the target too. */
    private fun explains(f: Finding, target: ChosenTarget) = when (f.rule) {
        Rule.OFFLINE, Rule.RESUMING, Rule.CHECKING, Rule.GATEWAY_UNREACHABLE, Rule.LAN_UNSTABLE -> true
        Rule.DNS -> target.isName
        Rule.CAPTIVE_PORTAL, Rule.IPV6_BROKEN, Rule.IPV4_BROKEN, Rule.INTERNET_UNREACHABLE, Rule.ISP_LOSS -> !target.isLocal
        else -> false
    }
}

/** The walk as a list a person reads (spec rules/network-view.md, "The Verdict's steps"). */
data class VerdictRow(val check: String, val mark: Mark, val detail: String) {
    sealed interface Mark {
        data object Passed : Mark
        /** Failing, and part of the Verdict. */
        data class Fault(val severity: Severity) : Mark
        /** Failing, but not for long enough to count. */
        data object Pending : Mark
        data object Waiting : Mark
        data object Skipped : Mark
    }

    companion object {
        /** [findings] are the network's, as shown. [stats] gives a Diagnostics member's. */
        fun list(
            walk: List<Verdict.Checked>, state: VerdictState, findings: List<Finding>, connection: String?, reading: TargetReading,
            shown: TargetJudge.Shown, references: List<String>, timing: SettlingTiming, stats: (Role) -> ProbeStats?,
        ): List<VerdictRow> {
            val showing = findings.mapNotNull { it.rule?.step }.toSet()
            fun best(keep: (Role) -> Boolean) = Role.entries.filter(keep).mapNotNull { stats(it)?.loss }.minOrNull()?.let(::percent) ?: "—"

            fun row(ids: Set<Step>, check: String, detail: String, missing: String = "No answer yet."): VerdictRow {
                val steps = walk.filter { it.step in ids }
                val fired = steps.filter { it.finding != null }
                val worst = fired.filter { it.step in showing }.minOfOrNull { it.finding!!.severity }
                return when {
                    worst != null -> VerdictRow(check, if (state.isVerdict) Mark.Fault(worst) else Mark.Waiting, detail)
                    fired.isNotEmpty() -> VerdictRow(check, Mark.Pending, "$detail It has to last ${timing.sustainS.toInt()} s to count.")
                    steps.any { it.outcome == Verdict.Outcome.PASSED } ->
                        VerdictRow(check, Mark.Passed, if (ids.any { it in showing }) "$detail The Verdict keeps it until this has passed for ${timing.holdS.toInt()} s." else detail)
                    steps.any { it.outcome == Verdict.Outcome.DECIDED } && state == VerdictState.Judged -> VerdictRow(check, Mark.Skipped, "Not checked: a step above decided it.")
                    else -> VerdictRow(check, Mark.Skipped, missing)
                }
            }

            val offline = state is VerdictState.Offline
            val dns = stats(Role.SYSTEM_DNS)
            val told = walk.firstNotNullOfOrNull { it.told }?.let(::percent)
            val ignoresPing = walk.any { it.note == Verdict.Note.GATEWAY_IGNORES_PING }
            return buildList {
                add(if (offline) VerdictRow("Connected", Mark.Fault(Severity.CRIT), "No network.") else VerdictRow("Connected", Mark.Passed, connection?.let { "$it." } ?: ""))
                if (!state.isVerdict) add(VerdictRow("Taking measurements", Mark.Waiting, "No results yet."))
                add(row(setOf(Step.GATEWAY, Step.LAN), "Router answers",
                    if (ignoresPing) "It ignores ping, but what passes through it arrives." else "${best { it == Role.GATEWAY }} lost. A fault from 5%.",
                    missing = "This connection has no router to check."))
                add(row(setOf(Step.SIGN_IN), "No sign-in page",
                    if (findings.any { it.rule == Rule.CAPTIVE_PORTAL }) "The network answers web requests with its own page." else "A test page came back unchanged."))
                add(row(setOf(Step.INTERNET, Step.ISP), "Internet works", "${told ?: best { it.isInternet }} lost. A fault from 5% past your router. ${about(references)}".trim()))
                add(row(setOf(Step.VERSIONS), "IPv4 and IPv6 both work",
                    "IPv4 ${best { it.isInternet && it.version == IpVersion.IP4 }} lost, IPv6 ${best { it.isInternet && it.version == IpVersion.IP6 }} lost. A fault from 50% on one.",
                    missing = "Only one of them has answered."))
                add(row(setOf(Step.PING), "Ping isn't blocked", "Ping ${best { it.isIcmp }} lost, HTTPS ${best { it.isInternet && !it.isIcmp }} lost.",
                    missing = "Needs an answer to ping and to HTTPS."))
                add(row(setOf(Step.DNS), "Your DNS server answers",
                    "${dns?.let { percent(it.loss) } ?: "—"} lost${dns?.rttMs?.let { ", ${Rtt.display(it)} ms" } ?: ""}. A fault from 30%, or over 250 ms."))
                add(target(reading, shown))
            }
        }

        private fun target(reading: TargetReading, shown: TargetJudge.Shown): VerdictRow {
            val counted = reading.rows.mapNotNull { r -> r.stats?.let { "${r.item.label} ${percent(it.loss)}" } }
            val detail = if (counted.isEmpty()) "No check has answered yet." else "Lost: ${counted.joinToString()}."
            val check = "${reading.target.name} answers"
            return when (shown) {
                TargetJudge.Shown.Network -> VerdictRow(check, Mark.Skipped, "Not judged: the network comes first. $detail")
                TargetJudge.Shown.Waiting -> VerdictRow(check, Mark.Waiting, detail)
                TargetJudge.Shown.Fine -> VerdictRow(check, Mark.Passed, detail)
                is TargetJudge.Shown.Fault -> VerdictRow(check, Mark.Fault(shown.finding.severity), detail)
            }
        }

        private fun about(references: List<String>) = when (references.size) {
            0 -> ""
            1 -> "Checked with ${references[0]}, not your target."
            else -> "Checked with ${references.dropLast(1).joinToString()} and ${references.last()}, not your target; one answering is enough."
        }
    }
}
