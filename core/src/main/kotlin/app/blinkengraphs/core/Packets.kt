package app.blinkengraphs.core

/** ICMP echo for both IP versions (RFC 792, RFC 4443). The kernel fills in the checksum and the identifier of a datagram ICMP socket. */
object Icmp {
    enum class Kind { ECHO_REPLY, TIME_EXCEEDED, UNREACHABLE }

    fun echoRequest(version: IpVersion, sequence: Int, payload: ByteArray): ByteArray =
        byteArrayOf(if (version == IpVersion.IP4) 8 else -128, 0, 0, 0, 0, 0, (sequence shr 8).toByte(), sequence.toByte()) + payload

    /** The sequence an echo reply answers; null for any other message. Linux delivers no IP header. */
    fun repliedSequence(version: IpVersion, bytes: ByteArray, length: Int): Int? =
        if (length >= 8 && bytes[0].toInt() == (if (version == IpVersion.IP4) 0 else -127)) be16(bytes, 6) else null

    /** What an error on the socket's queue says, by its type (`sock_extended_err.ee_type`). */
    fun errorKind(version: IpVersion, type: Int): Kind? = when (type) {
        if (version == IpVersion.IP4) 11 else 3 -> Kind.TIME_EXCEEDED
        if (version == IpVersion.IP4) 3 else 1 -> Kind.UNREACHABLE
        else -> null
    }
}

/** DNS over UDP (RFC 1035): one query, enough of the answer to time it, and TXT answers for the Public Address. */
object DnsPacket {
    const val A = 1
    const val AAAA = 28
    const val TXT = 16

    /** Null for a name no packet can hold. */
    fun query(id: Int, name: String, type: Int = A): ByteArray? {
        val labels = name.trimEnd('.').split('.').map { it.toByteArray() }
        if (labels.any { it.size !in 1..63 } || labels.sumOf { it.size + 1 } > 254) return null
        val head = byteArrayOf((id shr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0)
        return labels.fold(head) { q, l -> q + l.size.toByte() + l } + byteArrayOf(0, (type shr 8).toByte(), type.toByte(), 0, 1)
    }

    /** Whether the bytes answer query [id]. Any rcode counts: the server replied, which is what the Probe measures. */
    fun answers(b: ByteArray, length: Int, id: Int) = length >= 12 && be16(b, 0) == id && b[2] < 0

    /** The strings of every TXT answer, in order; null when the bytes don't answer [id] or are cut short. */
    fun txt(b: ByteArray, id: Int): List<String>? {
        if (!answers(b, b.size, id)) return null
        var i = 12
        fun skipName(): Boolean {
            while (i < b.size) {
                val n = b[i].toInt() and 0xff
                if (n == 0) { i++; return true }
                if (n and 0xC0 == 0xC0) { i += 2; return i <= b.size }
                i += 1 + n
            }
            return false
        }
        repeat(be16(b, 4)) { if (!skipName() || i + 4 > b.size) return null; i += 4 }
        val out = mutableListOf<String>()
        repeat(be16(b, 6)) {
            if (!skipName() || i + 10 > b.size) return null
            val type = be16(b, i)
            val end = i + 10 + be16(b, i + 8)
            i += 10
            if (end > b.size) return null
            if (type == TXT) while (i < end) {
                val n = b[i].toInt() and 0xff
                if (i + 1 + n > end) return null
                out += String(b, i + 1, n)
                i += 1 + n
            }
            i = end
        }
        return out
    }
}

internal fun be16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff shl 8) or (b[i + 1].toInt() and 0xff)

/** An HTTP/1.1 reply (RFC 9112) as it arrives. Anyone on the way can write a plain one, so nothing in it is trusted: not its lengths, and not that it ever ends. */
class HttpReply {
    private var data = ByteArray(0)
    private var bodyAt = -1
    private var chunked = false
    private var length: Long? = null

    /** Null before the headers are in, or when they don't start with an HTTP status line. */
    var status: Int? = null
        private set
    var headers: List<Pair<String, String>> = emptyList()
        private set
    val hasHeaders: Boolean get() = bodyAt >= 0
    val isFull: Boolean get() = data.size >= LIMIT

    fun append(chunk: ByteArray, count: Int = chunk.size) {
        val from = maxOf(0, data.size - 3)
        data += chunk.copyOf(minOf(count, LIMIT - data.size))
        if (hasHeaders) return
        val end = data.indexOf(BLANK_LINE, from)
        if (end < 0) return
        bodyAt = end + 4
        val lines = String(data, 0, end).split("\r\n")
        lines[0].split(' ').let { if (it.size > 1 && it[0].lowercase().startsWith("http/")) status = it[1].toIntOrNull() }
        headers = lines.drop(1).filter { ':' in it }.map { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        chunked = header("transfer-encoding")?.lowercase()?.contains("chunked") == true
        length = header("content-length")?.toLongOrNull()
    }

    fun header(name: String): String? = headers.firstOrNull { it.first == name }?.second

    /** Whether the whole body has arrived; without a length, the server closing says so. */
    val isComplete: Boolean
        get() {
            if (!hasHeaders) return false
            val s = status ?: return true
            if (s == 204 || s == 304 || s < 200) return true
            if (chunked) return data.size - bodyAt >= 5 && data.indexOf(LAST_CHUNK, data.size - 5) >= 0
            return length?.let { data.size - bodyAt >= it } ?: false
        }

    /** How much of the body arrived, without chunk framing. */
    val bodyBytes: Int
        get() {
            if (!hasHeaders) return 0
            if (!chunked) return data.size - bodyAt
            var total = 0
            var i = bodyAt
            while (true) {
                val eol = data.indexOf(LINE_END, i)
                if (eol < 0) break
                val size = String(data, i, eol - i).substringBefore(';').trim().toLongOrNull(16)?.takeIf { it > 0 } ?: break
                val left = data.size - (eol + 2)
                total += minOf(size, left.toLong()).toInt()
                if (size > left - 2) break
                i = eol + 2 + size.toInt() + 2
            }
            return total
        }

    companion object {
        /** The most kept, headers and all. A portal's page can be large; whether there is one is enough. */
        const val LIMIT = 65_536
        private val BLANK_LINE = "\r\n\r\n".toByteArray()
        private val LINE_END = "\r\n".toByteArray()
        private val LAST_CHUNK = "0\r\n\r\n".toByteArray()
    }
}

private fun ByteArray.indexOf(what: ByteArray, from: Int): Int =
    (from..size - what.size).firstOrNull { i -> what.indices.all { this[i + it] == what[it] } } ?: -1
