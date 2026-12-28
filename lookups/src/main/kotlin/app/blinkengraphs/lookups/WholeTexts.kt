package app.blinkengraphs.lookups

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reads a name's TXT records whole (spec rules/lookups.md, "Names"). A resolver on the way may cut a long set to fit one datagram without
 * marking it cut. The zone's own name servers, asked over TCP, send all of it.
 */
class WholeTexts(private val ask: Ask, private val patienceMs: Long = 1000, private val exchange: Exchange) {
    /** Everything but a TXT question goes to the system's resolver alone. */
    suspend fun answer(name: String, type: RecordType): DnsAnswer {
        if (type != RecordType.TXT || holdsOneRecord(name)) return ask(name, type)
        return coroutineScope {
            val system = async { ask(name, RecordType.TXT) }
            val whole = authoritative(name)
            // Some resolvers drop a long set and then say nothing for as long as they are given.
            val said = if (whole.isNullOrEmpty()) system.await() else withTimeoutOrNull(patienceMs) { system.await() } ?: DnsAnswer.Failed.also { system.cancel() }
            choose(said, whole)
        }
    }

    private suspend fun authoritative(name: String): List<Record>? {
        for (server in servers(name).take(SERVERS_TRIED)) {
            val reply = exchange(server, Question(name, RecordType.TXT)) ?: continue
            if (reply.authoritative && reply.code == 0 && !reply.truncated) return reply.answers.filter { it.type == RecordType.TXT }
        }
        return null
    }

    /** Of the closest zone above the name, or the name's own. */
    private suspend fun servers(name: String): List<String> = namesAbove(name).firstNotNullOfOrNull { zone ->
        ask(zone, RecordType.NS).records.filter { it.name == zone && it.type == RecordType.NS }
            .mapNotNull { (it.value as? Record.Value.Host)?.host?.takeIf(String::isNotEmpty) }.sorted().takeIf { it.isNotEmpty() }
    }.orEmpty()

    companion object {
        private const val SERVERS_TRIED = 2

        /** Most DKIM names tried are guesses. */
        private fun holdsOneRecord(name: String) = listOf("_dmarc.", "_mta-sts.", "_smtp._tls.").any(name::startsWith) || "._domainkey." in name

        /** The resolver's answer stands where it holds something the name servers don't: a network can answer for a domain differently inside. */
        fun choose(system: DnsAnswer, whole: List<Record>?): DnsAnswer {
            if (whole.isNullOrEmpty()) return system
            val all = DnsAnswer.Records(whole)
            return if (all.texts.containsAll(system.texts)) all else system
        }
    }
}
