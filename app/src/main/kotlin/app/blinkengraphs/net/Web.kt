package app.blinkengraphs.net

import android.net.Network
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.core.Probe
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.lookups.WebReply
import app.blinkengraphs.lookups.logged
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.cert.CertificateException
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.withContext

/** Gets a file or a page from a stranger's web server, with limits on all of it, headers too. */
object Web {
    class Page(val reply: WebReply, /** Where it was in the end, after any redirect. */ val uri: URI)

    /** No file read here comes near it. */
    const val LIMIT = 1 shl 20

    /** The body of anything but a 200 is left unread, or of anything but a 206 where only [range] was asked for: the whole file can be gigabytes. [plain]: whether `http` will do. Throws [IOException]. */
    suspend fun get(url: String, head: Boolean = false, limit: Int = LIMIT, redirects: Int = 0, plain: Boolean = false, network: Network? = null, withinMs: Long = 15_000, range: LongRange? = null): Page = withContext(Blocking) {
        val deadline = Deadline(withinMs)
        var uri = uri(url)
        for (hop in 0..redirects) {
            val reply = LookupLog.shared.log({ "${if (head) "HEAD" else "GET"} $uri${range?.let { " bytes ${it.first}-${it.last}" }.orEmpty()}" }, WebReply::logged) { exchange(uri, head, limit, plain, network, deadline, range) }
            val next = reply.headers["location"]?.takeIf { hop < redirects && reply.status in setOf(301, 302, 303, 307, 308) } ?: return@withContext Page(reply, uri)
            uri = runCatching { uri.resolve(uri(next)) }.getOrElse { throw IOException("bad redirect") }
        }
        throw IOException("too many redirects")
    }

    /** Servers send addresses with spaces and worse in them. */
    private fun uri(text: String): URI = runCatching { URI(text.trim()) }.recoverCatching {
        URI(text.trim().toByteArray().joinToString("") { b -> if (b in 33..126 && b.toInt().toChar() !in "\"<>\\^`{|}") b.toInt().toChar().toString() else "%%%02X".format(b) })
    }.getOrElse { throw IOException("bad address") }

    private fun exchange(uri: URI, head: Boolean, limit: Int, plain: Boolean, network: Network?, deadline: Deadline, range: LongRange?): WebReply {
        val secure = uri.scheme.equals("https", ignoreCase = true)
        val host = uri.host?.removeSurrounding("[", "]")
        if (!(secure || (plain && uri.scheme.equals("http", ignoreCase = true))) || host.isNullOrEmpty() || host.any { it.code !in 33..126 }) throw IOException("not a web address")
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val reply = WebReply(limit, head)
        // A server that is there says something sooner than the whole may take.
        val first = Deadline(8000)
        fun wait() = if (reply.hasHeaders) deadline.orThrow() else minOf(first.orThrow(), deadline.orThrow())
        open(host, port, network, ::wait).use { raw ->
            val socket = if (secure) Sockets.secure(raw, host, port, Deadline(wait().toLong())) else raw
            val path = (uri.rawPath?.ifEmpty { null } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val name = Probe.bracketed(host) + if (uri.port > 0) ":${uri.port}" else ""
            socket.getOutputStream().write(
                "${if (head) "HEAD" else "GET"} $path HTTP/1.1\r\nHost: $name\r\nUser-Agent: blinkengraphs\r\nAccept: */*\r\nAccept-Language: en\r\nAccept-Encoding: identity\r\n${range?.let { "Range: bytes=${it.first}-${it.last}\r\n" }.orEmpty()}Connection: close\r\n\r\n".toByteArray(),
            )
            val buffer = ByteArray(65_536)
            try {
                while (!reply.isComplete && !(reply.hasHeaders && reply.status != if (range == null) 200 else 206)) {
                    socket.soTimeout = wait()
                    val n = socket.getInputStream().read(buffer)
                    if (n < 0) { reply.close(); break }
                    reply.append(buffer, n)
                }
            } catch (_: WebReply.Malformed) { throw IOException("not HTTP") }
        }
        return reply
    }

    /** To whichever of a name's addresses answers first in turn: one version may be broken. */
    fun open(host: String, port: Int, network: Network?, wait: () -> Int): Socket {
        val addresses = IpAddress.canonical(host)?.let { listOf(inet(it)) } ?: (network?.getAllByName(host) ?: InetAddress.getAllByName(host)).toList()
        // One of each version first, so an unreachable one costs a single try.
        val order = addresses.groupBy { it.address.size }.values.let { by -> (0 until (by.maxOfOrNull { it.size } ?: 0)).flatMap { i -> by.mapNotNull { it.getOrNull(i) } } }.take(4)
        var last: IOException? = null
        for ((i, a) in order.withIndex()) {
            val socket = Socket()
            try {
                network?.bindSocket(socket)
                socket.connect(InetSocketAddress(a, port), if (i < order.lastIndex) (wait() / 2).coerceIn(1, 3000) else wait())
                return socket
            } catch (e: IOException) { socket.close(); last = e }
        }
        throw last ?: IOException("no address")
    }

    /** Up to [LIMIT], so a small file can't fill the memory. */
    fun unzip(data: ByteArray): ByteArray? = runCatching {
        GZIPInputStream(ByteArrayInputStream(data)).use { zip ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(65_536)
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) return@use out.toByteArray()
                out.write(buffer, 0, n)
                if (out.size() >= LIMIT) return@use null
            }
            @Suppress("UNREACHABLE_CODE") null
        }
    }.getOrNull()

    /** Whether a failure is the certificate's fault rather than the way there. */
    fun isBadCertificate(e: Throwable) = generateSequence(e) { it.cause }.take(8).any { it is CertificateException || it is SSLPeerUnverifiedException }
}
