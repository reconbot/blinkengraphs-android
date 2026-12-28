package app.blinkengraphs.net

import android.system.OsConstants
import app.blinkengraphs.core.NotSent
import app.blinkengraphs.lookups.Checks
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.lookups.PortReading
import app.blinkengraphs.lookups.Service
import app.blinkengraphs.lookups.ServicePort
import java.io.IOException
import java.net.Socket
import java.net.UnknownHostException
import kotlinx.coroutines.withContext

/** Tries one port: connects, sends the protocol's own opening if it has one, and reads the first thing that comes back. */
object ServiceSockets {
    private const val ENOUGH = 32_768

    suspend fun read(port: ServicePort, host: String, denied: () -> Boolean): PortReading = withContext(Blocking) {
        // Always first without TLS, so a port that is open but fails at TLS isn't taken for a closed one.
        val quiet = port.tls || port.hello == ServicePort.Hello.NOTHING
        val reply = try {
            val opening = if (quiet) null else port.opening(host)
            logged("TCP", port, host, opening) { open(host, port.port).use { if (quiet) ByteArray(0) else hear(it, opening) } }
        } catch (_: UnknownHostException) { return@withContext PortReading.NoAddress } catch (e: IOException) {
            return@withContext when {
                e.errno == OsConstants.ECONNREFUSED || e.errno == OsConstants.ECONNRESET -> PortReading.Closed
                Sockets.unsent(e.errno) == NotSent.DENIED || denied() -> PortReading.Denied
                else -> PortReading.Silent
            }
        }
        if (port.tls) return@withContext PortReading.Open(Service.of(port, secure(port, host) ?: ByteArray(0)))
        if (port.hello == ServicePort.Hello.WEB && (reply.isEmpty() || Service.wantsTls(reply))) {
            secure(port, host)?.takeIf { it.isNotEmpty() }?.let { return@withContext PortReading.Open(Service.of(port.overTls, it)) }
        }
        PortReading.Open(Service.of(port, reply))
    }

    private fun open(host: String, port: Int): Socket { val d = Deadline(Checks.timeoutMs("port_connect").toLong()); return Web.open(host, port, null, d::orThrow) }

    /** Nothing private is sent, and routers and storage boxes sign their own certificates: the question is what listens here, not whether to trust it. */
    private fun secure(port: ServicePort, host: String): ByteArray? = runCatching {
        val opening = port.overTls.opening(host)
        logged("TLS", port, host, opening) {
            open(host, port.port).use { raw -> hear(Sockets.secure(raw, host, port.port, Deadline(Checks.timeoutMs("port_connect").toLong()), LookupSockets.anyCertificate, verify = false), opening) }
        }
    }.getOrNull()

    private inline fun logged(over: String, port: ServicePort, host: String, opening: ByteArray?, work: () -> ByteArray): ByteArray = LookupLog.shared.log(
        { "$over $host port ${port.port}" + opening?.let { "\n" + it.decodeToString() }.orEmpty() },
        { "Connected" + if (it.isEmpty()) "" else ", ${it.size} bytes\n${it.decodeToString()}" }, work,
    )

    /** Everything it says until it is quiet, and for no longer than the whole may take: one byte at a time would otherwise never be. */
    private fun hear(socket: Socket, opening: ByteArray?): ByteArray {
        val all = Deadline(Checks.timeoutMs("port_total").toLong())
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        // What came before an error still counts.
        try {
            opening?.let { socket.getOutputStream().write(it) }
            while (out.size() < ENOUGH) {
                socket.soTimeout = minOf(all.orThrow(), Checks.timeoutMs(if (out.size() == 0) "port_first_byte" else "port_quiet"))
                val n = socket.getInputStream().read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        } catch (_: IOException) {}
        return out.toByteArray()
    }
}
