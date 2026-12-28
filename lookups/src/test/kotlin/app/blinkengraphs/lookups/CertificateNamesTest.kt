package app.blinkengraphs.lookups

import app.blinkengraphs.core.*
import java.time.Instant
import java.time.LocalDate
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.*
import org.junit.Test

/** The spec's `vectors/certificate-names/`, whose folder is laid out as the server is. */
class CertificateNamesTest {
    private fun file(path: String) = Spec.bytes("vectors/certificate-names/$path")
    private val plain: Unpack = { packed, _ -> packed }
    private val list = """{"indexes":[{"path":"x"}]}""".toByteArray()

    private fun cut(bytes: ByteArray, range: LongRange?) =
        if (range == null) bytes else bytes.copyOfRange(minOf(range.first, bytes.size.toLong()).toInt(), minOf(range.last + 1, bytes.size.toLong()).toInt())

    /** Searches an index of one file. */
    private fun search(file: ByteArray, domain: String, unpack: Unpack = ::unbrotli) = runBlocking {
        CertificateNames.search(domain, 2, unpack) { path, range -> cut(if (path == "x") file else list, range) }
    }

    private fun name(j: JsonElement?) = CertificateNames.Name(j["name"].string!!, j["organization"].string!!, j["issuer"].string!!, j["created"].int!!.toLong(), j["expires"].int!!.toLong())

    @Test fun searchesFindWhatTheSpecExpects() = searches("certificate-names")

    /** Names known only by the day they were seen. */
    @Test fun aRealCertificateReplacesTheDayANameWasSeen() = searches("certificate-names-seen")

    private fun searches(folder: String) = runBlocking {
        val cases = Spec.json("vectors/$folder/search.json")["cases"].items
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            val said = c["name"].string
            val asked = java.util.concurrent.ConcurrentLinkedQueue<String>()
            val found = CertificateNames.search(c["domain"].string!!, c["blocks"].int!!) { path, range -> if (range != null) asked += path; cut(Spec.bytes("vectors/$folder/$path"), range) }
            val e = c["expected"]
            assertEquals(said, e["more"].bool, found.more)
            if ("names" in e) assertEquals(said, e["names"].items.map(::name), found.names)
            if ("count" in e) assertEquals(said, e["count"].int, found.names.size)
            if ("first" in e) assertEquals(said, name(e["first"]), found.names.first())
            if ("last" in e) assertEquals(said, name(e["last"]), found.names.last())
            assertTrue("$said: $asked", asked.groupingBy { it }.eachCount().values.all { it <= 5 })
        }
    }

    @Test fun onlyADomainIsAskedAbout() = runBlocking {
        for (name in listOf("", "com", ".com", "a..com", "*.*.com", "a b.com", "exa\u0001mple.com", "a".repeat(64) + ".com", "a.".repeat(127) + "com"))
            assertEquals(name, CertificateNames(emptyList(), false), CertificateNames.search(name, 1) { _, _ -> throw AssertionError("asked about $name") })
    }

    /** Changed at random, half the time in the header, and half the time past Brotli so the readers behind it meet the change. */
    @Test(timeout = 60_000) fun aDamagedFileIsRefusedOrRead() {
        val random = Random(1)
        val good = file("indexes/recent.ctn")
        repeat(4000) { i ->
            var b = good.copyOf()
            repeat(random.nextInt(1, 5)) { b[random.nextInt(if (random.nextBoolean()) 28 else b.size)] = listOf(0, 1, 127, 128, 255, random.nextInt(256)).random(random).toByte() }
            if (i % 5 == 0) b = b.copyOf(random.nextInt(b.size))
            try { search(b, "wide.test", if (i % 2 == 0) ::unbrotli else plain) } catch (_: CertificateNames.Damaged) {}
        }
    }

    @Test fun plainPartsWithAnyNumbersAreRead() {
        fun little(n: Long, size: Int) = ByteArray(size) { (n shr (8 * it)).toByte() }
        // A file whose parts aren't packed, so that each number in it can be anything.
        fun file(root: ByteArray, page: ByteArray, names: Long = 1, blocks: Long = 1, issuers: String = "O\tN\n") =
            "CTNI".toByteArray() + little(1, 2) + little(1024, 2) + little(names, 8) + little(blocks, 4) + little(issuers.length.toLong(), 4) + little(root.size.toLong(), 4) + issuers.toByteArray() + root + page
        fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        val huge = bytes(255, 255, 255, 255, 255, 255, 255, 127)
        val block = bytes(0, 5) + "a\u0001com".toByteArray() + bytes(0, 1, 0, 1)
        val good = file(bytes(0, 0, 3, block.size), bytes(0, 0, block.size) + block)
        assertEquals(listOf(CertificateNames.Name("com.a", "O", "N", 1, 2)), search(good, "com.a", plain).names)
        // A name without its certificate: an empty issuer, and 0 for the day created.
        val seen = bytes(0, 5) + "a\u0001com".toByteArray() + bytes(0, 0, 0, 9)
        assertEquals(listOf(CertificateNames.Name("com.a", "", "", 0, 9)), search(file(bytes(0, 0, 3, seen.size), bytes(0, 0, seen.size) + seen, issuers = "\t\n"), "com.a", plain).names)
        val bad = listOf(
            file(bytes(0, 0) + huge + huge, bytes()), file(bytes(0, 0, 11) + huge, bytes(0, 0) + huge), file(bytes(0, 0, 3, 1), bytes(0, 0, 1)), file(bytes(), bytes(), -1, 0xFFFFFFFF),
            file(bytes(), bytes(), 1L shl 42, 0xFFFFFFFF), file(bytes(9, 0, 3, 1), bytes()), file(bytes(0, 0, 3, block.size + 1), bytes(0, 0, block.size) + block),
            // An issuer there is no line for.
            file(bytes(0, 0, 3, block.size), bytes(0, 0, block.size) + block.copyOf().also { it[7] = 9 }),
        )
        for ((i, f) in bad.withIndex()) assertThrows("$i", CertificateNames.Damaged::class.java) { search(f, "com.a", plain) }
    }

    @Test fun unpackingStopsAtItsLimit() {
        val file = file("indexes/recent.ctn")
        val part = file.copyOfRange(28, 28 + (file[20].toInt() and 255) + 256 * file[21])
        val whole = unbrotli(part, 10_000)
        assertTrue(whole.decodeToString().contains("Let's Encrypt\tR13\n"))
        assertArrayEquals(whole, unbrotli(part, whole.size))
        assertThrows(CertificateNames.Damaged::class.java) { unbrotli(part, whole.size - 1) }
        assertThrows(CertificateNames.Damaged::class.java) { unbrotli(part.copyOf(part.size - 3), 10_000) }
    }

    @Test fun aCertificateHoldsThroughItsLastDay() {
        val name = CertificateNames.Name("a.example", "", "", 20_815, 20_816)
        assertEquals(LocalDate.of(2026, 12, 29), name.ends)
        assertFalse(name.isOver(Instant.parse("2026-12-29T23:59:59Z")))
        assertTrue(name.isOver(Instant.parse("2026-12-30T00:00:00Z")))
        assertFalse(name.copy(created = 0).isOver(Instant.parse("2027-12-30T00:00:00Z")))
        assertEquals(4707, name.copy(expires = UInt.MAX_VALUE.toLong()).ends.year)
    }
}
