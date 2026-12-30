package app.blinkengraphs.lookups

import app.blinkengraphs.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The spec's `vectors/lookups/` against this code. */
class LookupsVectorTest {
    @Test fun text() = Spec.check("text") { c ->
        val t = c["text"].string!!
        if (c["fit"].string == "line") t.tidy else t.printable(c["limit"].int!!, c["lines"].int!!)
    }

    @Test fun zone() = Spec.check("zone") { c ->
        when (val z = Zone.find(c["host"].string!!, ask(c))) { is Zone.Found -> obj("reading" to "zone", "zone" to z.zone); Zone.Missing -> obj("reading" to "missing"); Zone.Unanswered -> obj("reading" to "unanswered") }
    }

    @Test fun domainAbove() = Spec.check("domain-above") { c ->
        val above = Zone.above(c["host"].string!!, ask(c))
        // The button's room is held only where one can come.
        if (above != null) assertTrue(Zone.canHaveAbove(c["host"].string!!))
        above?.let(::JsonPrimitive) ?: JsonNull
    }

    @Test fun spf() = Spec.check("spf") { c ->
        Spf.read(c["domain"].string!!, ask(c))?.let { s ->
            obj("record" to s.record, "includes" to s.includes, "lookups" to s.lookups, "problems" to s.problems.map(::problem),
                "rest" to if (s.rest == Spf.Rest.SOFT_FAIL) "softfail" else s.rest, "broken" to s.problems.any { it.isFatal })
        }
    }
    private fun problem(p: Spf.Problem) = when (p) {
        Spf.Problem.SeveralRecords -> obj("kind" to "several-records")
        is Spf.Problem.Syntax -> obj("kind" to "syntax", "term" to p.term, "domain" to p.domain)
        Spf.Problem.TooManyLookups -> obj("kind" to "too-many-lookups")
        is Spf.Problem.TooManyVoidLookups -> obj("kind" to "too-many-void-lookups", "names" to p.names)
        is Spf.Problem.TooManyMailServers -> obj("kind" to "too-many-mail-servers", "name" to p.name)
        is Spf.Problem.Broken -> obj("kind" to "broken-include", "name" to p.name)
        is Spf.Problem.Unanswered -> obj("kind" to "unanswered", "name" to p.name)
        Spf.Problem.UsesPtr -> obj("kind" to "uses-ptr")
        is Spf.Problem.Ignored -> obj("kind" to "ignored", "terms" to p.terms)
        is Spf.Problem.Repeated -> obj("kind" to "repeated-include", "name" to p.name)
        Spf.Problem.OldType -> obj("kind" to "old-type")
    }

    @Test fun spfTerms() = Spec.check("spf-terms") { SpfTerm.of(it["term"].string!!) != null }

    @Test fun spfSenders() = Spec.check("spf-senders") { c ->
        val s = SpfSenders.read(c["domain"].string!!, c["record"].string!!, ask(c))
        obj("addresses" to s.addresses, "everyone" to s.letsEveryoneSend, "cut" to s.isCut, "sources" to s.sources.map { obj("name" to it.name, "via" to it.via, "lines" to it.lines) })
    }

    @Test fun dmarc() {
        Spec.check("dmarc") { c ->
            when (val r = Dmarc.read(c["domain"].string!!, ask(c))) {
                is Dmarc.Reading.Found -> r.dmarc.let { obj("reading" to "found", "from" to it.from, "policy" to it.policy, "testing" to it.testing, "reports" to it.reports) }
                Dmarc.Reading.Missing -> obj("reading" to "missing")
                is Dmarc.Reading.Several -> obj("reading" to "several", "at" to r.at)
                Dmarc.Reading.Unanswered -> obj("reading" to "unanswered")
            }
        }
        Spec.check("dmarc", "walks") { Dmarc.treeWalk(it["domain"].string!!) }
    }

    @Test fun dkim() {
        Spec.check("dkim") { c -> DkimKey.find(c["domain"].string!!, c["selectors"].strings, "zz", ask(c))?.map { obj("selector" to it.selector, "revoked" to it.revoked, "testing" to it.testing) } }
        Spec.check("dkim", "selectors") { DkimKey.isSelector(it["text"].string!!) }
    }

    private fun failure(f: FetchFailure) = when (f) { FetchFailure.Unreachable -> "unreachable"; FetchFailure.BadCertificate -> "bad-certificate"; is FetchFailure.Status -> "status ${f.code}"; FetchFailure.Invalid -> "invalid" }
    private fun failure(j: JsonElement?): Fetched.Failed? = (j["status"].int?.let { FetchFailure.Status(it) } ?: j["failed"].string?.let { if (it == "bad-certificate") FetchFailure.BadCertificate else FetchFailure.Unreachable })?.let { Fetched.Failed(it) }

