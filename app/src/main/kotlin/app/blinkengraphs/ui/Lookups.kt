package app.blinkengraphs.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.blinkengraphs.AppModel
import app.blinkengraphs.LookupStore
import app.blinkengraphs.LookupStore.Read
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.Severity
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.lookups.Bimi
import app.blinkengraphs.lookups.BuiltWith
import app.blinkengraphs.lookups.Certificate
import app.blinkengraphs.lookups.CertificateNames
import app.blinkengraphs.lookups.Contact
import app.blinkengraphs.lookups.CertificateReading
import app.blinkengraphs.lookups.DkimKey
import app.blinkengraphs.lookups.Dmarc
import app.blinkengraphs.lookups.DnsAnswer
import app.blinkengraphs.lookups.DnsHost
import app.blinkengraphs.lookups.Dnssec
import app.blinkengraphs.lookups.FetchFailure
import app.blinkengraphs.lookups.Headline
import app.blinkengraphs.lookups.Headline.Level
import app.blinkengraphs.lookups.MailHost
import app.blinkengraphs.lookups.MailReach
import app.blinkengraphs.lookups.MailRoute
import app.blinkengraphs.lookups.MailServerReading
import app.blinkengraphs.lookups.MarkCertificate
import app.blinkengraphs.lookups.MtaSts
import app.blinkengraphs.lookups.NameServerReading
import app.blinkengraphs.lookups.OwnerReading
import app.blinkengraphs.lookups.PageReading
import app.blinkengraphs.lookups.Party
import app.blinkengraphs.lookups.PortReading
import app.blinkengraphs.lookups.RecordType
import app.blinkengraphs.lookups.RegistrationReading
import app.blinkengraphs.lookups.RegistryMismatch
import app.blinkengraphs.lookups.SendingReading
import app.blinkengraphs.lookups.SendingServer
import app.blinkengraphs.lookups.Service
import app.blinkengraphs.lookups.ServicePort
import app.blinkengraphs.lookups.ServiceSweep
import app.blinkengraphs.lookups.Spf
import app.blinkengraphs.lookups.SpfSenders
import app.blinkengraphs.lookups.Spread
import app.blinkengraphs.lookups.TlsReports
import app.blinkengraphs.lookups.VerifiedServices
import app.blinkengraphs.lookups.Zone
import app.blinkengraphs.lookups.listed
import app.blinkengraphs.lookups.printable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private fun day(date: LocalDate): String = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
/** The registry's day, whatever the device's time zone. */
private fun day(at: Instant): String = day(at.atZone(ZoneOffset.UTC).toLocalDate())

/** The router, which the app reaches without knowing it by an address or a name. */
@Composable
private fun NoDomain(target: ChosenTarget) = Card(target.name, LocalPalette.current.section("network")) {
    Waiting("Your router has no public domain. Type a name such as example.com above, or your router's address to see its web certificate.")
}

// Domain

@Composable
fun DomainView(model: AppModel, s: Snapshot) {
    val p = LocalPalette.current
    val target = s.target
    val now = Instant.ofEpochSecond(s.now.toLong())
    val host = LookupStore.name(target)
    if (host == null) return if (LookupStore.isPlace(target)) PlaceView(model, target, now) else NoDomain(target)
    LaunchedEffect(target) { if (model.live) model.lookups.loadDomain(host, LookupStore.webPort(target)) }
    val d = model.lookups.domain
    when (val zone = d?.zone) {
        null -> LookupHeadline(null)
        Zone.Unanswered -> Waiting("The lookup went unanswered. Pull down to try again.")
        Zone.Missing -> Waiting("$host isn't in any domain that DNS knows.")
        is Zone.Found -> {
            LookupHeadline(d.registration?.let { r -> d.servers?.let { n -> d.certificate?.let { c -> d.dnssec?.let { Headline.domain(zone.zone, r, n, c, it, host, now) } } } })
            WhoCard(d, zone.zone)
            BuiltWithCard(d.page, host)
            RegistrationCard(d.registration, d.contacts)
            CertificateCard(d.certificate, host, LookupStore.webPort(target), lenient = false, now)
            NameServersCard(d)
            SpreadCard(d.spread)
            if (host != zone.zone) RecordsCard(d.own, "Records of $host", p)
            RecordsCard(d.records, if (host == zone.zone) "Records" else "Records of ${zone.zone}", p)
            TextsCard(d.texts)
            NamesCard(d.names, now)
        }
    }
}

