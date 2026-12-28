package app.blinkengraphs

import androidx.test.core.app.ApplicationProvider
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.TargetOptions
import app.blinkengraphs.net.Sockets
import app.blinkengraphs.net.Web
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppTest {
    private fun model(live: Boolean = false) = AppModel(ApplicationProvider.getApplicationContext(), live)

    /** The live model hears the engine's first value while it is still being made. */
    @Test fun `the app opens, starts and stops`() = with(model(live = true)) { start(); stop() }

    @Test fun `choices are kept`() {
        val first = model()
        first.use(ChosenTarget.of("shop.example.com", first.defaults.presets)!!)
        first.set(TargetOptions(intervalMs = 5000, version = IpVersion.IP4, port = 8443))
        first.set(Appearance.LIGHT)
        val next = model()
        assertEquals("shop.example.com", next.target.host)
        assertEquals(TargetOptions(intervalMs = 5000, version = IpVersion.IP4, port = 8443), next.options)
        assertEquals(Appearance.LIGHT, next.appearance)
        assertEquals(listOf("shop.example.com"), next.recents.typed.map { it.text })
        next.reset()
        assertTrue(model().isDefault)
    }

    @Test fun `a report hides who the person is, not what they checked`() {
        val model = Demo.TARGET_DOWN.model(ApplicationProvider.getApplicationContext())
        val secrets = listOf("router.lan", "203.0.113.9")
        val open = model.report(redact = false)
        val hidden = model.report(redact = true)
        for (s in secrets) { assertTrue(s, s in open); assertTrue(s, s !in hidden) }
        assertTrue("shop.example.com" in hidden)
    }

    /** `struct sock_extended_err` for "time exceeded" from 192.0.2.1, as Linux lays it out. */
    @Test fun `the router behind an ICMP error is read`() {
        val error = byteArrayOf(113, 0, 0, 0, 2, 11, 0, 0) + ByteArray(8) + byteArrayOf(2, 0, 0, 0, 192.toByte(), 0, 2, 1) + ByteArray(8)
        assertEquals(11 to "192.0.2.1", Sockets.offender(error, IpVersion.IP4))
        assertNull("from this device itself", Sockets.offender(error.clone().also { it[4] = 1 }, IpVersion.IP4))
        assertNull("cut short", Sockets.offender(error.copyOf(20), IpVersion.IP4))
    }

    private fun serving(handler: (HttpExchange) -> Unit, test: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { x -> x.use(handler) }
        server.start()
        try { test("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }

    @Test fun `a page is read, through a redirect`() = serving({ x ->
        if (x.requestURI.path == "/") { x.responseHeaders["Location"] = "/there"; x.sendResponseHeaders(302, -1) }
        else { x.sendResponseHeaders(200, 0); x.responseBody.write("hello".toByteArray()) }
    }) { url ->
        val page = runBlocking { Web.get(url, redirects = 2, plain = true) }
        assertEquals("hello", page.reply.body.decodeToString())
        assertEquals("/there", page.uri.path)
        assertThrows(IOException::class.java) { runBlocking { Web.get(url, redirects = 2) } }
    }

    @Test fun `part of a file is asked for, and the whole of it left unread`() = serving({ x ->
        if (x.requestURI.path == "/whole") { x.sendResponseHeaders(200, 0); runCatching { while (true) x.responseBody.write(ByteArray(4096)) }.getOrDefault(Unit) }
        else { x.sendResponseHeaders(206, 0); x.responseBody.write(x.requestHeaders.getFirst("Range").toByteArray()) }
    }) { url ->
        assertEquals("bytes=5-9", runBlocking { Web.get(url, plain = true, range = 5L..9L) }.reply.body.decodeToString())
        val whole = runBlocking { Web.get("$url/whole", plain = true, range = 5L..9L) }.reply
        assertEquals(200, whole.status)
        // What came along with the headers.
        assertTrue("${whole.body.size}", whole.body.size <= 65_536)
    }

    @Test fun `an endless page stops at the limit`() = serving({ x ->
        x.sendResponseHeaders(200, 0)
        runCatching { while (true) x.responseBody.write(ByteArray(4096)) }.getOrDefault(Unit)
    }) { url ->
        val size = try { runBlocking { Web.get(url, limit = 10_000, plain = true) }.reply.body.size } catch (_: IOException) { 0 }
        assertTrue("$size", size <= 10_000)
    }
}
