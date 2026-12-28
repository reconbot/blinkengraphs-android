package app.blinkengraphs.net

import android.net.DnsResolver
import android.net.Network
import android.os.CancellationSignal
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructMsghdr
import android.system.StructPollfd
import app.blinkengraphs.core.DnsPacket
import app.blinkengraphs.core.HopName
import app.blinkengraphs.core.HopResult
import app.blinkengraphs.core.HttpReply
import app.blinkengraphs.core.Icmp
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.NotSent
import app.blinkengraphs.core.Outcome
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.ProbeDetails
import app.blinkengraphs.core.Role
import app.blinkengraphs.lookups.LookupLog
import java.io.FileDescriptor
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Threads for sockets that block. Each call ends by itself within its timeout. */
val Blocking: CoroutineDispatcher = Executors.newCachedThreadPool { Thread(it, "socket").apply { isDaemon = true } }.asCoroutineDispatcher()

/** Time left of a limit that covers everything done within it. */
class Deadline(ms: Long) {
    private val end = System.nanoTime() + ms * 1_000_000
    val left: Int get() = ((end - System.nanoTime() + 999_999) / 1_000_000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    val passed: Boolean get() = left == 0

    /** For a socket, where 0 would wait for ever. */
    fun orThrow(): Int = left.takeIf { it > 0 } ?: throw java.net.SocketTimeoutException()
}

/** For the work whose failure changes nothing, such as closing what is already closed. */
inline fun quietly(work: () -> Unit) { try { work() } catch (_: Exception) {} }

fun msSince(start: Long) = (System.nanoTime() - start) / 1e6

/** The OS's own error beneath a Java one. */
val Throwable.errno: Int? get() = generateSequence(this) { it.cause }.take(8).firstNotNullOfOrNull { (it as? ErrnoException)?.errno }

/** Built from its bytes, so nothing is looked up. */
fun inet(address: String): InetAddress = InetAddress.getByAddress(IpAddress.parse(address) ?: throw IOException("no address: $address"))

object Sockets {
    private const val IP_RECVERR = 11
    private const val IPV6_RECVERR = 25
    private const val MSG_ERRQUEUE = 0x2000
    private const val MSG_DONTWAIT = 0x40
    private val payload = "blinkengraphs".toByteArray()

    /** Why an error isn't a loss; null when it is one. */
    fun unsent(errno: Int?): NotSent? = when (errno) {
        OsConstants.ENETUNREACH, OsConstants.EAFNOSUPPORT, OsConstants.EADDRNOTAVAIL, OsConstants.ENETDOWN -> NotSent.UNREACHABLE
        // What a send the OS doesn't allow gets.
        OsConstants.EPERM, OsConstants.EACCES -> NotSent.DENIED
        else -> null
    }

    private fun failed(e: Throwable): Outcome = unsent(e.errno)?.let { Outcome.Unsent(it) } ?: Outcome.Failure

    /** One Round of one Probe, to [address]. */
    suspend fun run(probe: Probe, address: String, network: Network?, timeoutMs: Int, role: Role?, dnsQueryName: String): Outcome = withContext(Blocking) {
        try {
            when (probe.scheme) {
                Probe.Scheme.ICMP -> ping(address, network, timeoutMs)
                Probe.Scheme.TCP -> connect(address, probe.port!!, network, timeoutMs)
                Probe.Scheme.DNS -> dns(probe, address, network, timeoutMs, dnsQueryName)
                Probe.Scheme.HTTP, Probe.Scheme.HTTPS -> http(probe, address, network, timeoutMs, get = role == Role.CAPTIVE_PORTAL)
                else -> Outcome.Failure
            }
        } catch (e: Exception) { failed(e) }
    }

    private fun ping(address: String, network: Network?, timeoutMs: Int): Outcome {
        // The whole path in one hop's place: the default TTL reaches any host.
        val hop = echo(address, listOf(64), network, timeoutMs).firstOrNull() ?: return Outcome.Unsent(NotSent.UNREACHABLE)
        return if (hop.reached) Outcome.Success(hop.rttMs!!) else Outcome.Failure
    }