    @Test fun mtaSts() = Spec.check("mta-sts") { c ->
        val file = failure(c["file"]) ?: Fetched.Data(c["file"]["text"].string!!.toByteArray())
        when (val r = MtaSts.read(c["domain"].string!!, c["mail"].strings, ask(c)) { file }) {
            is MtaSts.Reading.Found -> r.policy.let { obj("reading" to "found", "mode" to it.mode, "servers" to it.servers, "missing" to it.missing) }
            MtaSts.Reading.None -> obj("reading" to "none")
            MtaSts.Reading.BadRecord -> obj("reading" to "bad-record")
            is MtaSts.Reading.NoPolicy -> obj("reading" to "no-policy", "why" to failure(r.why))
            MtaSts.Reading.Unanswered -> obj("reading" to "unanswered")
        }
    }

    @Test fun tlsReports() = Spec.check("tls-reports") { c ->
        when (val r = TlsReports.read(c["domain"].string!!, ask(c))) {
            is TlsReports.Found -> obj("reading" to "found", "to" to r.to)
            TlsReports.None -> obj("reading" to "none")
            TlsReports.BadRecord -> obj("reading" to "bad-record")
            TlsReports.Unanswered -> obj("reading" to "unanswered")
        }
    }

    @Test fun mailRoute() = Spec.check("mail-route") { c ->
        when (val r = MailRoute.read(c["domain"].string!!, ask(c))) {
            is MailRoute.Servers -> obj("reading" to "servers", "servers" to r.list.map { obj("host" to it.host, "preference" to it.preference) })
            MailRoute.Refused -> obj("reading" to "refused")
            MailRoute.Itself -> obj("reading" to "itself")
            MailRoute.Unanswered -> obj("reading" to "unanswered")
        }
    }

    @Test fun mailReach() = Spec.check("mail-reach") { c ->
        val readings = c["readings"].strings.map {
            when (it) {
                "greeted" -> MailServerReading.Greeted(1.0, true); "turned-away" -> MailServerReading.TurnedAway(1.0)
                "refused" -> MailServerReading.Refused; "silent" -> MailServerReading.Silent; else -> MailServerReading.NoAddress
            }
        }
        when (val r = MailReach.judge(readings, c["control"].bool!!)) {
            MailReach.All -> obj("reach" to "all")
            is MailReach.Some -> obj("reach" to "some", "down" to r.down)
            MailReach.NetworkBlocks -> obj("reach" to "network-blocks")
            MailReach.None -> obj("reach" to "none")
        }
    }

    @Test fun smtpReply() = Spec.check("smtp-reply") { c -> SmtpReply.of(c["text"].string!!)?.let { obj("code" to it.code, "starttls" to it.offersStartTls) } }

    private fun server(s: SendingServer) = obj("host" to s.host, "port" to s.port, "security" to s.security, "source" to s.source)
    private fun server(j: JsonElement?) = SendingServer(j["host"].string!!, j["port"].int!!, SendingServer.Security.valueOf(j["security"].string!!.uppercase()), SendingServer.Source.valueOf(j["source"].string!!.uppercase()))
    private fun sending(j: JsonElement?): SendingReading = when (j["outcome"].string) {
        "secure" -> SendingReading.Secure(server(j["server"]), 1.0)
        "bad-certificate" -> SendingReading.BadCertificate(server(j["server"]))
        "no-tls" -> SendingReading.NoTls(server(j["server"]))
        "silent" -> SendingReading.Silent(server(j["server"]))
        "not-found" -> SendingReading.NotFound
        else -> SendingReading.None
    }

    @Test fun sendingServers() = Spec.check("sending-servers") { c ->
        SendingServer.candidates(c["domain"].string!!, MailRoute.read(c["domain"].string!!, ask(c)), ask(c)).map(::server)
    }

    @Test fun sendingReading() = Spec.check("sending-reading") { c ->
        val tried = c["tried"].items.associate { server(it["server"]) to sending(it) }
        when (val r = SendingReading.first(tried.keys.toList()) { tried.getValue(it) }) {
            is SendingReading.Secure -> obj("outcome" to "secure", "server" to server(r.server))
            is SendingReading.BadCertificate -> obj("outcome" to "bad-certificate", "server" to server(r.server))
            is SendingReading.NoTls -> obj("outcome" to "no-tls", "server" to server(r.server))
            is SendingReading.Silent -> obj("outcome" to "silent", "server" to server(r.server))
            SendingReading.NotFound -> obj("outcome" to "not-found")
            SendingReading.None -> obj("outcome" to "none")
        }
    }

