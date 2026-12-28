package app.blinkengraphs.lookups

import app.blinkengraphs.lookups.CertificateNames.Damaged
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.brotli.dec.BrotliInputStream

/** Unpacks a part, and throws [Damaged] when that makes more bytes than `most`. */
internal typealias Unpack = (packed: ByteArray, most: Int) -> ByteArray

/** Android has Brotli, but no public way to it. */
internal fun unbrotli(packed: ByteArray, most: Int): ByteArray = try {
    BrotliInputStream(packed.inputStream()).use { from ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(65_536)
        while (true) {
            val n = from.read(buffer)
            if (n < 0) break
            if (n > most - out.size()) throw Damaged()
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }
} catch (_: IOException) { throw Damaged() } catch (_: RuntimeException) {
    // The decoder leaves some of its checks to the bounds of its arrays.
    throw Damaged()
}

/** One index file, version 1 (spec rules/certificate-names.md). It came over the internet, so every count and length is checked before it is used. */
internal class CertificateIndex(private val path: String, private val unpack: Unpack, private val read: ReadPart) {
    /** What one file has, by key, and the key where reading it stopped short. */
    class Part(val names: List<Pair<String, CertificateNames.Name>> = emptyList(), val cut: String? = null)

    /** A page or a block: the shortest key that comes after everything before it, and where it is. */
    private class Place(val index: Long, val separator: String, val from: Long, val to: Long, /** Where a page's blocks start and end, counted from the first block of all. */ val blocks: LongRange = LongRange.EMPTY)

    /** Keeps the first [most] places that can hold [domain] or a name under it. They come in order, and a damaged file can have millions. */
    private class Near(private val domain: String, private val most: Int) {
        val places = mutableListOf<Place>()
        fun add(place: Place) {
            if (place.separator <= domain) places.clear() else if (place.separator >= "$domain\u0002" || places.size == most) return
            places += place
        }
    }

    /** A name as a block has it, with its issuer's line. */
    private class Found(val key: String, val line: Long, val created: Long, val expires: Long)

    suspend fun search(domain: String, most: Int): Part {
        var start = bytes(0, FIRST_READ, whole = false)
        if (start.size < HEADER || String(start, 0, 4, Charsets.ISO_8859_1) != "CTNI" || number(start, 4, 2) != 1L || number(start, 6, 2) != FULL.toLong()) throw Damaged()
        val names = number(start, 8, 8)
        val blocks = number(start, 16, 4)
        val issuersSize = number(start, 20, 4)
        val rootSize = number(start, 24, 4)
        // Eight bytes with the top bit set come out negative.
        if (names < 0 || blocks != pieces(names) || issuersSize > TABLE_LIMIT || rootSize > TABLE_LIMIT) throw Damaged()
        val rootStart = HEADER + issuersSize.toInt()
        val rootEnd = rootStart + rootSize.toInt()
        if (rootEnd > start.size) start = bytes(0, rootEnd.toLong())

        val root = Reader(unpack(start.copyOfRange(rootStart, rootEnd), TABLE_LIMIT))
        // Two pages hold more blocks than are read, and a domain can start at the end of the first.
        val pages = Near(domain, 2 + most / FULL)
        var at = rootEnd.toLong()
        var block = 0L
        var separator = ""
        for (i in 0 until pieces(blocks)) {
            separator = root.key(separator)
            val to = root.end(at)
            val end = root.end(block)
            pages.add(Place(i, separator, at, to, block..end))
            at = to
            block = end
        }
        root.finish()
        val first = at

        val near = Near(domain, most + 1)
        for (page in pages.places) {
            val table = Reader(unpack(if (page.to <= start.size) start.copyOfRange(page.from.toInt(), page.to.toInt()) else bytes(page.from, page.to), PART_LIMIT))
            var from = sum(first, page.blocks.first)
            separator = ""
            for (i in page.index * FULL until minOf(blocks, (page.index + 1) * FULL)) {
                separator = table.key(separator)
                val to = table.end(from)
                near.add(Place(i, separator, from, to))
                from = to
            }
            table.finish()
            // The next page's blocks start where the root says these end.
            if (from != sum(first, page.blocks.last)) throw Damaged()
        }

        val chosen = near.places.take(most)
        if (chosen.isEmpty()) return Part()
        val offset = chosen.first().from
        val packed = bytes(offset, chosen.last().to)
        val found = chosen.flatMap { b ->
            val raw = unpack(packed.copyOfRange((b.from - offset).toInt(), (b.to - offset).toInt()), PART_LIMIT)
            names(raw, minOf(names - b.index * FULL, FULL.toLong()).toInt(), domain)
        }
        val issuers = issuers(unpack(start.copyOfRange(HEADER, rootStart), TABLE_LIMIT), found.mapTo(mutableSetOf()) { it.line })
        return Part(found.map { f ->
            val issuer = issuers[f.line] ?: throw Damaged()
            f.key to CertificateNames.Name(CertificateNames.nameOf(f.key), issuer.substringBefore('\t'), issuer.substringAfter('\t', ""), f.created, f.expires)
        }, near.places.getOrNull(most)?.separator)
    }

    /** The names of [domain] in one block. */
    private fun names(raw: ByteArray, count: Int, domain: String): List<Found> {
        val reader = Reader(raw)
        var key = ""
        val keys = List(count) { reader.key(key).also { key = it } }
        val lines = LongArray(count) { reader.varint() }
        val low = reader.take(count)
        val high = reader.take(count)
        val found = mutableListOf<Found>()
        for (i in 0 until count) {
            val lasts = reader.varint()
            if (keys[i] != domain && !keys[i].startsWith("$domain\u0001")) continue
            if (lasts > UInt.MAX_VALUE.toLong()) throw Damaged()
            val created = (raw[low + i].toLong() and 255) or ((raw[high + i].toLong() and 255) shl 8)
            found += Found(keys[i], lines[i], created, created + lasts)
        }
        reader.finish()
        return found
    }

    /** The lines of the issuers that are [wanted], by number. */
    private fun issuers(raw: ByteArray, wanted: Set<Long>): Map<Long, String> {
        val lines = mutableMapOf<Long, String>()
        var line = 0L
        var from = 0
        while (from <= raw.size) {
            var to = from
            while (to < raw.size && raw[to] != '\n'.code.toByte()) to++
            if (line in wanted) lines[line] = String(raw, from, to - from, Charsets.UTF_8)
            line++
            from = to + 1
        }
        return lines
    }

    private suspend fun bytes(from: Long, to: Long, whole: Boolean = true): ByteArray {
        val count = to - from
        if (count !in 1..READ_LIMIT) throw Damaged()
        return read(path, from until to).also { if (it.size > count || (whole && it.size < count)) throw Damaged() }
    }

    companion object {
        /** A hostname's longest. */
        const val KEY_LIMIT = 253
        private const val HEADER = 28
        /** Names in a block, and blocks in a page. */
        private const val FULL = 1024
        /** Holds the start of most files, and all of a small one's pages. */
        private const val FIRST_READ = 65_536L
        /** The spec's 271,360, the most a block or a page can unpack to: a key and its lengths, a five-byte issuer, a two-byte day and a three-byte lifetime for each name. */
        private const val PART_LIMIT = FULL * (KEY_LIMIT + 2 + 5 + 2 + 3)
        private const val TABLE_LIMIT = 16 shl 20
        /** The header, issuers and root at their largest. Blocks that come to more are no real ones. */
        private const val READ_LIMIT = HEADER + 2L * TABLE_LIMIT

        /** How many blocks hold [n] names, or pages [n] blocks. */
        private fun pieces(n: Long) = n / FULL + if (n % FULL == 0L) 0 else 1

        private fun sum(a: Long, b: Long): Long = try { Math.addExact(a, b) } catch (_: ArithmeticException) { throw Damaged() }

        /** Little-endian. */
        private fun number(bytes: ByteArray, at: Int, size: Int): Long = (size - 1 downTo 0).fold(0L) { n, i -> (n shl 8) or (bytes[at + i].toLong() and 255) }
    }

    /** Reads what a part unpacked to, from front to back. */
    private class Reader(private val bytes: ByteArray) {
        private var at = 0

        /** Where the next [count] bytes start. */
        fun take(count: Int): Int {
            if (count > bytes.size - at) throw Damaged()
            return at.also { at += count }
        }

        /** Seven bits a byte, the low ones first. */
        fun varint(): Long {
            var n = 0L
            for (shift in 0 until 56 step 7) {
                val byte = bytes[take(1)].toLong()
                n = n or ((byte and 127) shl shift)
                if (byte >= 0) return n
            }
            throw Damaged()
        }

        /** The key after [last]: how many bytes of it to keep, how many follow, and those. */
        fun key(last: String): String {
            val lengths = take(2)
            val kept = bytes[lengths].toInt() and 255
            val rest = bytes[lengths + 1].toInt() and 255
            if (kept > last.length || kept + rest > KEY_LIMIT) throw Damaged()
            return last.substring(0, kept) + String(bytes, take(rest), rest, Charsets.ISO_8859_1)
        }

        /** Where what starts at [from] ends, from its length. */
        fun end(from: Long): Long = sum(from, varint())

        fun finish() { if (at != bytes.size) throw Damaged() }
    }
}
