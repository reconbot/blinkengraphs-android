package app.blinkengraphs.lookups

import app.blinkengraphs.core.IpAddress

/** One term of an SPF record, held to the grammar of RFC 7208 section 12. */
sealed interface SpfTerm {
    data class All(val sign: Spf.Rest) : SpfTerm
    data class Include(val name: String) : SpfTerm
    /** These three stand for the record's own domain where they name none. */
    data class A(val name: String?, val lengths: Lengths) : SpfTerm
    data class Mx(val name: String?, val lengths: Lengths) : SpfTerm
    data class Ptr(val name: String?) : SpfTerm
    /** An address, or a block of them. */
    data class Ip(val network: String) : SpfTerm
    data class Exists(val name: String) : SpfTerm
    data class Redirect(val name: String) : SpfTerm
    data object Explanation : SpfTerm
    /** Allowed, and ignored (section 6). */
    data object UnknownModifier : SpfTerm

    /** How much of each kind of address has to match; null for all of it. */
    data class Lengths(val four: String? = null, val six: String? = null)

    companion object {
        private val signs = mapOf('+' to Spf.Rest.PASS, '-' to Spf.Rest.FAIL, '~' to Spf.Rest.SOFT_FAIL, '?' to Spf.Rest.NEUTRAL)
        private val dualCidr = Regex("(?:/(\\d+))?(?://(\\d+))?$")
        private val macroEnd = Regex("\\.[^.]*$")

        /** What a sender that matches the term gets; a term without a sign lets it pass (section 4.6.2). */
        fun sign(term: String) = signs[term.firstOrNull()] ?: Spf.Rest.PASS

        /** The terms of a record, or null where one breaks the grammar, which voids it (section 4.6). */
        fun all(record: String): List<Pair<String, SpfTerm>>? =
            // Only a space separates terms.
            record.split(' ').filter { it.isNotEmpty() }.drop(1).map { it to (of(it) ?: return null) }

        fun of(term: String): SpfTerm? {
            // A qualifier can't lead a modifier, so an `=` after the name decides which it is.
            val modifier = term.takeWhile { it.isAsciiLetter() || it.isAsciiDigit() || it in "-_." }
            if (modifier.firstOrNull()?.isAsciiLetter() == true && term.getOrNull(modifier.length) == '=') {
                val value = term.substring(modifier.length + 1)
                return when (modifier.lowercase()) {
                    "redirect" -> if (isDomain(value)) Redirect(hostName(value)) else null
                    "exp" -> if (isDomain(value)) Explanation else null
                    else -> if (macroString(value) != null) UnknownModifier else null
                }
            }
            val sign = signs[term.firstOrNull()]
            val body = if (sign == null) term else term.drop(1)
            val name = body.takeWhile { it != ':' && it != '/' }
            val rest = body.drop(name.length)
            val argument = if (rest.startsWith(":")) rest.drop(1) else null
            return when (name.lowercase()) {
                "all" -> if (rest.isEmpty()) All(sign ?: Spf.Rest.PASS) else null
                "include" -> argument?.takeIf(::isDomain)?.let { Include(hostName(it)) }
                "exists" -> argument?.takeIf(::isDomain)?.let { Exists(hostName(it)) }
                "ptr" -> if (rest.isEmpty()) Ptr(null) else argument?.takeIf(::isDomain)?.let { Ptr(hostName(it)) }
                "a" -> hostAndLengths(rest)?.let { A(it.first, it.second) }
                "mx" -> hostAndLengths(rest)?.let { Mx(it.first, it.second) }
                "ip4" -> argument?.takeIf { isNetwork(it, 32) { a -> !IpAddress.isV6(a) } }?.let(::Ip)
                "ip6" -> argument?.takeIf { isNetwork(it, 128, IpAddress::isV6) }?.let(::Ip)
                else -> null
            }
        }

        /** `/24`, `//64` and `/24//64` come off the end; any other slash belongs to the domain, whose grammar allows it. */
        private fun hostAndLengths(rest: String): Pair<String?, Lengths>? {
            val found = dualCidr.find(rest)!!
            val (four, six) = found.groups.drop(1).map { it?.value }
            if (four?.let { isLength(it, 32) } == false || six?.let { isLength(it, 128) } == false) return null
            val bare = rest.substring(0, found.range.first)
            val lengths = Lengths(four, six)
            return if (bare.isEmpty()) null to lengths else if (bare[0] == ':' && isDomain(bare.drop(1))) hostName(bare.drop(1)) to lengths else null
        }

        /** domain-spec: a macro-string that ends in a macro, or in a dot and a top label. */
        private fun isDomain(s: String): Boolean {
            val endsInMacro = macroString(s) ?: return false
            if (s.isEmpty() || endsInMacro) return s.isNotEmpty()
            val top = macroEnd.find(s.removeSuffix("."))?.value?.drop(1) ?: return false
            // An all-digit label would make it an IP address.
            return top.isNotEmpty() && top.first() != '-' && top.last() != '-' && top.all { it.isAsciiLetter() || it.isAsciiDigit() || it == '-' } && !top.all { it.isAsciiDigit() }
        }

        /** Null when [s] isn't a macro-string; otherwise whether a macro ends it. */
        private fun macroString(s: String): Boolean? {
            var i = 0
            var endsInMacro = false
            while (i < s.length) {
                val c = s[i++]
                endsInMacro = c == '%'
                if (!endsInMacro) { if (c !in '!'..'~') return null; continue }
                when (s.getOrNull(i)) {
                    '%', '_', '-' -> i++
                    '{' -> {
                        val close = s.indexOf('}', i)
                        if (close < 0 || !isMacro(s.substring(i + 1, close))) return null
                        i = close + 1
                    }
                    else -> return null
                }
            }
            return endsInMacro
        }

        /** `c`, `r` and `t` belong to explanations alone (section 7.2), and the number of labels "MUST be nonzero" (section 7.1). */
        private val macro = Regex("[slodiphvSLODIPHV](?:0*[1-9][0-9]*)?[rR]?[.\\-+,/_=]*")
        private fun isMacro(s: String) = macro.matches(s)

        private fun isLength(s: String, most: Int) = s.length in 1..3 && s.all { it.isAsciiDigit() } && (s == "0" || s[0] != '0') && s.toInt() <= most

        private fun isNetwork(s: String, most: Int, kind: (String) -> Boolean): Boolean {
            val address = s.substringBefore('/')
            return IpAddress.parse(address) != null && kind(address) && ('/' !in s || isLength(s.substringAfter('/'), most))
        }
    }
}