    private fun fixture(name: String) = Spec.bytes("vectors/lookups/bimi/$name")

    private suspend fun bimi(c: JsonElement): Bimi.Reading {
        fun fetched(j: JsonElement?): Fetched = if (j !is JsonObject) Fetched.Failed(FetchFailure.Unreachable)
            else failure(j) ?: Fetched.Data(j["file"].string?.let(::fixture) ?: j["text"].string!!.toByteArray())
        val lists = c["lists"]?.takeIf { it is JsonArray }?.strings
        val domain = c["domain"].string!!
        return Bimi.read(domain, Dmarc.read(domain, ask(c)), Instant.ofEpochSecond(1_780_272_000), ask(c), Bimi.Tools(
            fetch = { if (it.endsWith(".pem")) fetched(c["certificate"]) else fetched(c["logo"]) },
            revocationList = { url -> url.substringAfterLast('/').takeIf { lists == null || it in lists }?.let(::fixture) },
            holds = { chain, _ -> (c["chain_holds"].bool ?: true) && chain.size == 3 }, signed = { _, _ -> c["lists_signed"].bool ?: true },
        ))
    }

    private fun problems(logo: BrandLogo) = logo.problems.map {
        when (it) {
            BrandLogo.Problem.NotSvg -> obj("kind" to "not-svg")
            BrandLogo.Problem.Profile -> obj("kind" to "profile")
            BrandLogo.Problem.NoTitle -> obj("kind" to "no-title")
            is BrandLogo.Problem.Forbidden -> obj("kind" to "forbidden", "elements" to it.elements)
            is BrandLogo.Problem.Large -> obj("kind" to "large", "bytes" to it.bytes)
        }
    }

    @Test fun bimi() = Spec.check("bimi") { c ->
        when (val r = bimi(c)) {
            Bimi.Reading.None -> obj("reading" to "none")
            is Bimi.Reading.Declined -> obj("reading" to "declined", "per_sender" to r.perSender)
            is Bimi.Reading.Several -> obj("reading" to "several", "at" to r.at)
            is Bimi.Reading.BadRecord -> obj("reading" to "bad-record")
            Bimi.Reading.Unanswered -> obj("reading" to "unanswered")
            is Bimi.Reading.Found -> r.bimi.let { b ->
                obj("reading" to "found", "from" to b.from, "gap" to b.gap, "blocker" to b.blocker,
                    "logo" to when (val l = b.logo) { is Bimi.Logo.Read -> obj("problems" to problems(l.logo)); is Bimi.Logo.Failed -> obj("failed" to failure(l.why)) },
                    "certificate" to when (val e = b.evidence) {
                        Bimi.Evidence.None -> null
                        is Bimi.Evidence.Failed -> obj("failed" to failure(e.why))
                        is Bimi.Evidence.Read -> e.certificate.let { m ->
                            obj("kind" to m.kind, "mark" to m.mark, "organization" to m.organization, "issuer" to m.issuer, "names" to m.names,
                                "expires" to m.expires.toString().take(10), "revocation" to e.revocation, "faults" to e.faults)
                        }
                    })
            }
        }
    }

    @Test fun brandLogo() = Spec.check("brand-logo") { c -> problems(BrandLogo.of(c["svg"].string!!.replace("{}", "a".repeat(c["fill"].int ?: 0)).toByteArray())) }

    @Test fun registryMismatch() = Spec.check("registry-mismatch") { c ->
        RegistryMismatch.of(c["registry"].strings, c["domain"].strings)?.let { obj("only_registry" to it.onlyRegistry, "only_domain" to it.onlyDomain) }
    }

    @Test fun forward() = Spec.check("forward") { c ->
        Forward.of(c["host"].string!!, c["records"].items.map { record(it["name"].string!!, RecordType.valueOf(it["type"].string!!), it["value"].string!!, it["ttl"].int!!.toLong()) })
            .let { obj("chain" to it.chain, "addresses" to it.addresses, "ttl" to it.ttl) }
    }