/** The web server's certificate, on the port a browser would use. [lenient]: reached by address or on the person's own network, where one that doesn't fit is usual. */
@Composable
private fun CertificateCard(reading: CertificateReading?, host: String, port: Int, lenient: Boolean, now: Instant) = Card("Web certificate", LocalPalette.current.section("network"), { Note("port $port") }) {
    when (reading) {
        null -> Waiting("Connecting…")
        CertificateReading.None -> Waiting("Nothing here serves HTTPS.")
        CertificateReading.Unanswered -> Waiting("Nothing answered with a certificate.")
        is CertificateReading.Found -> {
            val c = reading.certificate
            val (level, title, detail) = when (c.fault) {
                null -> if (c.endsSoon(now)) Triple(Level.WARN, "Valid, but ends soon", "Browsers accept it for $host") else Triple(Level.FINE, "Valid", "Browsers accept it for $host")
                Certificate.Fault.EXPIRED -> Triple(if (lenient) Level.WARN else Level.BAD, "Expired", "Browsers refuse it")
                Certificate.Fault.NOT_YET_VALID -> Triple(if (lenient) Level.WARN else Level.BAD, "Not valid yet", "Browsers refuse it")
                Certificate.Fault.UNTRUSTED -> if (lenient) Triple(Level.UNKNOWN, "Not trusted", "Usual for a router or NAS, which signs its own") else Triple(Level.BAD, "Not trusted", "It isn't signed by anyone this device trusts")
                Certificate.Fault.WRONG_NAME -> if (lenient) Triple(Level.UNKNOWN, "For another name", "Usual for an address: certificates are mostly for names") else Triple(Level.BAD, "For another name", "Browsers warn that it isn't for $host")
            }
            CheckRow(level, title, detail, figure(reading.ms))
            FactRow("For", c.subject)
            c.issuer?.let { FactRow("Issued by", it) }
            FactRow("Expires", day(c.expires))
        }
    }
}

/** What can be said of an address, or of a name on the person's own network. */
@Composable
private fun PlaceView(model: AppModel, target: ChosenTarget, now: Instant) {
    val p = LocalPalette.current
    LaunchedEffect(target) { if (model.live) model.lookups.loadPlace(target) }
    val place = model.lookups.place
    if (!target.isLocal) {
        LookupHeadline(place?.owner?.let { o -> place.certificate?.let { Headline.address(target.host, o, it) } })
        Card("Network", p.section("latency"), { Note("RDAP") }) {
            when (val o = place?.owner) {
                null -> Waiting()
                OwnerReading.Unlisted -> Waiting("No registry lists it.")
                OwnerReading.Unanswered -> Waiting("The registry didn't answer.")
                is OwnerReading.Found -> {
                    FactRow("Run by", o.owner.name)
                    o.owner.network?.takeIf { it != o.owner.name }?.let { FactRow("Network", it) }
                    o.owner.country?.let { FactRow("Country", Locale.Builder().runCatching { setRegion(it).build().displayCountry }.getOrDefault(it)) }
                    FactRow("Addresses", "${o.owner.first} to ${o.owner.last}")
                }
            }
            place?.reverse?.let { FactRow("Reverse name", it.ifEmpty { "None" }, copies = it.isNotEmpty()) }
        }
    }
    CertificateCard(place?.certificate, target.host, LookupStore.webPort(target), lenient = true, now)
    Note(if (target.isLocal) "This is on your own network, so it has no public domain to look up." else "An address has no registration or name servers of its own. Type a domain to see those.")
}

@Composable
private fun PartyRow(name: String, p: Party) = EvidenceRow(name, if (p.sure) p.name else "Probably ${p.name}", p.evidence)

/** The companies behind the target, one line each. The cards below have the details. */
@Composable
private fun WhoCard(d: LookupStore.Domain, zone: String) = Card("Who runs this", LocalPalette.current.section("latency")) {
    val web = d.web
    if (d.addresses?.isEmpty() == true) EvidenceRow("Web host", "None", "The name has no address")
    else if (web == null) EvidenceRow("Web host", null)
    else {
        web.host?.let { PartyRow("Web host", it) } ?: web.front?.let { EvidenceRow("Web host", "Hidden behind ${it.name}", it.evidence) } ?: EvidenceRow("Web host", "Couldn't tell")
        if (web.host != null) web.front?.let { PartyRow("In front", it) }
    }
    d.addresses?.firstOrNull()?.let { first ->
        when (val o = d.owner) {
            null -> EvidenceRow("IP address", null)
            is OwnerReading.Found -> EvidenceRow("IP address", o.owner.name, first)
            OwnerReading.Unlisted -> EvidenceRow("IP address", "No registry lists it", first)
            OwnerReading.Unanswered -> EvidenceRow("IP address", "The registry didn't answer", first)
        }
    }
    val dns = d.servers?.let { DnsHost.read(it.map { s -> s.host }, zone) }
    if (dns == null) EvidenceRow("DNS", null) else if (dns.isEmpty()) EvidenceRow("DNS", "Couldn't tell")
    dns?.forEachIndexed { i, party -> PartyRow(if (i == 0) "DNS" else "", party) }
    when (d.route) {
        null -> EvidenceRow("Mail", null)
        MailRoute.Refused -> EvidenceRow("Mail", "Takes no mail")
        MailRoute.Itself -> EvidenceRow("Mail", "No mail servers listed")
        MailRoute.Unanswered -> EvidenceRow("Mail", "The lookup went unanswered")
        is MailRoute.Servers -> d.mail?.let { m ->
            val boxes = m.boxes
            val filter = m.filter
            if (boxes != null) PartyRow("Mail", boxes) else if (filter != null) EvidenceRow("Mail", "Hidden behind ${filter.name}", filter.evidence)
            if (boxes != null && filter != null) PartyRow("Mail filter", filter)
            if (m.senders.isNotEmpty()) EvidenceRow("Also sends", m.senders.joinToString(), "Allowed by its SPF record")
        }
    }
    EvidenceRow("Registrar", when (val r = d.registration) {
        null -> null
        is RegistrationReading.Found -> r.registration.registrar ?: "Not named"
        RegistrationReading.NotOffered, RegistrationReading.Withheld -> "Not published by this registry"
        RegistrationReading.Missing -> "The registry has no record of it"
        RegistrationReading.Unanswered -> "The registry didn't answer"
    })
    // Left out where there are none; the TXT card says what became of the lookup.
    val services = remember(d.texts) { VerifiedServices.read(d.texts?.texts.orEmpty()) }
    if (services.isNotEmpty()) EvidenceRow("Verified with", services.joinToString(), "Its TXT records prove control of the domain to these. Some may no longer be used.")
}

