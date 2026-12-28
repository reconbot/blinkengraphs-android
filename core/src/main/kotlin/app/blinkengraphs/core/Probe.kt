package app.blinkengraphs.core

/** spec rules/probe.md: a Probe is a URL, and its normalized URL is its identity. */
@ConsistentCopyVisibility
data class Probe private constructor(
    val scheme: Scheme,
    /** Lowercased for a network Probe, an IPv6 literal without its brackets; as given for a disk or an adapter. */
    val host: String,
    /** Null at the scheme's default. */
    val port: Int?,
    /** `/…` for `http` and `https`, empty otherwise. */
    val path: String,
    /** Parameters away from their defaults. */
    val parameters: Map<String, String>,
) {
    enum class Scheme(val defaultPort: Int? = null, val isLocal: Boolean = false) {
        ICMP, TCP, DNS(53), HTTP(80), HTTPS(443), TRACE, PUBLIC,
        CPU(isLocal = true), MEMORY(isLocal = true), DISK(isLocal = true), NET(isLocal = true);

        val text = name.lowercase()
    }

    /** The normalized URL. */
    val url: String = buildString {
        append(scheme.text, "://", bracketed(host))
        port?.let { append(':', it) }
        append(path)
        if (parameters.isNotEmpty()) append(parameters.toSortedMap().entries.joinToString("&", "?") { "${it.key}=${it.value}" })
    }

    override fun toString() = url

    /** The IP version of an address-literal host. */
    val literalFamily: IpVersion?
        get() = if (scheme.isLocal || IpAddress.canonical(host) == null) null else IpVersion.of(host)

    /** Null takes the first address the OS resolver returns. */
    val family: IpVersion?
        get() = if (scheme == Scheme.PUBLIC) IpVersion.named(host) else literalFamily ?: parameters["family"]?.let(IpVersion::named)

    val via: String? get() = parameters["via"]
    val isGateway: Boolean get() = !scheme.isLocal && host == GATEWAY
    val isSystemDns: Boolean get() = scheme == Scheme.DNS && host == SYSTEM

    /** A name the OS resolver must look up before the Probe can send. */
    val needsLookup: Boolean get() = !scheme.isLocal && scheme != Scheme.PUBLIC && literalFamily == null && !isGateway && !isSystemDns
    val queryName: String? get() = parameters["name"]
    val recordType: String get() = parameters["type"] ?: "A"

    /** The same Probe on another adapter; `auto` follows the default route. */
    fun via(adapter: String): Probe = if (scheme.isLocal) this else
        copy(parameters = if (adapter == AUTO) parameters - "via" else parameters + ("via" to adapter))

    /** The same Probe held to one IP version, or null when its host is a literal of the other. */
    fun over(version: IpVersion): Probe? {
        if (scheme.isLocal || scheme == Scheme.PUBLIC) return this
        literalFamily?.let { return if (it == version) this else null }
        return copy(parameters = parameters + ("family" to version.text))
    }

    companion object {
        const val GATEWAY = "gateway"
        const val SYSTEM = "system"
        const val AUTO = "auto"

        fun bracketed(host: String) = if (':' in host) "[$host]" else host

        /** Normalizes [text], or refuses it (spec rules/probe.md, "Normalizing"). A DNS `name` equal to [dnsQueryName] is dropped. */
        fun of(text: String, dnsQueryName: String? = null): Probe? {
            val trimmed = text.trim()
            val sep = trimmed.indexOf("://")
            if (sep < 0) return null
            val name = trimmed.substring(0, sep).lowercase()
            val scheme = Scheme.entries.firstOrNull { it.text == name } ?: return null
            var rest = trimmed.substring(sep + 3)
            val query = rest.substringAfter('?', "").takeIf { '?' in rest }
            rest = rest.substringBefore('?')
            val authority = rest.substringBefore('/')
            val path = rest.substring(authority.length)
            if ('@' in authority || ' ' in authority) return null

            if (scheme.isLocal) {
                if (query != null || (path.isNotEmpty() && path != "/")) return null
                val host = when (scheme) {
                    Scheme.DISK -> authority.ifEmpty { "all" }
                    Scheme.NET -> authority.ifEmpty { "auto" }
                    else -> if (authority.isEmpty()) "" else return null
                }
                return Probe(scheme, host, null, "", emptyMap())
            }

            val host: String
            val portText: String?
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) return null
                host = IpAddress.canonical(authority.substring(1, close))?.takeIf(IpAddress::isV6) ?: return null
                val after = authority.substring(close + 1)
                if (after.isNotEmpty() && after[0] != ':') return null
                portText = after.drop(1).takeIf { after.isNotEmpty() }
            } else {
                val parts = authority.split(':')
                // A bare IPv6 literal lacks its brackets.
                if (parts.size > 2) return null
                val lower = parts[0].lowercase()
                host = IpAddress.canonical(lower) ?: lower.takeIf(::isName) ?: return null
                portText = parts.getOrNull(1)
            }
            var port = portText?.let { t -> if (t.isNotEmpty() && t.all { it in '0'..'9' }) t.toIntOrNull()?.takeIf { it in 1..65535 } else null }
            if (portText != null && port == null) return null
            val literal = if (IpAddress.canonical(host) == null) null else IpVersion.of(host)

            when (scheme) {
                Scheme.PUBLIC -> if ((host != "ip4" && host != "ip6") || port != null) return null
                Scheme.TCP -> if (port == null) return null
                Scheme.ICMP, Scheme.TRACE -> if (port != null) return null
                else -> {}
            }
            if (host == SYSTEM && (scheme != Scheme.DNS || port != null)) return null
            if (port == scheme.defaultPort) port = null
            val isHttp = scheme == Scheme.HTTP || scheme == Scheme.HTTPS
            if (!isHttp && path.isNotEmpty() && path != "/") return null

            val seen = mutableSetOf<String>()
            val parameters = mutableMapOf<String, String>()
            for (pair in query.orEmpty().split('&').filter(String::isNotEmpty)) {
                val eq = pair.indexOf('=')
                if (eq < 0) return null
                val key = pair.substring(0, eq)
                var value = pair.substring(eq + 1)
                if (value.isEmpty() || !seen.add(key)) return null
                val isDefault = when (key) {
                    "family" -> {
                        value = value.lowercase()
                        val version = IpVersion.named(value)
                        if (scheme == Scheme.PUBLIC || (version == null && value != AUTO)) return null
                        if (literal != null && version != null && version != literal) return null
                        version == null || literal != null
                    }
                    "via" -> value == AUTO
                    "name" -> {
                        value = value.lowercase()
                        if (scheme != Scheme.DNS || host == SYSTEM || !isName(value)) return null
                        value == dnsQueryName?.lowercase()
                    }
                    "type" -> {
                        value = value.uppercase()
                        if (scheme != Scheme.DNS || !value.all { it in 'A'..'Z' || it in '0'..'9' }) return null
                        value == "A"
                    }
                    "proto" -> {
                        value = value.lowercase()
                        if (scheme != Scheme.TRACE) return null
                        if (value != "icmp") {
                            val p = value.removePrefix("tcp:").toIntOrNull()
                            if (!value.startsWith("tcp:") || p == null || p !in 1..65535) return null
                            value = "tcp:$p"
                        }
                        value == "icmp"
                    }
                    else -> return null
                }
                if (!isDefault) parameters[key] = value
            }
            return Probe(scheme, host, port, if (isHttp) path.ifEmpty { "/" } else "", parameters)
        }

        /** A host name in RFC 1123 labels. An all-numeric name would be a malformed address. */
        fun isName(text: String): Boolean {
            val labels = text.split('.')
            return text.length <= 253 && labels.any { l -> l.any { it !in '0'..'9' } } && labels.all { l ->
                l.length in 1..63 && l.first() != '-' && l.last() != '-' &&
                    l.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }
            }
        }
    }
}

enum class IpVersion(val text: String, val label: String) {
    IP4("ip4", "IPv4"), IP6("ip6", "IPv6");

    companion object {
        fun of(address: String) = if (IpAddress.isV6(address)) IP6 else IP4
        fun named(text: String) = entries.firstOrNull { it.text == text }
    }
}
