package app.blinkengraphs.net

import android.net.http.X509TrustManagerExtensions
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.lookups.Ask
import app.blinkengraphs.lookups.Bimi
import app.blinkengraphs.lookups.BuiltWith
import app.blinkengraphs.lookups.Certificate
import app.blinkengraphs.lookups.CertificateNames
import app.blinkengraphs.lookups.Contact
import app.blinkengraphs.lookups.CertificateReading
import app.blinkengraphs.lookups.Checks
import app.blinkengraphs.lookups.DnsAnswer
import app.blinkengraphs.lookups.DnsReply
import app.blinkengraphs.lookups.Exchange
import app.blinkengraphs.lookups.FetchFailure
import app.blinkengraphs.lookups.Fetched
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.lookups.MailServerReading
import app.blinkengraphs.lookups.NameServerReading
import app.blinkengraphs.lookups.NetworkOwner
import app.blinkengraphs.lookups.OwnerReading
import app.blinkengraphs.lookups.PageReading
import app.blinkengraphs.lookups.Question
import app.blinkengraphs.lookups.RdapList
import app.blinkengraphs.lookups.RecordType
import app.blinkengraphs.lookups.Registration
import app.blinkengraphs.lookups.RegistrationReading
import app.blinkengraphs.lookups.SendingReading
import app.blinkengraphs.lookups.SendingServer
import app.blinkengraphs.lookups.SmtpReply
import app.blinkengraphs.lookups.WholeTexts
import app.blinkengraphs.lookups.WebReply
import app.blinkengraphs.lookups.Whois
import app.blinkengraphs.lookups.logged
import android.system.OsConstants
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.random.Random
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Sends what `:lookups` asks for: the system's resolver, a domain's own name servers, its registry, its web server and its mail servers. Every call ends by itself within a few seconds. */
object LookupSockets {
    private val log = LookupLog.shared

    private fun asked(q: Question, server: String, over: String) =
        "${q.type} ${q.name}, asked of $server over $over" + (if (q.recursive) ", to be looked up" else "") + if (q.unchecked) ", signatures unchecked" else ""

    // MARK: Names

    private suspend fun system(name: String, type: RecordType): DnsAnswer {
        val reply = log.log({ "$type $name, system resolver" }, { it?.logged ?: "No answer" }) {
            Sockets.ask("${name.removeSuffix(".")}.", type.code, null, Checks.timeoutMs("resolver").toLong())?.takeIf { it.size >= 12 }
                ?.let { DnsReply.of(it, (it[0].toInt() and 0xff shl 8) or (it[1].toInt() and 0xff)) }
        }
        return DnsAnswer.of(reply, type)
    }

    /** Over TCP, where nothing is cut to fit a datagram: each message is led by its length (RFC 1035 section 4.2.2). */
    val exchange: Exchange = { server, question ->
        withContext(Blocking) {
            runCatching {
                val id = Random.nextInt(0x10000)
                val query = DnsReply.query(id, question) ?: return@runCatching null
                log.log({ asked(question, server, "TCP") }, { it?.logged ?: "Not a DNS reply" }) {
                    val deadline = Deadline(Checks.timeoutMs("name_server").toLong())
                    Web.open(server, 53, null, deadline::orThrow).use { socket ->
                        socket.getOutputStream().write(byteArrayOf((query.size shr 8).toByte(), query.size.toByte()) + query)
                        val input = DataInputStream(Timed(socket, deadline))
                        val reply = ByteArray(input.readUnsignedShort())
                        input.readFully(reply)
                        DnsReply.of(reply, id)
                    }
                }
            }.getOrNull()
        }
    }

    val ask: Ask = WholeTexts(::system, exchange = exchange)::answer

