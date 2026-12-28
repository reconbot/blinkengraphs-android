package app.blinkengraphs.lookups

/** An HTTP/1.1 reply as it arrives (RFC 9112), from any web server a stranger runs. Nothing in it is trusted: not its lengths, and not that it ever ends. */
class WebReply(
    private val limit: Int,
    /** The request was a HEAD, so a length says nothing about what follows. */
    private val bodiless: Boolean = false,
) {
    /** Not HTTP, headers without end, or a body cut short. */
    class Malformed : Exception("not a whole HTTP reply")

    var status = 0
        private set
    /** Names in lower case; one sent twice has both values, as RFC 9110 section 5.3 joins them. */
    var headers: Map<String, String> = emptyMap()
        private set
    /** The names of the cookies it set. */
    var cookies: List<String> = emptyList()
        private set
    var hasHeaders = false
        private set
    var isComplete = false
        private set
    /** The body is longer than the limit, and is kept up to there. */
    var isCut = false
        private set
    val body: ByteArray get() = kept.toByteArray()

    private enum class Next { HEADERS, SIZE, DATA, DATA_END, TRAILER, UNTIL_CLOSED }
    private var next = Next.HEADERS
    private var left = 0L
    private val line = java.io.ByteArrayOutputStream()
    private val kept = java.io.ByteArrayOutputStream()
    private val lines = mutableListOf<String>()
    private var overhead = 0

    fun append(bytes: ByteArray, count: Int = bytes.size) {
        var at = 0
        while (!isComplete && at < count) {
            when (next) {
                Next.DATA -> {
                    val taken = minOf(left, (count - at).toLong()).toInt()
                    keep(bytes, at, taken)
                    at += taken
                    left -= taken
                    if (left == 0L) if (chunked) next = Next.DATA_END else isComplete = true
                }
                Next.UNTIL_CLOSED -> { keep(bytes, at, count - at); at = count }
                Next.HEADERS, Next.SIZE, Next.DATA_END, Next.TRAILER -> {
                    var end = at
                    while (end < count && bytes[end] != '\n'.code.toByte()) end++
                    overhead += end - at + 1
                    if (overhead > Checks.limit("http_overhead_bytes")) throw Malformed()
                    line.write(bytes, at, end - at)
                    if (end == count) return
                    at = end + 1
                    val whole = line.toByteArray().decodeToString().removeSuffix("\r")
                    line.reset()
                    read(whole)
                }
            }
        }
    }

    /** The server closed the connection, which is how a body without a length ends. */
    fun close() {
        if (next == Next.UNTIL_CLOSED) isComplete = true
        if (!isComplete) throw Malformed()
    }

    private val chunked get() = headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true

    private fun keep(bytes: ByteArray, from: Int, count: Int) {
        kept.write(bytes, from, minOf(count, limit - kept.size()))
        if (kept.size() == limit) { isCut = true; isComplete = true }
    }

    private fun read(line: String) {
        when (next) {
            Next.HEADERS -> if (line.isEmpty()) readHeaders() else lines += line
            Next.SIZE -> {
                left = line.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw Malformed()
                next = if (left == 0L) Next.TRAILER else Next.DATA
            }
            Next.DATA_END -> if (line.isEmpty()) next = Next.SIZE else throw Malformed()
            Next.TRAILER -> isComplete = line.isEmpty()
            Next.DATA, Next.UNTIL_CLOSED -> {}
        }
    }

    private fun readHeaders() {
        val start = lines.firstOrNull().orEmpty().split(' ').filter { it.isNotEmpty() }
        val code = start.getOrNull(1)?.toIntOrNull()?.takeIf { start[0].startsWith("HTTP/1.") && it in 100..999 } ?: throw Malformed()
        val fields = lines.drop(1).filter { ':' in it }.map { it.substringBefore(':').lowercase() to it.substringAfter(':').trim(' ', '\t') }
        lines.clear()
        // An interim reply; the real one follows.
        if (code < 200) return
        status = code
        headers = fields.groupBy({ it.first }, { it.second }).mapValues { it.value.joinToString() }
        cookies = fields.filter { it.first == "set-cookie" }.map { it.second.takeWhile { c -> c != '=' && c != ';' } }
        hasHeaders = true
        val length = headers["content-length"]
        when {
            bodiless || code == 204 || code == 304 -> isComplete = true
            chunked -> next = Next.SIZE
            length != null -> {
                left = length.toLongOrNull()?.takeIf { it >= 0 } ?: throw Malformed()
                next = Next.DATA
                isComplete = left == 0L
            }
            else -> next = Next.UNTIL_CLOSED
        }
    }
}
