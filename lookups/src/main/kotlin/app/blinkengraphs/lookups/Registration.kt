package app.blinkengraphs.lookups

import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.core.get
import app.blinkengraphs.core.items
import app.blinkengraphs.core.parseJsonOrNull
import app.blinkengraphs.core.string
import app.blinkengraphs.core.strings
import kotlinx.serialization.json.JsonElement
import java.time.LocalDate

/** Who registered a domain, and until when. */
data class Registration(
    val registrar: String? = null, val registered: LocalDate? = null, val expires: LocalDate? = null, val nameServers: List<String> = emptyList(),
    /** In RDAP's words, such as `client transfer prohibited`. */
    val status: List<String> = emptyList(),
    /** Told by whois, not RDAP. */
    val isWhois: Boolean = false,
    /** Those that are public. */
    val contacts: List<Contact> = emptyList(),
    /** Where the registrar's own record is, if this names it: the registries of .com and .net hold no contacts. */
    val registrarRecord: String? = null,
) {
    companion object {
        /** An RDAP domain object (RFC 9083). */
        fun of(rdap: String): Registration? {
            val json = parseJsonOrNull(rdap)?.takeIf { it["objectClassName"].string == "domain" } ?: return null
            fun date(action: String) = json["events"].items.firstOrNull { it["eventAction"].string == action }?.get("eventDate").string?.let(::date)
            return Registration(
                entities(json).firstOrNull { "registrar" in it.roles }?.name?.tidy, date("registration"), date("expiration"),
                servers(json["nameservers"].items.mapNotNull { it["ldhName"].string }.map(::hostName).sorted()),
                json["status"].strings.take(Checks.limit("status")).map { it.tidy }, contacts = Contact.of(json), registrarRecord = Contact.registrar(json),
            )
        }

        internal fun servers(names: List<String>) = names.take(Checks.servers).map { it.printable(255) }

        /** Only the day is shown, and registries differ in what follows it. */
        internal fun date(text: String): LocalDate? {
            val (y, m, d) = text.take(10).split('-').map { it.toIntOrNull() ?: return null }.takeIf { it.size == 3 } ?: return null
            return if (y in 1901..9999) runCatching { LocalDate.of(y, m, d) }.getOrNull() else null
        }
    }
}

/** What came of asking who registered a domain. */
sealed interface RegistrationReading {
    data class Found(val registration: Registration) : RegistrationReading
    /** IANA lists neither an RDAP server nor a whois server for the registry. */
    data object NotOffered : RegistrationReading
    /** Its whois server answered, but with nothing about the domain: some refuse, and send people to their website. */
    data object Withheld : RegistrationReading
    data object Missing : RegistrationReading
    data object Unanswered : RegistrationReading
}

internal class RdapEntity(val roles: List<String>, val name: String?, /** `org`, `individual` or `group` (RFC 6350 section 6.1.4). */ val kind: String?)

/** Each with its name from its jCard (RFC 7095): `["vcard", [["fn", {}, "text", "Name"], …]]`. */
internal fun entities(json: JsonElement): List<RdapEntity> = json["entities"].items.map { e ->
    val card = e["vcardArray"].items.getOrNull(1).items.map { it.items }
    fun field(name: String) = card.firstNotNullOfOrNull { p -> p.takeIf { it.firstOrNull().string == name }?.getOrNull(3).string?.takeIf(String::isNotEmpty) }
    RdapEntity(e["roles"].strings, field("fn"), field("kind"))
}

/** Who an address was handed to, from the regional registry that did (RFC 9083 section 5.4). */
data class NetworkOwner(
    /** Null where the registry names none. */
    val organization: String?,
    /** The network's own short name, such as `CLOUDFLARENET`. */
    val network: String?,
    /** Two letters. */
    val country: String?,
    val first: String, val last: String,
) {
    /** What to call it. */
    val name: String get() = organization ?: network ?: "$first to $last"

    companion object {
        fun of(rdap: String): NetworkOwner? {
            val json = parseJsonOrNull(rdap)?.takeIf { it["objectClassName"].string == "ip network" } ?: return null
            return NetworkOwner(
                registrant(json)?.tidy, json["name"].string?.tidy, json["country"].string?.tidy,
                json["startAddress"].string?.tidy ?: return null, json["endAddress"].string?.tidy ?: return null,
            )
        }

        /** RIPE lists the record's maintainer as a registrant too, and a person isn't named. */
        internal fun registrant(json: JsonElement) = entities(json).firstOrNull { "registrant" in it.roles && it.kind == "org" && it.name != null }?.name
    }
}

