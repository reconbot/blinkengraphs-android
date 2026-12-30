package app.blinkengraphs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.core.Probe
import app.blinkengraphs.lookups.Bimi
import app.blinkengraphs.lookups.CertificateNames
import app.blinkengraphs.lookups.Contact
import app.blinkengraphs.lookups.CertificateReading
import app.blinkengraphs.lookups.Checks
import app.blinkengraphs.lookups.DkimKey
import app.blinkengraphs.lookups.Dmarc
import app.blinkengraphs.lookups.DnsAnswer
import app.blinkengraphs.lookups.Dnssec
import app.blinkengraphs.lookups.Forward
import app.blinkengraphs.lookups.Headline
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.lookups.MailHost
import app.blinkengraphs.lookups.MailReach
import app.blinkengraphs.lookups.MailRoute
import app.blinkengraphs.lookups.MailServerReading
import app.blinkengraphs.lookups.MtaSts
import app.blinkengraphs.lookups.NameServerReading
import app.blinkengraphs.lookups.OwnerReading
import app.blinkengraphs.lookups.Outline
import app.blinkengraphs.lookups.PageReading
import app.blinkengraphs.lookups.Record
import app.blinkengraphs.lookups.RecordType
import app.blinkengraphs.lookups.RegistrationReading
import app.blinkengraphs.lookups.SendingReading
import app.blinkengraphs.lookups.SendingServer
import app.blinkengraphs.lookups.Spf
import app.blinkengraphs.lookups.SpfSenders
import app.blinkengraphs.lookups.Spread
import app.blinkengraphs.lookups.TlsReports
import app.blinkengraphs.lookups.WebHost
import app.blinkengraphs.lookups.Zone
import app.blinkengraphs.lookups.printable
import app.blinkengraphs.net.LookupSockets
import app.blinkengraphs.net.Sockets
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What the app has looked up about the target's name, held in memory. Each view asks when it is first opened for a target, and again when pulled down. */
class LookupStore(private val scope: CoroutineScope) {
    data class Address(
        /** Null when the lookup went unanswered. */
        val forward: Forward? = null,
        /** The name each address gives itself, once asked; empty for none. */
        val names: Map<String, String> = emptyMap(),
        /** Who holds the first address. */
        val owner: OwnerReading? = null,
    )

    /** A target that is an address, or a name on the person's own network: no domain, but a few of the same questions. Null while asking. */
    data class Place(val reverse: String? = null, val owner: OwnerReading? = null, val certificate: CertificateReading? = null) {
        fun headline(host: String): Headline? = Headline.address(host, owner ?: return null, certificate ?: return null)
    }

    /** [blocked]: nothing answered, and neither did a mail server known to be up. */
    data class Mail(val reading: MailServerReading, val blocked: Boolean)

    data class Row(val type: RecordType, val answer: DnsAnswer)

    /** Each null while asking. */
    data class Domain(
        val zone: Zone, val registration: RegistrationReading? = null, val servers: List<NameServerReading>? = null, val records: List<Row>? = null,
        val texts: DnsAnswer? = null, val certificate: CertificateReading? = null,
        /** The typed name's own records, where it isn't the domain itself. */
        val own: List<Row>? = null,
        val dnssec: Dnssec? = null,
        /** What public resolvers say; empty when the name servers didn't. */
        val spread: List<Spread>? = null,
        /** Empty when the name has none. */
        val addresses: List<String>? = null,
        val owner: OwnerReading? = null, val web: WebHost? = null, val route: MailRoute? = null, val mail: MailHost? = null, val page: PageReading? = null,
        /** Hostnames that public certificates name. */
        val names: Read<CertificateNames>? = null,
        /** Those the registration publishes, or the registrar where the registry has none. */
        val contacts: Read<List<Contact>>? = null,
    ) {
        /** Null until all it speaks of is in. [host] is the name typed. */
        fun headline(host: String, now: Instant): Headline? =
            Headline.domain((zone as? Zone.Found)?.zone ?: return null, registration ?: return null, servers ?: return null, certificate ?: return null, dnssec ?: return null, host, now)
    }

    data class Receiving(val server: MailRoute.Server, val reading: MailServerReading)

    /** An answer, or that none came. */
    sealed interface Read<out T> {
        data class Got<T>(val value: T) : Read<T>
        data object Unanswered : Read<Nothing>
        companion object { fun <T> of(value: T?): Read<T> = value?.let { Got(it) } ?: Unanswered }
    }