    @Test fun spread() = Spec.check("spread") { c ->
        Spread.read(c["host"].string!!, c["servers"].strings, exchange(c) { it.type.name })?.map { s ->
            when (val o = s.outcome) {
                Spread.Outcome.Same -> obj("resolver" to s.resolver.name, "outcome" to "same")
                Spread.Outcome.Pool -> obj("resolver" to s.resolver.name, "outcome" to "pool")
                Spread.Outcome.Unanswered -> obj("resolver" to s.resolver.name, "outcome" to "unanswered")
                is Spread.Outcome.Different -> obj("resolver" to s.resolver.name, "outcome" to "different",
                    "differences" to o.list.map { obj("type" to it.type.name, "resolver" to it.resolver.sorted(), "servers" to it.servers.sorted(), "ttl" to it.ttl) })
            }
        }
    }

    @Test fun aDifferenceIsToldShort() {
        fun told(resolver: List<String>, servers: List<String>, ttl: Long? = null) = Spread.Difference(RecordType.A, resolver, servers, ttl).told
        assertEquals("A: says 1, 2 and 2 more, the name servers say 9. It may keep that for 60 s", told(listOf("4", "3", "2", "1", "same"), listOf("9", "same"), 60))
        assertEquals("A: also says 2", told(listOf("1", "2"), listOf("1")))
        assertEquals("A: leaves out 2", told(listOf("1"), listOf("1", "2")))
        assertEquals("A: says nothing, the name servers say 1", told(emptyList(), listOf("1")))
        assertEquals("A: says 1, the name servers say nothing", told(listOf("1"), emptyList()))
    }

    @Test fun dnssec() = Spec.check("dnssec") { c ->
        Dnssec.read(c["zone"].string!!, exchange(c) { if (it.type == RecordType.DNSKEY) "dnskey" else if (it.unchecked) "soa_unchecked" else "soa" })
    }

    @Test fun wholeTexts() = Spec.check("whole-texts") { c ->
        fun answer(key: String) = if (key !in c) DnsAnswer.Failed else c[key].strings.let { l -> if (l.isEmpty()) DnsAnswer.None else DnsAnswer.Records(l.map { record("a.test", RecordType.TXT, it) }) }
        WholeTexts.choose(answer("system"), if ("servers" in c) answer("servers").records else null).let { if (it == DnsAnswer.Failed) null else it.texts }
    }

    private fun party(p: Party?) = p?.let { obj("name" to it.name, "evidence" to it.evidence, "sure" to it.sure) }

    @Test fun webHost() = Spec.check("web-host") { c ->
        val owner = c["owner"].string?.let { NetworkOwner(it, null, null, "192.0.2.0", "192.0.2.255") }
        WebHost.of(c["chain"].strings, c["headers"].fields.mapValues { it.value.string!! }, owner).let { obj("front" to party(it.front), "host" to party(it.host)) }
    }
    @Test fun dnsHost() = Spec.check("dns-host") { c -> DnsHost.read(c["servers"].strings, c["zone"].string!!).map(::party) }
    @Test fun mailHost() = Spec.check("mail-host") { c ->
        MailHost.of(c["servers"].strings, c["zone"].string!!, c["spf"].string, c["autodiscover"].string).let { obj("filter" to party(it.filter), "boxes" to party(it.boxes), "senders" to it.senders) }
    }
    @Test fun verified() = Spec.check("verified") { VerifiedServices.read(it["texts"].strings) }
    @Test fun internetProvider() = Spec.check("internet-provider") { c -> InternetProvider.known(c["asn"].string!!) ?: c["rdap"]?.let { InternetProvider.name(it.toString()) } }
    @Test fun networkOwner() = Spec.check("network-owner") { c ->
        NetworkOwner.of(c["rdap"].toString())?.let { obj("name" to it.name, "organization" to it.organization, "network" to it.network, "country" to it.country, "first" to it.first, "last" to it.last) }
    }

    @Test fun registryServer() = Spec.check("registry-server") { c ->
        val list = c["list"].toString().let { when (c["kind"].string) { "domain" -> RdapList.Domains(it); "ip" -> RdapList.Networks(it); else -> RdapList.Numbers(it) } }
        c["ask"].strings.map(list::url)
    }

