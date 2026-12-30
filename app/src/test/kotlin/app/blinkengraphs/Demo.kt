package app.blinkengraphs

import android.content.Context
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.HopResult
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.Link
import app.blinkengraphs.core.LinkKind
import app.blinkengraphs.core.Measurements
import app.blinkengraphs.core.Outcome
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.ProbeDetails
import app.blinkengraphs.core.PublicAddressReading
import app.blinkengraphs.core.Role
import app.blinkengraphs.core.SpeedGrade
import app.blinkengraphs.lookups.Bimi
import app.blinkengraphs.lookups.BuiltWith
import app.blinkengraphs.lookups.Certificate
import app.blinkengraphs.lookups.CertificateNames
import app.blinkengraphs.lookups.CertificateReading
import app.blinkengraphs.lookups.Contact
import app.blinkengraphs.lookups.DkimKey
import app.blinkengraphs.lookups.Dmarc
import app.blinkengraphs.lookups.DnsAnswer
import app.blinkengraphs.lookups.Dnssec
import app.blinkengraphs.lookups.Forward
import app.blinkengraphs.lookups.MailHost
import app.blinkengraphs.lookups.MailReach
import app.blinkengraphs.lookups.MailRoute
import app.blinkengraphs.lookups.MailServerReading
import app.blinkengraphs.lookups.MtaSts
import app.blinkengraphs.lookups.NameServerReading
import app.blinkengraphs.lookups.NetworkOwner
import app.blinkengraphs.lookups.OwnerReading
import app.blinkengraphs.lookups.PageReading
import app.blinkengraphs.lookups.Party
import app.blinkengraphs.lookups.PortReading
import app.blinkengraphs.lookups.PublicResolver
import app.blinkengraphs.lookups.Record
import app.blinkengraphs.lookups.RecordType
import app.blinkengraphs.lookups.Registration
import app.blinkengraphs.lookups.RegistrationReading
import app.blinkengraphs.lookups.SendingReading
import app.blinkengraphs.lookups.SendingServer
import app.blinkengraphs.lookups.Service
import app.blinkengraphs.lookups.ServicePort
import app.blinkengraphs.lookups.ServiceSweep
import app.blinkengraphs.lookups.Spf
import app.blinkengraphs.lookups.SpfSenders
import app.blinkengraphs.lookups.Spread
import app.blinkengraphs.lookups.TlsReports
import app.blinkengraphs.lookups.WebHost
import app.blinkengraphs.lookups.Zone
import java.time.Instant
import java.time.LocalDate
import java.util.Random
import kotlin.math.abs

/** Made-up results run through the real rules, so a screenshot shows what the app would. Every address is one set aside for documentation (RFC 5737, RFC 3849). */
enum class Demo(val target: String) {
    WIFI("Cloudflare"), ISP_LOSS("Cloudflare"), CELLULAR("Cloudflare"), OFFLINE("Cloudflare"), CAPTIVE("Cloudflare"), CHECKING("Cloudflare"),
    TARGET_DOWN("shop.example.com"), TARGET_WAITING("nas.local"), DOMAIN("shop.example.com");

    private class Shape(val base: Double, val jitter: Double, val loss: Double = 0.0)

    private val link get() = when (this) {
        OFFLINE -> null
        CELLULAR -> Link("2", LinkKind.CELLULAR, ipv6 = true, metered = true, addresses = listOf("2001:db8:a::5"))
        else -> Link("1", LinkKind.WIFI, "192.168.1.1", ipv4 = true, ipv6 = true, addresses = listOf("192.168.1.20", "2001:db8:1:4000::20"))
    }

    private fun shape(p: Probe): Shape? {
        val far = when (p.scheme) { Probe.Scheme.HTTPS -> 2.8; Probe.Scheme.DNS -> 1.3; else -> 1.0 }
        val v6 = p.family == IpVersion.IP6
        return when (this) {
            CHECKING -> null
            CELLULAR -> if (p.isGateway) null else Shape((if (v6) 31 else 38) * far, 9.0)
            ISP_LOSS -> if (p.isGateway) Shape(3.0, 1.5) else Shape((if (v6) 78 else 86) * far, 16.0, 0.21)
            CAPTIVE -> if (p.isGateway) Shape(3.5, 1.5) else Shape(20.0, 2.0, 1.0)
            else -> if (p.isGateway) Shape(2.5, 1.2) else Shape((if (v6) 11 else 13) * far, 2.5)
        }
    }

