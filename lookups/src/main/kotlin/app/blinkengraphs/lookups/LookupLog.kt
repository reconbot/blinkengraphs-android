package app.blinkengraphs.lookups

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asContextElement

/** Every request the lookups send and what came back, for the debug report. In memory only, and only the newest [most]. */
class LookupLog(private val most: Int = 800) {
    /** What a lookup is for: the view that shows it, and the host typed. */
    data class Scope(val view: String, val host: String)

    private class Entry(val scope: Scope, val at: Instant, val request: String) {
        var reply: String? = null
        var tookMs = 0L
    }

    /** A request whose reply is still to come. */
    interface Sent {
        /** The first counts. */
        fun reply(text: String)
    }

    private inner class Waiting(private val entry: Entry) : Sent {
        private val start = System.nanoTime()

        override fun reply(text: String) {
            val kept = text.printable(MOST_TEXT, lines = 200)
            synchronized(entries) {
                if (entry.reply == null) { entry.reply = kept; entry.tookMs = (System.nanoTime() - start) / 1_000_000 }
            }
        }
    }

    private val entries = ArrayDeque<Entry>()

    /** Null outside a view's lookups, where nothing is kept. */
    fun send(request: () -> String, at: Instant = Instant.now()): Sent? {
        val entry = Entry(current.get() ?: return null, at, request().printable(MOST_TEXT))
        synchronized(entries) { entries += entry; if (entries.size > most) entries.removeFirst() }
        return Waiting(entry)
    }

    /** Logs [request] and then what [work] gave, as [shown] writes it, or how it failed. */
    inline fun <T> log(noinline request: () -> String, shown: (T) -> String, work: () -> T): T {
        val sent = send(request)
        return try { work().also { if (sent != null) sent.reply(shown(it)) } } catch (e: Exception) { sent?.reply(failure(e)); throw e }
    }

    /** The requests about [host], oldest first. [replies]: whether to say what came back, which can hold anything. Past [limit] characters the oldest go. */
    fun text(host: String, replies: Boolean, limit: Int = Int.MAX_VALUE): String {
        val blocks = synchronized(entries) {
            entries.filter { it.scope.host == host }.map { e ->
                buildList {
                    add("${e.at.truncatedTo(ChronoUnit.SECONDS)}  ${e.scope.view}")
                    addAll(e.request.indented("  > "))
                    val reply = e.reply
                    if (reply == null) add("  < still waiting") else {
                        add("  < after ${e.tookMs} ms" + if (replies) "" else ", left out")
                        if (replies) addAll(reply.indented("    "))
                    }
                }.joinToString("\n")
            }
        }
        if (blocks.isEmpty()) return "  none"
        var size = 0
        val kept = blocks.takeLastWhile { size += it.length + 2; size <= limit }
        return (listOfNotNull("  ${blocks.size - kept.size} earlier left out".takeIf { kept.size < blocks.size }) + kept).joinToString("\n\n")
    }

    /** Every line, so a reply can't pass for a part of the report. */
    private fun String.indented(indent: String) = split('\n').map { indent + it }

    companion object {
        val shared = LookupLog()

        /** Code points kept of one request or reply. A registry's reply about a domain is some 3,000. */
        const val MOST_TEXT = 4096

        private val current = ThreadLocal<Scope?>()

        /** For the coroutine that makes a view's lookups: every coroutine it starts has it too. */
        fun about(view: String, host: String): CoroutineContext = current.asContextElement(Scope(view, host))

        fun failure(e: Exception) = if (e is CancellationException) "Stopped" else "Failed: ${generateSequence<Throwable>(e) { it.cause }.take(4).joinToString("\n") { "$it" }}"
    }
}

val DnsReply.logged: String
    get() = listOfNotNull("code $code", "authoritative".takeIf { authoritative }, "signatures hold".takeIf { authentic }, "truncated".takeIf { truncated }).joinToString() + "\n" +
        if (answers.isEmpty()) "no records" else answers.take(100).joinToString("\n") { "${it.name} ${it.type} ${it.value.shown} (ttl ${it.ttl})" }

val WebReply.logged: String
    get() = buildList {
        add("HTTP $status")
        headers.toSortedMap().forEach { (name, value) -> add("$name: $value") }
        val whole = body
        if (whole.isEmpty()) return@buildList
        add(""); add("${whole.size} bytes" + if (isCut) ", cut" else "")
        // More than is kept, since control characters go.
        val start = whole.copyOf(minOf(whole.size, LookupLog.MOST_TEXT * 4)).decodeToString()
        // A picture or an archive; a page in an old encoding has only a few of these.
        if ('\u0000' !in start && start.count { it == '\uFFFD' } * 20 < start.length) add(start)
    }.joinToString("\n")
