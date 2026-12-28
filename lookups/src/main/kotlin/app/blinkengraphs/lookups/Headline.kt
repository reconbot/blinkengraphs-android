package app.blinkengraphs.lookups

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.ceil

/** The one line a view of lookups opens with: the worst thing found, in plain words. */
data class Headline(val level: Level, val title: String, val note: String) {
    enum class Level { FINE, UNKNOWN, WARN, BAD }

    companion object {
        /** [host] is the name typed, which the certificate is for; [zone] is the domain it is in (spec rules/domain.md, "Headline"). */
        fun domain(zone: String, registration: RegistrationReading, servers: List<NameServerReading>, certificate: CertificateReading, dnssec: Dnssec, host: String, now: Instant): Headline {
            val registered = (registration as? RegistrationReading.Found)?.registration
            registered?.expires?.let { expires ->
                val days = daysLeft(expires, now)
                if (days < 0) return Headline(Level.BAD, "The registration has expired", "$zone ran out ${count(-days, "day")} ago")
                if (days <= Checks.registrationEndsSoonDays) return Headline(Level.WARN, if (days == 0) "The registration ends today" else "The registration ends in ${count(days, "day")}", zone)
            }
            if (dnssec == Dnssec.BROKEN) return Headline(Level.BAD, "DNSSEC is broken", "Its signatures don't hold, so many networks can't find $zone")
            certificate(certificate, host, now)?.let { return it }
            if (registered != null && RegistryMismatch.of(registered.nameServers, servers.map { it.host }) != null) {
                return Headline(Level.WARN, "The registry lists other name servers", "$zone's registration and its NS records don't match")
            }
            val up = servers.count { it.outcome is NameServerReading.Outcome.Answered }
            return Headline(Level.FINE, "The domain is working", if (servers.isEmpty()) zone else "$up of ${count(servers.size, "name server")} answered")
        }

        /** Null when there is nothing to warn of. */
        private fun certificate(reading: CertificateReading, host: String, now: Instant): Headline? {
            val c = (reading as? CertificateReading.Found)?.certificate ?: return null
            val days = daysLeft(c.expires, now)
            return when (c.fault) {
                Certificate.Fault.EXPIRED -> Headline(Level.BAD, "The web certificate has expired", "It ran out ${count(maxOf(1, -days), "day")} ago, so browsers refuse $host")
                Certificate.Fault.NOT_YET_VALID -> Headline(Level.BAD, "The web certificate isn't valid yet", "Browsers refuse $host until it is")
                Certificate.Fault.UNTRUSTED -> Headline(Level.BAD, "The web certificate isn't trusted", "Browsers warn before they open $host")
                Certificate.Fault.WRONG_NAME -> Headline(Level.BAD, "The web certificate is for another name", "Browsers warn before they open $host")
                null -> if (!c.endsSoon(now)) null
                    else Headline(Level.WARN, if (days <= 1) "The web certificate ends within a day" else "The web certificate ends in ${count(days, "day")}", "$host's renewal looks overdue")
            }
        }

        /** Of an address: what a registry and its web server say of it. */
        fun address(address: String, owner: OwnerReading, certificate: CertificateReading): Headline {
            val c = (certificate as? CertificateReading.Found)?.certificate
            // A certificate for names, not this address, is how shared servers work, so it isn't a fault here.
            if (c?.fault == Certificate.Fault.EXPIRED) return Headline(Level.WARN, "Its web certificate has expired", c.subject)
            return when (owner) {
                is OwnerReading.Found -> Headline(Level.FINE, "Run by ${owner.owner.name}", address)
                OwnerReading.Unlisted -> Headline(Level.UNKNOWN, "No registry lists this address", address)
                OwnerReading.Unanswered -> Headline(Level.UNKNOWN, "The registry didn't answer", address)
            }
        }

        /** spec rules/email.md, "Headline". */
        fun email(
            domain: String, route: MailRoute, reach: MailReach?, sending: SendingReading, spf: Spf?, dmarc: Dmarc.Reading, policy: MtaSts.Reading, bimi: Bimi.Reading,
        ): Headline {
            fun warn(title: String, note: String) = Headline(Level.WARN, title, note)
            if (route == MailRoute.Unanswered) return Headline(Level.UNKNOWN, "Email couldn't be checked", "The lookup for $domain went unanswered")
            if (reach == MailReach.None) {
                return if (route == MailRoute.Itself) warn("No mail servers are listed", "$domain has no MX record, and nothing answers mail there")
                else Headline(Level.BAD, "No mail server is answering", "Mail to $domain is waiting or bouncing")
            }
            (policy as? MtaSts.Reading.Found)?.policy?.takeIf { it.mode == MtaSts.Mode.ENFORCE && it.missing.isNotEmpty() }?.let {
                return Headline(Level.BAD, "Some senders can't deliver", "The MTA-STS policy leaves out ${it.missing.joinToString()}")
            }
            if (sending is SendingReading.BadCertificate) return warn("The sending server's certificate isn't trusted", "${sending.server.host} on port ${sending.server.port}")
            if (sending is SendingReading.NoTls) return warn("The sending server doesn't encrypt", "${sending.server.host} on port ${sending.server.port} doesn't offer TLS")
            spf?.problems?.firstOrNull { it.isFatal }?.let { return warn("SPF is broken", it.explained(domain)) }
            val forged = "The From address can be forged"
            when (dmarc) {
                Dmarc.Reading.Missing -> return warn(forged, "There is no DMARC record")
                is Dmarc.Reading.Several -> return warn(forged, "${dmarc.at} has more than one DMARC record, so receivers use none")
                is Dmarc.Reading.Found -> if (dmarc.dmarc.policy == Dmarc.Policy.NONE) return warn(forged, "DMARC is set to take no action")
                Dmarc.Reading.Unanswered -> {}
            }
            if (reach is MailReach.Some) return warn(if (reach.down == 1) "One mail server isn't answering" else "${reach.down} mail servers aren't answering", "Others are, so mail still arrives")
            if (sending is SendingReading.Silent) return warn("The sending server isn't answering", "${sending.server.host} didn't answer on port ${sending.server.port}")
            if (spf != null && spf.record == null) return warn("There is no SPF record", "Receivers can't tell which servers may send for $domain")
            if (spf == null || dmarc == Dmarc.Reading.Unanswered || spf.problems.any { it is Spf.Problem.Unanswered }) {
                return Headline(Level.UNKNOWN, "Some of it couldn't be read", "A lookup went unanswered. Pull down to try again.")
            }
            spf.problems.firstNotNullOfOrNull { it as? Spf.Problem.Ignored }?.let { return warn("Part of the SPF record is ignored", "Receivers skip ${it.terms.joinToString(" ").printable(200, 1)}") }
            // A logo is optional, so only one the domain asks for and won't get is worth a line.
            val noLogo = "The brand logo won't show"
            when (bimi) {
                is Bimi.Reading.BadRecord -> return warn(noLogo, "The BIMI record isn't valid")
                is Bimi.Reading.Several -> return warn(noLogo, "${bimi.at} has more than one BIMI record, so inboxes use none")
                is Bimi.Reading.Found -> bimi.bimi.blocker?.let { return warn(noLogo, it) }
                Bimi.Reading.None, is Bimi.Reading.Declined, Bimi.Reading.Unanswered -> {}
            }
            if (route == MailRoute.Refused) return Headline(Level.FINE, "Takes no email, on purpose", "$domain says so in its MX record")
            if (reach == MailReach.NetworkBlocks) {
                return if (sending is SendingReading.Secure) Headline(Level.FINE, "Email is set up well", "Receiving couldn't be tested: this network blocks port 25")
                else Headline(Level.UNKNOWN, "The records are in order", "This network blocks port 25, so receiving wasn't tested")
            }
            return Headline(Level.FINE, "Email is set up well", domain)
        }

        fun daysLeft(date: Instant, now: Instant): Int = ceil((date.epochSecond - now.epochSecond) / 86_400.0).toInt()
        fun daysLeft(date: LocalDate, now: Instant): Int = daysLeft(date.atStartOfDay(ZoneOffset.UTC).toInstant(), now)
        fun count(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"
    }
}
