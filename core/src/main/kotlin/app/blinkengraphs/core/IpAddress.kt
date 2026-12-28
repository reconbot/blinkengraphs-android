package app.blinkengraphs.core

/** IP addresses as text, read without a resolver so a name can never be looked up by mistake. */
object IpAddress {
    /** The address in canonical text (RFC 5952 for IPv6), or null when [text] isn't one. */
    fun canonical(text: String): String? = parse(text)?.let(::format)

    fun isV6(address: String): Boolean = ':' in address

    /** 4 or 16 bytes. */
    fun parse(text: String): ByteArray? = if (':' in text) parseV6(text) else parseV4(text)

    private fun parseV4(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        return ByteArray(4) { i ->
            val p = parts[i]
            // inet_pton refuses leading zeros, which some readers take as octal.
            if (p.isEmpty() || p.length > 3 || !p.all { it in '0'..'9' } || (p.length > 1 && p[0] == '0')) return null
            p.toInt().takeIf { it <= 255 }?.toByte() ?: return null
        }
    }

    private fun parseV6(text: String): ByteArray? {
        val gap = text.indexOf("::")
        if (gap >= 0 && text.indexOf("::", gap + 1) >= 0) return null
        fun groups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val out = mutableListOf<Int>()
            val pieces = part.split(':')
            for ((i, p) in pieces.withIndex()) {
                if ('.' in p) {
                    val v4 = if (i == pieces.lastIndex) parseV4(p) else null
                    v4 ?: return null
                    out += (v4[0].toInt() and 0xff shl 8) or (v4[1].toInt() and 0xff)
                    out += (v4[2].toInt() and 0xff shl 8) or (v4[3].toInt() and 0xff)
                } else {
                    if (p.isEmpty() || p.length > 4 || !p.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                    out += p.toInt(16)
                }
            }
            return out
        }
        val all = if (gap < 0) {
            groups(text)?.takeIf { it.size == 8 } ?: return null
        } else {
            val head = text.substring(0, gap)
            // An IPv4 tail may only end the address.
            if ('.' in head) return null
            val before = groups(head) ?: return null
            val after = groups(text.substring(gap + 2)) ?: return null
            if (before.size + after.size > 7) return null
            before + List(8 - before.size - after.size) { 0 } + after
        }
        return ByteArray(16) { i -> (all[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }
    }

    fun format(bytes: ByteArray): String {
        if (bytes.size == 4) return bytes.joinToString(".") { (it.toInt() and 0xff).toString() }
        val g = List(8) { (bytes[it * 2].toInt() and 0xff shl 8) or (bytes[it * 2 + 1].toInt() and 0xff) }
        if (g.take(5).all { it == 0 } && g[5] == 0xffff) return "::ffff:" + format(bytes.copyOfRange(12, 16))
        // The longest run of two or more zero groups, the first of equals (RFC 5952 section 4.2).
        var best = 0..-1
        var i = 0
        while (i < 8) {
            if (g[i] != 0) { i++; continue }
            var j = i
            while (j < 8 && g[j] == 0) j++
            if (j - i > maxOf(1, best.last - best.first + 1)) best = i until j
            i = j
        }
        fun hex(range: IntRange) = range.joinToString(":") { g[it].toString(16) }
        if (best.isEmpty()) return hex(0..7)
        return hex(0 until best.first) + "::" + hex(best.last + 1..7)
    }

    /** Private (RFC 1918, IPv6 unique local) or link-local. */
    fun isPrivate(address: String): Boolean {
        val b = parse(address)?.map { it.toInt() and 0xff } ?: return false
        if (b.size == 16) return b[0] and 0xfe == 0xfc || (b[0] == 0xfe && b[1] and 0xc0 == 0x80)
        return b[0] == 10 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254)
    }

    fun isLoopback(address: String): Boolean = address == "::1" || (!isV6(address) && parse(address)?.get(0)?.toInt() == 127)

    /** Carrier-grade NAT, RFC 6598. */
    fun isShared(address: String): Boolean = !isV6(address) && parse(address)?.let { it[0].toInt() == 100 && (it[1].toInt() and 0xc0) == 0x40 } == true

    /** The address a name asks for in reverse DNS. */
    fun reverseName(address: String): String? {
        val b = parse(address) ?: return null
        if (b.size == 4) return b.reversed().joinToString(".") { (it.toInt() and 0xff).toString() } + ".in-addr.arpa"
        return b.reversed().joinToString(".") { "%x.%x".format(it.toInt() and 0xf, it.toInt() shr 4 and 0xf) } + ".ip6.arpa"
    }
}
