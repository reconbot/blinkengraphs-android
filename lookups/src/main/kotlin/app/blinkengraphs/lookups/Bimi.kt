package app.blinkengraphs.lookups

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.net.URI
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509CRL
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * The logo a domain asks inboxes to show beside its mail, and whether they would: BIMI (spec rules/email.md, "Brand logo";
 * https://datatracker.ietf.org/doc/draft-brand-indicators-for-message-identification/, revision 15).
 */
data class Bimi(
    val record: String,
    /** The domain whose record it is: the one asked about, or the one above it. */
    val from: String,
    val gap: Gap?, val logo: Logo, val evidence: Evidence,
) {
    sealed interface Reading {
        data class Found(val bimi: Bimi) : Reading
        data object None : Reading
        /** The domain says it takes no part. [perSender]: except for some of its addresses. */
        data class Declined(val record: String, val perSender: Boolean) : Reading
        /** Two records count as none (section 7.2). */
        data class Several(val at: String) : Reading
        /** No logo is named, or an address isn't an `https` one. */
        data class BadRecord(val record: String) : Reading
        data object Unanswered : Reading
    }

    /** Why DMARC keeps every inbox from showing the logo (section 7.1). */
    enum class Gap(val explained: String) {
        MISSING("It needs a DMARC record that refuses failing mail"),
        NO_ACTION("It needs DMARC to refuse failing mail or send it to spam"),
        SUBDOMAINS("DMARC takes no action for subdomains (sp=none)"),
        PARTIAL("DMARC covers only part of the mail (pct)"),
    }

    sealed interface Logo {
        data class Read(val logo: BrandLogo) : Logo
        data class Failed(val why: FetchFailure) : Logo
    }

    sealed interface Evidence {
        /** The record names no certificate. Some inboxes show the logo anyway. */
        data object None : Evidence
        data class Failed(val why: FetchFailure) : Evidence
        data class Read(val certificate: MarkCertificate, val faults: List<Fault>, val revocation: Revocation) : Evidence
    }

    enum class Fault(val explained: String) {
        REVOKED("The certificate has been revoked"), EXPIRED("The certificate has expired"), NOT_YET_VALID("The certificate isn't valid yet"),
        UNTRUSTED("The certificate isn't signed by a known issuer of logo certificates"), NOT_FOR_MARKS("The certificate isn't one for logos"),
        WRONG_DOMAIN("The certificate isn't for this domain"), NO_LOGO("The certificate has no logo in it"),
        BAD_LOGO("The logo in the certificate isn't in the form inboxes accept"), OTHER_LOGO("The certificate is for a different logo"),
        /** The profile demands proof that it was published. */
        UNLOGGED("The certificate has no proof of being publicly logged"),
    }

    enum class Revocation { CLEAR, REVOKED, UNKNOWN }

    /** What of the checks needs a network, and the signatures, which tests stand in for. */
    class Tools(
        val fetch: Fetch,
        val revocationList: suspend (url: String) -> ByteArray?,
        /** Whether a chain, its own certificate first, leads to one of [MarkCertificate.roots] on a day. */
        val holds: (List<X509Certificate>, Instant) -> Boolean = ::leadsToRoot,
        val signed: (X509CRL, X509Certificate) -> Boolean = { list, by -> runCatching { list.verify(by.publicKey) }.isSuccess },
    )

    /** Why inboxes that go by the standard won't show the logo; null when they would, or could. */
    val blocker: String?
        get() = gap?.explained ?: when (evidence) {
            is Evidence.Read -> evidence.faults.firstOrNull()?.let { if (it == Fault.WRONG_DOMAIN) "The certificate isn't for $from" else it.explained }
            is Evidence.Failed -> "The certificate ${evidence.why.explained}"
            Evidence.None -> null
        } ?: when (logo) {
            is Logo.Failed -> "The logo ${logo.why.explained}"
            is Logo.Read -> logo.logo.problems.firstOrNull { it.isFatal }?.explained
        }

    companion object {
        internal const val SELECTOR = "default"

        /** Without a message there is no `BIMI-Selector` header or sender, so only the default record is read. */
        suspend fun read(name: String, dmarc: Dmarc.Reading, now: Instant, ask: Ask, tools: Tools): Reading {
            // DMARC found its record at the Organizational Domain when the domain has none of its own.
            val places = listOfNotNull(hostName(name), (dmarc as? Dmarc.Reading.Found)?.dmarc?.from).distinct()
            for (place in places) {
                val answer = ask("$SELECTOR._bimi.$place", RecordType.TXT)
                if (answer == DnsAnswer.Failed) return Reading.Unanswered
                val records = answer.texts.filter { isRecord(it, "BIMI1") }
                if (records.size > 1) return Reading.Several(place)
                val record = records.firstOrNull() ?: continue
                val tags = tags(record)
                val logo = tags["l"]
                val evidence = tags["a"].orEmpty()
                if (logo == "" && evidence.isEmpty()) return Reading.Declined(record, tags["lps"] != null)
                if (logo == null || !isAddress(logo) || (evidence.isNotEmpty() && !isAddress(evidence))) return Reading.BadRecord(record)
                return Reading.Found(check(record, place, places, logo, evidence, gap(dmarc), now, tools))
            }
            return Reading.None
        }

        private fun isAddress(text: String) = runCatching { URI(text) }.getOrNull()?.let { it.scheme?.lowercase() == "https" && it.host?.contains('.') == true } ?: false

        private fun gap(dmarc: Dmarc.Reading): Gap? {
            val d = (dmarc as? Dmarc.Reading.Found)?.dmarc ?: return if (dmarc == Dmarc.Reading.Unanswered) null else Gap.MISSING
            val tags = tags(d.record)
            return when {
                d.policy == Dmarc.Policy.NONE -> Gap.NO_ACTION
                tags["sp"]?.lowercase() == "none" -> Gap.SUBDOMAINS
                // RFC 9989 dropped `pct`, but the BIMI draft still goes by it.
                d.policy == Dmarc.Policy.QUARANTINE && (tags["pct"] ?: "100") != "100" -> Gap.PARTIAL
                else -> null
            }
        }

        private suspend fun check(record: String, from: String, places: List<String>, logo: String, evidence: String, gap: Gap?, now: Instant, tools: Tools): Bimi = coroutineScope {
            val picture = async { tools.fetch(logo) }
            val proof = if (evidence.isEmpty()) null else async { tools.fetch(evidence) }
            val fetched = picture.await()
            val svg = (fetched as? Fetched.Data)?.let { plain(it.bytes) }
            Bimi(
                record, from, gap, if (fetched is Fetched.Failed) Logo.Failed(fetched.why) else Logo.Read(BrandLogo.of(svg ?: ByteArray(0))),
                when (val file = proof?.await()) {
                    null -> Evidence.None
                    is Fetched.Failed -> Evidence.Failed(file.why)
                    is Fetched.Data -> judge(MarkCertificate.pem(file.bytes.decodeToString()), places, svg, now, tools)
                },
            )
        }

        /** Logos may come gzipped; one that unpacks to more than a file may hold is none. */
        private fun plain(data: ByteArray): ByteArray? {
            if (data.size < 2 || data[0] != 0x1F.toByte() || data[1] != 0x8B.toByte()) return data
            val most = Checks.limit("file_bytes")
            return runCatching { GZIPInputStream(ByteArrayInputStream(data)).use { it.readNBytes(most + 1) } }.getOrNull()?.takeIf { it.size <= most }
        }

        private suspend fun judge(file: List<X509Certificate>, places: List<String>, svg: ByteArray?, now: Instant, tools: Tools): Evidence {
            val chain = file.map(::MarkCertificate)
            // An issuer's certificate is marked for logos too, but has none in it.
            val own = chain.firstOrNull { it.logo != null } ?: chain.firstOrNull() ?: return Evidence.Failed(FetchFailure.Invalid)
            // On a day it was valid, so that an expired one isn't called untrusted too.
            val day = if (now > own.expires) own.expires else if (now < own.starts) own.starts else now
            val trusted = tools.holds(listOf(own.x509) + (file - own.x509), day)
            // Only a certificate that holds gets to send the app to further addresses.
            val revocation = if (trusted) revocation(own.x509, file, now, tools) else Revocation.UNKNOWN
            val vouched = own.logo?.let(::plain)
            return Evidence.Read(own, listOfNotNull(
                Fault.REVOKED.takeIf { revocation == Revocation.REVOKED },
                if (now > own.expires) Fault.EXPIRED else if (now < own.starts) Fault.NOT_YET_VALID else null,
                Fault.UNTRUSTED.takeIf { !trusted },
                Fault.NOT_FOR_MARKS.takeIf { !own.isForMarks },
                Fault.WRONG_DOMAIN.takeIf { !own.covers(places) },
                if (vouched == null) Fault.NO_LOGO else Fault.BAD_LOGO.takeIf { BrandLogo.of(vouched).problems.any { it.isFatal } },
                Fault.OTHER_LOGO.takeIf { vouched != null && svg != null && !svg.contentEquals(vouched) },
                Fault.UNLOGGED.takeIf { !own.isLogged },
            ), revocation)
        }

        /** Of the certificate and those above it, up to the root, which nobody can revoke. */
        private suspend fun revocation(own: X509Certificate, chain: List<X509Certificate>, now: Instant, tools: Tools): Revocation {
            val issuers = chain + MarkCertificate.roots
            val path = mutableListOf<Pair<X509Certificate, X509Certificate>>()
            var next = own
            while (path.size < 4 && next.subjectX500Principal != next.issuerX500Principal) {
                val issuer = issuers.firstOrNull { it.subjectX500Principal == next.issuerX500Principal } ?: return Revocation.UNKNOWN
                path += next to issuer
                next = issuer
            }
            val all = each(path) { (certificate, issuer) -> revocation(certificate, issuer, now, tools) }
            return if (Revocation.REVOKED in all) Revocation.REVOKED else if (Revocation.UNKNOWN in all) Revocation.UNKNOWN else Revocation.CLEAR
        }

        private suspend fun revocation(certificate: X509Certificate, issuer: X509Certificate, now: Instant, tools: Tools): Revocation {
            for (address in MarkCertificate(certificate).revocationLists.take(2)) {
                val data = tools.revocationList(address) ?: continue
                val list = runCatching { CertificateFactory.getInstance("X.509").generateCRL(ByteArrayInputStream(data)) as X509CRL }.getOrNull() ?: continue
                // The list comes over plain HTTP, so its signature is all that vouches for it.
                if (list.issuerX500Principal != issuer.subjectX500Principal || !tools.signed(list, issuer) || list.nextUpdate?.toInstant()?.let { it <= now } == true) continue
                return if (list.getRevokedCertificate(certificate.serialNumber) != null) Revocation.REVOKED else Revocation.CLEAR
            }
            return Revocation.UNKNOWN
        }

        private fun leadsToRoot(chain: List<X509Certificate>, day: Instant): Boolean {
            val roots = MarkCertificate.roots
            // The file may hold them in any order, or the root too.
            val path = mutableListOf(chain[0])
            while (path.size < 6) path += chain.firstOrNull { it.subjectX500Principal == path.last().issuerX500Principal && it !in path && it !in roots } ?: break
            return runCatching {
                val rules = PKIXParameters(roots.map { TrustAnchor(it, null) }.toSet()).apply { isRevocationEnabled = false; date = Date.from(day) }
                CertPathValidator.getInstance("PKIX").validate(CertificateFactory.getInstance("X.509").generateCertPath(path), rules)
            }.isSuccess
        }
    }
}

/**
 * A certificate that vouches for a brand's logo (VMC or CMC). The profile is
 * https://datatracker.ietf.org/doc/draft-fetch-validation-vmc-wchuang/ section 4, and the kinds of mark are in
 * https://bimigroup.org/resources/VMC_Requirements_latest.pdf section 7.1.4.2.2.
 */
class MarkCertificate(internal val x509: X509Certificate) {
    /** A Verified Mark Certificate is for a trademark or a government's mark; a Common one for a logo that is only in use, or pending, or changed from the trademark. */
    enum class Kind { VERIFIED, COMMON }

    private val subject = Der.of(x509.subjectX500Principal.encoded)
    /** In the certificate's words, such as "Registered Mark"; null in ones that don't say. */
    val mark: String? = subject?.named("1.3.6.1.4.1.53087.1.13")
    val kind: Kind = if (mark == null || mark == "Registered Mark" || mark == "Government Mark") Kind.VERIFIED else Kind.COMMON
    val organization: String? = subject?.named("2.5.4.10")
    val issuer: String? = Der.of(x509.issuerX500Principal.encoded)?.named("2.5.4.10")
    val names: List<String> = runCatching { x509.subjectAlternativeNames }.getOrNull().orEmpty().filter { it[0] == 2 }.map { hostName(it[1].toString()) }
    val starts: Instant = x509.notBefore.toInstant()
    val expires: Instant = x509.notAfter.toInstant()
    internal val isForMarks = runCatching { x509.extendedKeyUsage }.getOrNull()?.contains("1.3.6.1.5.5.7.3.31") == true
    /** It carries proof of having been published in a Certificate Transparency log. */
    internal val isLogged = x509.getExtensionValue("1.3.6.1.4.1.11129.2.4.2") != null
    internal val revocationLists = extension("2.5.29.31")?.all(0x86).orEmpty().map { it.text }.filter { it.lowercase().startsWith("http") }

    /** As embedded, gzipped SVG: the subject's logo (RFC 9399 section 4.1), not its issuer's or a community's. */
    val logo: ByteArray? = extension("1.3.6.1.5.5.7.1.12")?.children?.firstOrNull { it.tag == 0xA2 }?.all(0x16)
        ?.firstOrNull { it.text.lowercase().startsWith("data:image/svg+xml") }?.let { decode(it.text.substringAfter(',')) }

    private fun extension(oid: String) = x509.getExtensionValue(oid)?.let(Der::of)?.let { Der.of(it.content) }

    /** A name covers the domain with any selector, or one selector at one domain (section 5.2). */
    internal fun covers(domains: List<String>) = domains.map(::hostName).any { it in names || "${Bimi.SELECTOR}._bimi.$it" in names }

    companion object {
        private val block = Regex("-----BEGIN CERTIFICATE-----([^-]*)-----END CERTIFICATE-----")

        /** The roots of the issuers the BIMI Group lists (https://bimigroup.org/vmc-issuers/). The phone's own trust store has none of them. */
        val roots: List<X509Certificate> by lazy { pem(Tables.text("mark-roots.pem")) }

        /** The certificates in a PEM file, in its order. */
        internal fun pem(text: String): List<X509Certificate> = block.findAll(text).take(10).mapNotNull { found ->
            runCatching { CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(decode(found.groupValues[1])!!)) as X509Certificate }.getOrNull()
        }.toList()

        private fun decode(base64: String) = runCatching { Base64.getMimeDecoder().decode(base64) }.getOrNull()
    }
}

