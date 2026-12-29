package app.blinkengraphs.lookups

import app.blinkengraphs.core.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** The pinned spec, whose vectors are the authority. */
object Spec {
    private val root = File(System.getProperty("spec"))
    fun json(path: String): JsonElement = parseJson(root.resolve(path).readText())
    fun bytes(path: String): ByteArray = root.resolve(path).readBytes()

    /** Holds what [got] gives for each case of a file's list to its `expected`, and tells of every one that differs. */
    fun check(name: String, list: String = "cases", got: suspend (JsonElement) -> Any?) = runBlocking {
        val cases = json("vectors/lookups/$name.json")[list].items
        assertTrue("$name has $list", cases.isNotEmpty())
        val wrong = cases.mapNotNull { c ->
            val expected = (c as JsonObject).getValue("expected")
            val value = got(c).json()
            if (expected == value) null else "$name $list: ${c["name"].string ?: c}\n  expected $expected\n  got      $value"
        }
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
    }
}

fun obj(vararg fields: Pair<String, Any?>) = JsonObject(fields.associate { it.first to it.second.json() })

fun Any?.json(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Enum<*> -> JsonPrimitive(name.lowercase().replace('_', '-'))
    is Map<*, *> -> JsonObject(entries.associate { it.key.toString() to it.value.json() })
    is Iterable<*> -> JsonArray(map { it.json() })
    else -> JsonPrimitive(toString())
}

/** An object in a vector, where the field may be null or left out. */
operator fun JsonElement?.contains(key: String) = this[key] != null && this[key] !is JsonNull

fun day(text: String?): Instant? = text?.let { LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant() }

fun record(owner: String, type: RecordType, text: String, ttl: Long = 60): Record {
    val w = text.split(' ')
    fun host(s: String) = if (s == ".") "" else s
    return Record(owner, type, ttl, when (type) {
        RecordType.A, RecordType.AAAA -> Record.Value.Address(text)
        RecordType.NS, RecordType.CNAME, RecordType.PTR -> Record.Value.Host(text)
        RecordType.MX -> Record.Value.Mail(w[0].toInt(), host(w[1]))
        RecordType.SRV -> Record.Value.Service(w[0].toInt(), w[1].toInt(), host(w[2]))
        RecordType.SOA -> Record.Value.Authority(w[0], w[1].toLong())
        RecordType.DNSKEY -> Record.Value.Key
        else -> Record.Value.Text(text)
    })
}

/** A resolver that knows a vector's `dns`, and says nothing for the names in `silent`. */
fun ask(c: JsonElement): Ask {
    val table = c["dns"].fields.flatMap { (name, types) ->
        types.fields.map { (type, values) ->
            val t = RecordType.valueOf(type)
            (name to t) to if (values.items.isEmpty()) DnsAnswer.None else DnsAnswer.Records(values.items.map { v ->
                if (v is JsonObject) record(v["name"].string!!, t, v["value"].string!!) else record(name, t, v.string!!)
            })
        }
    }.toMap()
    val silent = c["silent"].strings
    return { name, type -> if (name in silent) DnsAnswer.Failed else table[name to type] ?: DnsAnswer.None }
}

/** Name servers that answer as a vector's `replies` say: a real message, read back. */
fun exchange(c: JsonElement, key: (Question) -> String): Exchange = { server, q -> c["replies"][server][key(q)].takeIf { it is JsonObject }?.let { reply(q, it) } }

private fun reply(q: Question, j: JsonElement): DnsReply {
    val records = j["records"].items
    val m = DnsReply.query(7, q)!!
    m[2] = (0x80 or if (j["authoritative"].bool == true) 4 else 0).toByte()
    m[3] = ((if (j["authentic"].bool == true) 0x20 else 0) or j["code"].int!!).toByte()
    m[7] = records.size.toByte()
    return DnsReply.of(records.fold(m) { all, r ->
        val type = RecordType.valueOf(r["type"].string!!)
        val text = r["value"].string!!
        val data = if (type == RecordType.A || type == RecordType.AAAA) IpAddress.parse(text)!! else text.toByteArray().let { byteArrayOf(it.size.toByte()) + it }
        all + byteArrayOf(0xC0.toByte(), 12, 0, type.code.toByte(), 0, 1, 0, 0, 0, r["ttl"].int!!.toByte(), 0, data.size.toByte()) + data
    }, 7)!!
}
