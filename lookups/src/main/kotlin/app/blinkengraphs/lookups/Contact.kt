package app.blinkengraphs.lookups

import app.blinkengraphs.core.get
import app.blinkengraphs.core.items
import app.blinkengraphs.core.string
import app.blinkengraphs.core.strings
import kotlinx.serialization.json.JsonElement

/** Whom a registration names, as far as that is public (spec rules/domain.md, "Registration"). Each field is null where it isn't. */
data class Contact(
    /** In the order of [Role]. */
    val roles: List<Role>,
    val name: String? = null, val organization: String? = null, val email: String? = null, val phone: String? = null, val address: String? = null,
    /** The `https` form some registrars give in place of an email. */
    val form: String? = null,
) {
    /** By RDAP's name (RFC 9083 section 10.2.4), and what a whois reply's lines start with. */
    enum class Role(internal val whois: String) { REGISTRANT("registrant"), ADMINISTRATIVE("admin"), TECHNICAL("tech"), BILLING("billing") }

    /** What it says, one line for each. */
    val lines: List<String> get() = listOfNotNull(name, organization, email, phone, address, form)

    companion object {
        /** A registration has four at most. One that names more is a stranger filling the screen. */
        private const val MOST = 8
        private const val MOST_PARTS = 12
        private val redactions = listOf("redacted", "data protected", "not disclosed", "masking enabled", "gdpr masked", "non-public data")

        /** From an RDAP domain object: each entity's jCard (RFC 7095), `["vcard", [["fn", {}, "text", "Name"], …]]`. */
        internal fun of(rdap: JsonElement): List<Contact> = merged(rdap["entities"].items.mapNotNull { e ->
            val roles = e["roles"].strings.mapNotNull { r -> Role.entries.firstOrNull { it.name.lowercase() == r } }.ifEmpty { return@mapNotNull null }
            val card = e["vcardArray"].items.getOrNull(1).items.map { it.items }
            fun all(name: String) = card.filter { it.firstOrNull().string == name }
            // A company can come with its departments after it (RFC 6350 section 6.6.4).
            fun text(name: String) = all(name).firstNotNullOfOrNull { p -> p.getOrNull(3).let { it.string ?: it.strings.firstOrNull() }?.let(::public) }
            contact(
                roles, text("fn"), text("org"), text("email"), all("tel").firstOrNull { !isFax(it.getOrNull(1)) }?.getOrNull(3).string?.let(::phone),
                all("adr").firstOrNull()?.let(::address), all("contact-uri").firstOrNull()?.getOrNull(3).string,
            )
        })

        /** From the lines of a whois reply in ICANN's layout: `Registrant Name`, `Admin Email` and so on. */
        internal fun of(whois: List<Pair<String, String>>): List<Contact> = merged(Role.entries.mapNotNull { role ->
            fun all(field: String) = whois.filter { it.first == "${role.whois} $field" }.mapNotNull { public(it.second) }
            fun one(field: String) = all(field).firstOrNull()
            contact(
                listOf(role), one("name"), one("organization"), one("email"), one("phone")?.let { p -> p + one("phone ext")?.let { " ext. $it" }.orEmpty() },
                joined(listOf("street", "city", "state/province", "postal code", "country").flatMap(::all)), null,
            )
        })

        /** The address of the registrar's own record, in the registry's (RFC 9083 section 4.2). */
        internal fun registrar(rdap: JsonElement): String? = rdap["links"].items
            .firstOrNull { it["rel"].string == "related" && it["type"].string == "application/rdap+json" && it["href"].string?.startsWith("https://") == true }?.get("href").string

        private fun contact(roles: List<Role>, name: String?, organization: String?, email: String?, phone: String?, address: String?, form: String?) =
            Contact(roles, name, organization.takeIf { it != name }, email?.takeIf(::isEmail), phone, address, listOfNotNull(form, email).firstOrNull(::isForm)).takeIf { it.lines.isNotEmpty() }

        /** The same party in several roles is one contact. */
        private fun merged(contacts: List<Contact>) = contacts.groupBy { it.copy(roles = emptyList()) }
            .map { (c, same) -> c.copy(roles = same.flatMap { it.roles }.distinct().sorted()) }.sortedBy { it.roles.first() }.take(MOST)

        /** Null for what is empty, or says that it isn't given. */
        private fun public(text: String): String? = text.tidy.takeIf { t -> t.isNotEmpty() && redactions.none { t.contains(it, ignoreCase = true) } }

        private fun joined(parts: List<String>) = parts.take(MOST_PARTS).ifEmpty { null }?.joinToString()

        private fun isEmail(text: String) = text.none { it.isWhitespace() } && text.count { it == '@' } == 1 && !text.startsWith('@') && !text.endsWith('@')
        private fun isForm(text: String) = text.startsWith("https://") && text.length in 9..500 && text.all { it.code in 33..126 }

        private fun isFax(parameters: JsonElement?) = parameters["type"].let { t -> listOfNotNull(t.string) + t.strings }.any { it.equals("fax", ignoreCase = true) }

        /** `tel:+1.2025550100;ext=12` (RFC 3966), or only the number. */
        private fun phone(text: String): String? {
            val parts = text.removePrefix("tel:").split(';')
            val extension = parts.firstOrNull { it.startsWith("ext=") }?.removePrefix("ext=").orEmpty()
            return public(parts[0] + if (extension.isEmpty()) "" else " ext. $extension")
        }

        /** Its parts from the street to the country, any of which can be a list; or the label, where all are empty (RFC 7095 section 3.3.1.3). */
        private fun address(property: List<JsonElement>): String? {
            val parameters = property.getOrNull(1)
            val parts = property.getOrNull(3).items.map { p -> (listOfNotNull(p.string) + p.strings).mapNotNull(::public) }
            val country = parts.getOrNull(6).orEmpty().ifEmpty { listOfNotNull(parameters["cc"].string?.let(::public)) }
            val lines = parts.take(6).flatten()
            if (lines.isEmpty()) parameters["label"].string?.split('\n')?.mapNotNull(::public)?.let(::joined)?.let { return it }
            return joined(lines.take(MOST_PARTS - 1) + country)
        }
    }
}