sealed interface OwnerReading {
    data class Found(val owner: NetworkOwner) : OwnerReading
    /** Not an address that a registry hands out, as on a private network. */
    data object Unlisted : OwnerReading
    data object Unanswered : OwnerReading
}

/** What a person calls the company behind a public address, from the AS number its network announces it under (spec rules/domain.md, "The internet provider"). */
object InternetProvider {
    private val table = Tables.json("internet-providers.json")
    private val brands: Map<Int, String> = table["providers"].items.flatMap { p -> p["asns"].items.map { it.toString().toInt() to p["name"].string!! } }.toMap()
    private val forms = table["company_forms"].strings.toSet()

    /** The brand on the bill, where the registry has another name. Null for a network not listed. */
    fun known(asn: String): String? = brands[number(asn)]

    /** The registered name of an AS number, from its registry's RDAP answer (RFC 9083 section 5.5), without the company form. */
    fun name(rdap: String): String? {
        val json = parseJsonOrNull(rdap)?.takeIf { it["objectClassName"].string == "autnum" } ?: return null
        val words = NetworkOwner.registrant(json)?.tidy?.split(' ', ',')?.filter { it.isNotEmpty() }?.toMutableList() ?: return null
        while (words.size > 1 && words.last().lowercase().replace(".", "") in forms) words.removeAt(words.lastIndex)
        return words.joinToString(" ").printable(40)
    }

    internal fun number(asn: String): Int? = asn.uppercase().removePrefix("AS").toIntOrNull()
}

/** IANA's lists of which registry answers for what (RFC 9224). Each gives the RDAP address to ask. */
sealed class RdapList(data: String) {
    /** What each service covers, and its address; none over plain HTTP. */
    protected val services: List<Pair<List<String>, String>> = parseJsonOrNull(data)["services"].items.mapNotNull { s ->
        s.items.getOrNull(1).strings.firstOrNull { it.startsWith("https://") }?.let { s.items[0].strings to it.trimEnd('/') }
    }

    abstract fun url(asked: String): String?

    /** By the longest matching suffix. Null where the registry has none listed, as .io and .de don't: those are asked by [Whois]. */
    class Domains(data: String) : RdapList(data) {
        private val servers = services.flatMap { (names, url) -> names.map { it.lowercase() to url } }.toMap()
        override fun url(asked: String): String? {
            val labels = hostName(asked).split('.')
            return (1 until labels.size).firstNotNullOfOrNull { servers[labels.drop(it).joinToString(".")] }?.let { "$it/domain/${hostName(asked)}" }
        }
    }

    /** By the longest matching prefix, for one IP version. */
    class Networks(data: String) : RdapList(data) {
        private val blocks = services.flatMap { (names, url) ->
            names.mapNotNull { n ->
                val bytes = IpAddress.parse(n.substringBefore('/')) ?: return@mapNotNull null
                n.substringAfter('/', "").toIntOrNull()?.takeIf { it in 0..bytes.size * 8 }?.let { Triple(bytes, it, url) }
            }
        }

        override fun url(asked: String): String? {
            val bytes = IpAddress.parse(asked) ?: return null
            return blocks.filter { (b, length) -> b.size == bytes.size && (0 until length).all { (b[it / 8].toInt() xor bytes[it / 8].toInt()) shr (7 - it % 8) and 1 == 0 } }
                .maxByOrNull { it.second }?.let { "${it.third}/ip/$asked" }
        }
    }

    class Numbers(data: String) : RdapList(data) {
        private val ranges = services.flatMap { (names, url) ->
            names.mapNotNull { n -> n.split('-').mapNotNull { it.toLongOrNull() }.takeIf { it.isNotEmpty() }?.let { it.first()..it.last() to url } }
        }

        override fun url(asked: String): String? {
            val n = InternetProvider.number(asked) ?: return null
            return ranges.firstOrNull { n in it.first }?.let { "${it.second}/autnum/$n" }
        }
    }
}
