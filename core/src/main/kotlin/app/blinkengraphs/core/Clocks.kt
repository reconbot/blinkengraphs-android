package app.blinkengraphs.core

import kotlin.math.floor

/** spec rules/history.md, "Timing": round k starts at `start + k × interval`; one that came due while the previous ran starts when that ends, and those it missed are skipped. */
class RoundClock(start: Double, private val interval: Double) {
    private var due = start

    /** When the current round starts, in seconds. */
    var start = start
        private set

    /** The round's `at`: whole seconds, rounded down. */
    val at: Double get() = floor(start)

    fun finished(end: Double) {
        val next = due + interval
        due = if (end >= next) due + floor((end - due) / interval) * interval else next
        start = if (end >= next) end else next
    }
}

/** `[begin, end)` when nothing was measured; [end] includes the settle time after measuring resumed. */
data class Pause(val begin: Double, val end: Double) {
    companion object {
        /** Whether a Round, from its start to the end of its last Probe, falls in any Pause, so it records nothing. */
        fun cuts(start: Double, end: Double, pauses: List<Pause>) = pauses.any { start < it.end && end > it.begin }
    }
}

/** Whether the path has settled: the OS reports a working route that hasn't changed for [quietS], so the first results don't measure the switch itself. */
class PathSettle<Route : Any>(private val quietS: Double) {
    private var route: Route? = null
    private var since = 0.0

    /** Null when there is no working route. */
    fun report(route: Route?, now: Double) {
        if (route != this.route) { this.route = route; since = now }
    }

    fun ready(now: Double) = route != null && now - since >= quietS
}

/** Text a stranger wrote, such as a Hop's reverse DNS name: whoever owns the address writes it, so one that could rearrange the screen counts as none. */
object HopName {
    /** The most addresses looked up in one session: replies can come from as many as someone cares to forge. */
    const val MAX_LOOKUPS = 1024

    fun shown(name: String): String? = name.takeIf { it.isNotEmpty() && it.toByteArray().size <= 255 && it.codePoints().allMatch(::prints) && !pilesAccents(it) }

    fun prints(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
        // Format covers the bidirectional overrides and zero-width characters.
        Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
        Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> false
        else -> true
    }

    /** More accents on one letter than any language stacks, which reach over the lines above and below. */
    fun pilesAccents(text: String): Boolean {
        var marks = 0
        return text.codePoints().anyMatch { c ->
            val type = Character.getType(c).toByte()
            marks = if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) marks + 1 else 0
            marks > 4
        }
    }
}
