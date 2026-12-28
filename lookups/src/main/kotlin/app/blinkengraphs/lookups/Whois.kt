package app.blinkengraphs.lookups

import java.time.LocalDate

/**
 * Registration details from whois (RFC 3912), for the registries without RDAP. The standard says nothing of what a reply looks like, so this
 * reads the layouts the registries of such domains were seen to use (spec rules/domain.md, "Registration").
 */
object Whois {
    /** IANA's own server, which names the one for a top-level domain. */
    const val ROOT = "whois.iana.org"
    const val PORT = 43

    sealed interface Server {
        data class At(val host: String) : Server
        data object None : Server
        data object Unanswered : Server
    }

    /** The server IANA's reply for a top-level domain names. */
    fun server(reply: String): Server {
        val pairs = lines(reply).mapNotNull { it.content as? Line.Pair }
        pairs.firstNotNullOfOrNull { p -> host(p.value).takeIf { p.key == "whois" } }?.let { return Server.At(it) }
        return if (pairs.any { it.key == "domain" }) Server.None else Server.Unanswered
    }

    /** What to send, or null for a name that isn't one: a line break would start another question. */
    fun query(name: String, server: String): ByteArray? {
        if (name.isEmpty() || name.length > 253 || !name.all(::isHostChar)) return null
        val text = when (server) {
            // Without it, only the status.
            "whois.denic.de" -> "-T dn $name"
            // Else in Japanese.
            "whois.jprs.jp" -> "$name/e"
            else -> name
        }
        return "$text\r\n".toByteArray()
    }

    fun read(reply: String, domain: String): RegistrationReading {
        val reader = Reader(hostName(domain))
        lines(reply).forEach(reader::take)
        if (reader.states.any { it in listOf("available", "free", "no object found") }) return RegistrationReading.Missing
        reader.registration?.let { r -> return RegistrationReading.Found(r.copy(contacts = Contact.of(lines(reply).mapNotNull { l -> (l.content as? Line.Pair)?.let { it.key to it.value } }))) }
        val plain = reply.lowercase()
        return if (absent.any { it in plain }) RegistrationReading.Missing else RegistrationReading.Withheld
    }

    private val absent = listOf(
        "not found", "no match", "no entries", "no data", "no object", "no record", "no such domain", "nothing found",
        "does not exist", "not registered", "not been registered", "no found", "not known", "no information available",
    )

    private class Line(val content: Content, val isIndented: Boolean) {
        sealed interface Content
        data object Blank : Content
        class Pair(val key: String, val value: String) : Content
        class Text(val text: String) : Content
    }

    private fun lines(reply: String): List<Line> = reply.split('\n').mapNotNull { line ->
        val raw = line.replace("\r", "")
        val text = raw.trim { it.isWhitespace() || it == '*' }
        if (text.isEmpty()) Line(Line.Blank, false)
        else if (text[0] == '%' || text[0] == '#') null
        else Line(content(text), raw[0] == ' ' || raw[0] == '\t')
    }

    private fun content(text: String): Line.Content {
        // `[Name Server]   ns1.example`, or with `p. ` before it, as Japan's does.
        val bare = if (text.startsWith(". [", 1)) text.drop(3) else text
        val end = if (bare.startsWith("[")) bare.indexOf(']') else -1
        if (end > 0) return Line.Pair(key(bare.substring(1, end)), bare.substring(end + 1).trim())
        // A web address has a colon too.
        val colon = text.indexOf(':')
        if (colon < 0 || text.startsWith("://", colon)) return Line.Text(text)
        return Line.Pair(key(text.substring(0, colon)), text.substring(colon + 1).trim())
    }

    /** `Registry-Expiry  Date....` as `registry expiry date`. */
    private fun key(text: String) = text.lowercase().split(Regex("[\\s\\-.]+")).filter { it.isNotEmpty() }.joinToString(" ")

    private fun host(text: String): String? {
        val name = hostName(text.trim().split(Regex("\\s+"))[0])
        // Uzbekistan fills empty places with `not.defined.`
        return name.takeIf { '.' in it && it.length <= 253 && it.all(::isHostChar) && it != "not.defined" && !it.substringAfterLast('.').all(Char::isAsciiDigit) }
    }

    private fun isHostChar(c: Char) = c.isAsciiLetter() || c.isAsciiDigit() || c in "-._"

    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val dateWord = Regex("[0-9]+|[A-Za-z]+")

    /**
     * The day in `2027-02-23`, `20270223`, `2027. 02. 23.`, `23/02/2027`, `23-Feb-2027`, `2027-Feb-23`, `Tue Feb 23 2027` or
     * `23rd February 2027`. Where only numbers say it, the day comes before the month.
     */
    fun date(text: String): LocalDate? {
        val numbers = mutableListOf<String>()
        var month: Int? = null
        for (word in dateWord.findAll(text.take(60)).map { it.value }) {
            if (word[0].isAsciiDigit()) {
                numbers += word
                if (numbers.size == 3 || (numbers.size == 1 && word.length == 8)) break
            } else if (month == null) month = (months.indexOf(word.take(3).lowercase()) + 1).takeIf { it > 0 }
        }
        val first = numbers.firstOrNull() ?: return null
        val (y, m, d) = when {
            first.length == 8 -> listOf(first.take(4), first.substring(4, 6), first.takeLast(2))
            month != null && numbers.size >= 2 -> if (first.length == 4) listOf(first, "$month", numbers[1]) else listOf(numbers[1], "$month", first)
            numbers.size == 3 -> if (first.length == 4) numbers else listOf(numbers[2], numbers[1], first)
            else -> return null
        }
        return if (y.length == 4 && d.length <= 2 && m.length <= 2) Registration.date("$y-${m.padStart(2, '0')}-${d.padStart(2, '0')}") else null
    }

