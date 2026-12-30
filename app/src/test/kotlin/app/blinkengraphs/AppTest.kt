package app.blinkengraphs

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.app.ApplicationExitInfo
import androidx.test.core.app.ApplicationProvider
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.TargetOptions
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.net.Sockets
import app.blinkengraphs.net.Web
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.time.Instant
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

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

    @Test fun `a report says the app was ended for memory only when it was on screen`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val endings = shadowOf(context.getSystemService(ActivityManager::class.java))
        fun ended(reason: Int, importance: Int, at: Long) = endings.addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setReason(reason).setImportance(importance).setTimestamp(at).build(),
        )
        ended(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_CACHED, 1_000)
        ended(ApplicationExitInfo.REASON_USER_REQUESTED, RunningAppProcessInfo.IMPORTANCE_FOREGROUND, 2_000)
        assertFalse("== ended" in model().report(redact = false))
        ended(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_FOREGROUND, 3_000)
        assertTrue("\n== ended 1970-01-01T00:00:03Z: for memory, while on screen\n" in model().report(redact = false))
    }

    @Test fun `a report holds what each view shows, its requests and their replies`() {
        val model = Demo.DOMAIN.model(ApplicationProvider.getApplicationContext())
        runBlocking(LookupLog.about("Domain", model.target.host)) {
            LookupLog.shared.send({ "A shop.example.com, system resolver" })!!.reply("192.0.2.10, says a server to 203.0.113.7")
        }
        val open = model.report(redact = false)
        for (s in listOf("\nConnection\n  provider: Example Fiber\n", "address: 203.0.113.7", "\nServices\n  \"5 services found.", "  > A shop.example.com, system resolver", "says a server")) assertTrue(s, s in open)
        val hidden = model.report(redact = true)
        assertTrue("address: 203.0.113.x" in hidden && "  > A shop.example.com, system resolver" in hidden)
        for (s in listOf("203.0.113.7", "2001:db8:1:4000", "says a server")) assertFalse(s, s in hidden)
    }

    /** Each kept for one target: the fields of another would pass for this one's. */
    @Test fun `what a view shows is told of the target it was looked up for`() {
        val demo = Demo.DOMAIN.model(ApplicationProvider.getApplicationContext())
        val store = LookupStore(CoroutineScope(object : CoroutineDispatcher() { override fun dispatch(context: CoroutineContext, block: Runnable) = Unit }))
        store.loadDomain("shop.example.com", 443)
        store.domain = demo.lookups.domain
        val (view, text) = store.outline(demo.target, Instant.ofEpochSecond(Demo.NOW.toLong())).single()
        assertEquals(TargetView.DOMAIN, view)
        assertTrue(text, text.startsWith("  \"The domain is working. 2 of 2 name servers answered\"\n  Domain\n") && "registrar: Example Registrar, LLC" in text && "… cut here" !in text)
        assertTrue(store.outline(ChosenTarget.of("example.org", demo.defaults.presets)!!, Instant.EPOCH).isEmpty())
    }

    @Test fun `a request is logged with its reply, and a failed one with why`() = serving({ x -> x.sendResponseHeaders(404, 0); x.responseBody.write("gone".toByteArray()) }) { url ->
        val dead = ServerSocket(0).use { "http://127.0.0.1:${it.localPort}/" }
        runBlocking(LookupLog.about("Domain", "logged.example")) {
            Web.get("$url/a", plain = true)
            runCatching { Web.get(dead, plain = true) }
        }
        val text = LookupLog.shared.text("logged.example", replies = true)
        assertTrue(text, "  > GET $url/a\n" in text && "    HTTP 404\n" in text && "  > GET $dead\n" in text && "    Failed: java.net.ConnectException" in text)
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