    /**
     * An echo request per TTL, all from one ICMP datagram socket, which Android gives any app without root (`net.ipv4.ping_group_range`).
     * The routers' "time exceeded" come on the socket's error queue (https://man7.org/linux/man-pages/man7/ip.7.html, IP_RECVERR).
     * Empty when nothing could be sent.
     */
    fun echo(address: String, ttls: List<Int>, network: Network?, timeoutMs: Int): List<HopResult> {
        val version = IpVersion.of(address)
        val v4 = version == IpVersion.IP4
        val to = inet(address)
        val fd = Os.socket(if (v4) OsConstants.AF_INET else OsConstants.AF_INET6, OsConstants.SOCK_DGRAM, if (v4) OsConstants.IPPROTO_ICMP else OsConstants.IPPROTO_ICMPV6)
        try {
            network?.bindSocket(fd)
            if (v4) Os.setsockoptInt(fd, OsConstants.IPPROTO_IP, IP_RECVERR, 1) else Os.setsockoptInt(fd, OsConstants.IPPROTO_IPV6, IPV6_RECVERR, 1)
            val first = Random.nextInt(0, 0x8000)
            val sent = LongArray(ttls.size)
            val out = arrayOfNulls<HopResult>(ttls.size)
            var last: ErrnoException? = null
            for ((i, ttl) in ttls.withIndex()) {
                if (v4) Os.setsockoptInt(fd, OsConstants.IPPROTO_IP, OsConstants.IP_TTL, ttl) else Os.setsockoptInt(fd, OsConstants.IPPROTO_IPV6, OsConstants.IPV6_UNICAST_HOPS, ttl)
                val packet = Icmp.echoRequest(version, first + i, payload)
                // An error that came back for an earlier packet is reported by the next send, which then sent nothing.
                for (attempt in 0..3) {
                    sent[i] = System.nanoTime()
                    try { Os.sendto(fd, packet, 0, packet.size, 0, to, 0); break } catch (e: ErrnoException) {
                        sent[i] = 0
                        last = e
                        if (unsent(e.errno) != null) break
                    }
                }
            }
            if (sent.all { it == 0L }) { if (unsent(last?.errno) == NotSent.UNREACHABLE) return emptyList(); throw last!! }

            fun take(sequence: Int, from: String?, reached: Boolean) {
                val i = sequence - first
                if (i in ttls.indices && out[i] == null && sent[i] != 0L) out[i] = HopResult(ttls[i], from, msSince(sent[i]), reached)
            }
            val deadline = Deadline(timeoutMs.toLong())
            val poll = StructPollfd().also { it.fd = fd; it.events = OsConstants.POLLIN.toShort() }
            while (ttls.indices.any { out[it] == null && sent[it] != 0L } && !deadline.passed) {
                if (try { Os.poll(arrayOf(poll), deadline.left) } catch (e: ErrnoException) { if (e.errno == OsConstants.EINTR) continue else throw e } == 0) break
                while (true) { val (sequence, from, reached) = routerSaid(fd, version, address) ?: break; take(sequence, from, reached) }
                while (true) { val (sequence, from) = replied(fd, version) ?: break; take(sequence, from, true) }
            }
            return ttls.indices.filter { sent[it] != 0L }.map { out[it] ?: HopResult(ttls[it], null, null, false) }
        } finally { quietly { Os.close(fd) } }
    }

    private fun replied(fd: FileDescriptor, version: IpVersion): Pair<Int, String?>? {
        val buffer = ByteArray(256)
        val from = InetSocketAddress(0)
        while (true) {
            val n = try { Os.recvfrom(fd, buffer, 0, buffer.size, MSG_DONTWAIT, from) } catch (e: ErrnoException) { if (e.errno == OsConstants.EAGAIN) return null else continue }
            return (Icmp.repliedSequence(version, buffer, n) ?: continue) to from.address?.hostAddress?.substringBefore('%')
        }
    }

