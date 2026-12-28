package app.blinkengraphs.lookups

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Which servers may send mail as a domain (RFC 7208, spec rules/email.md, "SPF"). */
data class Spf(
    val record: String? = null,
    /** The domains it includes, in order, at the top level only: these are the services in use. */
    val includes: List<String> = emptyList(),
    /** Terms that make the receiver ask DNS, its includes' own counted. */
    val lookups: Int = 0,
    /** What becomes of every other sender; null when the record doesn't say, which means neutral. */
    val rest: Rest? = null,
    val problems: List<Problem> = emptyList(),
) {
    enum class Rest { FAIL, SOFT_FAIL, NEUTRAL, PASS }

    sealed interface Problem {
        /** Receivers then treat the domain as having a broken record (section 4.5). */
        data object SeveralRecords : Problem
        /** A term outside the grammar voids the whole record (section 4.6). [domain] is whose record. */
        data class Syntax(val term: String, val domain: String) : Problem
        /** Section 4.6.4: past ten, receivers stop and return an error. */
        data object TooManyLookups : Problem
        /** Section 4.6.4: so do more than two that find nothing. */
        data class TooManyVoidLookups(val names: List<String>) : Problem
        /** Section 4.6.4: so does an `mx` term that leads to more than ten servers. */
        data class TooManyMailServers(val name: String) : Problem
        data class Broken(val name: String) : Problem
        data class Unanswered(val name: String) : Problem
        /** Section 5.5: "SHOULD NOT be published". */
        data object UsesPtr : Problem
        /** Section 5.1: ignored, so a server listed there isn't allowed. A redirect beside `all` is ignored wherever it stands (section 6.1). */
        data class Ignored(val terms: List<String>) : Problem
        data class Repeated(val name: String) : Problem
        /** The SPF record type, which section 3.1 retired. */
        data object OldType : Problem

        /** Receivers get an error instead of an answer, so the record protects nothing. */
        val isFatal: Boolean
            get() = when (this) {
                SeveralRecords, is Syntax, TooManyLookups, is TooManyVoidLookups, is TooManyMailServers, is Broken -> true
                is Unanswered, UsesPtr, is Ignored, is Repeated, OldType -> false
            }

        /** In plain words. [domain] is the one looked up. */
        fun explained(domain: String): String = when (this) {
            SeveralRecords -> "$domain has more than one SPF record, so receivers use none"
            is Syntax -> "${term.printable(100, 1)} in ${if (this.domain == hostName(domain)) "the record" else "${this.domain}'s record"} isn't valid, so receivers reject all of it"
            TooManyLookups -> "It needs more than $LOOKUP_LIMIT DNS lookups, where receivers stop"
            is TooManyVoidLookups -> "${names.toSortedSet().joinToString()} lead nowhere, and receivers allow only $VOID_LIMIT such lookups"
            is TooManyMailServers -> "$name has more than $MAIL_SERVER_LIMIT mail servers, where receivers stop"
            is Broken -> "It includes $name, which has no usable SPF record"
            is Unanswered -> "The lookup for $name went unanswered"
            UsesPtr -> "It uses ptr, which the standard says not to: it is slow, and some receivers skip it"
            is Ignored -> "Receivers skip ${terms.joinToString(" ").printable(200, 1)}, because the record has an all"
            is Repeated -> "$name is included twice, which wastes a lookup"
            OldType -> "There is also a record of the old SPF type, which receivers no longer read"
        }
    }

    private class Walk(private val ask: Ask) {
        val includes = mutableListOf<String>()
        val problems = mutableListOf<Problem>()
        val voids = mutableListOf<String>()
        var lookups = 0
        var rest: Rest? = null

        /** [top]: its `all` decides for the domain, as a redirect's does too. [own]: the domain's owner wrote it. */
        suspend fun walk(record: String, domain: String, seen: Set<String>, top: Boolean, own: Boolean) {
            val terms = parse(record, domain) ?: return
            val all = terms.indexOfFirst { it.second is SpfTerm.All }
            if (own) advise(terms, all)
            // Said before the lookups, which may stop short of it.
            if ((top || rest == null) && all >= 0) rest = (terms[all].second as SpfTerm.All).sign
            for ((_, term) in terms) {
                when (term) {
                    // Nothing after it is ever read.
                    is SpfTerm.All -> return
                    // A redirect is read last, wherever it stands, and only where the record has no `all` (section 6.1).
                    is SpfTerm.Ip, SpfTerm.Explanation, SpfTerm.UnknownModifier, is SpfTerm.Redirect -> continue
                    is SpfTerm.Include -> {
                        if (!count()) return
                        if (own) includes += term.name
                        follow(term.name, seen, redirect = false)
                    }
                    is SpfTerm.A -> { if (!count()) return; look(term.name ?: domain, RecordType.A, RecordType.AAAA) }
                    is SpfTerm.Exists -> { if (!count()) return; look(term.name, RecordType.A) }
                    is SpfTerm.Mx -> {
                        if (!count()) return
                        if (look(term.name ?: domain, RecordType.MX) > MAIL_SERVER_LIMIT) problems += Problem.TooManyMailServers(term.name ?: domain)
                    }
                    is SpfTerm.Ptr -> if (!count()) return
                }
                if (Problem.TooManyLookups in problems) return
            }
            for ((_, term) in terms) if (term is SpfTerm.Redirect) { if (!count()) return; follow(term.name, seen, redirect = true) }
        }

        private fun parse(record: String, domain: String): List<Pair<String, SpfTerm>>? {
            val once = mutableSetOf<String>()
            return record.split(' ').filter { it.isNotEmpty() }.drop(1).map { text ->
                val term = SpfTerm.of(text)
                // Each may appear once (section 6).
                val modifier = when (term) { is SpfTerm.Redirect -> "redirect"; SpfTerm.Explanation -> "exp"; else -> null }
                if (term == null || (modifier != null && !once.add(modifier))) {
                    problems += Problem.Syntax(text, domain)
                    return null
                }
                text to term
            }
        }

        /** What works, but not as its author may think. */
        private fun advise(terms: List<Pair<String, SpfTerm>>, all: Int) {
            if (terms.any { it.second is SpfTerm.Ptr }) problems += Problem.UsesPtr
            if (all >= 0) {
                val ignored = terms.filterIndexed { i, (_, t) -> t is SpfTerm.Redirect || (i > all && t != SpfTerm.Explanation && t != SpfTerm.UnknownModifier) }
                if (ignored.isNotEmpty()) problems += Problem.Ignored(ignored.map { it.first })
            }
            val names = terms.mapNotNull { (it.second as? SpfTerm.Include)?.name }
            names.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.sortedBy { n -> names.withIndex().filter { it.value == n }[1].index }
                .forEach { problems += Problem.Repeated(it) }
        }

        private fun count(): Boolean {
            if (++lookups > LOOKUP_LIMIT) problems += Problem.TooManyLookups
            return lookups <= LOOKUP_LIMIT
        }

        /** Notes a name that leads nowhere, and returns how many records it has. A receiver asks for one IP version, the sender's, so a name with either kind counts as found. */
        private suspend fun look(name: String, vararg types: RecordType): Int {
            // A macro stands for the sender's address, which only a receiver has.
            if ('%' in name) return 0
            for (type in types) {
                val answer = ask(name, type)
                if (answer == DnsAnswer.Failed) { problems += Problem.Unanswered(name); return 0 }
                answer.records.count { it.type == type }.let { if (it > 0) return it }
            }
            voids += name
            return 0
        }

        private suspend fun follow(name: String, seen: Set<String>, redirect: Boolean) {
            if ('%' in name) return
            if (name in seen) { problems += Problem.Broken(name); return }
            val answer = ask(name, RecordType.TXT)
            if (answer == DnsAnswer.Failed) { problems += Problem.Unanswered(name); return }
            val record = answer.texts.filter(::isSpf).singleOrNull() ?: run { problems += Problem.Broken(name); return }
            // An include's own `all` decides nothing for the domain; a redirect's does.
            val mine = rest
            walk(record, name, seen + name, top = redirect, own = false)
            if (!redirect) rest = mine
        }
    }

    companion object {
        const val LOOKUP_LIMIT = 10
        const val VOID_LIMIT = 2
        const val MAIL_SERVER_LIMIT = 10

        internal fun isSpf(text: String) = text.lowercase().let { it == "v=spf1" || it.startsWith("v=spf1 ") }

        /** Null when the question itself went unanswered. */
        suspend fun read(domain: String, ask: Ask): Spf? = coroutineScope {
            val old = async { ask(domain, RecordType.SPF) }
            val answer = ask(domain, RecordType.TXT)
            if (answer == DnsAnswer.Failed) { old.cancel(); return@coroutineScope null }
            val records = answer.texts.filter(::isSpf)
            val walk = Walk(ask)
            if (records.size > 1) walk.problems += Problem.SeveralRecords
            if (records.size == 1) walk.walk(records[0], hostName(domain), setOf(hostName(domain)), top = true, own = true)
            if (walk.voids.size > VOID_LIMIT) walk.problems += Problem.TooManyVoidLookups(walk.voids)
            if (old.await().records.any { it.type == RecordType.SPF }) walk.problems += Problem.OldType
            Spf(records.firstOrNull(), walk.includes, walk.lookups, walk.rest, walk.problems)
        }
    }
}

