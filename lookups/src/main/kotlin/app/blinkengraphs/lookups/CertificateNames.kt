package app.blinkengraphs.lookups

import app.blinkengraphs.core.get
import app.blinkengraphs.core.items
import app.blinkengraphs.core.parseJson
import app.blinkengraphs.core.string
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** The bytes of an index file in the range, or as many as there are; the whole file without one. */
typealias ReadPart = suspend (path: String, range: LongRange?) -> ByteArray

/** The hostnames at and under a domain that public certificates name (spec rules/certificate-names.md). */
data class CertificateNames(
    /** By their labels from the right, so a name comes before those under it. */
    val names: List<Name>,
    /** There are names after the last one here. */
    val more: Boolean,
) {
    /** A name and its newest certificate. [organization] is empty where the issuer gives none; the days count from 1970-01-01 UTC. A name that comes without its certificate has no issuer, 0 for [created], and in [expires] the day it was seen. */
    data class Name(val name: String, val organization: String, val issuer: String, val created: Long, val expires: Long) {
        /** No date can be drawn for the days a damaged file can hold. */
        val ends: LocalDate get() = LocalDate.ofEpochDay(expires.coerceAtMost(LAST_DAY))

        val isOnlySeen get() = created == 0L

        /** The last day a certificate holds is counted whole. */
        fun isOver(now: Instant) = !isOnlySeen && expires < Math.floorDiv(now.epochSecond, 86_400L)
    }

    /** Cut short, altered, or of a version this can't read. */
    class Damaged : Exception("not a whole certificate index")

    companion object {
        /** The most bytes the list of files may have. */
        const val LIST_LIMIT = 65_536
        private const val FILE_LIMIT = 16
        /** In the year 4707. */
        private const val LAST_DAY = 1_000_000L

        /** Opens at most [blocks] blocks in one file, of up to 1,024 names each. Throws [Damaged], and what [read] throws. */
        suspend fun search(domain: String, blocks: Int, read: ReadPart): CertificateNames = search(domain, blocks, ::unbrotli, read)

        internal suspend fun search(domain: String, blocks: Int, unpack: Unpack, read: ReadPart): CertificateNames {
            val key = keyOf(domain) ?: return CertificateNames(emptyList(), false)
            val list = read("current.json", null)
            if (list.size > LIST_LIMIT) throw Damaged()
            val files = runCatching { parseJson(list.decodeToString()) }.getOrElse { throw Damaged() }["indexes"]
            val paths = files.items.map { it["path"].string ?: throw Damaged() }
            if (files == null || paths.size > FILE_LIMIT) throw Damaged()
            val parts = coroutineScope { paths.map { async { CertificateIndex(it, unpack, read).search(key, maxOf(1, blocks)) } }.awaitAll() }
            // A name past where one file was cut could have a newer certificate in what wasn't read.
            val cut = parts.mapNotNull { it.cut }.minOrNull()
            val newest = sortedMapOf<String, Name>()
            for ((k, name) in parts.flatMap { it.names }) if (cut == null || k < cut) newest.merge(k, name) { a, b -> maxOf(a, b, compareBy({ it.created }, { it.expires })) }
            return CertificateNames(newest.values.toList(), cut != null)
        }

        /**
         * A hostname in lower case with its labels reversed and character 1 between them, which sorts below any in a name: a domain and all under it are one run.
         * A key read from a file has a character for each byte, so that strings sort as the bytes do. Null for what no certificate names.
         */
        internal fun keyOf(name: String): String? {
            val labels = hostName(name).split('.')
            val fits = labels.withIndex().all { (i, l) -> l.length in 1..63 && (l.all { it.isAsciiLetter() || it.isAsciiDigit() || it == '-' || it == '_' } || (i == 0 && l == "*")) }
            return labels.asReversed().joinToString("\u0001").takeIf { labels.size > 1 && fits && it.length <= CertificateIndex.KEY_LIMIT }
        }

        internal fun nameOf(key: String) = key.split('\u0001').asReversed().joinToString(".")
    }
}
