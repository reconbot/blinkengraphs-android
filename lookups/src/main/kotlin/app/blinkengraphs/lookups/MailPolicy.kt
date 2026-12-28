package app.blinkengraphs.lookups

import java.security.SecureRandom

/** What a domain asks receivers to do with mail that fails SPF and DKIM (RFC 9989, which replaced RFC 7489 in May 2026). */
data class Dmarc(
    val record: String,
    /** Where the record was found: the domain, or one above it. */
    val from: String,
    /** What applies to the domain asked about. */
    val policy: Policy,
    /** `t=y`: the domain asks receivers not to enforce the policy fully yet. */
    val testing: Boolean,
    /** Somebody gets the reports. */
    val reports: Boolean,
) {
    enum class Policy { NONE, QUARANTINE, REJECT }

    sealed interface Reading {
        data class Found(val dmarc: Dmarc) : Reading
        data object Missing : Reading
        /** Two records at one name are all discarded (section 4.10). */
        data class Several(val at: String) : Reading
        data object Unanswered : Reading
    }

    companion object {
        suspend fun read(name: String, ask: Ask): Reading {
            val domain = hostName(name)
            val found = mutableListOf<Triple<String, String, String?>>()
            var several: String? = null
            for (at in treeWalk(domain)) {
                val answer = ask("_dmarc.$at", RecordType.TXT)
                // A record nearer the domain could be the one that failed to answer.
                if (answer == DnsAnswer.Failed) return Reading.Unanswered
                val records = answer.texts.filter { isRecord(it, "DMARC1") }
                if (records.size > 1) several = several ?: at
                val record = records.singleOrNull() ?: continue
                if (at == domain) return Reading.Found(of(record, at, inherited = false))
                val psd = tags(record)["psd"]?.lowercase()
                found += Triple(at, record, psd)
                if (psd == "y" || psd == "n") break
            }
            // The Organizational Domain's record, else its public suffix's (sections 4.10.1, 4.10.2).
            val last = found.lastOrNull() ?: return several?.let { Reading.Several(it) } ?: Reading.Missing
            val below = found.getOrNull(found.size - 2)?.takeIf { last.third == "y" && it.first.count { c -> c == '.' } == last.first.count { c -> c == '.' } + 1 }
            val chosen = below ?: last
            return Reading.Found(of(chosen.second, chosen.first, inherited = true))
        }

        /** The names asked, longest first: at most eight (section 4.10). */
        fun treeWalk(domain: String): List<String> {
            val labels = domain.split('.').filter { it.isNotEmpty() }
            val above = if (labels.size > 8) labels.takeLast(7) else labels.drop(1)
            return listOf(domain) + above.indices.map { above.drop(it).joinToString(".") }
        }

        private fun of(record: String, from: String, inherited: Boolean): Dmarc {
            val tags = tags(record)
            fun policy(name: String) = tags[name]?.let { v -> Policy.entries.firstOrNull { it.name.lowercase() == v.lowercase() } }
            return Dmarc(
                record, from,
                // Without a valid `p` it counts as `none` (section 4.7).
                (if (inherited) policy("sp") else null) ?: policy("p") ?: Policy.NONE,
                tags["t"]?.lowercase() == "y", tags.any { it.first == "rua" && it.second.isNotEmpty() },
            )
        }
    }
}

/** A key a domain signs mail with (RFC 6376). It is found only by its selector, a name the sender made up, so finding none proves nothing. */
data class DkimKey(
    val selector: String,
    /** An empty `p` takes the key out of use (section 3.6.1). */
    val revoked: Boolean,
    val testing: Boolean,
) {
    companion object {
        fun isSelector(text: String) = text.split('.').all { l -> l.length in 1..63 && l.all { it.isAsciiLetter() || it.isAsciiDigit() || it == '-' || it == '_' } }

        /** Null when nothing was answered at all. [nonsense] is a selector nobody has: a domain that answers it answers every name, and those answers aren't keys. */
        suspend fun find(domain: String, selectors: List<String> = Checks.dkimSelectors, nonsense: String = nonsense(), ask: Ask): List<DkimKey>? {
            val answers = each(listOf(nonsense) + selectors) { ask("$it._domainkey.$domain", RecordType.TXT) }
            val found = answers.drop(1)
            if (found.all { it == DnsAnswer.Failed }) return null
            val wildcard = answers[0].texts.toSet()
            return selectors.zip(found).mapNotNull { (selector, answer) -> answer.texts.filter { it !in wildcard }.firstNotNullOfOrNull { of(selector, it) } }
        }

        private fun nonsense() = "x" + ByteArray(8).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

        private fun of(selector: String, record: String): DkimKey? {
            val tags = tags(record)
            // `v` may be left out.
            if ((tags["v"] ?: "DKIM1") != "DKIM1") return null
            return DkimKey(selector, (tags["p"] ?: return null).isEmpty(), "y" in tags["t"].orEmpty().split(':'))
        }
    }
}

