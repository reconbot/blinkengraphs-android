package app.blinkengraphs.core

/** How long a rule fires before its Finding shows, and how long it stays after the rule stops. */
data class SettlingTiming(val sustainS: Double, val holdS: Double)

/** Turns each run of the rules into the Verdict shown, so a blip doesn't change it (spec rules/verdict.md, "Settling"). */
class Settler {
    private class Track(
        /** When its unbroken run began; null once a run of the rules left it out. */
        var start: Double?,
        var last: Double,
        var finding: Finding,
        var shown: Boolean = false,
    )

    private val tracks = sortedMapOf<Rule, Track>()

    fun reset() = tracks.clear()

    /** Ends the network and DNS rules' runs alone: the network they judged is gone. */
    fun resetNetwork() { tracks.keys.removeAll { !it.isLocal } }

    /** [at] is seconds on a clock that only moves forward. */
    fun settle(at: Double, findings: List<Finding>, timing: SettlingTiming): List<Finding> {
        val firing = findings.mapNotNull { f -> f.rule?.let { it to f } }.toMap()
        for ((rule, t) in tracks) if (rule !in firing) t.start = null
        for ((rule, f) in firing) {
            val t = tracks.getOrPut(rule) { Track(at, at, f) }
            val start = t.start ?: at
            t.start = start
            t.last = at
            t.finding = f
            // A sign-in page is a state of the network, not a rate one lost Round can push past a threshold.
            t.shown = t.shown || rule == Rule.CAPTIVE_PORTAL || at - start >= timing.sustainS
        }
        tracks.entries.removeAll { (rule, t) -> rule !in firing && !(t.shown && at - t.last < timing.holdS) }
        // A held blocker yields once a rule it stops fires: that network is back.
        tracks.keys.removeAll { rule -> rule !in firing && rule.stops.any { it in firing } }
        // A blocker showing and firing drops what the rules it stops still hold.
        val stopped = tracks.filter { it.value.shown && it.key in firing }.flatMap { it.key.stops }.toSet()
        tracks.keys.removeAll { it in stopped && it !in firing }
        return Verdict.ranked(tracks.values.filter { it.shown }.map { it.finding })
    }
}

/** The one state the Verdict is in (spec rules/verdict-state.md). Only [Judged] can say "All clear". */
sealed interface VerdictState {
    data object Off : VerdictState
    data object Paused : VerdictState
    data class Offline(val headline: String) : VerdictState
    data object Checking : VerdictState
    data object Judged : VerdictState

    /** Whether it says something about the network. The rest take no severity color. */
    val isVerdict: Boolean get() = this is Offline || this == Judged

    /** The state's own Finding, shown above the rules'. */
    val finding: Finding?
        get() = when (this) {
            Off, Judged -> null
            Paused -> Finding(Rule.RESUMING, FaultDomain.PAUSED, Severity.OK, "Taking measurements")
            Checking -> Finding(Rule.CHECKING, FaultDomain.CHECKING, Severity.OK, "Taking measurements")
            is Offline -> Finding(Rule.OFFLINE, FaultDomain.OFFLINE, Severity.CRIT, headline)
        }
}

class VerdictMachine {
    data class Input(
        val diagnosticsOn: Boolean = true,
        val paused: Boolean = false,
        /** The Offline headline, when there is no path or no `via` adapter. */
        val offline: String? = null,
        val link: String,
        /** A Gateway or Internet member has a result from this Link since the last Pause, Link change or lost path. */
        val evidence: Boolean,
        val firing: List<Finding>,
    )

    var state: VerdictState = VerdictState.Paused
        private set
    private var link: String? = null
    private val settler = Settler()

    /** The Verdict shown: empty in `Off`, never otherwise. */
    fun run(at: Double, input: Input, timing: SettlingTiming): List<Finding> {
        enter(input)
        link = input.link
        when (state) {
            VerdictState.Off, VerdictState.Paused -> return listOfNotNull(state.finding)
            is VerdictState.Offline -> return shown(settler.settle(at, input.firing.filter { it.isLocal }, timing))
            else -> {
                val firing = if (input.evidence) input.firing else input.firing.filter { it.isLocal }
                val settled = settler.settle(at, firing, timing)
                val pending = firing.any { !it.isLocal } && settled.all { it.isLocal }
                if (input.evidence && !pending) state = VerdictState.Judged
                return shown(settled)
            }
        }
    }

    private fun enter(input: Input) {
        when {
            !input.diagnosticsOn -> { state = VerdictState.Off; settler.reset() }
            input.paused -> { state = VerdictState.Paused; settler.reset() }
            input.offline != null -> { state = VerdictState.Offline(input.offline); settler.resetNetwork() }
            state != VerdictState.Checking && state != VerdictState.Judged -> state = VerdictState.Checking
            input.link != link || (state == VerdictState.Judged && !input.evidence) -> { state = VerdictState.Checking; settler.resetNetwork() }
        }
    }

    private fun shown(settled: List<Finding>): List<Finding> {
        val own = state.finding ?: return settled
        return Verdict.ranked(listOf(own) + settled.filter { it.rule != null })
    }
}