    /** The next message on the error queue: which request, who answered, and whether that was the host itself. */
    private fun routerSaid(fd: FileDescriptor, version: IpVersion, host: String): Triple<Int, String, Boolean>? {
        while (true) {
            val packet = ByteBuffer.allocate(256)
            val message = StructMsghdr(InetSocketAddress(0), arrayOf(packet), null, 0)
            val n = try { Os.recvmsg(fd, message, MSG_ERRQUEUE or MSG_DONTWAIT) } catch (_: ErrnoException) { return null }
            // The request it is about, from its ICMP header on.
            if (n < 8) continue
            val b = packet.array()
            val sequence = (b[6].toInt() and 0xff shl 8) or (b[7].toInt() and 0xff)
            val error = message.msg_control?.firstNotNullOfOrNull { c -> c.cmsg_data.takeIf { it.size >= 24 } } ?: continue
            val (type, from) = offender(error, version) ?: continue
            return when (Icmp.errorKind(version, type)) {
                Icmp.Kind.TIME_EXCEEDED -> Triple(sequence, from, false)
                // The host, or a router in front of it, says it can't be reached: an end to the way, but no reply.
                else -> if (from == host) Triple(sequence, from, false) else continue
            }
        }
    }

    /** `struct sock_extended_err` and the `sockaddr` after it: the ICMP type and who sent it. */
    fun offender(error: ByteArray, version: IpVersion): Pair<Int, String>? {
        val v4 = version == IpVersion.IP4
        // ee_origin: 2 is ICMP, 3 is ICMPv6, 1 this device itself.
        if (error[4].toInt() != (if (v4) 2 else 3)) return null
        val at = 16 + if (v4) 4 else 8
        val end = at + if (v4) 4 else 16
        return if (error.size < end) null else (error[5].toInt() and 0xff) to IpAddress.format(error.copyOfRange(at, end))
    }

    private fun connect(address: String, port: Int, network: Network?, timeoutMs: Int): Outcome {
        val start = System.nanoTime()
        return try {
            Socket().use { network?.bindSocket(it); it.connect(InetSocketAddress(inet(address), port), timeoutMs) }
            Outcome.Success(msSince(start))
        } catch (e: IOException) {
            // A reset is an answer: the port is closed, the host is there.
            if (e.errno == OsConstants.ECONNREFUSED) Outcome.Success(msSince(start)) else failed(e)
        }
    }

    private fun dns(probe: Probe, address: String, network: Network?, timeoutMs: Int, queryName: String): Outcome {
        val type = when (probe.recordType) { "AAAA" -> DnsPacket.AAAA; "TXT" -> DnsPacket.TXT; else -> DnsPacket.A }
        val start = System.nanoTime()
        return if (query(probe.queryName ?: queryName, type, address, probe.port ?: 53, network, timeoutMs) == null) Outcome.Failure else Outcome.Success(msSince(start))
    }

    /** One UDP question; the whole reply, whatever its code. */
    fun query(name: String, type: Int, server: String, port: Int, network: Network?, timeoutMs: Int): ByteArray? {
        val id = Random.nextInt(0x10000)
        val question = DnsPacket.query(id, name, type) ?: return null
        val deadline = Deadline(timeoutMs.toLong())
        DatagramSocket().use { socket ->
            network?.bindSocket(socket)
            // Connected, so only the server's own packets come in.
            socket.connect(InetSocketAddress(inet(server), port))
            socket.send(DatagramPacket(question, question.size))
            val packet = DatagramPacket(ByteArray(4096), 4096)
            while (true) {
                socket.soTimeout = deadline.left.takeIf { it > 0 } ?: return null
                try { socket.receive(packet) } catch (_: java.net.SocketTimeoutException) { return null }
                if (DnsPacket.answers(packet.data, packet.length, id)) return packet.data.copyOf(packet.length)
            }
        }
    }

