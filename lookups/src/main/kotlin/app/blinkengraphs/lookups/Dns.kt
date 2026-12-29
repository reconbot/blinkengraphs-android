package app.blinkengraphs.lookups

import app.blinkengraphs.core.IpAddress

enum class RecordType(val code: Int) {
    A(1), NS(2), CNAME(5), SOA(6), PTR(12), MX(15), TXT(16), AAAA(28), SRV(33), DNSKEY(48), SPF(99), CAA(257);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
    }
}

/** [name] is lowercased, without the root dot. */
data class Record(val name: String, val type: RecordType, val ttl: Long, val value: Value) {
    sealed interface Value {
        data class Address(val address: String) : Value
        /** What an NS, CNAME or PTR record points to. */
        data class Host(val host: String) : Value
        data class Mail(val preference: Int, val host: String) : Value
        data class Text(val text: String) : Value
        data class Authority(val primary: String, val serial: Long) : Value
        data class Issuer(val tag: String, val value: String) : Value
        data class Service(val priority: Int, val port: Int, val host: String) : Value
        /** A DNSSEC key, which only has to be there. */
        data object Key : Value

        /** As the app shows it. */
        val shown: String
            get() = when (this) {
                is Address -> address
                is Host -> host
                is Text -> text.printable(4096, lines = 1)
                is Mail -> if (host.isEmpty()) "Takes no mail" else "$preference $host"
                is Authority -> "$primary, version $serial"
                is Issuer -> "$tag $value".printable(1024)
                is Service -> "$host:$port"
                Key -> "DNSSEC key"
            }
    }
}

/** A question's outcome. Silence is kept apart from "there is none": a bad network must not read as a domain without SPF. */
sealed interface DnsAnswer {
    data class Records(val list: List<Record>) : DnsAnswer
    data object None : DnsAnswer
    data object Failed : DnsAnswer

    val records: List<Record> get() = (this as? Records)?.list.orEmpty()
    val texts: List<String> get() = records.mapNotNull { (it.value as? Record.Value.Text)?.text }

    companion object {
        /** What a resolver's reply says of a question; an alias on the way comes with it. */
        fun of(reply: DnsReply?, type: RecordType): DnsAnswer = when {
            reply == null || !reply.isAnswer -> Failed
            type == RecordType.SOA && reply.answers.isEmpty() -> None
            reply.answers.none { it.type == type } -> None
            else -> Records(reply.answers)
        }
    }
}

/** Asks the system's resolver. The app passes Android's; the tests pass a table. */
typealias Ask = suspend (name: String, type: RecordType) -> DnsAnswer

data class Question(
    val name: String, val type: RecordType,
    /** For a resolver, which finds the answer; a zone's own server is to answer for itself. */
    val recursive: Boolean = false,
    /** Answer even what fails DNSSEC (RFC 4035 section 3.2.2). */
    val unchecked: Boolean = false,
)

/** Sends one query to a server, over TCP so that nothing is cut; null when no whole reply came. */
typealias Exchange = suspend (server: String, question: Question) -> DnsReply?

