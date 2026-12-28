package app.blinkengraphs.lookups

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