private val BuiltWith.Kind.title
    get() = when (this) {
        BuiltWith.Kind.SITE -> "Site"; BuiltWith.Kind.PLUGIN -> "Plugins"; BuiltWith.Kind.FRAMEWORK -> "Framework"; BuiltWith.Kind.BUILD -> "Build tool"
        BuiltWith.Kind.LIBRARY -> "Libraries"; BuiltWith.Kind.SERVICE -> "Services"; BuiltWith.Kind.SERVER -> "Server"; BuiltWith.Kind.LEFTOVER -> "Left behind"
    }

private val BuiltWith.Tool.shown get() = (if (sure) "" else "Probably ") + listOfNotNull(name, version).joinToString(" ")

/** What the target's website was made with, as far as its front page shows. */
@Composable
private fun BuiltWithCard(reading: PageReading?, host: String) {
    var open by remember(host) { mutableStateOf(emptySet<BuiltWith.Kind>()) }
    val last = (reading as? PageReading.Read)?.host
    Card("Built with", LocalPalette.current.section("upload"), { if (last != null && last != host) Words(last, Type.SMALL, LocalPalette.current.weak, lines = 1, overflow = TextOverflow.MiddleEllipsis) }) {
        when (reading) {
            null -> Waiting()
            PageReading.Unanswered -> Waiting("Its front page couldn't be read over HTTPS.")
            is PageReading.Refused -> Waiting("The site didn't give the app its front page (status ${reading.status}). Some turn away anything but a browser.")
            PageReading.NotHtml -> Waiting("Its front page isn't HTML.")
            is PageReading.Read -> {
                if (reading.made.tools.isEmpty()) Waiting("Nothing on its front page says.")
                for (kind in BuiltWith.Kind.entries) {
                    val tools = reading.made.tools.filter { it.kind == kind }
                    // A page can have dozens of these.
                    if (kind in setOf(BuiltWith.Kind.PLUGIN, BuiltWith.Kind.LIBRARY, BuiltWith.Kind.SERVICE) && tools.size > 1 && kind !in open) {
                        Box(Modifier.clickable { open = open + kind }) { EvidenceRow(kind.title, tools.joinToString { it.shown }, "Tap for what says so", copies = false) }
                    } else tools.forEachIndexed { i, t -> EvidenceRow(if (i == 0) kind.title else "", t.shown, t.evidence) }
                }
            }
        }
    }
}

private val Contact.Role.shown
    get() = when (this) { Contact.Role.REGISTRANT -> "registrant"; Contact.Role.ADMINISTRATIVE -> "admin"; Contact.Role.TECHNICAL -> "technical"; Contact.Role.BILLING -> "billing" }

@Composable
private fun RegistrationCard(reading: RegistrationReading?, contacts: Read<List<Contact>>?) {
    val r = (reading as? RegistrationReading.Found)?.registration
    Card("Registration", LocalPalette.current.section("network"), { if (r != null) Note(if (r.isWhois) "whois" else "RDAP") }) {
        when (reading) {
            null -> Waiting()
            RegistrationReading.Missing -> Waiting("The registry has no record of it.")
            RegistrationReading.Unanswered -> Waiting("The registry didn't answer.")
            RegistrationReading.NotOffered -> Waiting("This registry offers neither RDAP nor whois, so its details can't be read.")
            RegistrationReading.Withheld -> Waiting("This registry's whois server doesn't give details to apps.")
            is RegistrationReading.Found -> with(reading.registration) {
                registrar?.let { FactRow("Registrar", it) }
                expires?.let { FactRow("Expires", day(it)) }
                registered?.let { FactRow("Registered", day(it)) }
                if (status.isNotEmpty()) FactRow("Status", status)
                when (contacts) {
                    null -> EvidenceRow("Contacts", null)
                    Read.Unanswered -> FactRow("Contacts", "The registrar didn't answer", copies = false)
                    is Read.Got -> if (contacts.value.isEmpty()) FactRow("Contacts", "Not public", copies = false)
                        else for (c in contacts.value) FactRow(c.roles.joinToString { it.shown }.replaceFirstChar(Char::uppercase), c.lines)
                }
            }
        }
    }
}