/** One element of a certificate's encoding (X.690 DER), for the extensions the platform doesn't read. Nothing is read past the end, since a stranger wrote it. */
internal class Der private constructor(val tag: Int, val content: ByteArray, private val size: Int) {
    val text: String get() = content.decodeToString()

    /** What a constructed element holds, up to the first thing that isn't an element. */
    val children: List<Der>
        get() = buildList {
            var at = 0
            while (tag and 0x20 != 0) { val next = of(content, at) ?: break; add(next); at += next.size }
        }

    /** Every element of a kind, however deep. */
    fun all(wanted: Int, depth: Int = 0): List<Der> = if (tag == wanted) listOf(this) else if (depth < 12) children.flatMap { it.all(wanted, depth + 1) } else emptyList()

    /** The value a distinguished name has for [oid]. */
    fun named(oid: String): String? {
        val wanted = encoded(oid)
        return children.flatMap { it.children }.map { it.children }.firstOrNull { it.size == 2 && it[0].content.contentEquals(wanted) }?.get(1)?.text
    }

    companion object {
        fun of(bytes: ByteArray, from: Int = 0): Der? {
            fun at(i: Int) = bytes.getOrNull(i)?.let { it.toInt() and 0xff }
            val tag = at(from) ?: return null
            var length = at(from + 1) ?: return null
            var start = from + 2
            if (length >= 0x80) {
                val size = length and 0x7F
                if (size !in 1..3) return null
                length = 0
                repeat(size) { length = (length shl 8) or (at(start++) ?: return null) }
            }
            return if (length <= bytes.size - start) Der(tag, bytes.copyOfRange(start, start + length), start + length - from) else null
        }

        /** `1.3.6.1` as it is encoded. */
        private fun encoded(oid: String): ByteArray {
            val arcs = oid.split('.').map { it.toInt() }
            return (listOf(arcs[0] * 40 + arcs[1]) + arcs.drop(2)).flatMap { arc ->
                generateSequence(arc) { (it shr 7).takeIf { r -> r > 0 } }.mapIndexed { i, r -> ((r and 0x7F) or (if (i > 0) 0x80 else 0)).toByte() }.toList().reversed()
            }.toByteArray()
        }
    }
}