    private fun shown(r: Registration) = arrayOf("registrar" to r.registrar, "registered" to r.registered, "expires" to r.expires, "name_servers" to r.nameServers, "status" to r.status)
    @Test fun registrationRdap() = Spec.check("registration-rdap") { c -> Registration.of(c["rdap"].toString())?.let { obj(*shown(it)) } }
    @Test fun registrationWhois() {
        Spec.check("registration-whois") { c ->
            when (val r = Whois.read(c["reply"].string!!, c["domain"].string!!)) {
                is RegistrationReading.Found -> obj("reading" to "found", *shown(r.registration))
                RegistrationReading.Missing -> obj("reading" to "missing")
                else -> obj("reading" to "withheld")
            }
        }
        Spec.check("registration-whois", "dates") { Whois.date(it["text"].string!!) }
        Spec.check("registration-whois", "servers") { c ->
            when (val s = Whois.server(c["reply"].string!!)) { is Whois.Server.At -> obj("reading" to "at", "host" to s.host); Whois.Server.None -> obj("reading" to "none"); Whois.Server.Unanswered -> obj("reading" to "unanswered") }
        }
        Spec.check("registration-whois", "queries") { Whois.query(it["domain"].string!!, it["server"].string!!)?.decodeToString() }
    }

    @Test fun registrationContacts() {
        fun shown(contacts: List<Contact>) = contacts.map { obj("roles" to it.roles, "name" to it.name, "organization" to it.organization, "email" to it.email, "phone" to it.phone, "address" to it.address, "form" to it.form) }
        Spec.check("registration-contacts", "rdap") { shown(Registration.of(it["rdap"].toString())!!.contacts) }
        Spec.check("registration-contacts", "whois") { shown((Whois.read(it["reply"].string!!, "example.io") as RegistrationReading.Found).registration.contacts) }
        Spec.check("registration-contacts", "registrar") { Registration.of(it["rdap"].toString())!!.registrarRecord }
    }

    private fun certificate(j: JsonElement?, now: Instant) = j.takeIf { it is JsonObject }?.let {
        Certificate.of(it["subject"].string!!, it["issuer"].string, day(it["starts"].string)!!, day(it["expires"].string)!!, it["trusted"].bool!!, it["named"].bool!!, now)
    }
    private fun reading(c: JsonElement, now: Instant) = certificate(c["certificate"], now)?.let { CertificateReading.Found(it, 1.0) } ?: CertificateReading.None
    private fun shown(h: Headline?) = h?.let { obj("level" to it.level, "title" to it.title, "note" to it.note) }

    @Test fun certificate() = Spec.check("certificate") { c ->
        val now = day(c["today"].string)!!
        certificate(c["certificate"], now)!!.let { obj("fault" to it.fault, "ends_soon" to it.endsSoon(now)) }
    }
    @Test fun domainHeadline() = Spec.check("domain-headline") { c ->
        val now = day(c["today"].string)!!
        val r = c["registration"]
        val registration = if (r["reading"].string == "found") RegistrationReading.Found(Registration(expires = r["expires"].string?.let(Registration::date), nameServers = r["name_servers"].strings)) else RegistrationReading.NotOffered
        val servers = c["servers"].items.map { NameServerReading(it["host"].string!!, if (it["outcome"].string == "answered") NameServerReading.Outcome.Answered(1.0, 1) else NameServerReading.Outcome.Silent) }
        shown(Headline.domain(c["zone"].string!!, registration, servers, reading(c, now), Dnssec.valueOf(c["dnssec"].string!!.uppercase()), c["host"].string!!, now))
    }
    @Test fun addressHeadline() = Spec.check("address-headline") { c ->
        val owner = when (c["owner"]["reading"].string) {
            "found" -> OwnerReading.Found(NetworkOwner(null, c["owner"]["name"].string, null, "192.0.2.0", "192.0.2.255"))
            "unlisted" -> OwnerReading.Unlisted
            else -> OwnerReading.Unanswered
        }
        shown(Headline.address(c["address"].string!!, owner, reading(c, day(c["today"].string)!!)))
    }
    @Test fun emailHeadline() = Spec.check("email-headline") { c ->
        val d = c["domain"].string!!
        val route = MailRoute.read(d, ask(c))
        val policy = c["policy_file"].string?.let { Fetched.Data(it.toByteArray()) } ?: Fetched.Failed(FetchFailure.Unreachable)
        val reach = c["reach"].int?.let { MailReach.Some(it) } ?: mapOf("all" to MailReach.All, "none" to MailReach.None, "network-blocks" to MailReach.NetworkBlocks)[c["reach"].string]
        val hosts = (route as? MailRoute.Servers)?.list?.map { it.host } ?: listOf(d)
        shown(Headline.email(d, route, reach, sending(c["sending"]), Spf.read(d, ask(c)), Dmarc.read(d, ask(c)), MtaSts.read(d, hosts, ask(c)) { policy }, bimi(c)))
    }