@Composable
private fun NameServersCard(d: LookupStore.Domain) = Card("Name servers", LocalPalette.current.section("latency"), { Note("asked directly") }) {
    val servers = d.servers
    if (servers == null) Waiting() else {
        if (servers.isEmpty()) Waiting("None were found.")
        for (s in servers) when (val o = s.outcome) {
            is NameServerReading.Outcome.Answered -> CheckRow(Level.FINE, s.host, "Version ${o.serial}", figure(o.ms), s.host)
            is NameServerReading.Outcome.Lame -> CheckRow(Level.UNKNOWN, s.host, "Answers, but not for this domain", figure(o.ms), s.host)
            NameServerReading.Outcome.Silent -> CheckRow(Level.UNKNOWN, s.host, "No answer", copies = s.host)
            NameServerReading.Outcome.NoAddress -> CheckRow(Level.UNKNOWN, s.host, "This name has no address", copies = s.host)
        }
        (d.registration as? RegistrationReading.Found)?.let { r -> RegistryMismatch.of(r.registration.nameServers, servers.map { it.host }) }?.let { m ->
            val parts = listOfNotNull(
                m.onlyRegistry.takeIf { it.isNotEmpty() }?.let { "Only in the registration: ${it.listed()}" }, m.onlyDomain.takeIf { it.isNotEmpty() }?.let { "Only in the NS records: ${it.listed()}" },
            ).joinToString(". ")
            CheckRow(Level.WARN, "The registration doesn't match", parts, copies = parts)
        }
    }
    val (level, detail) = when (d.dnssec) {
        null -> Level.UNKNOWN to "Looking up…"
        Dnssec.SIGNED -> Level.FINE to "Signed, and the signatures hold"
        Dnssec.UNSIGNED -> Level.UNKNOWN to "Not signed"
        Dnssec.INCOMPLETE -> Level.WARN to "Signed, but the registry has no DS record for it, so nobody checks the signatures"
        Dnssec.BROKEN -> Level.BAD to "The signatures don't hold, so resolvers that check them refuse to answer"
        Dnssec.UNANSWERED -> Level.UNKNOWN to "The lookup went unanswered"
    }
    CheckRow(level, "DNSSEC", detail)
}

/** Whether a change to the domain has reached the rest of the internet. */
@Composable
private fun SpreadCard(readings: List<Spread>?) = Card("Public resolvers", LocalPalette.current.section("latency"), { Note("against the name servers") }) {
    if (readings == null) return@Card Waiting()
    if (readings.isEmpty()) return@Card Waiting("The name servers didn't answer, so there is nothing to compare with.")
    for (r in readings) when (val o = r.outcome) {
        Spread.Outcome.Same -> CheckRow(Level.FINE, r.resolver.name, "Same as the name servers")
        Spread.Outcome.Unanswered -> CheckRow(Level.UNKNOWN, r.resolver.name, "No answer")
        is Spread.Outcome.Different -> o.list.joinToString("\n") { d ->
            fun list(values: List<String>) = if (values.isEmpty()) "nothing" else values.sorted().listed()
            "${d.type}: says ${list(d.resolver)}, the name servers say ${list(d.servers)}${d.ttl?.let { ". It may keep that for $it s" }.orEmpty()}"
        }.let { CheckRow(Level.UNKNOWN, r.resolver.name, it, copies = it) }
    }
    if (readings.any { it.outcome is Spread.Outcome.Different }) Note("After a change, old answers last until they expire. Some sites answer each place differently on purpose.")
}

@Composable
private fun RecordsCard(rows: List<LookupStore.Row>?, title: String, p: Palette) = Card(title, p.section("upload")) {
    if (rows == null) Waiting()
    for (row in rows.orEmpty()) FactRow(row.type.name, when (val a = row.answer) {
        DnsAnswer.None -> listOf("None")
        DnsAnswer.Failed -> listOf("No answer")
        is DnsAnswer.Records -> a.list.filter { it.type == row.type }.map { it.value.shown }
    }, copies = row.answer.records.isNotEmpty())
}

/** Every TXT record, whole, a row each. */
@Composable
private fun TextsCard(answer: DnsAnswer?) {
    val p = LocalPalette.current
    val records = remember(answer) { answer?.records.orEmpty().filter { it.type == RecordType.TXT }.map { it.value.shown } }
    val step = 40
    var most by remember(answer) { mutableIntStateOf(step) }
    Card("TXT records", p.section("upload"), { if (records.isNotEmpty()) CopyAll(records.size) { records.joinToString("\n") } }) {
        when (answer) {
            null -> Waiting()
            DnsAnswer.None -> Waiting("None")
            DnsAnswer.Failed -> Waiting("No answer")
            is DnsAnswer.Records -> {
                records.take(most).forEachIndexed { i, record ->
                    if (i > 0) Line()
                    Copies(record, Modifier.fillMaxWidth()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                                (VerifiedServices.name(record) ?: if (record.lowercase().startsWith("v=spf1")) "SPF" else null)?.let { Words(it, weight = FontWeight.Medium) }
                                Words(record, Type.SMALL, p.weak, mono = true, anywhere = true)
                            }
                            Symbol(Symbols.copy, p.weak, size = 14.sp)
                        }
                    }
                }
                ShowMore(step, records.size - most) { most += step }
            }
        }
    }
}