/** Why a file at an `https` address couldn't be used. */
sealed interface FetchFailure {
    data object Unreachable : FetchFailure
    data object BadCertificate : FetchFailure
    /** Redirects aren't followed where the standard forbids it, so they land here too. */
    data class Status(val code: Int) : FetchFailure
    data object Invalid : FetchFailure

    /** To follow what was fetched. */
    val explained: String
        get() = when (this) {
            Unreachable -> "couldn't be fetched"
            BadCertificate -> "is on a server whose own certificate isn't trusted"
            is Status -> "couldn't be fetched: the server answered $code"
            Invalid -> "isn't a file of the right kind"
        }
}

sealed interface Fetched {
    class Data(val bytes: ByteArray) : Fetched
    data class Failed(val why: FetchFailure) : Fetched
}
typealias Fetch = suspend (url: String) -> Fetched

/** A domain's demand that mail to it be encrypted (MTA-STS, RFC 8461). */
data class MtaSts(
    val mode: Mode,
    /** Mail server names, `*.` standing for one label. */
    val servers: List<String>,
    /** The domain's mail servers the policy leaves out. Senders that enforce it skip them. */
    val missing: List<String>,
) {
    enum class Mode { ENFORCE, TESTING, NONE }

    sealed interface Reading {
        data class Found(val policy: MtaSts) : Reading
        data object None : Reading
        /** The DNS record breaks section 3.1, or there are two; senders act as if there were none. */
        data object BadRecord : Reading
        /** The record is there, but its policy can't be used. */
        data class NoPolicy(val why: FetchFailure) : Reading
        data object Unanswered : Reading
    }

    companion object {
        private val id = Regex("[A-Za-z0-9]{1,32}")

        /** Where the policy of a domain is, always. */
        fun url(domain: String) = "https://mta-sts.$domain/.well-known/mta-sts.txt"

        /** [mail] are the domain's mail servers. */
        suspend fun read(domain: String, mail: List<String>, ask: Ask, fetch: Fetch): Reading {
            val answer = ask("_mta-sts.$domain", RecordType.TXT)
            if (answer == DnsAnswer.Failed) return Reading.Unanswered
            // Others are discarded; if one record isn't left, there is no policy (section 3.1).
            val records = answer.texts.filter { it.startsWith("v=STSv1") }
            if (records.isEmpty()) return Reading.None
            if (records.size > 1 || !isRecord(records[0], "STSv1") || tags(records[0])["id"]?.let(id::matches) != true) return Reading.BadRecord
            return when (val file = fetch(url(domain))) {
                is Fetched.Failed -> Reading.NoPolicy(file.why)
                is Fetched.Data -> of(file.bytes.decodeToString(), mail)?.let { Reading.Found(it) } ?: Reading.NoPolicy(FetchFailure.Invalid)
            }
        }

        /** The policy file (section 3.2); null when senders would reject it. */
        private fun of(text: String, mail: List<String>): MtaSts? {
            val fields = mutableMapOf<String, String>()
            val servers = mutableListOf<String>()
            for (line in text.lines().filter { it.isNotEmpty() }) {
                if (':' !in line) return null
                val name = line.substringBefore(':')
                val value = line.substringAfter(':').trim()
                // Of a repeated field only the first counts, except `mx`.
                if (name == "mx") servers += hostName(value) else fields.putIfAbsent(name, value)
            }
            val mode = Mode.entries.firstOrNull { it.name.lowercase() == fields["mode"] }
            if (fields["version"] != "STSv1" || mode == null || (fields["max_age"]?.toIntOrNull() ?: -1) !in 0..31_557_600 || (mode != Mode.NONE && servers.isEmpty())) return null
            return MtaSts(mode, servers, if (mode == Mode.NONE) emptyList() else mail.map(::hostName).filter { host -> servers.none { matches(it, host) } })
        }

        /** Section 4.1: a wildcard stands for the whole leftmost label and nothing more. */
        private fun matches(pattern: String, host: String) =
            if (pattern.startsWith("*.")) host.substringAfter('.', "") == pattern.drop(2) else pattern == host
    }
}

/** Where senders report encryption that failed (TLS-RPT, RFC 8460). */
sealed interface TlsReports {
    data class Found(val to: List<String>) : TlsReports
    data object None : TlsReports
    /** The record names nowhere to report to, or there are two, which count as none (section 3). */
    data object BadRecord : TlsReports
    data object Unanswered : TlsReports

    companion object {
        suspend fun read(domain: String, ask: Ask): TlsReports {
            val answer = ask("_smtp._tls.$domain", RecordType.TXT)
            if (answer == DnsAnswer.Failed) return Unanswered
            val records = answer.texts.filter { it.startsWith("v=TLSRPTv1") }
            if (records.isEmpty()) return None
            val to = tags(records[0])["rua"].orEmpty().split(',').map { it.trim() }.filter { it.lowercase().startsWith("mailto:") || it.lowercase().startsWith("https:") }
            return if (records.size == 1 && to.isNotEmpty()) Found(to) else BadRecord
        }
    }
}
