package app.blinkengraphs.lookups

import app.blinkengraphs.core.bool
import app.blinkengraphs.core.fields
import app.blinkengraphs.core.get
import app.blinkengraphs.core.int
import app.blinkengraphs.core.items
import app.blinkengraphs.core.string
import com.google.re2j.Pattern
import java.net.URI

/** Rapid7's Recog: patterns that name the software behind what a service says about itself (spec rules/services.md, "Naming what answers"). */
object Recog {
    /** Which of the things a service says is being read. */
    enum class Family { SSH, FTP, SMTP, IMAP, POP, MYSQL, HTTP, TITLE, REALM, RTSP, TELNET }

    class Match internal constructor(
        /** Where the matching pattern is in its family. */
        internal val index: Int,
        /** By Recog's own names, such as `service.product`. */
        internal val values: Map<String, String>,
    ) {
        /** The program and its version: "OpenSSH 9.6p1". */
        val software: String?
            get() {
                val product = values["service.product"] ?: return null
                // "HTTPD" alone names nothing, where "OpenSSH" does without "OpenBSD" before it.
                val vendor = values["service.vendor"].takeIf { product.lowercase().split(' ').all { it in generic } }
                return listOfNotNull(vendor, product, values["service.version"]).joinToString(" ")
            }

        /** The device it runs on: "Synology", "Ubiquiti UniFi Cloud Key". */
        val device: String? get() = name(values["hw.vendor"], values["hw.product"])

        /** "Ubuntu Linux 24.04". */
        val system: String?
            get() = values["os.product"]?.let { product ->
                val vendor = values["os.vendor"].takeIf { it != "Microsoft" && it != "Apple" }
                listOfNotNull(name(vendor, product), values["os.version"]).joinToString(" ")
            }

        private fun name(vendor: String?, product: String?) = when {
            vendor == null -> product
            product == null -> vendor
            product.lowercase().startsWith(vendor.lowercase()) -> product
            else -> "$vendor $product"
        }
    }

    private val generic = setOf(
        "httpd", "http", "ftp", "ftpd", "ssh", "smtp", "esmtp", "server", "web", "webserver", "mail", "service", "services", "daemon", "proxy",
        "gateway", "virtual", "environment", "collaboration", "media", "management", "agent", "access", "manager", "streaming", "engine",
        "messaging", "internet", "email", "e-mail", "security", "embedded", "secure", "print",
    )

    private class Fingerprint(val index: Int, val pattern: Pattern, val values: Map<String, String>, val groups: Map<String, Int>)

    /** Its copyright notice, which has to ship with the patterns. */
    val license: String by lazy { Tables.text("recog/LICENSE") }

    /** Patterns the engine couldn't read; empty, as a test makes sure. */
    internal val unread = mutableListOf<String>()

    /** Some 1,700 patterns, compiled once on first use, so not on the main thread. RE2 never backtracks: the text is a stranger's, and some patterns would take hours on the wrong one. */
    private val families: Map<Family, List<Fingerprint>> by lazy {
        val json = Tables.json("recog/patterns.json")
        Family.entries.associateWith { family ->
            json[family.name.lowercase()].items.mapIndexedNotNull { i, e ->
                // As Ruby reads them, which is what Recog is written for: ^ and $ stop at every line.
                val flags = Pattern.MULTILINE or (if (e["ignoreCase"].bool == true) Pattern.CASE_INSENSITIVE else 0) or (if (e["multiline"].bool == true) Pattern.DOTALL else 0)
                val text = e["pattern"].string!!
                runCatching { Pattern.compile(text, flags) }.onFailure { unread += "$family $i $text" }.getOrNull()
                    ?.let { Fingerprint(i, it, e["values"].fields.mapValues { v -> v.value.string!! }, e["groups"].fields.mapValues { v -> v.value.int!! }) }
            }
        }
    }

    /** The first pattern that fits, as Recog orders them. One that fits and says nothing is a match too: Recog lists text such as "Login" so that nothing later claims it. */
    fun match(family: Family, whole: String): Match? {
        val text = whole.take(Checks.limit("recog_text"))
        for (f in families.getValue(family)) {
            val m = f.pattern.matcher(text)
            if (!m.find()) continue
            val values = f.values.toMutableMap()
            for ((name, group) in f.groups) if (group <= m.groupCount()) m.group(group).orEmpty().takeIf { it.isNotEmpty() }?.let { values[name] = it.printable(100) }
            // A value such as "{hw.model} Firmware" is made of the others; without them it says nothing. Only Recog's own are filled in: what the service sent may hold braces too.
            for ((name, template) in f.values) if ('{' in template && values[name] == template) {
                val filled = values.entries.fold(template) { t, (k, v) -> t.replace("{$k}", v) }
                if ('{' in filled) values -= name else values[name] = filled
            }
            return Match(f.index, values)
        }
        return null
    }
}