/** Every server a domain's SPF record lets send, its includes followed. [Spf] stops where a receiver does; this goes on, to show what the owner meant to allow. */
data class SpfSenders(
    /** The domain's own first, then what it includes, then what those do. */
    val sources: List<Source>,
    /** Some of it was left out, for size. */
    val isCut: Boolean,
) {
    sealed interface Who {
        /** Addresses or blocks; [host] where the record names a server instead. */
        data class Addresses(val list: List<String>, val host: String?) : Who
        /** A term only a receiver can judge, as the record has it: it depends on the sender. */
        data class Rule(val text: String) : Who
        data object Everyone : Who
        data class NoAddress(val host: String) : Who
        data class Unanswered(val host: String) : Who
        data class NotAsked(val host: String) : Who
    }

    /** [allowed] is false where the term, or the include that led to it, has a sign other than `+`. */
    data class Sender(val who: Who, val allowed: Boolean)

    /** One SPF record on the way. [via] is the record that includes it; null for the domain's own. */
    data class Source(val name: String, val via: String?, val outcome: Outcome, val senders: List<Sender> = emptyList()) {
        /** `UNUSABLE`: none, several, or one that breaks the grammar. */
        enum class Outcome { READ, UNUSABLE, UNANSWERED, NOT_ASKED }

        /** What the record allows, as text: its addresses together on the first line, then a line for each server or rule. */
        val lines: List<String>
            get() {
                when (outcome) {
                    Outcome.UNUSABLE -> return listOf("No usable SPF record")
                    Outcome.UNANSWERED -> return listOf("The lookup went unanswered")
                    Outcome.NOT_ASKED -> return listOf("Not looked up, nor the rest: ${Checks.limit("spf_names")} names is this app's limit")
                    Outcome.READ -> {}
                }
                fun not(allowed: Boolean) = if (allowed) "" else "Not allowed: "
                val (bare, others) = senders.partition { (it.who as? Who.Addresses)?.host == null && it.who is Who.Addresses }
                // Sixty of the longest blocks fit what a row draws; copying gives them all.
                val plain = listOf(true, false).mapNotNull { ok ->
                    bare.filter { it.allowed == ok }.flatMap { (it.who as Who.Addresses).list }.takeIf { it.isNotEmpty() }?.let { not(ok) + it.listed(60) }
                }
                return (plain + others.map { (who, allowed) ->
                    not(allowed) + when (who) {
                        is Who.Addresses -> "${who.host}: ${who.list.joinToString()}"
                        is Who.Rule -> "${who.text.printable(300, 1)} (depends on the sender)"
                        Who.Everyone -> "Everyone"
                        is Who.NoAddress -> "${who.host}: no address"
                        is Who.Unanswered -> "${who.host}: no answer"
                        is Who.NotAsked -> "${who.host}: not looked up"
                    }
                }).ifEmpty { listOf("No servers of its own") }
            }
    }

    /** Every address and block that may send, once each. */
    val addresses: List<String> get() = sources.flatMap { it.senders }.filter { it.allowed }.flatMap { (it.who as? Who.Addresses)?.list.orEmpty() }.distinct()
    val letsEveryoneSend: Boolean get() = sources.any { s -> s.senders.any { it.allowed && it.who == Who.Everyone } }

    /** A term, before the servers it names are looked up. */
    private class Draft(val text: String, val term: SpfTerm, val allowed: Boolean)

    private class Search(private val ask: Ask) {
        var names = Checks.limit("spf_names")
        var isCut = false

        suspend fun read(domain: String, record: String): SpfSenders {
            val perRecord = Checks.limit("spf_senders_per_record")
            val seen = mutableSetOf(domain)
            val found = mutableListOf<Pair<Source, List<Draft>>>()
            var last: Source? = null
            var level = listOf(Source(domain, null, Source.Outcome.READ) to true)
            var answers: List<DnsAnswer> = listOf(DnsAnswer.Records(listOf(Record(domain, RecordType.TXT, 0, Record.Value.Text(record)))))
            while (level.isNotEmpty()) {
                val next = mutableListOf<Pair<Source, Boolean>>()
                for ((entry, answer) in level.zip(answers)) {
                    val (source, allowed) = entry
                    val terms = answer.texts.filter(Spf::isSpf).singleOrNull()?.let(::reached)
                    if (terms == null) {
                        found += source.copy(outcome = if (answer == DnsAnswer.Failed) Source.Outcome.UNANSWERED else Source.Outcome.UNUSABLE) to emptyList()
                        continue
                    }
                    val drafts = mutableListOf<Draft>()
                    for ((text, term) in terms) {
                        val passes = allowed && SpfTerm.sign(text) == Spf.Rest.PASS
                        val name = when (term) { is SpfTerm.Include -> term.name; is SpfTerm.Redirect -> term.name; else -> null }
                        when {
                            term == SpfTerm.Explanation || term == SpfTerm.UnknownModifier || (term is SpfTerm.All && term.sign != Spf.Rest.PASS) -> {}
                            // A macro stands for the sender, which only a receiver has.
                            name == null || '%' in name -> drafts += Draft(text, term, passes)
                            !seen.add(name) -> {}
                            names <= 0 -> {
                                // The first of them says so for all.
                                last = last ?: Source(name, source.name, Source.Outcome.NOT_ASKED)
                                isCut = true
                            }
                            else -> { names--; next += Source(name, source.name, Source.Outcome.READ) to passes }
                        }
                    }
                    if (drafts.size > perRecord) isCut = true
                    found += source to drafts.take(perRecord)
                }
                level = next
                answers = each(level.map { it.first.name }) { ask(it, RecordType.TXT) }
            }
            return SpfSenders(resolve(found) + listOfNotNull(last), isCut)
        }

        /** The terms a receiver would reach, or null where one breaks the grammar. */
        private fun reached(record: String): List<Pair<String, SpfTerm>>? {
            val terms = SpfTerm.all(record) ?: return null
            val all = terms.indexOfFirst { it.second is SpfTerm.All }
            val (redirects, rest) = (if (all < 0) terms else terms.take(all + 1)).partition { it.second is SpfTerm.Redirect }
            // Read last, wherever it stands (section 6.1).
            return if (all < 0) rest + redirects else rest
        }

        /** As many as the limit leaves room for, once each. */
        private fun take(wanted: List<String>): List<String> {
            val all = wanted.filter { '%' !in it }.distinct()
            val taken = all.take(names)
            if (taken.size < all.size) isCut = true
            names -= taken.size
            return taken
        }

        private suspend fun resolve(found: List<Pair<Source, List<Draft>>>): List<Source> {
            fun host(d: Draft, own: String) = when (d.term) { is SpfTerm.A -> d.term.name ?: own; is SpfTerm.Mx -> d.term.name ?: own; else -> null }
            val all = found.flatMap { (source, drafts) -> drafts.map { it to host(it, source.name) } }
            val mailNames = take(all.filter { it.first.term is SpfTerm.Mx }.map { it.second!! })
            val mail = mailNames.zip(each(mailNames) { ask(it, RecordType.MX) }).toMap()
            fun servers(name: String) = mail[name]?.records.orEmpty().mapNotNull { (it.value as? Record.Value.Mail)?.let { m -> hostName(m.host) } }.take(Spf.MAIL_SERVER_LIMIT)
            val hosts = take(all.flatMap { (d, name) -> when (d.term) { is SpfTerm.A -> listOf(name!!); is SpfTerm.Mx -> servers(name!!); else -> emptyList() } })
            val addresses = hosts.zip(each(hosts) { host -> each(listOf(RecordType.A, RecordType.AAAA)) { ask(host, it) } }).toMap()

            fun who(host: String, lengths: SpfTerm.Lengths): Who {
                val (four, six) = addresses[host] ?: return Who.NotAsked(host)
                fun list(answer: DnsAnswer, type: RecordType, length: String?) = answer.records.filter { it.type == type }
                    .mapNotNull { (it.value as? Record.Value.Address)?.address?.let { a -> if (length == null) a else "$a/$length" } }
                val list = list(four, RecordType.A, lengths.four) + list(six, RecordType.AAAA, lengths.six)
                val most = Checks.limit("spf_addresses_per_host")
                if (list.size > most) isCut = true
                return if (list.isNotEmpty()) Who.Addresses(list.take(most), host)
                else if (four == DnsAnswer.Failed || six == DnsAnswer.Failed) Who.Unanswered(host) else Who.NoAddress(host)
            }
            return found.map { (source, drafts) ->
                source.copy(senders = drafts.flatMap { d ->
                    val name = host(d, source.name)
                    val term = d.term
                    when {
                        term is SpfTerm.Ip -> listOf(Who.Addresses(listOf(term.network), null))
                        term is SpfTerm.All -> listOf(Who.Everyone)
                        name == null || '%' in name -> listOf(Who.Rule(d.text))
                        term is SpfTerm.A -> listOf(who(name, term.lengths))
                        mail[name] == null -> listOf(Who.NotAsked(name))
                        mail[name] == DnsAnswer.Failed -> listOf(Who.Unanswered(name))
                        else -> servers(name).map { who(it, (term as SpfTerm.Mx).lengths) }.ifEmpty { listOf(Who.NoAddress(name)) }
                    }.map { Sender(it, d.allowed) }
                })
            }
        }
    }

    companion object {
        /** [record] is the domain's own, as [Spf.read] found it. */
        suspend fun read(domain: String, record: String, ask: Ask): SpfSenders = Search(ask).read(hostName(domain), record)
    }
}

/** [body] of every item at once, in the items' order. */
internal suspend fun <T, R> each(items: List<T>, body: suspend (T) -> R): List<R> = coroutineScope { items.map { async { body(it) } }.awaitAll() }