    suspend fun nameServer(host: String, zone: String): NameServerReading = coroutineScope {
        val v4 = async { ask(host, RecordType.A) }
        val v6 = async { ask(host, RecordType.AAAA) }
        if (v4.await() == DnsAnswer.None && v6.await() == DnsAnswer.None) return@coroutineScope NameServerReading(host, NameServerReading.Outcome.NoAddress)
        // Twice: one lost datagram isn't a dead server.
        repeat(2) {
            val outcome = withContext(Blocking) {
                runCatching {
                    val id = Random.nextInt(0x10000)
                    val question = Question(zone, RecordType.SOA)
                    val query = DnsReply.query(id, question) ?: return@runCatching null
                    val start = System.nanoTime()
                    val reply = log.log({ asked(question, host, "UDP") }, { it?.logged ?: "Not a DNS reply" }) { DnsReply.of(datagram(query, host), id) }
                    reply?.let { NameServerReading.outcome(it, zone, msSince(start)) }
                }.getOrNull()
            }
            if (outcome != null) return@coroutineScope NameServerReading(host, outcome)
        }
        NameServerReading(host, NameServerReading.Outcome.Silent)
    }

    private fun datagram(query: ByteArray, host: String): ByteArray = DatagramSocket().use { socket ->
        socket.soTimeout = Checks.timeoutMs("name_server")
        socket.connect(InetSocketAddress(InetAddress.getByName(host), 53))
        socket.send(DatagramPacket(query, query.size))
        val packet = DatagramPacket(ByteArray(65_535), 65_535)
        socket.receive(packet)
        packet.data.copyOf(packet.length)
    }

    // MARK: Registries

    private suspend fun get(url: String): WebReply? = runCatching { Web.get(url, redirects = 5).reply }.getOrNull()?.takeUnless { it.isCut }
    private suspend fun text(url: String): String? = get(url)?.takeIf { it.status == 200 }?.body?.decodeToString()

    /** IANA's lists of registries, by file name. They change a few times a year. */
    private val lists = ConcurrentHashMap<String, RdapList>()

    private suspend fun list(file: String, read: (String) -> RdapList): RdapList? =
        lists[file] ?: text("https://data.iana.org/rdap/$file.json")?.let { t -> runCatching { read(t) }.getOrNull() }?.also { lists[file] = it }

    /** Who holds a public address. */
    suspend fun owner(address: String): OwnerReading {
        val url = (list(if (IpAddress.isV6(address)) "ipv6" else "ipv4", RdapList::Networks) ?: return OwnerReading.Unanswered).url(address) ?: return OwnerReading.Unlisted
        val reply = get(url) ?: return OwnerReading.Unanswered
        return when (reply.status) {
            200 -> NetworkOwner.of(reply.body.decodeToString())?.let { OwnerReading.Found(it) } ?: OwnerReading.Unanswered
            404 -> OwnerReading.Unlisted
            else -> OwnerReading.Unanswered
        }
    }

    /** A network number's own registry entry, for the provider's name. */
    suspend fun network(asn: String): String? = list("asn", RdapList::Numbers)?.url(asn)?.let { text(it) }

    /** A zone can sit below the name that was registered, so a name the registry doesn't know is tried without its first label. */
    suspend fun registration(zone: String): RegistrationReading {
        val list = list("dns", RdapList::Domains) ?: return RegistrationReading.Unanswered
        var labels = zone.split('.')
        while (labels.size >= 2) {
            val url = list.url(labels.joinToString(".")) ?: return whois(labels)
            val reply = get(url) ?: return RegistrationReading.Unanswered
            if (reply.status == 200) return Registration.of(reply.body.decodeToString())?.let { RegistrationReading.Found(it) } ?: RegistrationReading.Unanswered
            if (reply.status != 404) return RegistrationReading.Unanswered
            labels = labels.drop(1)
        }
        return RegistrationReading.Missing
    }

    /** The contacts in a registrar's own record, whose address the registry gave. Null when it didn't answer. */
    suspend fun contacts(record: String): List<Contact>? = text(record)?.let(Registration::of)?.contacts

    private val whoisServers = ConcurrentHashMap<String, Whois.Server>()