    fun model(context: Context): AppModel {
        val model = AppModel(context, live = false)
        model.use(ChosenTarget.of(target, model.defaults.presets)!!)
        val random = Random(name.hashCode().toLong())
        val m = Measurements(model.defaults, model.plan, 0.0)
        val link = link
        val on = link ?: Link("1", LinkKind.WIFI, "192.168.1.1", ipv4 = true, ipv6 = true)
        val start = NOW - 900
        m.setLink(on, null, start)
        m.resume(start)
        val end = if (this == OFFLINE) NOW - 25 else NOW
        val trace = model.plan.traces
        var t = start
        while (t <= end) {
            for (s in model.plan.schedule) {
                if (((t - start) * 1000).toLong() % s.intervalMs != 0L) continue
                val p = s.probe
                if (p.scheme == Probe.Scheme.TRACE) { if (this != CAPTIVE && this != CHECKING && this != TARGET_WAITING) sweep(m, p, t, on.key, random); continue }
                if (p.scheme == Probe.Scheme.PUBLIC) continue
                val portal = model.plan.diagnostics.any { it.first.role == Role.CAPTIVE_PORTAL && p in it.second }
                val gone = p.host == "nas.local" || p.host == "shop.example.com" && (p.scheme == Probe.Scheme.DNS || this == TARGET_DOWN && t > NOW - 45)
                val shape = shape(p)
                val outcome = when {
                    portal -> if (this == CHECKING) null else Outcome.Success(24.0, if (this == CAPTIVE) ProbeDetails(200, 4096) else ProbeDetails(204, 0))
                    gone -> Outcome.Failure
                    shape == null -> null
                    random.nextDouble() < shape.loss -> Outcome.Failure
                    else -> Outcome.Success(shape.base * (if (t.toLong() % 240 < 20) 1.8 else 1.0) + abs(random.nextGaussian()) * shape.jitter)
                } ?: continue
                m.commit(p, t, t + 0.3, on.key, outcome)
            }
            if (t > NOW - 60) m.judge(t + 0.5, t)
            t += 1
        }
        if (link == null) for (i in 0..24) { m.setLink(null, null, end + i); m.judge(end + i, end + i) }
        else if (this != CAPTIVE && this != CHECKING) {
            if (this != CELLULAR) m.setPublicAddress(IpVersion.IP4, PublicAddressReading(PublicAddressReading.State.AGREE, "203.0.113.7", asn = "64500"), on.key)
            else m.setPublicAddress(IpVersion.IP4, PublicAddressReading(PublicAddressReading.State.NAT64, "192.0.2.44"), on.key)
            m.setPublicAddress(IpVersion.IP6, PublicAddressReading(PublicAddressReading.State.AGREE, "2001:db8:1:4000::1", asn = "64500"), on.key)
        }
        model.snapshot = m.judge(NOW + 0.5, NOW + 0.5)
        model.names = mapOf("192.168.1.1" to "router.lan", "203.0.113.9" to "ae2.cr1.example.net", "198.51.100.17" to "peer.ix.example.net", "2001:db8:ff::1" to "lo0.bras1.example.net")
        if (this in setOf(WIFI, ISP_LOSS, TARGET_DOWN, DOMAIN)) { model.provider = "Example Fiber"; model.wifiName = "Example Wi-Fi" }
        if (this == CELLULAR) model.provider = "Example Mobile"
        if (trace.isNotEmpty() && !model.target.isLocal) model.lookups.address = if (model.target.isPreset) LookupStore.Address(Forward(listOf("one.one.one.one"), listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"), 300),
            listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001").associateWith { "one.one.one.one" })
            else LookupStore.Address(Forward(listOf(target, "edge.example.net"), listOf("192.0.2.10", "192.0.2.11", "2001:db8::10"), 300), mapOf("192.0.2.10" to "edge-10.example.net", "192.0.2.11" to ""), OwnerReading.Found(owner))
        model.addresses = if (model.target.isPreset) setOf("1.1.1.1", "2606:4700:4700::1111") else setOf("192.0.2.10", "2001:db8::10")
        if (this == WIFI) model.speed.state = SpeedTest.State.Done(SpeedTest.Result(SpeedGrade(412.0, model.defaults.speed.hdMbps, model.defaults.speed.uhdMbps), 38.4, NOW - 200, on.key, on.name, 3.0 to 9.0))
        if (target == "shop.example.com") model.lookups.above = LookupStore.Above(target, "example.com", isAsking = false)
        if (this == DOMAIN) lookups(model)
        return model
    }

    /** Hops 4 and 5 never answer, so they fold into one line. */
    private fun sweep(m: Measurements, p: Probe, t: Double, on: String, random: Random) {
        val slow = if (this == ISP_LOSS) 6.5 else 1.0
        val far = p.family?.let { v -> if (p.host == "shop.example.com") (if (v == IpVersion.IP4) "192.0.2.10" else "2001:db8::10") else p.host } ?: p.host
        val path = if (p.family == IpVersion.IP6) listOf("2001:db8:1::1" to 2.6, "2001:db8:ff::1" to 8.4 * slow, "2001:db8:ff:10::2" to 10.2 * slow, far to 11.3 * slow)
            else listOf("192.168.1.1" to 2.4, "100.64.0.1" to 7.9 * slow, "203.0.113.9" to 9.6 * slow, null to 0.0, null to 0.0, "198.51.100.17" to 12.1 * slow, far to 12.8 * slow)
        m.recordSweep(p, t, t + 0.3, on, path.mapIndexed { i, (address, ms) ->
            val lost = address == null || i > 0 && this == ISP_LOSS && random.nextDouble() < 0.22 || i == path.lastIndex && this == TARGET_DOWN && t > NOW - 45
            HopResult(i + 1, if (lost) null else address, if (lost) null else ms * (0.9 + 0.1 * abs(random.nextGaussian())), !lost && i == path.lastIndex)
        })
    }

    private val owner = NetworkOwner("Example Hosting, Inc.", "EXAMPLE-NET", "US", "192.0.2.0", "192.0.2.255")

    private fun lookups(model: AppModel) {
        val at = Instant.ofEpochSecond(NOW.toLong())
        fun row(type: RecordType, vararg values: Record.Value) = LookupStore.Row(type, if (values.isEmpty()) DnsAnswer.None else DnsAnswer.Records(values.map { Record("example.com", type, 300, it) }))
        val spf = "v=spf1 include:_spf.example.net include:mail.example.org ip4:192.0.2.0/24 -all"
        val texts = listOf(spf, "google-site-verification=abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG", "MS=ms12345678")
        val servers = listOf("ns1.example-dns.net", "ns2.example-dns.net")
        val mx = listOf(MailRoute.Server("mx1.mail.example.net", 10), MailRoute.Server("mx2.mail.example.net", 20))
        model.lookups.domain = LookupStore.Domain(
            Zone.Found("example.com"),
            RegistrationReading.Found(Registration("Example Registrar, LLC", LocalDate.of(1995, 8, 14), LocalDate.ofInstant(at, java.time.ZoneOffset.UTC).plusDays(224), servers, listOf("client transfer prohibited"))),
            servers.mapIndexed { i, s -> NameServerReading(s, NameServerReading.Outcome.Answered(11.0 + 6 * i, 2026122801)) },
            listOf(row(RecordType.A, Record.Value.Address("192.0.2.10")), row(RecordType.AAAA, Record.Value.Address("2001:db8::10")), row(RecordType.MX, Record.Value.Mail(10, mx[0].host), Record.Value.Mail(20, mx[1].host)), row(RecordType.CAA)),
            row(RecordType.TXT, *texts.map { Record.Value.Text(it) }.toTypedArray()).answer,
            CertificateReading.Found(Certificate("shop.example.com", "Example CA R3", at.minusSeconds(40 * 86400), at.plusSeconds(50 * 86400), null), 42.0),
            listOf(row(RecordType.CNAME, Record.Value.Host("edge.example.net")), row(RecordType.A, Record.Value.Address("192.0.2.10"))),
            Dnssec.SIGNED,
            listOf(Spread(PublicResolver("Cloudflare", "1.1.1.1"), Spread.Outcome.Pool), Spread(PublicResolver("Google", "8.8.8.8"), Spread.Outcome.Different(listOf(Spread.Difference(RecordType.AAAA, (1..8).map { "2001:db8:a:${it}00::10" }, (1..8).map { "2001:db8:b:${it}00::10" }, 240))))),
            listOf("192.0.2.10", "2001:db8::10"), OwnerReading.Found(owner), WebHost(Party("Example CDN", "server: example-edge"), Party("Example Hosting", "edge.example.net", sure = false)),
            MailRoute.Servers(mx), MailHost(null, Party("Example Mail", mx[0].host), listOf("Example Newsletter")),
            PageReading.Read(BuiltWith(listOf(
                BuiltWith.Tool("WordPress", "6.8", BuiltWith.Kind.SITE, "<meta name=\"generator\">"), BuiltWith.Tool("WooCommerce", "9.1", BuiltWith.Kind.PLUGIN, "/plugins/woocommerce/"),
                BuiltWith.Tool("Yoast SEO", null, BuiltWith.Kind.PLUGIN, "A comment in the page"), BuiltWith.Tool("nginx", null, BuiltWith.Kind.SERVER, "server: nginx"),
            )), "shop.example.com"),
            LookupStore.Read.Got(CertificateNames(listOf(
                Triple("example.com", -30L, 90L), Triple("*.example.com", -12L, 90L), Triple("mail.example.com", -200L, 199L), Triple("shop.example.com", -30L, 90L),
                Triple("staging.shop.example.com", -95L, 90L), Triple("vpn.example.com", -8L, 6L),
            ).map { (name, made, lasts) -> CertificateNames.Name(name, "Example Trust Services", "Example CA R1", at.epochSecond / 86400 + made, at.epochSecond / 86400 + made + lasts) } + CertificateNames.Name("wiki.example.com", "", "", 0, at.epochSecond / 86400 - 45), more = false)),
            LookupStore.Read.Got(listOf(
                Contact(listOf(Contact.Role.REGISTRANT, Contact.Role.ADMINISTRATIVE), "A Person", "Example Company", "person@example.com", "+1.2025550100", "1 Example Street, Springfield, NY, 10001, US"),
                Contact(listOf(Contact.Role.TECHNICAL), "Example Privacy Service", form = "https://registrar.example/contact"),
            )),
        )
        model.lookups.email = LookupStore.Email(
            "example.com", MailRoute.Servers(mx), mx.mapIndexed { i, s -> LookupStore.Receiving(s, MailServerReading.Greeted(38.0 + 9 * i, true)) }, MailReach.All,
            SendingReading.Secure(SendingServer("smtp.example.com", 465, SendingServer.Security.TLS, SendingServer.Source.PUBLISHED), 61.0),
            LookupStore.Read.Got(Spf(spf, listOf("_spf.example.net", "mail.example.org"), 4, Spf.Rest.FAIL)),
            SpfSenders(listOf(
                SpfSenders.Source("example.com", null, SpfSenders.Source.Outcome.READ, listOf(SpfSenders.Sender(SpfSenders.Who.Addresses(listOf("192.0.2.0/24"), null), true))),
                SpfSenders.Source("_spf.example.net", "example.com", SpfSenders.Source.Outcome.READ, listOf(SpfSenders.Sender(SpfSenders.Who.Addresses(listOf("198.51.100.0/24", "2001:db8:25::/48"), null), true))),
            ), false),
            Dmarc.Reading.Found(Dmarc("v=DMARC1; p=none; rua=mailto:dmarc@example.com", "example.com", Dmarc.Policy.NONE, testing = false, reports = true)),
            LookupStore.Read.Got(listOf(DkimKey("selector1", revoked = false, testing = false), DkimKey("s2020", revoked = true, testing = false))), listOf("old"),
            MtaSts.Reading.Found(MtaSts(MtaSts.Mode.TESTING, listOf("*.mail.example.net"), emptyList())), TlsReports.Found(listOf("mailto:tls@example.com")), Bimi.Reading.None,
        )
        val said = mapOf(
            22 to "SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13.5\r\n", 25 to "220 mail.example.com ESMTP Postfix\r\n",
            80 to "HTTP/1.1 301 Moved Permanently\r\nServer: nginx/1.24.0 (Ubuntu)\r\nLocation: https://shop.example.com/\r\n\r\n",
            443 to "HTTP/1.1 200 OK\r\nServer: nginx/1.24.0 (Ubuntu)\r\n\r\n<title>Example Shop</title>", 6379 to "-NOAUTH Authentication required.\r\n",
        )
        val ports = ServicePort.list(null)
        model.services.found = model.target to ServiceSweep(ports.size, ports.associate { p ->
            p.port to (said[p.port]?.let { PortReading.Open(Service.of(p, it.toByteArray())) } ?: if (p.port in setOf(23, 445, 3389)) PortReading.Silent else PortReading.Closed)
        })
    }

    companion object { const val NOW = 1_800_000_000.0 }
}
