package app.blinkengraphs.lookups

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/** Replies made to crash, stall or disguise. */
class HostileTest {
    @Test fun textThatSteersOrPilesUpIsMadePlain() {
        assertEquals("safegpj.exe [2J", "safe\u202Egpj.exe\u200B\u001B[2J".tidy)
        assertEquals(5, ("a" + "\u0301".repeat(100_000)).tidy.length)
        assertEquals(101, "x".repeat(100_000).tidy.length)
        assertEquals("Zoë, Ngọc, 東京 🏠", "Zoë, Ngọc, 東京 🏠".tidy)
    }

    @Test fun contactsCannotFillTheScreen() {
        val long = "a".repeat(5000)
        val entities = (0 until 50).joinToString { """{"roles":["registrant","billing"],"vcardArray":["vcard",[["fn",{},"text","$it\u202E$long"],["tel",{},"uri","tel:$long;ext=$long"],["contact-uri",{},"uri","https://$long"],["adr",{},"text",["","",[${List(20) { "\"$long\"" }.joinToString()}],"","","",""]]]]}""" }
        val contacts = Registration.of("""{"objectClassName":"domain","entities":[$entities]}""")!!.contacts
        assertEquals(8, contacts.size)
        for (line in contacts.flatMap { it.lines }) assertTrue("${line.length}", line.length < 1300 && '\u202E' !in line)
    }

    /** 64 names of nothing but pointers, each to labels far past what a name may hold. */
    @Test fun aNamePastItsLimitIsNoName() {
        fun message(labels: Int): ByteArray {
            val label = byteArrayOf(63) + ByteArray(63) { 0x61 }
            return (1..labels).fold(byteArrayOf(0, 7, 0x84.toByte(), 0, 0, 1, 0, 0, 0, 0, 0, 0)) { m, _ -> m + label } + byteArrayOf(0, 0, 16, 0, 1)
        }
        assertNotNull(DnsReply.of(message(3), 7))
        assertNull(DnsReply.of(message(4), 7))
    }

    @Test fun aBlockNoAddressFitsIsSkipped() {
        for (length in listOf("-9", "-1", "33", "x", "")) {
            assertNull(length, RdapList.Networks("""{"services":[[["192.0.2.0/$length"],["https://example.com/"]]]}""").url("192.0.2.1"))
        }
    }

    @Test fun aliasesAreFollowedOnlySoFar() {
        assertEquals(32, Forward.of("0.example", (0 until 5000).map { record("$it.example", RecordType.CNAME, "${it + 1}.example") }).chain.size)
    }

    @Test fun onlySoManyServersAreAsked() = runBlocking {
        val ask: Ask = { name, type -> DnsAnswer.Records((0 until 3000).map { record(name, type, if (type == RecordType.SRV) "0 ${it % 2} $it.example" else "1 $it.example") }) }
        assertEquals(Checks.servers, (MailRoute.read("example.com", ask) as MailRoute.Servers).list.size)
        val candidates = SendingServer.candidates("example.com", MailRoute.Itself, ask)
        assertEquals(16, candidates.size)
        assertTrue(candidates.all { it.port > 0 })
    }

    @Test fun aReplyNeedsARealCode() { for (t in listOf("-12 a\r\n", "+22 a\r\n", " 22 a\r\n", "099 a\r\n")) assertNull(t, SmtpReply.of(t)) }

    @Test fun aServiceCannotFillTheScreen() {
        val long = "a".repeat(20_000)
        val marks = "e" + "\u0301".repeat(10_000)
        val s = Service.of(ServicePort.common.first { it.port == 80 }, "HTTP/1.1 302 Found\r\nServer: $marks\r\nLocation: https://$long/\r\n\r\n<title>$marks$long</title>".toByteArray())
        for (line in listOf(s.name) + s.details) assertTrue(line, line.length < 150)
    }

    /** An entity could hold a file of the phone's, or itself many times over. */
    @Test fun aLogoWithEntitiesIsNone() {
        val svg = """<!DOCTYPE svg [<!ENTITY a SYSTEM "file:///etc/hostname">]><svg version="1.2" baseProfile="tiny-ps"><title>&a;</title></svg>"""
        assertEquals(listOf(BrandLogo.Problem.NotSvg), BrandLogo.of(svg.toByteArray()).problems)
    }