    /** Each null while asking. */
    data class Email(
        val domain: String, val route: MailRoute, val receiving: List<Receiving>? = null, val reach: MailReach? = null, val sending: SendingReading? = null,
        val spf: Read<Spf>? = null, val senders: SpfSenders? = null, val dmarc: Dmarc.Reading? = null, val keys: Read<List<DkimKey>>? = null,
        /** Selectors the person typed that no key was found under. */
        val missed: List<String> = emptyList(),
        val policy: MtaSts.Reading? = null, val reports: TlsReports? = null, val bimi: Bimi.Reading? = null,
    ) {
        /** Null until all it speaks of is in. */
        val headline: Headline?
            get() {
                receiving ?: return null
                return Headline.email(domain, route, reach, sending ?: return null, ((spf ?: return null) as? Read.Got)?.value, dmarc ?: return null, policy ?: return null, bimi ?: return null)
            }
    }

    /** The domain a subdomain is in. [domain] is null while asking, and when there is none. */
    data class Above(val host: String, val domain: String? = null, val isAsking: Boolean = true)

    var above by mutableStateOf<Above?>(null)
    var address by mutableStateOf<Address?>(null)
    var domain by mutableStateOf<Domain?>(null)
    var email by mutableStateOf<Email?>(null)
    var place by mutableStateOf<Place?>(null)
    var mail by mutableStateOf<Mail?>(null)

    /** What each of the above is of, and the work still filling it in. */
    private val jobs = mutableMapOf<View, Pair<String, Job>>()
    private enum class View(/** The app's view that shows it. */ val shownIn: TargetView) {
        ABOVE(TargetView.CONNECTION), ADDRESS(TargetView.CONNECTION), DOMAIN(TargetView.DOMAIN), EMAIL(TargetView.EMAIL), PLACE(TargetView.DOMAIN), MAIL(TargetView.EMAIL)
    }

    /** Starts [work] unless [key] was already asked for. What it finds for a target since left is dropped, since it is cancelled. */
    private fun start(view: View, host: String, again: Boolean, key: String = host, work: suspend CoroutineScope.() -> Unit): Job {
        jobs[view]?.let { (last, job) -> if (last == key && !again) return job; job.cancel() }
        return scope.launch(LookupLog.about(view.shownIn.label, host), block = work).also { jobs[view] = key to it }
    }

    /** Null where there is nothing to ask. */
    fun loadAbove(target: ChosenTarget, again: Boolean = false): Job? {
        val host = name(target)?.takeIf { !target.isPreset && Zone.canHaveAbove(it) } ?: return null
        return start(View.ABOVE, host, again) {
            // Asked again, the last answer stays up meanwhile, so nothing on screen moves.
            if (above?.host != host) above = Above(host)
            above = Above(host, Zone.above(host, LookupSockets.ask), isAsking = false)
        }
    }

    fun loadAddress(host: String, isPreset: Boolean, again: Boolean = false) = start(View.ADDRESS, host, again) {
        address = null
        val isName = IpAddress.canonical(host) == null
        val answers = if (isName) both(host) else emptyList()
        val forward = if (isName && answers.all { it == DnsAnswer.Failed }) null else Forward.of(host, answers.flatMap { it.records })
        address = Address(forward)
        val all = if (isName) forward?.addresses.orEmpty() else listOf(host)
        // The targets that come with the app are named already.
        if (!isPreset) all.firstOrNull()?.let { first -> launch { val o = LookupSockets.owner(first); address = address?.copy(owner = o) } }
        for (a in all.take(8)) { val name = Sockets.reverse(a).orEmpty(); address = address?.let { it.copy(names = it.names + (a to name)) } }
    }

    private suspend fun both(host: String) = coroutineScope { listOf(RecordType.A, RecordType.AAAA).map { async { LookupSockets.ask(host, it) } }.awaitAll() }

    fun loadPlace(target: ChosenTarget, again: Boolean = false) = start(View.PLACE, target.host, again, key = target.text) {
        place = Place()
        if (!target.isName) launch { val n = Sockets.reverse(target.host).orEmpty(); place = place?.copy(reverse = n) }
        if (!target.isLocal) launch { val o = LookupSockets.owner(target.host); place = place?.copy(owner = o) }
        launch { val c = LookupSockets.certificate(target.host, webPort(target)); place = place?.copy(certificate = c) }
    }