    /** The registry's whois server, where it has no RDAP. IANA is asked about the TLD alone, never the domain. */
    private suspend fun whois(name: List<String>): RegistrationReading {
        val tld = name.last()
        val server = whoisServers[tld] ?: whois(tld, Whois.ROOT)?.let(Whois::server)?.also { if (it != Whois.Server.Unanswered) whoisServers[tld] = it }
        val host = when (server) {
            is Whois.Server.At -> server.host
            Whois.Server.None -> return RegistrationReading.NotOffered
            else -> return RegistrationReading.Unanswered
        }
        var labels = name
        while (labels.size >= 2) {
            val domain = labels.joinToString(".")
            val reading = Whois.read(whois(domain, host) ?: return RegistrationReading.Unanswered, domain)
            if (reading != RegistrationReading.Missing) return reading
            labels = labels.drop(1)
        }
        return RegistrationReading.Missing
    }

    /** One question over TCP; the server closes the connection after its answer (RFC 3912). */
    private suspend fun whois(name: String, server: String): String? = withContext(Blocking) {
        val query = Whois.query(name, server) ?: return@withContext null
        // For all of it, since a server may send a byte at a time.
        val deadline = Deadline(Checks.timeoutMs("whois").toLong())
        val most = Checks.limit("whois_bytes")
        val received = java.io.ByteArrayOutputStream()
        val sent = log.send({ "whois $server\n${query.decodeToString().trim()}" })
        var failure = ""
        try {
            Web.open(server, 43, null, deadline::orThrow).use { socket ->
                socket.getOutputStream().write(query)
                val input = Timed(socket, deadline)
                val buffer = ByteArray(16_384)
                while (received.size() < most) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    received.write(buffer, 0, minOf(n, most - received.size()))
                }
            }
        } catch (e: Exception) { failure = LookupLog.failure(e) }
        sent?.reply(listOf(failure, received.toByteArray().decodeToString()).filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { "Nothing" })
        received.takeIf { it.size() > 0 }?.toByteArray()?.decodeToString()
    }

    // MARK: Web server

    private val system: X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()

    /** Accepts any certificate, for looking at what a server shows or what it is, and never for sending it anything private. */
    val anyCertificate: SSLSocketFactory = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf(@android.annotation.SuppressLint("CustomX509TrustManager") object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            @android.annotation.SuppressLint("TrustAllX509TrustManager")
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }), null)
    }.socketFactory

    /** What a web server shows for itself, read even where a browser would refuse it. The connection ends after the handshake, so no request is sent. */
    suspend fun certificate(host: String, port: Int): CertificateReading = withContext(Blocking) {
        if (port !in 1..65535) return@withContext CertificateReading.None
        val start = System.nanoTime()
        val deadline = Deadline(Checks.timeoutMs("certificate").toLong())
        var connected = false
        try {
            val session = log.log({ "TLS $host:$port, for its certificate" }, ::shown) {
                Web.open(host, port, null, deadline::orThrow).use { raw ->
                    connected = true
                    Sockets.secure(raw, host, port, deadline, anyCertificate, verify = false).session
                }
            }
            val took = msSince(start)
            val chain = chain(session)
            val own = chain.firstOrNull() ?: return@withContext CertificateReading.None
            CertificateReading.Found(Certificate.of(
                subject = Certificate.name(own.subjectX500Principal.encoded) ?: host, issuer = Certificate.name(own.issuerX500Principal.encoded),
                starts = own.notBefore.toInstant(), expires = own.notAfter.toInstant(), trusted = trusts(chain, host) || trusts(chain + missing(chain), host),
                named = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session), now = Instant.now(),
            ), took)
        } catch (e: IOException) {
            // Refused, or not TLS: there is no certificate. Silence says nothing.
            if (e.errno == OsConstants.ECONNREFUSED || e.errno == OsConstants.ECONNRESET || (connected && e is javax.net.ssl.SSLException)) CertificateReading.None else CertificateReading.Unanswered
        }
    }

    private fun chain(session: SSLSession) = runCatching { session.peerCertificates.filterIsInstance<X509Certificate>() }.getOrDefault(emptyList())

    private fun shown(session: SSLSession) = (listOf("${session.protocol} ${session.cipherSuite}") + chain(session).take(10).map {
        "${it.subjectX500Principal.name}\n  by ${it.issuerX500Principal.name}\n  ${it.notBefore.toInstant()} to ${it.notAfter.toInstant()}"
    }).joinToString("\n")

    private fun trusts(chain: List<X509Certificate>, host: String) =
        runCatching { X509TrustManagerExtensions(system).checkServerTrusted(chain.toTypedArray(), "UNKNOWN", host) }.isSuccess

    /** The certificate above the last, where the server forgot to send it. A browser fetches it too. */
    private suspend fun missing(chain: List<X509Certificate>): List<X509Certificate> {
        val url = Certificate.issuerUrl(chain.last()) ?: return emptyList()
        val bytes = runCatching { Web.get(url, limit = 65_536, plain = true, withinMs = 3000).reply }.getOrNull()?.takeIf { it.status == 200 && !it.isCut }?.body ?: return emptyList()
        return runCatching { listOf(CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate) }.getOrDefault(emptyList())
    }

    /** What the server says of itself; empty when it doesn't answer. A redirect isn't followed, since it may lead to another company's server. */
    suspend fun headers(host: String, port: Int): Map<String, String> =
        runCatching { Web.get(at(host, port), head = true, withinMs = Checks.timeoutMs("web_headers").toLong()).reply.headers }.getOrDefault(emptyMap())

    private fun at(host: String, port: Int) = "https://$host:$port/"

    /** The front page, as a browser would find it. Its scripts don't run and nothing it refers to is loaded. */
    suspend fun page(host: String, port: Int): PageReading {
        val page = runCatching { Web.get(at(host, port), redirects = 10) }.getOrElse { return PageReading.Unanswered }
        val reply = page.reply
        if (reply.status != 200) return PageReading.Refused(reply.status)
        if (reply.headers["content-type"]?.lowercase()?.contains("html") != true) return PageReading.NotHtml
        // Asked not to, some servers compress it all the same.
        val html = if (reply.headers["content-encoding"]?.lowercase()?.contains("gzip") == true) Web.unzip(reply.body) ?: return PageReading.Unanswered else reply.body
        val last = page.uri.host ?: host
        return PageReading.Read(BuiltWith.of(html.decodeToString(), reply.headers, reply.cookies, last), last)
    }

    // MARK: The certificate index

    /** Null when the index didn't answer, or with something that isn't one. */
    suspend fun certificateNames(zone: String): CertificateNames? = withContext(Blocking) {
        try { CertificateNames.search(zone, Checks.certificateNamesBlocks, ::indexPart) } catch (_: IOException) { null } catch (_: CertificateNames.Damaged) { null }
    }

    private suspend fun indexPart(path: String, range: LongRange?): ByteArray {
        val most = range?.let { (it.last - it.first + 1).toInt() } ?: CertificateNames.LIST_LIMIT
        // A reply that reaches its limit counts as cut, so one more than is wanted.
        val reply = Web.get(Checks.certificateNamesUrl + path, limit = most + 1, range = range).reply
        if (reply.status != (if (range == null) 200 else 206) || reply.isCut) throw IOException("not the part asked for")
        return reply.body
    }

    // MARK: Files a domain publishes

    private suspend fun file(url: String, limit: Int, redirects: Int): Fetched = try {
        val reply = Web.get(url, limit = limit, redirects = redirects).reply
        if (reply.status != 200) Fetched.Failed(FetchFailure.Status(reply.status)) else if (reply.isCut) Fetched.Failed(FetchFailure.Invalid) else Fetched.Data(reply.body)
    } catch (e: IOException) { Fetched.Failed(if (Web.isBadCertificate(e)) FetchFailure.BadCertificate else FetchFailure.Unreachable) }

    /** RFC 8461 section 3.3 suggests this limit, and has senders follow no redirect. */
    suspend fun policy(url: String): Fetched = file(url, 65_536, 0)

    val bimi = Bimi.Tools(
        fetch = { file(it, Web.LIMIT, 5) },
        // Issuers publish these over plain HTTP, since the list is signed.
        revocationList = { url -> runCatching { Web.get(url, plain = true, withinMs = Checks.timeoutMs("revocation_list").toLong()).reply }.getOrNull()?.takeIf { it.status == 200 && !it.isCut }?.body },
    )

    // MARK: Mail servers

    /** A mail server known to be up, asked only when none of a domain's answers on port 25. If it is silent too, the network blocks the port. */
    suspend fun port25Open(): Boolean = receivingServer(Checks.port25Control).let { it is MailServerReading.Greeted || it is MailServerReading.TurnedAway }

    suspend fun receivingServer(host: String): MailServerReading = withContext(Blocking) {
        val start = System.nanoTime()
        try {
            Smtp.with(host, 25) { mail ->
                val greeting = mail.reply()
                val took = msSince(start)
                if (greeting.code != 220) return@withContext MailServerReading.TurnedAway(took)
                val hello = mail.hello()
                quietly { mail.send("QUIT") }
                MailServerReading.Greeted(took, hello.offersStartTls)
            }
        } catch (_: UnknownHostException) { MailServerReading.NoAddress } catch (e: IOException) {
            if (e.errno == OsConstants.ECONNREFUSED) MailServerReading.Refused else MailServerReading.Silent
        }
    }

    /** Connects as a mail app would, up to the point where it would send a password. */
    suspend fun sendingServer(server: SendingServer): SendingReading = withContext(Blocking) {
        val start = System.nanoTime()
        try {
            Smtp.with(server.host, server.port) { mail ->
                if (server.security == SendingServer.Security.TLS) mail.secure()
                if (mail.reply().code != 220) return@withContext SendingReading.Silent(server)
                if (server.security == SendingServer.Security.STARTTLS) {
                    if (!mail.hello().offersStartTls) return@withContext SendingReading.NoTls(server)
                    mail.send("STARTTLS")
                    if (mail.reply().code != 220) return@withContext SendingReading.NoTls(server)
                    mail.secure()
                    if (mail.hello().code != 250) return@withContext SendingReading.Silent(server)
                }
                quietly { mail.send("QUIT") }
                SendingReading.Secure(server, msSince(start))
            }
        } catch (e: IOException) { if (Web.isBadCertificate(e)) SendingReading.BadCertificate(server) else SendingReading.Silent(server) }
    }

    /** One conversation, under one limit, so a server that says nothing can't hold the screen up. */
    private class Smtp private constructor(private val host: String, private val port: Int, /** What both said, for the log. */ private val said: StringBuilder) : AutoCloseable {
        companion object {
            inline fun <T> with(host: String, port: Int, work: (Smtp) -> T): T {
                val sent = log.send({ "SMTP $host:$port" })
                val said = StringBuilder()
                return try { Smtp(host, port, said).use(work) } catch (e: Exception) { said.append(LookupLog.failure(e)); throw e } finally { sent?.reply(said.toString().trimEnd()) }
            }
        }

        private val deadline = Deadline(Checks.timeoutMs("mail").toLong())
        private var socket: Socket = Web.open(host, port, null, deadline::orThrow)

        fun send(line: String) { said.append("> $line\n"); socket.getOutputStream().write("$line\r\n".toByteArray()) }

        /** An address literal, since a phone has no host name, and one that tells the server nothing. */
        fun hello(): SmtpReply { send("EHLO [127.0.0.1]"); return reply() }

        fun reply(): SmtpReply {
            val unread = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (unread.size() < 16_384) {
                socket.soTimeout = deadline.orThrow()
                val n = socket.getInputStream().read(buffer)
                if (n < 0) break
                unread.write(buffer, 0, n)
                SmtpReply.of(unread.toByteArray().decodeToString())?.let { said.append(unread.toByteArray().decodeToString()); return it }
            }
            said.append(unread.toByteArray().decodeToString()).append('\n')
            throw IOException("not SMTP")
        }

        /** Nothing sent before TLS began is read after it: [reply] keeps none (RFC 3207 section 4.2). */
        fun secure() { socket = Sockets.secure(socket, host, port, deadline); said.append("TLS began\n") }
        override fun close() { quietly { socket.close() } }
    }

    /** A socket's input that ends with the limit on the whole exchange. */
    private class Timed(private val socket: Socket, private val deadline: Deadline) : java.io.InputStream() {
        private val input = socket.getInputStream()
        override fun read(): Int { socket.soTimeout = deadline.orThrow(); return input.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int { socket.soTimeout = deadline.orThrow(); return input.read(b, off, len) }
    }
}