    /** Real replies with bytes changed, cut and repeated. Whatever comes back, no reader may throw or stall. */
    @Test(timeout = 90_000) fun mangledRepliesNeverThrow() {
        val random = Random(7)
        fun mangle(seed: ByteArray): ByteArray {
            var b = seed.copyOf()
            repeat(random.nextInt(1, 6)) {
                if (b.isEmpty()) return b
                val at = random.nextInt(b.size)
                b = when (random.nextInt(4)) {
                    0 -> b.also { it[at] = random.nextInt().toByte() }
                    1 -> b.copyOf(at)
                    2 -> b.copyOfRange(0, at) + b.copyOfRange(at, minOf(at + 40, b.size)).let { p -> p + p + p } + b.copyOfRange(at, b.size)
                    else -> b.copyOfRange(0, at) + byteArrayOf(listOf(0, -1, 0x7f, 0x80.toByte().toInt(), 34, 60, 91, 123)[random.nextInt(8)].toByte()) + b.copyOfRange(at, b.size)
                }
            }
            return b
        }
        val dns = DnsReply.query(7, Question("www.example.com", RecordType.MX))!!.also { it[2] = 0x80.toByte(); it[7] = 1 } + byteArrayOf(0xC0.toByte(), 12, 0, 15, 0, 1, 0, 0, 0, 9, 0, 4, 0, 1, 0xC0.toByte(), 16)
        val chain = Spec.bytes("vectors/lookups/bimi/good.pem")
        val der = MarkCertificate.pem(chain.decodeToString()).first().encoded
        fun text(file: String) = Spec.bytes("vectors/lookups/$file.json")
        val readers: List<Pair<ByteArray, (ByteArray) -> Unit>> = listOf(
            dns to { b -> DnsReply.of(b, 7) },
            der to { b -> fun walk(d: Der, depth: Int) { d.text; if (depth < 12) d.children.forEach { walk(it, depth + 1) } }; Der.of(b)?.let { walk(it, 0); it.named("2.5.4.10"); it.all(0x16) } },
            chain to { b -> MarkCertificate.pem(b.decodeToString()) },
            Spec.bytes("vectors/lookups/bimi/logo.svg") to { b -> BrandLogo.of(b) },
            text("registration-whois").decodeToString().replace("\\n", "\n").toByteArray() to { b -> Whois.read(b.decodeToString(), "example.com"); Whois.server(b.decodeToString()) },
            text("registration-rdap") to { b -> Registration.of(b.decodeToString()); NetworkOwner.of(b.decodeToString()); InternetProvider.name(b.decodeToString()) },
            """{"objectClassName":"domain","entities":[{"roles":["registrar"],"vcardArray":["vcard",[["fn",{},"text","A"]]]},{"roles":["registrant"],"vcardArray":["vcard",[["fn",{},"text","A"],["org",{},"text",["B","C"]],["tel",{"type":["voice"]},"uri","tel:+1;ext=2"],["adr",{"cc":"US","label":"a\\nb"},"text",["","",["1","2"],"","","",""]]]]}],"links":[{"rel":"related","type":"application/rdap+json","href":"https://a.b/"}],"events":[{"eventAction":"expiration","eventDate":"2030-01-01"}],"status":["a"]}""".toByteArray() to { b -> Registration.of(b.decodeToString()) },
            """{"services":[[["192.0.2.0/24","2001:db8::/32","1-9","com"],["https://example.com/"]]]}""".toByteArray() to { b ->
                val t = b.decodeToString(); RdapList.Networks(t).url("192.0.2.1"); RdapList.Numbers(t).url("AS5"); RdapList.Domains(t).url("a.com")
            },
            "<html><script src='/js/jquery-3.7.1.min.js' type=module></script><link rel=stylesheet href=/wp-content/plugins/a/b.css><meta name=generator content='WordPress 6.1'><!-- x --><script>\"\\/\\/a.com/b\"</script>".toByteArray() to { b -> BuiltWith.of(b.decodeToString(), emptyMap(), emptyList(), "example.com") },
            "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nSet-Cookie: a=b\r\n\r\n5\r\nhello\r\n0\r\n\r\n".toByteArray() to { b -> try { WebReply(1000).run { append(b); close() } } catch (_: WebReply.Malformed) {} },
            "HTTP/1.1 401 No\r\nServer: nginx/1.2 (Ubuntu)\r\nLocation: https://a.b/\r\nWWW-Authenticate: Basic realm=\"x\"\r\n\r\n<title>a</title>".toByteArray() to { b -> for (p in ServicePort.common) Service.of(p, b); Service.wantsTls(b) },
            byteArrayOf(4, 1, 0, 37, 0, 0, 1, 0, 0, 0, 21, 0, 6, 1, 0, 27, 0, 1, 2, 0, 28, 0, 1, 3, 0, 29, 0, 0, -1, 16, 0, 16, 54) to { b -> for (p in ServicePort.common) Service.of(p, b) },
            byteArrayOf(-1, -5, 1, -1, -3, 3, 108, 111, 103, 105, 110, 58) to { b -> for (p in ServicePort.common) Service.of(p, b) },
        )
        for ((n, r) in readers.withIndex()) {
            val end = System.nanoTime() + 2_000_000_000
            while (System.nanoTime() < end) {
                val input = mangle(r.first)
                try { r.second(input) } catch (e: Exception) { throw AssertionError("reader $n on ${input.joinToString("") { "%02x".format(it) }.take(4000)}", e) }
            }
        }
    }
}