/** Hostnames under the domain that public certificates name (spec rules/certificate-names.md). */
@Composable
private fun NamesCard(reading: Read<CertificateNames>?, now: Instant) {
    val p = LocalPalette.current
    val found = (reading as? Read.Got)?.value
    val names = found?.names.orEmpty()
    val step = 40
    var most by remember(reading) { mutableIntStateOf(step) }
    Card("Certificate names", p.section("network"), { if (names.isNotEmpty()) CopyAll(names.size, isCut = found?.more == true) { names.joinToString("\n") { it.name.printable(300) } } }) {
        when (reading) {
            null -> Waiting()
            Read.Unanswered -> Waiting("The certificate index didn't answer. Pull down to try again.")
            is Read.Got -> {
                if (names.isEmpty()) Waiting(if (reading.value.more) "There are more than the app reads." else "None were found.")
                names.take(most).forEachIndexed { i, n ->
                    if (i > 0) Line()
                    val shown = n.name.printable(300)
                    Copies(shown, Modifier.fillMaxWidth()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Words(shown, weight = FontWeight.Medium, anywhere = true)
                            Note(listOf(n.organization.ifEmpty { n.issuer }.printable(100, lines = 1), "${if (n.isOnlySeen) "seen" else if (n.isOver(now)) "expired" else "expires"} ${day(n.ends)}").filter { it.isNotEmpty() }.joinToString())
                        }
                    }
                }
                ShowMore(step, names.size - most) { most += step }
                if (names.isNotEmpty() && names.size <= most && reading.value.more) Note("There are more, which the app doesn't read.")
                Note("From public certificates. The list isn't complete, and a name here may not be in use.")
            }
        }
    }
}

// Email

@Composable
fun EmailView(model: AppModel, s: Snapshot) {
    val p = LocalPalette.current
    val target = s.target
    val host = LookupStore.name(target)
    if (host == null) {
        if (!LookupStore.isPlace(target)) return NoDomain(target)
        LaunchedEffect(target) { if (model.live) model.lookups.loadMail(target) }
        return Card("Mail server", p.section("latency"), { Note("port 25") }) {
            PlaceMail(model.lookups.mail, target.host)
            Note("SPF, DMARC and DKIM belong to domains. Type one to check them.")
        }
    }
    LaunchedEffect(host) { if (model.live) model.lookups.loadEmail(host) }
    val e = model.lookups.email
    LookupHeadline(e?.let(::headline))
    if (e == null) return
    SendingCard(e.sending)
    ReceivingCard(e)
    EncryptionCard(e)
    Card("Who may send as ${e.domain}", p.section("upload"), gap = 12) {
        SpfRows(e.spf, e.domain)
        DmarcRows(e.dmarc)
        DkimRows(e) { model.lookups.find(it) }
    }
    if ((e.spf as? Read.Got)?.value?.record != null) SendersCard(e.senders, e.domain)
    LogoCard(e.bimi)
}

private fun headline(e: LookupStore.Email): Headline? {
    e.receiving ?: return null
    return Headline.email(e.domain, e.route, e.reach, e.sending ?: return null, ((e.spf ?: return null) as? Read.Got)?.value, e.dmarc ?: return null, e.policy ?: return null, e.bimi ?: return null)
}

/** Most addresses take no mail, so silence isn't a fault. */
@Composable
private fun PlaceMail(mail: LookupStore.Mail?, host: String) = when (val r = mail?.reading) {
    null -> Waiting("Connecting…")
    is MailServerReading.Greeted -> CheckRow(if (r.encrypts) Level.FINE else Level.WARN, host, if (r.encrypts) "Takes mail, encrypts" else "Takes mail, doesn't encrypt", figure(r.ms), host)
    is MailServerReading.TurnedAway -> CheckRow(Level.FINE, host, "Answers, but turns this network away", figure(r.ms), host)
    MailServerReading.NoAddress -> CheckRow(Level.UNKNOWN, host, "This name has no address", copies = host)
    MailServerReading.Refused -> CheckRow(Level.UNKNOWN, host, "Doesn't run a mail server", copies = host)
    MailServerReading.Silent -> CheckRow(Level.UNKNOWN, host, if (mail.blocked) "Couldn't be tested: this network blocks port 25, as most home and cellular networks do" else "No mail server answers here")
}

@Composable
private fun SendingCard(reading: SendingReading?) = Card("Sending", LocalPalette.current.section("network"), { Note("over TLS") }) {
    fun port(s: SendingServer) = "Port ${s.port}, ${s.security}"
    when (reading) {
        null -> Waiting("Connecting…")
        is SendingReading.Secure -> CheckRow(Level.FINE, reading.server.host, "${port(reading.server)}, certificate trusted", figure(reading.ms), reading.server.host)
        is SendingReading.BadCertificate -> CheckRow(Level.WARN, reading.server.host, "${port(reading.server)}, certificate not trusted", copies = reading.server.host)
        is SendingReading.NoTls -> CheckRow(Level.WARN, reading.server.host, "Port ${reading.server.port} doesn't offer TLS", copies = reading.server.host)
        is SendingReading.Silent -> CheckRow(Level.WARN, reading.server.host, "No answer on port ${reading.server.port}", copies = reading.server.host)
        SendingReading.NotFound -> CheckRow(Level.UNKNOWN, "Not found", "The domain doesn't publish its sending server, and the usual names didn't answer on ports 465 and 587.")
        SendingReading.None -> CheckRow(Level.UNKNOWN, "None", "The domain says it has no sending server.")
    }
}