/** A port worth trying on any host, and how to get what listens there to say what it is (spec `lookups/ports.json`). */
data class ServicePort(
    val port: Int,
    /** What this port is for, by registration or by habit. */
    val usual: String,
    /** `LISTEN`: the server speaks first. `NOTHING`: a printer prints what it is sent. */
    val hello: Hello, val tls: Boolean = false,
    /** The name of the protocol's own opening. */
    val send: String? = null,
) {
    enum class Hello { LISTEN, WEB, SEND, NOTHING }

    /** The same port, spoken to over TLS. */
    val overTls: ServicePort get() = copy(tls = true)

    /** What to send to [host]; null to send nothing. */
    fun opening(host: String): ByteArray? = when (hello) {
        Hello.LISTEN, Hello.NOTHING -> null
        Hello.SEND -> openings.getValue(send!!)
        Hello.WEB -> {
            val name = if (':' in host) "[$host]" else host
            val at = if (port == (if (tls) 443 else 80)) name else "$name:$port"
            "GET / HTTP/1.1\r\nHost: $at\r\nUser-Agent: blinkengraphs\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray()
        }
    }

    companion object {
        private val table = Tables.json("ports.json")
        val common: List<ServicePort> = table["ports"].items.map {
            ServicePort(it["port"].int!!, it["usual"].string!!, Hello.valueOf(it["hello"].string!!.uppercase()), it["tls"].bool ?: false, it["opening"].string)
        }
        /** Each protocol's own first message. None signs in with a name or changes anything. */
        private val openings: Map<String, ByteArray> = table["openings"].fields.mapValues { it.value["hex"].string!!.chunked(2).map { b -> b.toInt(16).toByte() }.toByteArray() }

        /** The common ports, and the one the person typed. That one is asked for a web page: a server that speaks first says what it is anyway. */
        fun list(typed: Int?): List<ServicePort> =
            if (typed == null || typed !in 0..65535 || common.any { it.port == typed }) common else (common + ServicePort(typed, "", Hello.WEB)).sortedBy { it.port }
    }
}