    /**
     * Takes a reply a line at a time. Many registries set the parts of a reply under headings, where the same word means something else: a
     * contact has a `created` and a `status` of its own.
     */
    private class Reader(private val domain: String) {
        private var registrar: String? = null
        private var registered: LocalDate? = null
        private var expires: LocalDate? = null
        private val servers = mutableListOf<String>()
        val states = mutableListOf<String>()
        private var heading = ""
        private var hasLines = false
        /** The registrar is a handle, such as `MARK-0292`, and its name may follow. */
        private var isHandle = false
        private var hasDomain = false

        val registration: Registration?
            get() {
                if (registrar == null && registered == null && expires == null && servers.isEmpty() && states.isEmpty()) return null
                return Registration(
                    registrar?.tidy, registered, expires, Registration.servers(servers.distinct().sorted()),
                    // Belgium's way to say that it is registered.
                    states.filter { it != "not available" }.distinct().take(Checks.limit("status")).map { it.tidy }, isWhois = true,
                )
            }

        fun take(line: Line) {
            when (val c = line.content) {
                // Some leave a line empty below the heading itself.
                Line.Blank -> if (hasLines) begin("")
                is Line.Pair -> {
                    if (c.value.isEmpty()) return begin(c.key)
                    if (c.key.startsWith("domain")) hasDomain = true
                    // A block that starts with one of these is about that party. Further down they are only fields of the domain.
                    if (hasDomain && !hasLines && heading.isEmpty()) {
                        if (c.key in listOf("person", "role", "contact", "organization")) heading = "contact"
                        if (c.key == "registrar") { heading = c.key; isHandle = registrar == null }
                    }
                    // A contact's own, wherever they stand.
                    if (c.key in listOf("nic hdl", "nic hdl br", "organization loc") && heading.isEmpty()) heading = "contact"
                    hasLines = true
                    pair(c.key, c.value)
                }
                is Line.Text -> {
                    val text = c.text
                    // A rule drawn below a heading.
                    if (text.none { it.isLetterOrDigit() }) return
                    val words = text.lowercase().split(Regex("\\s+"))
                    if (!line.isIndented && words.size <= 5 && !(listsServers && host(text) != null) && text.none { it.isDigit() }) return begin(words.joinToString(" "))
                    hasLines = true
                    sentence(text.lowercase())
                    if (listsServers && (words.size == 1 || words[1][0] in "(0123456789")) add(text)
                    if (heading == "registrar") registrar = registrar ?: name(text)
                    if (heading == "domain status") addStatus(text)
                }
            }
        }

        private fun begin(heading: String) { this.heading = heading; hasLines = false }

        private val listsServers get() = listOf("name server", "nameserver", "nserver", "domain server", "dns server").any { it in heading }
        /** Beneath the heading of a person or a company, not of the domain. */
        private val isOfParty get() = listOf("registrant", "contact", "holder", "owner", "admin", "tech", "registrar").any { it in heading }

        private fun pair(key: String, value: String) {
            when (key) {
                "registrar", "registrar name", "sponsoring registrar", "current registrar", "current registar", "authorized agency", "registration service provider" ->
                    registrar = registrar ?: name(value)
                "name", "organization", "organization name" ->
                    if (heading == "registrar") {
                        registrar = if (isHandle) name(value) ?: registrar else registrar ?: name(value)
                        isHandle = false
                    } else if (listsServers) add(value)
                "creation date", "created on", "registered on", "registered date", "created date", "registration date", "registration time", "record created",
                "domain record activated", "domain created", "domain name commencement date", "assigned" -> registered = registered ?: date(value)
                "created", "registered" -> if (!isOfParty) registered = registered ?: date(value)
                "registry expiry date", "registrar registration expiration date", "expiry date", "expiration date", "expire date", "expires on",
                "expiration time", "paid till", "valid until", "validity", "domain expires" -> expires = expires ?: date(value)
                "expires", "expire" -> if (!isOfParty) expires = expires ?: date(value)
                "name server", "name servers", "nameserver", "nserver" -> add(value)
                // Denmark's `DNS` is the domain itself.
                "dns", "hostname", "host name" -> if ((listsServers || key == "dns") && host(value) != domain) add(value)
                "domain status", "registration status", "domain state", "lock status" -> addStatus(value)
                "status", "state" -> if (!isOfParty) addStatus(value)
                // The time after the date holds a colon.
                else -> sentence(key)
            }
        }

        /** `Registered on 30th April 2003 at 00:00`, as Guernsey has it, or Taiwan's `Record expires on 2027-02-23`. */
        private fun sentence(text: String) {
            for (start in listOf("registered on ", "record created on ")) if (text.startsWith(start)) registered = registered ?: date(text.removePrefix(start))
            if (text.startsWith("record expires on ")) expires = expires ?: date(text.removePrefix("record expires on "))
        }

        private fun add(server: String) { host(server)?.let(servers::add) }

        /** `clientHold https://icann.org/epp#clientHold` as RDAP words it, `client hold`. */
        private fun addStatus(status: String) {
            states += status.substringBefore("http").split(',').map { it.replace(Regex("(?<=\\p{Ll})(?=\\p{Lu})"), " ").replace('_', ' ').lowercase().trim() }
                .filter { s -> s.any { it.isLetter() } }
        }

        /** Without the web address some put after it in brackets. */
        private fun name(text: String) = text.substringBefore("http").trim { it.isWhitespace() || it == '(' }.ifEmpty { null }
    }
}