@Composable
private fun ReceivingCard(e: LookupStore.Email) = Card("Receiving", LocalPalette.current.section("latency"), { Note("port 25") }) {
    if (e.route == MailRoute.Refused) return@Card Waiting("The domain says it takes no mail.")
    if (e.route == MailRoute.Unanswered) return@Card Waiting("The lookup went unanswered.")
    val read = e.receiving ?: return@Card Waiting("Connecting…")
    val blocked = e.reach == MailReach.NetworkBlocks
    for ((server, r) in read) {
        val first = "Priority ${server.preference}"
        when (r) {
            is MailServerReading.Greeted -> CheckRow(if (r.encrypts) Level.FINE else Level.WARN, server.host, "$first, ${if (r.encrypts) "encrypts" else "doesn't encrypt"}", figure(r.ms), server.host)
            is MailServerReading.TurnedAway -> CheckRow(Level.FINE, server.host, "$first, answers but turns this network away", figure(r.ms), server.host)
            MailServerReading.NoAddress -> CheckRow(Level.BAD, server.host, "$first, this name has no address", copies = server.host)
            MailServerReading.Refused, MailServerReading.Silent -> CheckRow(if (blocked) Level.UNKNOWN else Level.BAD, server.host, "$first, ${if (blocked) "couldn't be tested" else "no answer"}", copies = server.host)
        }
    }
    if (e.route == MailRoute.Itself) Note("There is no MX record, so mail goes to the domain's own address.")
    if (blocked) Note("A mail server known to be up didn't answer either, so this network blocks port 25. Most home and cellular networks do.")
}

/** What the domain asks of senders about encryption. Both are optional, so their absence isn't a warning. */
@Composable
private fun EncryptionCard(e: LookupStore.Email) = Card("Encryption policy", LocalPalette.current.section("network"), gap = 12) {
    when (val r = e.policy) {
        null -> CheckRow(Level.UNKNOWN, "MTA-STS", "Looking up…")
        MtaSts.Reading.Unanswered -> CheckRow(Level.UNKNOWN, "MTA-STS", "The lookup went unanswered")
        MtaSts.Reading.None -> CheckRow(Level.UNKNOWN, "MTA-STS", "Not set up, so senders may deliver without encryption")
        MtaSts.Reading.BadRecord -> CheckRow(Level.WARN, "MTA-STS", "The DNS record isn't valid, so senders ignore the policy")
        is MtaSts.Reading.NoPolicy -> {
            val what = when (val why = r.why) {
                FetchFailure.Unreachable -> "didn't answer"
                FetchFailure.BadCertificate -> "has a certificate that isn't trusted"
                is FetchFailure.Status -> "answered with status ${why.code}"
                FetchFailure.Invalid -> "holds a policy that isn't valid"
            }
            CheckRow(Level.WARN, "MTA-STS", "mta-sts.${e.domain} $what, so new senders ignore the policy")
        }
        is MtaSts.Reading.Found -> {
            val what = when (r.policy.mode) { MtaSts.Mode.ENFORCE -> "Senders must encrypt"; MtaSts.Mode.TESTING -> "Being tested: senders report problems but still deliver"; MtaSts.Mode.NONE -> "Turned off" }
            val missing = r.policy.missing
            CheckRow(if (missing.isEmpty()) Level.FINE else if (r.policy.mode == MtaSts.Mode.ENFORCE) Level.BAD else Level.WARN, "MTA-STS", if (missing.isEmpty()) what else "$what.\nIt leaves out ${missing.listed()}.")
        }
    }
    when (val r = e.reports) {
        null -> CheckRow(Level.UNKNOWN, "TLS reports", "Looking up…")
        TlsReports.Unanswered -> CheckRow(Level.UNKNOWN, "TLS reports", "The lookup went unanswered")
        TlsReports.None -> CheckRow(Level.UNKNOWN, "TLS reports", "Not set up, so nobody hears of failed encryption")
        TlsReports.BadRecord -> CheckRow(Level.WARN, "TLS reports", "The DNS record isn't valid, so senders ignore it")
        is TlsReports.Found -> CheckRow(Level.FINE, "TLS reports", "Sent to ${r.to.listed()}", copies = r.to.joinToString())
    }
}

@Composable
private fun SpfRows(read: Read<Spf>?, domain: String) {
    val s = when (read) {
        null -> return CheckRow(Level.UNKNOWN, "SPF", "Looking up…")
        Read.Unanswered -> return CheckRow(Level.UNKNOWN, "SPF", "The lookup went unanswered")
        is Read.Got -> read.value
    }
    val record = s.record ?: return CheckRow(Level.WARN, "SPF", "No record")
    val rest = when (s.rest) {
        Spf.Rest.FAIL -> "Others are refused"
        Spf.Rest.SOFT_FAIL -> "Others are marked suspicious"
        Spf.Rest.NEUTRAL, null -> "Says nothing about others"
        Spf.Rest.PASS -> "Lets anyone send"
    }
    // Counting stops at the limit, and the problem says so.
    val used = if (Spf.Problem.TooManyLookups in s.problems) "" else " ${s.lookups} of ${Spf.LOOKUP_LIMIT} lookups used."
    val summary = (if (s.includes.isEmpty()) "" else "Includes ${s.includes.listed()}. ") + "$rest.$used"
    CheckRow(if (s.problems.isEmpty() && s.rest != Spf.Rest.PASS) Level.FINE else Level.WARN, "SPF", (listOf(summary) + s.problems.map { it.explained(domain) + "." }).joinToString("\n"))
    Raw(record)
}

@Composable
private fun DmarcRows(read: Dmarc.Reading?) {
    val d = when (read) {
        null -> return CheckRow(Level.UNKNOWN, "DMARC", "Looking up…")
        Dmarc.Reading.Unanswered -> return CheckRow(Level.UNKNOWN, "DMARC", "The lookup went unanswered")
        Dmarc.Reading.Missing -> return CheckRow(Level.WARN, "DMARC", "No record")
        is Dmarc.Reading.Several -> return CheckRow(Level.WARN, "DMARC", "${read.at} has more than one record, so receivers use none")
        is Dmarc.Reading.Found -> read.dmarc
    }
    val what = when (d.policy) { Dmarc.Policy.NONE -> "Failing mail is delivered anyway."; Dmarc.Policy.QUARANTINE -> "Failing mail goes to spam."; Dmarc.Policy.REJECT -> "Failing mail is refused." }
    CheckRow(if (d.policy == Dmarc.Policy.NONE) Level.WARN else Level.FINE, "DMARC",
        listOfNotNull(what, "Marked as a test, so not fully enforced.".takeIf { d.testing }, "Nobody gets the reports.".takeIf { !d.reports }).joinToString(" "))
    Raw(d.record)
}

@Composable
private fun DkimRows(e: LookupStore.Email, find: (String) -> Unit) {
    val p = LocalPalette.current
    when (val read = e.keys) {
        null -> return CheckRow(Level.UNKNOWN, "DKIM", "Trying common selectors…")
        Read.Unanswered -> return CheckRow(Level.UNKNOWN, "DKIM", "The lookup went unanswered")
        is Read.Got -> if (read.value.isEmpty()) CheckRow(Level.UNKNOWN, "DKIM", "No key under the common selectors. DNS can't list the others.") else {
            fun name(k: DkimKey) = k.selector + if (k.revoked) " (revoked)" else if (k.testing) " (testing)" else ""
            CheckRow(if (read.value.any { !it.revoked }) Level.FINE else Level.WARN, "DKIM", "Keys: ${read.value.joinToString(transform = ::name)}")
        }
    }
    for (m in e.missed) CheckRow(Level.WARN, m, "No DKIM key under this selector")
    val typed = remember(e.domain) { TextFieldState() }
    Box(Modifier.fillMaxWidth().padding(start = 28.dp).border(1.dp, p.cardEdge, RoundedCornerShape(minOf(p.cardRadius, 12.dp))).padding(12.dp)) {
        Entry(typed, "Check another selector", "Another DKIM selector", KeyboardType.Uri, ImeAction.Search) { find(typed.text.trim().toString().lowercase()); typed.clearText() }
    }
}

/** Every server the SPF record lets send, by the record that names it. */
@Composable
private fun SendersCard(senders: SpfSenders?, domain: String) {
    val p = LocalPalette.current
    val step = 12
    var most by remember(domain) { mutableIntStateOf(step) }
    val addresses = remember(senders) { senders?.addresses.orEmpty() }
    Card("Servers SPF allows", p.section("upload"), { if (addresses.isNotEmpty()) CopyAll(addresses.size) { addresses.joinToString("\n") } }) {
        if (senders == null) return@Card Waiting()
        if (senders.letsEveryoneSend) CheckRow(Level.WARN, "Everyone may send", "A record below ends in +all, so mail from any server passes SPF as $domain")
        senders.sources.take(most).forEachIndexed { i, source ->
            if (i > 0) Line()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val name = source.name.printable(300)
                Copies(name) { Words(name, weight = FontWeight.Medium) }
                val about = listOfNotNull(MailHost.sender(source.name), source.via?.let { "Included by $it" }).joinToString(". ")
                if (about.isNotEmpty()) Note(about.printable(400))
                val lines = source.lines
                for (line in lines.take(MOST_ROWS)) line.printable(1500).let { Copies(it) { Words(it, Type.SMALL, p.weak, mono = true) } }
                More(lines.size)
            }
        }
        ShowMore(step, senders.sources.size - most) { most += step }
        if (senders.isCut) Note("Too long to list whole")
    }
}

/** The logo inboxes may show beside the domain's mail. Optional, so its absence isn't a warning. */
@Composable
private fun LogoCard(reading: Bimi.Reading?) = Card("Brand logo", LocalPalette.current.section("upload"), { Note("BIMI") }, gap = 12) {
    when (reading) {
        null -> CheckRow(Level.UNKNOWN, "Record", "Looking up…")
        Bimi.Reading.Unanswered -> CheckRow(Level.UNKNOWN, "Record", "The lookup went unanswered")
        Bimi.Reading.None -> CheckRow(Level.UNKNOWN, "Record", "Not set up, so inboxes show no logo of the domain's choosing")
        is Bimi.Reading.Several -> CheckRow(Level.WARN, "Record", "${reading.at} has more than one, so inboxes use none")
        is Bimi.Reading.Declined -> { CheckRow(Level.FINE, "Record", if (reading.perSender) "The domain asks for a logo only on mail from some of its addresses" else "The domain asks for no logo"); Raw(reading.record) }
        is Bimi.Reading.BadRecord -> { CheckRow(Level.WARN, "Record", "It isn't valid, so inboxes ignore it"); Raw(reading.record) }
        is Bimi.Reading.Found -> {
            val b = reading.bimi
            CheckRow(if (b.gap == null) Level.FINE else Level.WARN, "Record", if (b.gap == null) "Asks inboxes to show a logo" else "${b.blocker.orEmpty()}, so inboxes won't show the logo")
            Raw(b.record)
            when (val logo = b.logo) {
                is Bimi.Logo.Failed -> CheckRow(Level.WARN, "Logo", "It ${logo.why.explained}")
                is Bimi.Logo.Read -> {
                    val problems = logo.logo.problems
                    val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, logo.logo.size.toLong())
                    CheckRow(if (problems.isEmpty()) Level.FINE else Level.WARN, "Logo", if (problems.isEmpty()) "In the form inboxes accept, $size" else problems.joinToString("\n") { it.explained + "." })
                    logo.logo.svg?.let { LogoPicture(it, Modifier.padding(start = 28.dp)) }
                }
            }
            MarkRows(b)
        }
    }
}