    fun loadMail(target: ChosenTarget, again: Boolean = false) = start(View.MAIL, target.host, again) {
        mail = null
        val reading = LookupSockets.receivingServer(target.host)
        // A refusal came from the host, so the port isn't blocked on the way.
        mail = Mail(reading, blocked = reading == MailServerReading.Silent && !target.isLocal && !LookupSockets.port25Open())
    }

    fun loadDomain(host: String, port: Int, again: Boolean = false) = start(View.DOMAIN, host, again, key = "$host:$port") {
        val ask = LookupSockets.ask
        domain = null
        val found = Zone.find(host, ask)
        domain = Domain(found)
        val zone = (found as? Zone.Found)?.zone ?: return@start
        fun set(change: Domain.() -> Domain) { domain = domain?.change() }
        launch {
            val r = LookupSockets.registration(zone)
            set { copy(registration = r) }
            val found = (r as? RegistrationReading.Found)?.registration ?: return@launch
            val contacts = found.registrarRecord?.takeIf { found.contacts.isEmpty() }?.let { Read.of(LookupSockets.contacts(it)) } ?: Read.Got(found.contacts)
            set { copy(contacts = contacts) }
        }
        launch {
            val names = ask(zone, RecordType.NS).records.filter { it.type == RecordType.NS }.mapNotNull { (it.value as? Record.Value.Host)?.host?.ifEmpty { null } }.distinct().sorted().take(Checks.servers)
            val readings = names.map { async { LookupSockets.nameServer(it, zone) } }.awaitAll()
            set { copy(servers = readings) }
            val s = Spread.read(host, names, LookupSockets.exchange).orEmpty()
            set { copy(spread = s) }
        }
        launch { val r = rows(zone, RecordType.A, RecordType.AAAA, RecordType.MX, RecordType.CAA, RecordType.SOA); set { copy(records = r) } }
        launch { val t = ask(zone, RecordType.TXT); set { copy(texts = t) } }
        launch { val c = LookupSockets.certificate(host, port); set { copy(certificate = c) } }
        if (host != zone) launch {
            // Every name is expected to have an address; the rest are shown where there are any.
            val r = rows(host, RecordType.CNAME, RecordType.A, RecordType.AAAA, RecordType.MX, RecordType.TXT)
                .filter { row -> row.type == RecordType.A || row.type == RecordType.AAAA || row.answer.records.any { it.type == row.type } }
            set { copy(own = r) }
        }
        launch { val d = Dnssec.read(zone, LookupSockets.exchange); set { copy(dnssec = d) } }
        launch {
            val headers = async { LookupSockets.headers(host, port) }
            val forward = Forward.of(host, both(host).flatMap { it.records })
            set { copy(addresses = forward.addresses) }
            val owner = LookupSockets.owner(forward.addresses.firstOrNull() ?: return@launch)
            set { copy(owner = owner) }
            val w = WebHost.of(forward.chain, headers.await(), (owner as? OwnerReading.Found)?.owner)
            set { copy(web = w) }
        }
        launch { val p = LookupSockets.page(host, port); set { copy(page = p) } }
        launch { val n = LookupSockets.certificateNames(zone); set { copy(names = Read.of(n)) } }
        launch {
            var name = zone
            var route = MailRoute.read(name, ask)
            // `www` can be a zone of its own, with the mail at the domain above it.
            if (route == MailRoute.Itself) (Zone.find(name.substringAfter('.', ""), ask) as? Zone.Found)?.let { above ->
                val higher = MailRoute.read(above.zone, ask)
                if (higher is MailRoute.Servers) { name = above.zone; route = higher }
            }
            val servers = (route as? MailRoute.Servers)?.list ?: return@launch set { copy(route = route) }
            val texts = async { ask(name, RecordType.TXT).texts }
            val leads = ask("autodiscover.$name", RecordType.CNAME).records.firstNotNullOfOrNull { (it.value as? Record.Value.Host)?.host }
            val m = MailHost.of(servers.map { it.host }, name, texts.await().firstOrNull { it.lowercase().startsWith("v=spf1 ") }, leads)
            set { copy(route = route, mail = m) }
        }
    }

    private suspend fun rows(name: String, vararg types: RecordType) = coroutineScope { types.map { async { Row(it, LookupSockets.ask(name, it)) } }.awaitAll() }

