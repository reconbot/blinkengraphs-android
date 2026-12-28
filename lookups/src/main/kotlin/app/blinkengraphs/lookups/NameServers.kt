package app.blinkengraphs.lookups

/** What one of a domain's name servers said when asked directly for the zone's SOA record. */
data class NameServerReading(val host: String, val outcome: Outcome) {
    sealed interface Outcome {
        data class Answered(val ms: Double, val serial: Long) : Outcome
        /** It answers, but doesn't speak for this domain. */
        data class Lame(val ms: Double) : Outcome
        data object Silent : Outcome
        data object NoAddress : Outcome
    }

    companion object {
        /** Of a reply to an SOA question about [zone]. */
        fun outcome(reply: DnsReply, zone: String, ms: Double): Outcome {
            val soa = reply.answers.firstOrNull { it.name == hostName(zone) && it.value is Record.Value.Authority }?.value as? Record.Value.Authority
            return if (soa != null && reply.authoritative && reply.code == 0) Outcome.Answered(ms, soa.serial) else Outcome.Lame(ms)
        }
    }
}

/** Where a domain's registration and its own NS records name different servers. */
data class RegistryMismatch(val onlyRegistry: List<String>, val onlyDomain: List<String>) {
    companion object {
        /** Null where they agree, or where either side is unknown. */
        fun of(registry: List<String>, domain: List<String>): RegistryMismatch? {
            val a = registry.map(::hostName).toSortedSet()
            val b = domain.map(::hostName).toSortedSet()
            return if (a.isEmpty() || b.isEmpty() || a == b) null else RegistryMismatch((a - b).toList(), (b - a).toList())
        }
    }
}

/** How a name leads to addresses. */
data class Forward(
    /** The aliases followed, the name asked first; one entry when it isn't an alias. */
    val chain: List<String>,
    val addresses: List<String>,
    /** Seconds until the first of these records has to be asked for again. */
    val ttl: Long?,
) {
    companion object {
        fun of(name: String, records: List<Record>): Forward {
            val chain = mutableListOf(hostName(name))
            while (chain.size < Checks.limit("alias_chain")) {
                val next = records.firstOrNull { it.type == RecordType.CNAME && it.name == chain.last() }?.value as? Record.Value.Host ?: break
                if (next.host in chain) break
                chain += next.host
            }
            return Forward(chain, records.mapNotNull { (it.value as? Record.Value.Address)?.address }.distinct(), records.minOfOrNull { it.ttl })
        }
    }
}

/** A resolver anybody can use, asked what the rest of the internet sees. */
data class PublicResolver(val name: String, val address: String)

/** Whether a public resolver gives what a domain's own name servers do. After a change it won't until its copy expires, and some domains answer each place differently on purpose, so a difference isn't a fault. */
data class Spread(val resolver: PublicResolver, val outcome: Outcome) {
    data class Difference(
        val type: RecordType, val resolver: List<String>, val servers: List<String>,
        /** Seconds the resolver may keep its copy; null when it has none. */
        val ttl: Long?,
    )

    sealed interface Outcome {
        data object Same : Outcome
        data class Different(val list: List<Difference>) : Outcome
        data object Unanswered : Outcome
    }

    companion object {
        private val types = listOf(RecordType.A, RecordType.AAAA, RecordType.MX, RecordType.TXT)

        /** Null when none of [servers], the zone's own, answers. */
        suspend fun read(name: String, servers: List<String>, exchange: Exchange): List<Spread>? {
            val truth = types.mapNotNull { type ->
                servers.take(2).firstNotNullOfOrNull { s -> exchange(s, Question(name, type))?.takeIf { it.authoritative && it.isAnswer } }?.let { type to it }
            }
            if (truth.isEmpty()) return null
            return Checks.resolvers.map { resolver ->
                val replies = truth.mapNotNull { (type, own) ->
                    exchange(resolver.address, Question(name, type, recursive = true))?.takeIf { it.isAnswer }?.let { Triple(type, own, it) }
                }
                // An alias is answered with for every type, so it would be told of four times.
                val differences = replies.mapNotNull { (type, own, theirs) -> difference(name, type, own, theirs) }.distinctBy { it.resolver to it.servers }
                Spread(resolver, if (replies.isEmpty()) Outcome.Unanswered else if (differences.isEmpty()) Outcome.Same else Outcome.Different(differences))
            }
        }

        /** Only of records at the name itself: where an alias leads is another zone's to say. */
        private fun difference(name: String, type: RecordType, servers: DnsReply, resolver: DnsReply): Difference? {
            fun own(reply: DnsReply) = reply.answers.filter { it.name == hostName(name) }
            val ours = own(servers)
            val theirs = own(resolver)
            if (ours.map { it.value }.toSet() == theirs.map { it.value }.toSet()) return null
            return Difference(type, theirs.map { it.value.shown }, ours.map { it.value.shown }, theirs.minOfOrNull { it.ttl })
        }
    }
}

/** Whether a domain's answers are signed, and whether the signatures hold, as judged by a resolver that checks them (RFC 4035). */
enum class Dnssec {
    SIGNED, UNSIGNED,
    /** It has keys, but the zone above doesn't vouch for them, so nobody checks. */
    INCOMPLETE,
    /** Resolvers that check refuse to answer for it. */
    BROKEN,
    UNANSWERED;

    companion object {
        private const val SERVER_FAILURE = 2

        suspend fun read(zone: String, exchange: Exchange): Dnssec {
            for ((_, address) in Checks.resolvers) {
                val reply = exchange(address, Question(zone, RecordType.SOA, recursive = true)) ?: continue
                if (reply.code == SERVER_FAILURE) {
                    // It answers once told not to check, so the check is what failed.
                    if (exchange(address, Question(zone, RecordType.SOA, recursive = true, unchecked = true))?.code == 0) return BROKEN
                    continue
                }
                if (reply.code != 0) continue
                if (reply.authentic) return SIGNED
                val keys = exchange(address, Question(zone, RecordType.DNSKEY, recursive = true))?.takeIf { it.code == 0 } ?: return UNSIGNED
                return if (keys.answers.any { it.type == RecordType.DNSKEY }) INCOMPLETE else UNSIGNED
            }
            return UNANSWERED
        }
    }
}