    private fun bytes(j: JsonElement) = j["hex"].string?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray() ?: j["text"].string!!.toByteArray()
    private fun service(j: JsonElement) = j["port"].int!!.let { p -> Service.of(ServicePort.list(p).first { it.port == p }, bytes(j)) }

    @Test fun services() {
        Spec.check("services") { c -> service(c).let { obj("name" to it.name, "details" to it.details, "warning" to it.warning, "identified" to it.identified) } }
        Spec.check("services", "wants_tls") { Service.wantsTls(bytes(it)) }
        Spec.check("services", "openings") { c -> ServicePort.common.first { it.port == c["port"].int }.opening(c["host"].string!!)?.decodeToString() }
        Spec.check("services", "lists") { c -> ServicePort.list(c["typed"].int).map { it.port } }
    }
    @Test fun serviceSweep() = Spec.check("service-sweep") { c ->
        val names = mapOf("closed" to PortReading.Closed, "silent" to PortReading.Silent, "denied" to PortReading.Denied, "no-address" to PortReading.NoAddress)
        val readings = c["readings"].items.mapIndexed { i, r -> i + 1 to (names[r.string] ?: PortReading.Open(service(r))) }.toMap()
        // The spec's words are Apple's, whose platform the vectors were made on.
        shown(ServiceSweep(c["total"].int!!, readings).headline("example.com", "Allow it in Settings, Privacy & Security, Local Network."))
    }

    @Test fun webReply() = Spec.check("web-reply") { c ->
        fun reply() = WebReply(c["limit"].int ?: 1000, c["head"].bool ?: false)
        val whole = reply()
        val slow = reply()
        val text = c["text"].string!!.toByteArray()
        try {
            whole.append(text)
            for (b in text) slow.append(byteArrayOf(b))
            if (c["closed"].bool == true) { whole.close(); slow.close() }
            assertArrayEquals(whole.body, slow.body)
            obj("status" to whole.status, "headers" to whole.headers, "cookies" to whole.cookies, "body" to whole.body.decodeToString(), "complete" to whole.isComplete, "cut" to whole.isCut)
        } catch (_: WebReply.Malformed) { null }
    }

    @Test fun builtWith() {
        assertEquals(emptyList<String>(), Catalogue.unread)
        Spec.check("built-with") { c ->
            BuiltWith.of(c["html"].string!!, c["headers"].fields.mapValues { it.value.string!! }, c["cookies"].strings, c["host"].string!!).tools
                .map { obj("name" to it.name, "version" to it.version, "kind" to it.kind, "evidence" to it.evidence, "sure" to it.sure) }
        }
    }
}

/** The RFC 7208 test suite, read without a sender as spec rules/email.md, "SPF" says. */
class SpfStandardTest {
    /** The sender matches ip4 before the eleventh lookup; one that didn't would get permerror. */
    private val dependsOnSender = setOf("include-at-limit")

    @Test fun agrees() = runBlocking {
        val wrong = mutableListOf<String>()
        var checked = 0
        for (scenario in Spec.json("vectors/lookups/rfc7208/tests.json")["scenarios"].items) {
            val zones = scenario["zones"].fields
            val ask: Ask = { asked, type ->
                var name = asked.lowercase()
                zones[name].items.firstOrNull { it.strings[0] == "CNAME" }?.let { name = it.strings[1] }
                val records = zones[name].items.map { it.strings }
                val silent = records.indexOfFirst { it[0] == "TIMEOUT" }
                val found = (if (silent < 0) records else records.take(silent)).filter { it[0] == type.name }.map { record(name, type, if (type == RecordType.MX) "0 ${it[1].ifEmpty { "." }}" else it[1]) }
                if (found.isNotEmpty()) DnsAnswer.Records(found) else if (silent >= 0) DnsAnswer.Failed else DnsAnswer.None
            }
            for (t in scenario["tests"].items) {
                if (t["name"].string in dependsOnSender) continue
                val spf = Spf.read(t["domain"].string!!, ask)
                val got = when {
                    spf == null -> "temperror"
                    spf.problems.any { it.isFatal } -> "permerror"
                    spf.problems.any { it is Spf.Problem.Unanswered } -> "temperror"
                    spf.record == null -> "none"
                    else -> "works"
                }
                if (got !in t["results"].strings.map { if (it in listOf("pass", "fail", "softfail", "neutral")) "works" else it }) wrong += "${t["name"]} (${t["section"]}): $got $spf"
                checked++
            }
        }
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
        assertTrue(checked > 150)
    }
}