    fun loadEmail(host: String, again: Boolean = false) = start(View.EMAIL, host, again) {
        val ask = LookupSockets.ask
        email = null
        // `www.example.com` takes no mail itself; its domain does.
        var name = host
        var route = MailRoute.read(host, ask)
        if (route == MailRoute.Itself) (Zone.find(host, ask) as? Zone.Found)?.zone?.takeIf { it != host }?.let { name = it; route = MailRoute.read(it, ask) }
        email = Email(name, route)
        fun set(change: Email.() -> Email) { email = email?.change() }
        launch {
            val servers = when (val r = route) {
                is MailRoute.Servers -> r.list
                MailRoute.Itself -> listOf(MailRoute.Server(name, 0))
                MailRoute.Refused, MailRoute.Unanswered -> emptyList()
            }
            val read = servers.map { async { Receiving(it, LookupSockets.receivingServer(it.host)) } }.awaitAll()
            val readings = read.map { it.reading }
            var reach = if (read.isEmpty()) null else MailReach.judge(readings, control = false)
            if (reach == MailReach.NetworkBlocks) reach = MailReach.judge(readings, control = LookupSockets.port25Open())
            set { copy(receiving = read, reach = reach) }
        }
        launch {
            val s = if (route == MailRoute.Refused) SendingReading.None else SendingReading.first(SendingServer.candidates(name, route, ask), LookupSockets::sendingServer)
            set { copy(sending = s) }
        }
        launch {
            val s = Spf.read(name, ask)
            set { copy(spf = Read.of(s)) }
            // Takes longer than judging the record.
            val all = SpfSenders.read(name, s?.record ?: return@launch, ask)
            set { copy(senders = all) }
        }
        launch {
            val d = Dmarc.read(name, ask)
            set { copy(dmarc = d) }
            // Whether inboxes show a logo depends on DMARC.
            val b = Bimi.read(name, d, Instant.now(), ask, LookupSockets.bimi)
            set { copy(bimi = b) }
        }
        launch { val k = DkimKey.find(name, ask = ask); set { copy(keys = Read.of(k)) } }
        launch { val p = MtaSts.read(name, route.hosts(name), ask, LookupSockets::policy); set { copy(policy = p) } }
        launch { val r = TlsReports.read(name, ask); set { copy(reports = r) } }
    }

    /** Looks for a DKIM key under a selector the person typed. */
    fun find(selector: String) {
        val name = email?.domain ?: return
        if (!DkimKey.isSelector(selector)) return
        scope.launch(LookupLog.about(View.EMAIL.shownIn.label, jobs[View.EMAIL]?.first ?: name)) {
            val found = DkimKey.find(name, listOf(selector), ask = LookupSockets.ask) ?: return@launch
            val e = email?.takeIf { it.domain == name } ?: return@launch
            val keys = (e.keys as? Read.Got)?.value.orEmpty()
            email = found.firstOrNull()?.let { e.copy(keys = Read.Got((keys + it).distinct())) } ?: e.copy(missed = (e.missed + selector).distinct())
        }
    }

    /** What each view shows of [target], for the debug report: its headline, and the fields every other wording on screen follows from. */
    fun outline(target: ChosenTarget, now: Instant): List<Pair<TargetView, String>> {
        fun entry(view: View, key: String, value: Any?, headline: Headline? = null) =
            value?.takeIf { jobs[view]?.first == key }?.let { view.shownIn to listOfNotNull(headline?.quoted, Outline.text(it)).joinToString("\n") }
        val host = target.host
        return listOfNotNull(
            entry(View.ADDRESS, host, address), entry(View.DOMAIN, "$host:${webPort(target)}", domain, domain?.headline(host, now)), entry(View.PLACE, target.text, place, place?.headline(host)),
            entry(View.EMAIL, host, email, email?.headline), entry(View.MAIL, host, mail),
        )
    }

    companion object {
        val Headline.quoted get() = "  \"${title.printable(300, lines = 1)}. ${note.printable(600, lines = 1)}\""

        /** The name to look up; null for an address or a host on the person's own network. */
        fun name(target: ChosenTarget): String? = target.host.takeIf { target.isName && !target.isLocal }

        /** Where its certificate is: the port of an `https` link, else 443. */
        fun webPort(target: ChosenTarget): Int = target.port?.takeIf { target.web == Probe.Scheme.HTTPS } ?: 443

        /** The router is known only as the way out, so there is no address to ask. */
        fun isPlace(target: ChosenTarget) = name(target) == null && !target.isGateway
    }
}