/** One DNS message (RFC 1035), for asking a domain's own name servers, which the system's resolver can't do. */
data class DnsReply(
    val code: Int,
    /** The server speaks for the zone; one that doesn't is lame. */
    val authoritative: Boolean,
    /** A resolver checked its DNSSEC signatures, and they hold. */
    val authentic: Boolean,
    /** Cut to fit a datagram: ask again over TCP. */
    val truncated: Boolean,
    val answers: List<Record>,
) {
    /** It says what there is, or that there is nothing (RFC 2308). */
    val isAnswer: Boolean get() = !truncated && (code == 0 || code == 3)

    companion object {
        /** Null unless it is a whole reply to [id]. */
        fun of(message: ByteArray, id: Int): DnsReply? {
            val r = Reader(message, 0, message.size)
            if (r.u16() != id) return null
            val flags = r.u16()?.takeIf { it and 0x8000 != 0 } ?: return null
            val questions = r.u16() ?: return null
            val count = r.u16() ?: return null
            r.bytes(4) ?: return null
            val truncated = flags and 0x0200 != 0
            repeat(questions) { r.name() ?: return null; r.bytes(4) ?: return null }
            val answers = mutableListOf<Record>()
            for (i in 0 until count) {
                val name = r.name()
                val type = r.u16()
                r.u16()
                val ttl = r.u32()
                val length = r.u16()
                val start = r.at
                if (name == null || type == null || ttl == null || length == null || r.bytes(length) == null) {
                    // A truncated message may stop inside a record; what came before it stands.
                    if (truncated) break
                    return null
                }
                record(name, type, ttl, Reader(message, start, start + length))?.let { answers += it }
            }
            return DnsReply(flags and 0xF, flags and 0x0400 != 0, flags and 0x0020 != 0, truncated, answers)
        }

        private fun record(name: String, code: Int, ttl: Long, r: Reader): Record? {
            val type = RecordType.of(code) ?: return null
            val value: Record.Value? = when (type) {
                RecordType.A -> r.bytes(4)?.let { Record.Value.Address(IpAddress.format(it)) }
                RecordType.AAAA -> r.bytes(16)?.let { Record.Value.Address(IpAddress.format(it)) }
                RecordType.NS, RecordType.CNAME, RecordType.PTR -> r.name()?.let { Record.Value.Host(it) }
                RecordType.MX -> r.u16()?.let { p -> r.name()?.let { Record.Value.Mail(p, it) } }
                RecordType.DNSKEY -> Record.Value.Key
                RecordType.TXT, RecordType.SPF -> r.strings()?.let { Record.Value.Text(it) }
                RecordType.SOA -> r.name()?.let { primary -> r.name()?.let { r.u32() }?.let { Record.Value.Authority(primary, it) } }
                RecordType.CAA -> r.issuer()
                RecordType.SRV -> r.u16()?.let { priority -> r.u16()?.let { r.u16() }?.let { port -> r.name()?.let { Record.Value.Service(priority, port, it) } } }
            }
            return value?.let { Record(hostName(name), type, ttl, it) }
        }

        /** Null for a name DNS can't carry. */
        fun query(id: Int, question: Question): ByteArray? {
            val labels = hostName(question.name).split('.').map { it.toByteArray() }
            if (labels.any { it.size !in 1..63 } || question.name.toByteArray().size > 253) return null
            // RD, then AD, which asks a resolver to say whether it checked (RFC 6840 section 5.7), and CD.
            val head = byteArrayOf(
                (id shr 8).toByte(), id.toByte(), if (question.recursive) 1 else 0,
                ((if (question.recursive) 0x20 else 0) or (if (question.unchecked) 0x10 else 0)).toByte(), 0, 1, 0, 0, 0, 0, 0, 0,
            )
            val code = question.type.code
            return labels.fold(head) { q, l -> q + l.size.toByte() + l } + byteArrayOf(0, (code shr 8).toByte(), code.toByte(), 0, 1)
        }
    }

    private class Reader(private val message: ByteArray, var at: Int, private val end: Int) {
        fun bytes(n: Int): ByteArray? {
            if (at + n > end) return null
            at += n
            return message.copyOfRange(at - n, at)
        }

        fun u16(): Int? = bytes(2)?.let { (it[0].toInt() and 0xff shl 8) or (it[1].toInt() and 0xff) }
        fun u32(): Long? = bytes(4)?.fold(0L) { n, b -> (n shl 8) or (b.toLong() and 0xff) }

        fun name(): String? {
            val labels = mutableListOf<String>()
            var from = at
            var after: Int? = null
            var size = 1
            while (from < message.size) {
                val length = message[from].toInt() and 0xff
                if (length == 0) {
                    at = after ?: (from + 1)
                    return hostName(labels.joinToString("."))
                }
                if (length and 0xC0 == 0xC0) {
                    if (from + 1 >= message.size) return null
                    val to = (length and 0x3F shl 8) or (message[from + 1].toInt() and 0xff)
                    // Only backwards, so a loop can't be followed.
                    if (to >= from) return null
                    after = after ?: (from + 2)
                    from = to
                } else {
                    size += 1 + length
                    // Section 2.3.4. Pointers let a short message spell far longer names, thousands of times over.
                    if (length >= 64 || from + 1 + length > message.size || size > 255) return null
                    labels += label(message.decodeToString(from + 1, from + 1 + length))
                    from += 1 + length
                }
            }
            return null
        }

        /** A label may hold any byte; one that doesn't print would only disguise the name. */
        private fun label(text: String): String {
            if (text.all { it in '!'..'~' }) return text
            val out = StringBuilder()
            text.codePoints().forEach {
                out.appendCodePoint(when (Character.getType(it).toByte()) {
                    Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                    Character.SPACE_SEPARATOR, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE -> 0xFFFD
                    else -> it
                })
            }
            return out.toString()
        }

        /** A TXT record's strings, joined with nothing between, as SPF, DKIM and DMARC all read them. */
        fun strings(): String? {
            var out = ByteArray(0)
            while (at < end) out += bytes(bytes(1)!![0].toInt() and 0xff) ?: return null
            return out.decodeToString()
        }

        fun issuer(): Record.Value? {
            bytes(1) ?: return null
            val tag = bytes(1)?.let { bytes(it[0].toInt() and 0xff) } ?: return null
            return Record.Value.Issuer(tag.decodeToString().lowercase(), bytes(end - at)!!.decodeToString())
        }
    }
}

/** The domain a name belongs to: the nearest name at or above it that is a DNS zone. */
sealed interface Zone {
    data class Found(val zone: String) : Zone
    data object Missing : Zone
    data object Unanswered : Zone

    companion object {
        suspend fun find(host: String, ask: Ask): Zone {
            // A top-level domain is a zone too, but not a domain anybody looks up.
            for (name in namesAbove(host)) {
                val answer = ask(name, RecordType.SOA)
                if (answer == DnsAnswer.Failed) return Unanswered
                // An alias answers with its destination's SOA, under that name.
                if (answer.records.any { it.type == RecordType.SOA && it.name == name }) return Found(name)
            }
            return Missing
        }

        /** The domain a subdomain is in, also where the subdomain is a zone of its own. Null when unanswered too. */
        suspend fun above(host: String, ask: Ask): String? =
            (find(startAbove(host) ?: return null, ask) as? Found)?.zone?.takeUnless(::isRegistryEnding)

        /** Whether there can be a domain above it, told without asking. */
        fun canHaveAbove(host: String) = startAbove(host) != null

        private fun startAbove(host: String) = namesAbove(host).getOrNull(1)?.takeUnless(::isRegistryEnding)
    }
}

/** The name, then each above it that isn't a top-level domain. */
internal fun namesAbove(host: String): List<String> {
    val labels = hostName(host).split('.').filter { it.isNotEmpty() }
    return (0 until labels.size - 1).map { labels.drop(it).joinToString(".") }
}