@Composable
private fun MarkRows(b: Bimi) = when (val e = b.evidence) {
    Bimi.Evidence.None -> CheckRow(Level.UNKNOWN, "Certificate", "None. Some inboxes, Gmail and Apple Mail among them, show only logos that have one")
    is Bimi.Evidence.Failed -> CheckRow(Level.WARN, "Certificate", "It ${e.why.explained}")
    is Bimi.Evidence.Read -> {
        val c = e.certificate
        CheckRow(if (e.faults.isEmpty()) Level.FINE else Level.WARN, if (c.kind == MarkCertificate.Kind.VERIFIED) "Verified Mark Certificate" else "Common Mark Certificate",
            if (e.faults.isEmpty()) "Signed by a known issuer, for this domain and this logo${if (e.revocation == Bimi.Revocation.CLEAR) ", and not revoked" else ""}"
            else e.faults.joinToString("\n") { (if (it == Bimi.Fault.WRONG_DOMAIN) "The certificate isn't for ${b.from}" else it.explained) + "." })
        Column(Modifier.padding(start = 28.dp), Arrangement.spacedBy(6.dp)) {
            c.organization?.let { FactRow("For", it) }
            c.mark?.let { FactRow("Mark", it) }
            c.issuer?.let { FactRow("Issued by", it) }
            FactRow("Expires", day(c.expires))
            if (e.revocation == Bimi.Revocation.UNKNOWN && Bimi.Fault.UNTRUSTED !in e.faults) Note("Whether it was revoked couldn't be checked.")
        }
    }
}