/** What answers on an open port, as far as it says. */
data class Service(
    val port: Int,
    /** The software where it is known, else the kind of service, else "Open". */
    val name: String,
    /** The kind of service, what it runs on, and anything else it said, a line each. */
    val details: List<String>,
    /** Something the owner may not want. */
    val warning: String? = null,
    /** It said enough to tell what kind of service it is. */
    val identified: Boolean = true,
) {
    private data class Finding(val kind: String, val name: String? = null, val details: List<String> = emptyList(), val warning: String? = null)

    companion object {
        /** What it is, from the first thing it sent. The bytes decide, not the port: SSH on 443 is SSH. */
        fun of(port: ServicePort, reply: ByteArray): Service {
            val found = if (reply.isEmpty()) null else reply.decodeToString().let { spoken(it, port) ?: packet(reply) ?: answer(reply, it, port) }
            if (found == null) {
                // Bytes that aren't text would read as noise.
                val line = if (reply.all { it < 0 || it >= 32 || it.toInt() in listOf(9, 10, 13) }) reply.decodeToString().tidy else ""
                return Service(port.port, "Open", listOfNotNull(
                    if (line.isNotEmpty()) "It says “$line”" else "It didn't say what it is.".takeIf { port.hello != ServicePort.Hello.NOTHING },
                    "This port is usually ${port.usual}.".takeIf { port.usual.isNotEmpty() },
                ), identified = false)
            }
            val kind = if (found.name == null) listOfNotNull("Over TLS".takeIf { port.tls }) else listOf(found.kind + if (port.tls) ", over TLS" else "")
            return Service(port.port, found.name ?: found.kind, kind + found.details, found.warning)
        }

        /** A web server that was asked in the clear and wants TLS: a TLS alert, or a page saying so. */
        fun wantsTls(reply: ByteArray): Boolean {
            if (reply.size >= 3 && (reply[0].toInt() == 0x15 || reply[0].toInt() == 0x16) && reply[1].toInt() == 3) return true
            val text = reply.copyOf(minOf(reply.size, 2048)).decodeToString()
            return text.startsWith("HTTP/") && "HTTPS" in text && HttpHead.of(text)?.status == 400
        }

        private fun lines(text: String) = text.split('\n', '\r').filter { it.isNotEmpty() }

        /** Protocols of text, each known by how its first line begins. */
        private fun spoken(text: String, port: ServicePort): Finding? {
            val lines = lines(text)
            val first = lines.firstOrNull() ?: return null
            if (first.startsWith("SSH-")) return first.split('-', limit = 3).last().let { greeting("SSH", Recog.Family.SSH, listOf(it), it) }
            if (first.startsWith("HTTP/")) return web(text)
            if (first.startsWith("RTSP/")) return HttpHead.of(text)?.fields?.get("server").let { greeting("Camera or video stream (RTSP)", Recog.Family.RTSP, listOfNotNull(it), it) }
            // Apple's own version number, which Screen Sharing on a Mac sends.
            if (first.startsWith("RFB ")) return Finding("Screen sharing (VNC)", "macOS Screen Sharing".takeIf { first.startsWith("RFB 003.889") })
            fun after(words: Int) = first.split(' ', limit = words + 1).getOrElse(words) { "" }
            if (listOf("* OK", "* PREAUTH", "* BYE").any(first::startsWith)) return greeting("Mail (IMAP)", Recog.Family.IMAP, listOf(after(2)), after(2))
            if (first.startsWith("+OK")) return greeting("Mail (POP3)", Recog.Family.POP, listOf(after(1)), after(1))

            val code = first.take(3)
            if (code !in listOf("220", "421", "554", "530") || first.getOrElse(3) { ' ' } !in " -") return null
            val said = lines.filter { it.startsWith(code) }.map { it.drop(4) }
            // FTP and SMTP greet alike, so the words decide and then the port.
            val all = said.joinToString(" ").lowercase()
            val mail = "smtp" in all || ("ftp" !in all && "SMTP" in port.usual)
            if (!mail && "ftp" !in all && port.usual != "FTP") return null
            // A greeting of several lines is matched whole, then line by line.
            val texts = (if (said.size > 1) listOf(said.joinToString("\r\n")) else emptyList()) + said
            val found = greeting(if (mail) "Mail (SMTP)" else "FTP", if (mail) Recog.Family.SMTP else Recog.Family.FTP, texts, said[0])
            return if (code == "220") found else found.copy(details = found.details + "It turns this network away")
        }

        private fun greeting(kind: String, family: Recog.Family, texts: List<String>, said: String?): Finding {
            val match = texts.firstNotNullOfOrNull { Recog.match(family, it) }
            val name = match?.software ?: match?.device
            val words = said.orEmpty().tidy
            return Finding(kind, name, listOfNotNull(
                match?.system?.let { "On $it" }, match?.device?.takeIf { match.software != null },
                // Its own words, where nothing recognized them.
                "It says “$words”".takeIf { name == null && words.isNotEmpty() },
            ))
        }

        private fun web(text: String): Finding? {
            val head = HttpHead.of(text) ?: return null
            val server = head.fields["server"]
            val program = server?.let { Recog.match(Recog.Family.HTTP, it) }
            // The page and its sign-in name the application, which the Server header seldom does.
            val app = listOfNotNull(head.title?.let { Recog.match(Recog.Family.TITLE, it) }, head.fields["www-authenticate"]?.let { Recog.match(Recog.Family.REALM, it) })
                .firstOrNull { it.software != null || it.device != null }
            val running = program?.software ?: program?.device ?: server?.tidy?.ifEmpty { null }
            // nginx's own front page names nginx, without the version its header gives.
            val name = (app?.software ?: app?.device)?.takeUnless { running?.startsWith(it) == true } ?: running
            // "nginx/1.24.0 (Ubuntu)": the comment is where a server puts its system.
            val comment = server?.substringAfter('(', "")?.substringBefore(')')?.takeIf { c -> c.isNotEmpty() && c.all { it.isLetter() } }?.tidy
            val to = head.fields["location"]?.let { runCatching { URI(it) }.getOrNull() }?.takeIf { it.host != null }
            return Finding("Web server", name, listOfNotNull(
                running?.takeIf { it != name }?.let { "Served by $it" },
                (program?.system ?: app?.system ?: comment)?.takeIf { it != name }?.let { "On $it" },
                head.title?.let { plain(it).tidy }?.takeIf { it.isNotEmpty() && it != name }?.let { "Page title “$it”" },
                when {
                    head.status in 300..399 && to != null -> "Sends visitors to ${((to.scheme?.let { "$it://" } ?: "") + to.host).tidy}"
                    head.status == 401 -> "Asks for a password"
                    head.status >= 400 -> "Answers with error ${head.status}"
                    else -> null
                },
            ))
        }

        /** The few entities titles use. */
        private fun plain(html: String) = listOf(
            "&nbsp;" to " ", "&quot;" to "\"", "&#39;" to "'", "&#039;" to "'", "&lt;" to "<", "&gt;" to ">", "&ndash;" to "–", "&mdash;" to "—", "&middot;" to "·", "&amp;" to "&",
        ).fold(html) { t, (from, to) -> t.replace(from, to) }

        /** Binary protocols whose servers speak first, or whose replies carry a mark of their own. */
        private fun packet(bytes: ByteArray): Finding? {
            val b = IntArray(bytes.size) { bytes[it].toInt() and 0xff }
            if (b.size > 3 && b[0] == 0xFF && b[1] in 0xFB..0xFE) return telnet(bytes)
            // A MySQL packet: 3 bytes of length, sequence 0, then the greeting (10) or an error (255).
            if (b.size > 6 && b[3] == 0 && (b[0] or (b[1] shl 8) or (b[2] shl 16)) == b.size - 4) {
                val end = (5 until b.size).firstOrNull { b[it] == 0 }
                if (b[4] == 10 && end != null) return bytes.decodeToString(5, end).let { greeting("MySQL or MariaDB database", Recog.Family.MYSQL, listOf(it), it) }
                if (b[4] == 0xFF) return Finding("MySQL or MariaDB database", details = listOf("It turns this device away"))
            }
            if (b.size >= 72 && b[4] == 0xFE && bytes.decodeToString(5, 8) == "SMB") return Finding("Windows file sharing (SMB)")
            return if (b.size >= 11 && b[0] == 3 && b[1] == 0 && b[5] == 0xD0) Finding("Remote Desktop") else null
        }

        private fun telnet(b: ByteArray): Finding {
            val text = java.io.ByteArrayOutputStream()
            var i = 0
            // Option negotiation: IAC, a verb and an option (RFC 854).
            while (i < b.size) if (b[i] == 0xFF.toByte()) i += 3 else text.write(b[i++].toInt())
            val banner = text.toByteArray().decodeToString().trim { it.isWhitespace() || it.isISOControl() }
            return greeting("Telnet", Recog.Family.TELNET, listOf(banner), banner).copy(warning = "Anything typed here, passwords too, travels unencrypted.")
        }

        /** Replies that mean something only as the answer to what was sent. */
        private fun answer(bytes: ByteArray, text: String, port: ServicePort): Finding? {
            val b = IntArray(bytes.size) { bytes[it].toInt() and 0xff }
            val open = "It lets anyone in without a password."
            val asks = listOf("Asks for a password")
            return when (port.send) {
                "dns_version" -> {
                    val reply = DnsReply.of(bytes.drop(2).toByteArray(), 0x626C) ?: return null
                    Finding("DNS server", details = listOfNotNull(reply.answers.mapNotNull { (it.value as? Record.Value.Text)?.text?.tidy }.firstOrNull { it.isNotEmpty() }?.let { "It says “$it”" }))
                }
                "ldap" -> {
                    // A sequence holding message 1, and an entry or a result.
                    val id = b.take(8).indexOf(2)
                    if (b[0] != 0x30 || id < 0 || b.size <= id + 3 || b[id + 1] != 1 || b[id + 2] != 1 || b[id + 3] !in 0x64..0x65) null
                    // LDAP_CAP_ACTIVE_DIRECTORY_OID (MS-ADTS section 3.1.1.3.4.3.1).
                    else Finding("Directory (LDAP)", "Active Directory".takeIf { "1.2.840.113556.1.4.800" in text })
                }
                "sql_server" -> {
                    if (b.size <= 13 || b[0] != 4 || b[8] != 0) return null
                    val at = 8 + (b[9] shl 8) + b[10]
                    if (b.size < at + 4) return null
                    // https://learn.microsoft.com/en-us/troubleshoot/sql/releases/download-and-install-latest-updates
                    // Azure SQL Database says 12 too, so that one isn't given a year.
                    val year = mapOf(11 to "2012", 13 to "2016", 14 to "2017", 15 to "2019", 16 to "2022", 17 to "2025")[b[at]]
                    Finding("Database", listOfNotNull("SQL Server", year).joinToString(" "), listOf("Version ${b[at]}.${b[at + 1]}.${(b[at + 2] shl 8) or b[at + 3]}"))
                }
                "mqtt" -> if (b.size < 4 || b[0] != 0x20 || b[1] != 2) null
                    else if (b[3] == 0) Finding("MQTT broker", warning = open) else Finding("MQTT broker", details = if (b[3] == 4 || b[3] == 5) asks else emptyList())
                "postgres" -> when (text) {
                    "S" -> Finding("PostgreSQL database", details = listOf("Offers TLS"))
                    "N" -> Finding("PostgreSQL database", details = listOf("Doesn't offer TLS"))
                    else -> null
                }
                "redis" -> when {
                    text.startsWith("+PONG") -> Finding("Redis database", warning = open)
                    text.startsWith("-NOAUTH") -> Finding("Redis database", details = asks)
                    text.startsWith("-DENIED") -> Finding("Redis database", details = listOf("It turns this device away"))
                    else -> null
                }
                else -> null
            }
        }
    }

    /** The start of an HTTP or RTSP reply, and its page's title. [fields] by lowercased name; the first of each. */
    private class HttpHead(val status: Int, val fields: Map<String, String>, val title: String?) {
        companion object {
            private val titleTag = Pattern.compile("<title[^>]*>(.*?)</title", Pattern.CASE_INSENSITIVE or Pattern.DOTALL)

            fun of(raw: String): HttpHead? {
                val text = raw.replace("\r\n", "\n")
                val lines = text.substringBefore("\n\n").split('\n')
                val status = lines[0].split(' ').filter { it.isNotEmpty() }.getOrNull(1)?.toIntOrNull() ?: return null
                val fields = lines.drop(1).filter { ':' in it }.reversed().associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim(' ', '\t') }
                val title = titleTag.matcher(text.substringAfter("\n\n", "")).takeIf { it.find() }?.group(1)?.trim()
                return HttpHead(status, fields, title)
            }
        }
    }
}