/** An SVG checked against the profile inboxes accept, SVG Tiny Portable/Secure (https://datatracker.ietf.org/doc/draft-svg-tiny-ps-abrotman/ section 2). */
class BrandLogo private constructor(
    /** In bytes, uncompressed. */
    val size: Int,
    val problems: List<Problem>,
    /** The picture; null when the file isn't an SVG. Anyone can publish one, so draw it only where nothing in it can run or load. */
    val svg: ByteArray?,
) {
    sealed interface Problem {
        data object NotSvg : Problem
        /** The root must say `baseProfile="tiny-ps"` and `version="1.2"`. */
        data object Profile : Problem
        data object NoTitle : Problem
        /** Elements the profile rules out: pictures, scripts, animation, links. */
        data class Forbidden(val elements: List<String>) : Problem
        /** Over the 32 KB the profile advises, which isn't a rule. */
        data class Large(val bytes: Int) : Problem

        val isFatal: Boolean get() = this !is Large
        val explained: String
            get() = when (this) {
                NotSvg -> "The logo isn't an SVG picture"
                Profile -> "The logo isn't marked as SVG Tiny PS, the only form inboxes accept"
                NoTitle -> "The logo has no title, which the standard demands"
                is Forbidden -> "The logo uses ${elements.joinToString()}, which the standard rules out"
                is Large -> "The logo is ${bytes / 1024} KB, and the standard advises at most ${ADVISED / 1024}"
            }
    }

    private class Reader : DefaultHandler() {
        val path = mutableListOf<String>()
        var root: String? = null
        var profile: String? = null
        var version: String? = null
        val title = StringBuilder()
        val forbidden = sortedSetOf<String>()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            // Android's parser gives the first name, the JVM's the second.
            val name = qName.orEmpty().ifEmpty { localName.orEmpty() }.substringAfterLast(':')
            if (root == null) { root = name; profile = attributes.getValue("baseProfile"); version = attributes.getValue("version") }
            if (name in banned) forbidden += name
            path += name
        }
        override fun endElement(uri: String?, localName: String?, qName: String?) { path.removeAt(path.lastIndex) }
        override fun characters(ch: CharArray, start: Int, length: Int) { if (path == titlePath) title.appendRange(ch, start, start + length) }
        /** Nothing outside the file is read. */
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
    }

    companion object {
        private const val ADVISED = 32_768
        private val titlePath = listOf("svg", "title")

        /** Section 2.3, by the elements each ruled-out chapter of SVG Tiny 1.2 defines. */
        private val banned = setOf(
            "image", "switch", "audio", "video", "animation", "a", "script", "handler", "listener", "foreignObject",
            "animate", "set", "animateMotion", "animateColor", "animateTransform", "mpath", "discard", "prefetch",
        )

        /** Of uncompressed SVG. */
        fun of(svg: ByteArray): BrandLogo {
            val reader = Reader()
            // Entities that hold entities can make a small file endless.
            val parsed = !svg.decodeToString().contains("<!ENTITY") && runCatching { SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(svg), reader) }.isSuccess
            if (!parsed || reader.root != "svg") return BrandLogo(svg.size, listOf(Problem.NotSvg), null)
            return BrandLogo(svg.size, listOfNotNull(
                Problem.Profile.takeIf { reader.profile != "tiny-ps" || reader.version != "1.2" },
                Problem.NoTitle.takeIf { reader.title.isBlank() },
                reader.forbidden.takeIf { it.isNotEmpty() }?.let { Problem.Forbidden(it.toList()) },
                Problem.Large(svg.size).takeIf { svg.size > ADVISED },
            ), svg)
        }
    }
}
