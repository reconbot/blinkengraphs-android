package app.blinkengraphs.lookups

import app.blinkengraphs.core.get
import app.blinkengraphs.core.items
import app.blinkengraphs.core.string
import app.blinkengraphs.core.strings
import kotlinx.serialization.json.JsonElement

/** Who is behind a domain, told from the names and headers their services leave. No registry says which company hosts a site, so each finding carries what it was told from. */
data class Party(
    val name: String,
    /** What says so: a server's name, or a header. */
    val evidence: String,
    /** False where it is only likely. */
    val sure: Boolean = true,
)

/** The marks of `lookups/providers.json`. In each list the first match wins. */
private object Marks {
    private val table = Tables.json("providers.json")

    /** Hosts by name: `.example.com` for anything under it, `*x` for anything containing `x`, else that name alone. */
    class Names(json: JsonElement?) {
        private val list = json.items.map { it["name"].string!! to it["names"].strings }
        fun find(host: String): String? {
            val name = hostName(host)
            return list.firstOrNull { (_, marks) -> marks.any { if (it[0] == '.') name.endsWith(it) else if (it[0] == '*') it.drop(1) in name else name == it } }?.first
        }
        fun has(name: String) = list.any { it.first == name }
    }

    class Web(json: JsonElement?) {
        private val headers = json["headers"].items.map { Triple(it["header"].string!!, it["value"].string!!, it["name"].string!!) }
        private val names = Names(json["names"])
        private val owners = json["owners"].items.map { it["name"].string!! to it["starts"].strings }

        /** An alias's last name is nearest the server. */
        fun find(sent: Map<String, String>, chain: List<String>): Party? =
            headers.firstOrNull { (header, value) -> sent[header]?.lowercase()?.contains(value) == true }?.let { Party(it.third, "Its ${it.first} header") }
                ?: chain.drop(1).reversed().firstNotNullOfOrNull { alias -> names.find(alias)?.let { Party(it, alias) } }

        fun owner(name: String): String? = name.lowercase().trimStart('"').let { n -> owners.firstOrNull { it.second.any(n::startsWith) }?.first }
    }

    val front = Web(table["web_front"])
    val host = Web(table["web_host"])
    val dns = Names(table["dns_host"])
    val filters = Names(table["mail_filter"])
    val boxes = Names(table["mail_boxes"])
    val senders = Names(table["mail_senders"])
    /** By the byte each mark starts with, in the table's order. */
    val verified = table["verified"].items.flatMapIndexed { i, s -> s["starts"].strings.map { Triple(it, i, s["name"].string!!) } }.groupBy { it.first[0] }
}

/** Who answers for the website. */
data class WebHost(
    /** A network that passes visitors on to the server, and so hides where that is. */
    val front: Party?,
    /** Null when only the front shows. */
    val host: Party?,
) {
    companion object {
        /** [chain]: the aliases followed from the name, itself first. [headers]: of the server's reply, their names in lower case. */
        fun of(chain: List<String>, headers: Map<String, String>, owner: NetworkOwner?): WebHost {
            var front = Marks.front.find(headers, chain)
            var host = Marks.host.find(headers, chain)
            (owner?.organization ?: owner?.network)?.let { name ->
                val known = Marks.front.owner(name)
                if (known != null) front = front ?: Party(known, "Its address")
                else if (front == null && host == null) host = Party(Marks.host.owner(name) ?: name, "It runs the network the site is on", sure = false)
            }
            // Cloudflare Pages behind Cloudflare is one company, not one hiding another.
            return WebHost(front.takeUnless { f -> f != null && host?.name?.startsWith(f.name) == true }, host)
        }
    }
}

/** Who answers for the domain's DNS: one for each company, since a careful domain uses two. */
object DnsHost {
    fun read(servers: List<String>, zone: String): List<Party> = parties(servers, zone, "its own name servers", Marks.dns::find)
}

/** Who runs each server, once each, in the servers' order. An unknown company goes by its domain. */
private fun parties(servers: List<String>, zone: String, own: String, find: (String) -> String?): List<Party> = servers.map(::hostName).map { server ->
    find(server)?.let { Party(it, server) }
        // The name is the domain's; the machine could be rented.
        ?: if (server == hostName(zone) || server.endsWith("." + hostName(zone))) Party(own, server, sure = false) else Party(owningDomain(server), server)
}.distinctBy { it.name }

/** The registered part of a server's name, near enough to show: `co.uk` and its like count as one ending. */
internal fun owningDomain(host: String): String {
    val labels = host.split('.').filter { it.isNotEmpty() }
    val long = labels.size > 2 && isRegistryEnding(labels.takeLast(2).joinToString("."))
    return labels.takeLast(if (long) 3 else 2).joinToString(".")
}

/** `co.uk` and its like, under which names are registered. */
internal fun isRegistryEnding(name: String): Boolean {
    val labels = name.split('.')
    return labels.size == 2 && labels[1].length == 2 && labels[0] in listOf("co", "com", "net", "org", "ac", "gov")
}

/** Who answers for the domain's mail. */
data class MailHost(
    /** A service that checks incoming mail and hands it on. */
    val filter: Party?,
    /** Who holds the mailboxes; null when only the filter shows. */
    val boxes: Party?,
    /** Services the SPF record lets send for the domain. */
    val senders: List<String>,
) {
    companion object {
        private val hints = listOf("Microsoft 365" to "spf.protection.outlook.com", "Google Workspace" to "_spf.google.com")

        /** [autodiscover]: where that name of the domain leads, which is how Outlook finds its server. */
        fun of(servers: List<String>, zone: String, spf: String?, autodiscover: String?): MailHost {
            val includes = spf.orEmpty().lowercase().split(' ').map { it.trimStart('+', '?', '~', '-') }.mapNotNull {
                if (it.startsWith("include:")) it.drop(8) else if (it.startsWith("redirect=")) it.drop(9) else null
            }
            val found = parties(servers, zone, "its own mail server") { Marks.filters.find(it) ?: Marks.boxes.find(it) }
            val filter = found.firstOrNull { Marks.filters.has(it.name) }
            val shown = found.firstOrNull { !Marks.filters.has(it.name) }
            val boxes = when {
                // Beside a filter, another MX is as likely a spare as the mailboxes.
                shown != null -> if (filter == null) shown else shown.copy(sure = false)
                filter == null -> null
                autodiscover?.endsWith(".outlook.com") == true -> Party(hints[0].first, autodiscover)
                // Two may both send; that doesn't say which one receives.
                else -> hints.filter { it.second in includes }.singleOrNull()?.let { Party(it.first, "${it.second} in its SPF record", sure = false) }
            }
            return MailHost(filter, boxes, includes.mapNotNull(::sender).distinct() - setOf(filter?.name, boxes?.name).filterNotNull().toSet())
        }

        /** The service whose SPF record has this name. */
        fun sender(name: String): String? = Marks.senders.find(name)
    }
}

/** The services that a domain's TXT records name by a token each. A token says someone once set the service up, not that it is in use. */
object VerifiedServices {
    /** Each once, the most common first, since name servers shuffle their records. */
    fun read(texts: List<String>): List<String> = texts.mapNotNull(::find).sortedBy { it.second }.map { it.third }.distinct()

    /** Whose token a record is; null where it isn't one the table knows. */
    fun name(text: String): String? = find(text)?.third

    // Marks are shorter than this; a record can be 64 KB.
    private fun find(text: String) = text.trimStart().take(48).lowercase().let { t -> Marks.verified[t.firstOrNull()]?.firstOrNull { t.startsWith(it.first) } }
}
