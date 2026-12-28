package app.blinkengraphs.core

/** What one IP version's two lookups say about the Public Address (spec rules/public-address.md). */
data class PublicAddressReading(
    val state: State, val address: String? = null, val dns: String? = null, val https: String? = null,
    val source: Source? = null, val asn: String? = null,
) {
    enum class State { NONE, NAT64, AGREE, DIFFER, SINGLE }
    enum class Source { DNS, HTTPS }

    companion object {
        /** [dnsTxt] is the TXT strings of the whoami answer and [httpsBody] the icanhazip body; null when that lookup failed. */
        fun of(version: IpVersion, dnsTxt: List<String>?, httpsBody: String?): PublicAddressReading {
            fun field(name: String) = dnsTxt.orEmpty().firstOrNull { ':' in it && it.substringBefore(':').trim() == name }?.substringAfter(':')?.trim()
            val dns = field("remote_ip")?.let(IpAddress::canonical)
            // A plain UDP packet, so anyone on the way can write it.
            val asn = field("asn")?.toUIntOrNull()?.toString()
            val https = httpsBody?.trim()?.let(IpAddress::canonical)
            val v4 = listOfNotNull(dns, https).firstOrNull { !IpAddress.isV6(it) }
            return when {
                dns == null && https == null -> PublicAddressReading(State.NONE)
                version == IpVersion.IP6 && v4 != null -> PublicAddressReading(State.NAT64, address = v4)
                dns == null -> PublicAddressReading(State.SINGLE, address = https, source = Source.HTTPS)
                https == null -> PublicAddressReading(State.SINGLE, address = dns, source = Source.DNS, asn = asn)
                dns == https -> PublicAddressReading(State.AGREE, address = dns, asn = asn)
                else -> PublicAddressReading(State.DIFFER, dns = dns, https = https, asn = asn)
            }
        }
    }
}

/** One line of the Public Address card (spec rules/plain-words.md). */
data class AddressLine(val text: String, val note: String? = null, val isAddress: Boolean = false) {
    /** Why the lookup can't finish now, whatever the network supports. */
    enum class Blocked { OFFLINE, SIGN_IN, PINNED }

    companion object {
        /** [supported] is what the OS says of the network; a null [reading] hasn't come yet. */
        fun of(reading: PublicAddressReading?, supported: Boolean, blocked: Blocked? = null): AddressLine {
            val address = reading?.address ?: reading?.https
            return when {
                blocked == Blocked.OFFLINE -> AddressLine("Offline")
                blocked == Blocked.SIGN_IN -> AddressLine("Known after you sign in")
                blocked == Blocked.PINNED -> AddressLine("Not looked up", "Only while Connection in Advanced is Automatic.")
                !supported -> AddressLine(
                    "Not supported by this network",
                    address?.takeUnless(IpAddress::isV6)?.let { "IPv4 sites see $it, shared by your provider." },
                )
                reading == null -> AddressLine("Looking it up…")
                address == null || reading.state == PublicAddressReading.State.NAT64 -> AddressLine("Couldn't get it")
                else -> AddressLine(
                    address,
                    if (reading.state == PublicAddressReading.State.DIFFER) "DNS lookups leave from ${reading.dns}." else null, true,
                )
            }
        }
    }
}