    /** Timed from the start of the connection to the last of the headers. Any status is a success; a certificate that isn't the host's is not. */
    private fun http(probe: Probe, address: String, network: Network?, timeoutMs: Int, get: Boolean): Outcome {
        val https = probe.scheme == Probe.Scheme.HTTPS
        val name = if (probe.isGateway) address else probe.host
        val port = probe.port ?: probe.scheme.defaultPort!!
        val deadline = Deadline(timeoutMs.toLong())
        val start = System.nanoTime()
        val reply = HttpReply()
        var took: Double? = null
        open(address, port, network, deadline, if (https) name else null).use { socket ->
            val host = Probe.bracketed(name) + (probe.port?.let { ":$it" } ?: "")
            socket.getOutputStream().write("${if (get) "GET" else "HEAD"} ${probe.path} HTTP/1.1\r\nHost: $host\r\nUser-Agent: blinkengraphs\r\nAccept: */*\r\nConnection: close\r\n\r\n".toByteArray())
            val buffer = ByteArray(16_384)
            try {
                while (!reply.isFull && !(took != null && (!get || reply.isComplete))) {
                    socket.soTimeout = deadline.orThrow()
                    val n = socket.getInputStream().read(buffer)
                    if (n < 0) break
                    reply.append(buffer, n)
                    if (took == null && reply.hasHeaders) took = msSince(start)
                }
            } catch (e: IOException) { if (took == null) throw e }
        }
        val status = reply.status ?: return Outcome.Failure
        return Outcome.Success(took ?: return Outcome.Failure, ProbeDetails(httpStatus = status, bodyBytes = if (get) reply.bodyBytes else null))
    }

    /** A connection, over TLS for [tls], whose certificate has to be that name's or that address's. */
    fun open(address: String, port: Int, network: Network?, deadline: Deadline, tls: String?, factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory, verify: Boolean = true): Socket {
        val socket = Socket()
        try {
            network?.bindSocket(socket)
            socket.connect(InetSocketAddress(inet(address), port), deadline.orThrow())
            return if (tls == null) socket else secure(socket, tls, port, deadline, factory, verify)
        } catch (e: Throwable) { socket.close(); throw e }
    }

    fun secure(socket: Socket, name: String, port: Int, deadline: Deadline, factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory, verify: Boolean = true): SSLSocket {
        socket.soTimeout = deadline.orThrow()
        val tls = factory.createSocket(socket, name, port, true) as SSLSocket
        tls.sslParameters = tls.sslParameters.apply {
            if (verify) endpointIdentificationAlgorithm = "HTTPS"
            if (IpAddress.canonical(name) == null) quietly { serverNames = listOf(SNIHostName(name)) }
        }
        tls.startHandshake()
        return tls
    }

    /** The first address of [version] a name has, or of either. */
    fun resolve(name: String, version: IpVersion?, network: Network?): String? =
        runCatching { network?.getAllByName(name) ?: InetAddress.getAllByName(name) }.getOrNull().orEmpty()
            .mapNotNull { it.hostAddress?.substringBefore('%')?.let(IpAddress::canonical) }.firstOrNull { version == null || IpVersion.of(it) == version }

    /** The name an address gives itself. */
    suspend fun reverse(address: String): String? = withContext(Blocking) {
        LookupLog.shared.log({ "PTR $address, system resolver" }, { it ?: "No name" }) {
            // With no name, Java gives the address back.
            runCatching { inet(address).canonicalHostName }.getOrNull()?.takeIf { IpAddress.canonical(it.substringBefore('%')) == null }?.let(HopName::shown)
        }
    }

    /** One question to the resolver the rest of the device uses; the reply's bytes, whatever its code. */
    suspend fun ask(name: String, type: Int, network: Network?, timeoutMs: Long, cached: Boolean = true): ByteArray? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { wait ->
            val cancel = CancellationSignal()
            wait.invokeOnCancellation { cancel.cancel() }
            val callback = object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) { if (wait.isActive) wait.resume(answer) }
                override fun onError(error: DnsResolver.DnsException) { if (wait.isActive) wait.resume(null) }
            }
            // A name it can't put in a packet.
            runCatching {
                @Suppress("DEPRECATION")
                DnsResolver.getInstance().rawQuery(network, name, DnsResolver.CLASS_IN, type, if (cached) DnsResolver.FLAG_EMPTY else DnsResolver.FLAG_NO_CACHE_LOOKUP, Runnable::run, cancel, callback)
            }.onFailure { if (wait.isActive) wait.resume(null) }
        }
    }

    /** `dns://system`: a new random name under [domain], so no cache can answer and the resolver has to. That there is no such name is an answer. */
    suspend fun systemDns(domain: String, network: Network?, timeoutMs: Int): Outcome {
        val label = List(12) { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
        val start = System.nanoTime()
        return if (ask("$label.$domain", DnsPacket.A, network, timeoutMs.toLong(), cached = false) == null) Outcome.Failure else Outcome.Success(msSince(start))
    }
}
