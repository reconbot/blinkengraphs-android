package app.blinkengraphs.lookups

/** Where a domain's mail goes (spec rules/email.md, "Receiving"). */
sealed interface MailRoute {
    data class Server(val host: String, val preference: Int)

    /** Most preferred first. */
    data class Servers(val list: List<Server>) : MailRoute
    /** `MX 0 .` (RFC 7505): the domain takes no mail, on purpose. */
    data object Refused : MailRoute
    /** No MX, so mail goes to the domain's own address (RFC 5321 section 5.1). */
    data object Itself : MailRoute
    data object Unanswered : MailRoute

    /** The servers that take [domain]'s mail. */
    fun hosts(domain: String): List<String> = when (this) {
        is Servers -> list.map { it.host }
        Itself -> listOf(domain)
        Refused, Unanswered -> emptyList()
    }

    companion object {
        suspend fun read(domain: String, ask: Ask): MailRoute {
            val answer = ask(domain, RecordType.MX)
            if (answer == DnsAnswer.Failed) return Unanswered
            val servers = answer.records.mapNotNull { r -> (r.value as? Record.Value.Mail)?.let { Server(it.host, it.preference) } }
            if (servers.isEmpty()) return Itself
            val real = servers.filter { it.host.isNotEmpty() }
            return if (real.isEmpty()) Refused else Servers(real.sortedWith(compareBy({ it.preference }, { it.host })).take(Checks.servers))
        }
    }
}

/** What one mail server did on port 25. */
sealed interface MailServerReading {
    data class Greeted(val ms: Double, val encrypts: Boolean) : MailServerReading
    /** It answered, but not as a mail server that would take mail from this address. */
    data class TurnedAway(val ms: Double) : MailServerReading
    data object Refused : MailServerReading
    data object Silent : MailServerReading
    data object NoAddress : MailServerReading
}

sealed interface MailReach {
    data object All : MailReach
    data class Some(val down: Int) : MailReach
    /** Nothing answered, and neither did a mail server known to be up: many networks block port 25. */
    data object NetworkBlocks : MailReach
    data object None : MailReach

    companion object {
        /** [control] is whether a mail server known to be up answered; it is asked only when none did. */
        fun judge(readings: List<MailServerReading>, control: Boolean): MailReach {
            val up = readings.count { it is MailServerReading.Greeted || it is MailServerReading.TurnedAway }
            return when {
                up == readings.size -> All
                up > 0 -> Some(readings.size - up)
                // A missing address is the domain's own fault, whatever the network does.
                control || readings.all { it == MailServerReading.NoAddress } -> None
                else -> NetworkBlocks
            }
        }
    }
}

/** A reply as SMTP frames it (RFC 5321 section 4.2.1): `250-more` lines, then `250 last`. */
data class SmtpReply(val code: Int, val lines: List<String>) {
    /** In the reply to EHLO (RFC 3207). */
    val offersStartTls: Boolean get() = lines.drop(1).any { it.uppercase().startsWith("STARTTLS") }

    companion object {
        /** Null until the whole reply is in. */
        fun of(text: String): SmtpReply? {
            val lines = mutableListOf<String>()
            for (line in text.split('\n').dropLast(1).map { it.removeSuffix("\r") }) {
                val code = line.take(3).toIntOrNull()?.takeIf { it in 100..999 } ?: return null
                lines += line.drop(4)
                if (line.getOrNull(3) != '-') return SmtpReply(code, lines)
            }
            return null
        }
    }
}

/** Where a domain's people hand in the mail they send. It is seldom the MX, which takes other servers' mail and only on port 25 (RFC 8314 section 7.3). */
data class SendingServer(val host: String, val port: Int, val security: Security, val source: Source) {
    enum class Security {
        /** TLS from the first byte: `submissions`, port 465. */
        TLS,
        /** TLS after a STARTTLS command: `submission`, port 587. */
        STARTTLS,
    }

    /** How sure the app is that this is the server. */
    enum class Source { PUBLISHED, PROVIDER, GUESS }

    companion object {
        /** The servers to try, best first; the first that answers is the one shown. Empty only where the domain says it offers none. */
        suspend fun candidates(domain: String, route: MailRoute, ask: Ask): List<SendingServer> {
            var declined = false
            // RFC 8314 section 5.1 and RFC 6186, implicit TLS preferred.
            val published = listOf("_submissions._tcp" to Security.TLS, "_submission._tcp" to Security.STARTTLS).flatMap { (service, security) ->
                val found = ask("$service.$domain", RecordType.SRV).records.mapNotNull { it.value as? Record.Value.Service }
                // A target of "." means the service isn't offered (RFC 2782).
                if (found.isNotEmpty() && found.all { it.host.isEmpty() }) declined = true
                found.filter { it.host.isNotEmpty() && it.port > 0 }.sortedWith(compareBy({ it.priority }, { it.host }))
                    .take(Checks.limit("published_sending_servers")).map { SendingServer(it.host, it.port, security, Source.PUBLISHED) }
            }
            if (published.isNotEmpty() || declined) return published
            fun on(host: String, ports: List<Int>, source: Source) = ports.map { SendingServer(host, it, if (it == 465) Security.TLS else Security.STARTTLS, source) }
            val servers = (route as? MailRoute.Servers)?.list.orEmpty().map { it.host }
            Checks.sendingServers.firstOrNull { (mx) -> servers.any { s -> mx.any(s::endsWith) } }?.let { (_, host, ports) -> return on(host, ports, Source.PROVIDER) }
            return (listOf("smtp.$domain", "mail.$domain") + servers.take(1)).flatMap { on(it, listOf(465, 587), Source.GUESS) }
        }
    }
}

/** What came of trying to send through one. */
sealed interface SendingReading {
    data class Secure(val server: SendingServer, val ms: Double) : SendingReading
    /** It answers, but its certificate isn't one this device trusts for that name. */
    data class BadCertificate(val server: SendingServer) : SendingReading
    /** It answers on 587 without offering TLS, so a password would travel in the clear. */
    data class NoTls(val server: SendingServer) : SendingReading
    data class Silent(val server: SendingServer) : SendingReading
    /** Only guesses were left, and none answered: that is no fault of the domain's. */
    data object NotFound : SendingReading
    /** The domain says it offers none. */
    data object None : SendingReading

    companion object {
        /** Tries [candidates] together, since silent ones each take their whole timeout. The best that works is the one reported; else the best that answered at all. */
        suspend fun first(candidates: List<SendingServer>, attempt: suspend (SendingServer) -> SendingReading): SendingReading {
            val first = candidates.firstOrNull() ?: return None
            val readings = each(candidates, attempt)
            readings.firstOrNull { it is Secure }?.let { return it }
            // Any host may answer a guessed name, so only a known server is blamed.
            return candidates.zip(readings).firstOrNull { (s, r) -> s.source != SendingServer.Source.GUESS && (r is BadCertificate || r is NoTls) }?.second
                ?: if (first.source == SendingServer.Source.GUESS) NotFound else Silent(first)
        }
    }
}