/** What came of trying one port. */
sealed interface PortReading {
    data class Open(val service: Service) : PortReading
    /** The host answered that nothing listens there. */
    data object Closed : PortReading
    /** Nothing came back: a firewall there, or this network, dropped it. */
    data object Silent : PortReading
    /** Local network access is off, so Android sent nothing. */
    data object Denied : PortReading
    data object NoAddress : PortReading
}

/** Every port tried on one host. */
data class ServiceSweep(val total: Int, val readings: Map<Int, PortReading> = emptyMap()) {
    val isDone: Boolean get() = readings.size == total
    val services: List<Service> get() = readings.values.mapNotNull { (it as? PortReading.Open)?.service }.sortedBy { it.port }
    fun ports(reading: PortReading): List<Int> = readings.filterValues { it == reading }.keys.sorted()

    /** Nearly every port "open" and few saying what they are: a proxy, VPN or firewall is accepting the connections, so they say nothing of the host. */
    val isIntercepted: Boolean get() = services.let { open -> isDone && open.size * 10 >= total * 8 && open.count { it.identified } * 3 < open.size }

    /** Null until every port has been tried. [allow] is where the platform turns local network access on. */
    fun headline(host: String, allow: String): Headline? {
        if (!isDone) return null
        val open = services
        val warned = open.filter { it.warning != null }
        val title = if (open.size == 1) "1 service found" else "${open.size} services found"
        return when {
            isIntercepted -> Headline(Headline.Level.UNKNOWN, "Can't tell what's open", "Something on the way, such as a VPN or firewall, accepts every connection.")
            warned.isNotEmpty() -> Headline(Headline.Level.WARN, title, "Check ${warned.joinToString(", and ") { "port ${it.port}, ${it.name}" }}.")
            open.isNotEmpty() -> Headline(Headline.Level.FINE, title, "Of $total common ports on $host.")
            ports(PortReading.Denied).isNotEmpty() -> Headline(Headline.Level.UNKNOWN, "Local Network is off", allow)
            ports(PortReading.NoAddress).isNotEmpty() -> Headline(Headline.Level.UNKNOWN, "No address", "$host has no address to connect to.")
            ports(PortReading.Closed).isEmpty() -> Headline(Headline.Level.UNKNOWN, "Nothing answered", "$host may be off, or a firewall may be hiding it.")
            else -> Headline(Headline.Level.FINE, "No services found", "$host answers, but none of the $total common ports is open.")
        }
    }
}