// Services

@Composable
fun ServicesView(model: AppModel, s: Snapshot) {
    val p = LocalPalette.current
    val target = s.target
    val store = model.services
    val sweep = store.sweep(target)
    val running = store.isRunning && sweep != null
    val address = model.targetAddress
    if (sweep == null) Card("Services on ${target.name}", p.section("network")) {
        Note("Tries ${ServicePort.list(target.port).size} common ports, such as web, mail, SSH, file sharing and databases, and reads what each says about itself. Only check a host you run or may test: its owner can see the attempts.")
    } else {
        LookupHeadline(sweep.headline(target.name, "Allow the local network in Android's settings for this app."), "Trying ${sweep.readings.size} of ${sweep.total} ports…")
        val open = sweep.services
        if (open.isNotEmpty()) Card("Open", p.section("network"), { Note("${open.size}") }, gap = 12) { for (service in open) ServiceRow(service) }
        if (!running) ShutCard(sweep)
    }
    WideButton(if (running) "Stop" else if (sweep == null) "Find services" else "Check again", address != null) { if (running) store.stop() else if (address != null) store.start(target, address) }
    if (address == null) Note("Your router's address isn't known on this connection.")
}

@Composable
private fun ServiceRow(s: Service) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().semantics(true) {}, Arrangement.spacedBy(12.dp)) {
        Words("${s.port}", color = p.weak, modifier = Modifier.widthIn(min = 48.sp.dp()), align = TextAlign.End)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Copies(s.name) { Words(s.name, color = if (s.identified) p.text else p.weak, weight = FontWeight.Medium, lines = 3) }
            for (d in s.details) Copies(d) { Words(d, Type.SMALL, p.weak, lines = 4) }
            s.warning?.let { Words(it, Type.SMALL, p.severity(Severity.WARN)) }
        }
    }
}

@Composable
private fun ShutCard(sweep: ServiceSweep) {
    val closed = sweep.ports(PortReading.Closed)
    val silent = sweep.ports(PortReading.Silent)
    val denied = sweep.ports(PortReading.Denied)
    if ((closed + silent + denied).isEmpty()) return
    Card("Not open", LocalPalette.current.section("latency")) {
        if (closed.isNotEmpty()) FactRow("Closed", closed.joinToString())
        if (silent.isNotEmpty()) { FactRow("No answer", silent.joinToString()); Note("A firewall there, or this network, drops these. Many networks block port 25.") }
        if (denied.isNotEmpty()) FactRow("Not tried", denied.joinToString())
    }
}
