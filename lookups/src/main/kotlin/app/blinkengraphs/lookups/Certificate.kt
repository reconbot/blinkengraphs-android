package app.blinkengraphs.lookups

import java.security.cert.X509Certificate
import java.time.Duration
import java.time.Instant

/** The certificate a web server shows, and whether a browser would accept it. */
data class Certificate(
    /** Whom it is for, in its own words: usually one of its names. */
    val subject: String,
    /** Who signed it. */
    val issuer: String?,
    val starts: Instant,
    val expires: Instant,
    val fault: Fault?,
) {
    enum class Fault {
        EXPIRED, NOT_YET_VALID,
        /** Nobody the phone trusts vouches for it, as with one a router or NAS signs itself. */
        UNTRUSTED,
        WRONG_NAME,
    }

    /** Within two weeks, or less for one that never lasts long: they are renewed with about a third of their life left. */
    fun endsSoon(now: Instant): Boolean {
        val share = Duration.between(starts, expires).seconds * 0.15
        return fault == null && Duration.between(now, expires).seconds < minOf(14 * 86_400.0, share)
    }

    companion object {
        /** A distinguished name's common name, or else its organization, from its encoding. */
        fun name(encoded: ByteArray): String? = Der.of(encoded)?.let { it.named("2.5.4.3") ?: it.named("2.5.4.10") }?.tidy?.ifEmpty { null }

        /** Where a certificate says its issuer's can be fetched (Authority Information Access, RFC 5280 section 4.2.2.1). */
        fun issuerUrl(certificate: X509Certificate): String? = certificate.getExtensionValue("1.3.6.1.5.5.7.1.1")?.let(Der::of)?.let { Der.of(it.content) }?.children
            ?.firstOrNull { it.children.firstOrNull()?.content?.contentEquals(caIssuers) == true }?.children?.getOrNull(1)?.takeIf { it.tag == 0x86 }?.text?.takeIf { it.startsWith("http://") }

        /** 1.3.6.1.5.5.7.48.2 */
        private val caIssuers = byteArrayOf(0x2B, 6, 1, 5, 5, 7, 0x30, 2)

        /** [trusted]: the chain holds; [named]: it holds for this host too. */
        fun of(subject: String, issuer: String?, starts: Instant, expires: Instant, trusted: Boolean, named: Boolean, now: Instant) = Certificate(
            subject.tidy, issuer?.tidy, starts, expires,
            if (now > expires) Fault.EXPIRED else if (now < starts) Fault.NOT_YET_VALID else if (!trusted) Fault.UNTRUSTED else if (!named) Fault.WRONG_NAME else null,
        )
    }
}

sealed interface CertificateReading {
    data class Found(val certificate: Certificate, val ms: Double) : CertificateReading
    /** Nothing there speaks TLS on the port. */
    data object None : CertificateReading
    data object Unanswered : CertificateReading
}
