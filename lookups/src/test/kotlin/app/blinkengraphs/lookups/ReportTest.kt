package app.blinkengraphs.lookups

import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupLogTest {
    private val log = LookupLog()
    private fun <T> scoped(host: String = "example.com", work: suspend CoroutineScope.() -> T): T = runBlocking(LookupLog.about("Domain", host), work)
    private fun text(replies: Boolean = true) = log.text("example.com", replies)

    @Test fun `keeps a request with its reply`() {
        scoped { log.send({ "GET https://rdap.example/domain/example.com" }, Instant.EPOCH)!!.reply("HTTP 200\n\n{}") }
        assertTrue(text(), Regex("1970-01-01T00:00:00Z  Domain\n  > GET https://rdap.example/domain/example.com\n  < after \\d+ ms\n    HTTP 200\n    \n    \\{}").matches(text()))
    }

    @Test fun `keeps nothing outside a view, and shows one host alone`() {
        assertNull(log.send({ "GET /" }))
        scoped("other.example") { log.send({ "A other.example" }) }
        assertEquals("  none", text())
    }

    @Test fun `says what is still waiting, and how it failed`() {
        scoped { log.send({ "A example.com" }) }
        assertTrue(text().endsWith("  < still waiting"))
        assertThrows(IOException::class.java) { scoped { log.log({ "GET /" }, { _: Int -> "" }) { throw IOException("refused") } } }
        assertTrue(text(), text().endsWith("    Failed: java.io.IOException: refused"))
    }

    @Test fun `leaves replies out when asked`() {
        scoped { log.send({ "SMTP mail.example.com:25" })!!.reply("250 hello 203.0.113.9") }
        assertTrue("mail.example.com" in text(replies = false))
        assertFalse("203.0.113.9" in text(replies = false))
    }

    @Test fun `drops the oldest`() {
        val log = LookupLog(most = 3)
        scoped { for (i in 1..4) log.send({ "request $i" })!!.reply("reply $i") }
        assertEquals(listOf(false, true, true, true), (1..4).map { "reply $it" in log.text("example.com", true) })
        val short = log.text("example.com", true, limit = 150)
        assertTrue(short, short.startsWith("  1 earlier left out\n") && "reply 4" in short && "reply 2" !in short)
    }

    @Test fun `a reply can't pass for the report`() {
        scoped { log.send({ "GET /" })!!.reply("a\nVerdict\r\n\u202Eb" + "x".repeat(100_000)) }
        val lines = text().lines().drop(1)
        assertTrue(lines.all { it.startsWith("  ") })
        assertTrue(lines.sumOf { it.length } < 5000 && lines.none { '\u202E' in it })
    }

    @Test fun `every coroutine a view starts is for it, on any thread`() {
        scoped { async(Dispatchers.IO) { delay(1); withContext(Dispatchers.Default) { log.send({ "MX example.com" })!!.reply("none") } }.await() }
        assertTrue("Domain\n  > MX example.com" in text())
    }

    @Test fun `web replies, with what isn't text left out`() {
        fun reply(body: ByteArray) = WebReply(1 shl 20).apply { append("HTTP/1.1 429 Too Many\r\nRetry-After: 60\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body) }.logged
        assertEquals("HTTP 429\ncontent-length: 4\nretry-after: 60\n\n4 bytes\nwait", reply("wait".toByteArray()))
        assertTrue(reply(ByteArray(300) { (it * 37).toByte() }).endsWith("\n300 bytes"))
    }
}

class OutlineTest {
    @Test fun `a registration`() = assertEquals("""
        |  Found
        |    registration: Registration
        |      contacts: none
        |      expires: 2027-01-02
        |      isWhois: false
        |      nameServers: 2
        |        •: a.example
        |        •: b.example
        |      registered: -
        |      registrar: Example Registrar
        |      registrarRecord: -
        |      status: none
    """.trimMargin(), Outline.text(RegistrationReading.Found(Registration("Example Registrar", null, LocalDate.of(2027, 1, 2), listOf("a.example", "b.example"), emptyList()))))

    @Test fun `plain cases and pairs`() {
        assertEquals("  Unanswered", Outline.text(RegistrationReading.Unanswered))
        assertEquals("  80: Silent\n  443: Closed", Outline.text(mapOf(80 to PortReading.Silent, 443 to PortReading.Closed)))
        assertEquals("  NameServerReading\n    host: a.example\n    outcome: Answered\n      ms: 12.3\n      serial: 7", Outline.text(NameServerReading("a.example", NameServerReading.Outcome.Answered(12.34, 7))))
    }

    @Test fun `long ones are cut`() {
        val text = Outline.text(List(5000) { "name$it" })
        assertTrue(text.endsWith("and 4900 more"))
        assertEquals(101, text.lines().size)
        val huge = Outline.text(List(100) { "x".repeat(5000) }, limit = 10_000)
        assertTrue("${huge.length}", huge.length < 11_000 && huge.endsWith("… cut here"))
    }
}
