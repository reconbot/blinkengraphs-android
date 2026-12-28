package app.blinkengraphs.lookups

import app.blinkengraphs.core.get
import app.blinkengraphs.core.int
import app.blinkengraphs.core.items
import app.blinkengraphs.core.parseJson
import app.blinkengraphs.core.string
import app.blinkengraphs.core.strings
import kotlinx.serialization.json.JsonElement

/**
 * Text a server sent, made fit to draw (spec rules/lookups.md, "A stranger writes the replies"). It may be endless, turn the line around it
 * right to left, or pile hundreds of accents on one letter; Unicode's advice is https://www.unicode.org/reports/tr36/.
 * Its first [lines] lines stay lines, and it is cut to [limit] code points, since one character can hold any number of those.
 */
fun String.printable(limit: Int, lines: Int = 40): String {
    val out = StringBuilder()
    var count = 0
    var marks = 0
    var breaks = 0
    var i = 0
    while (i < length) {
        var c = codePointAt(i)
        i += Character.charCount(c)
        when (Character.getType(c).toByte()) {
            Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> {
                if (c == '\n'.code && breaks < lines - 1) breaks++ else c = ' '.code
                marks = 0
            }
            Character.FORMAT, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE -> continue
            Character.NON_SPACING_MARK, Character.ENCLOSING_MARK -> {
                marks++
                // Vietnamese and vocalized Hebrew stack two or three.
                if (marks > 4) continue
            }
            else -> marks = 0
        }
        if (count >= limit) return "$out…"
        out.appendCodePoint(c)
        count++
    }
    return out.toString()
}

/** One short line. */
val String.tidy: String
    get() {
        // Room for spaces that fold together.
        val line = printable(1000).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.codePointCount(0, line.length) > 100) line.printable(100) else line
    }

/** "a, b, c", or its first few and how many more. */
fun Collection<String>.listed(most: Int = 12): String = if (size <= most) joinToString() else take(most).joinToString() + " and ${size - most} more"

/** Lowercased, without the root dot. */
fun hostName(name: String): String = name.lowercase().removeSuffix(".")

/** `tag=value; tag=value`, as DMARC, DKIM and BIMI records are written (RFC 6376 section 3.2). */
internal fun tags(record: String): List<Pair<String, String>> =
    record.split(';').filter { '=' in it }.map { it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim() }

internal operator fun List<Pair<String, String>>.get(name: String): String? = firstOrNull { it.first == name }?.second

/** Whether a record's first tag says it is of this kind. */
internal fun isRecord(record: String, version: String) = tags(record.substringBefore(';')).firstOrNull() == "v" to version

internal fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
internal fun Char.isAsciiDigit() = this in '0'..'9'

/** The spec's tables, which ship in the app (`spec/lookups/`). */
internal object Tables {
    fun text(name: String): String = Tables::class.java.getResourceAsStream("/$name")!!.use { it.readBytes().decodeToString() }
    fun json(name: String): JsonElement = parseJson(text(name))
}

/** What the lookups ask and how far they go (spec `lookups/checks.json`). */
object Checks {
    private val json = Tables.json("checks.json")
    val resolvers: List<PublicResolver> = json["resolvers"].items.map { PublicResolver(it["name"].string!!, it["address"].string!!) }
    val dkimSelectors: List<String> = json["dkim_selectors"].strings
    val port25Control: String = json["port_25_control"].string!!
    val registrationEndsSoonDays: Int = json["registration_ends_soon_days"].int!!
    internal val sendingServers = json["sending_servers"].items.map { Triple(it["mx"].strings, it["host"].string!!, it["ports"].items.mapNotNull { p -> p.int }) }

    /** Where the certificate index is, ending in a slash (spec rules/certificate-names.md). */
    val certificateNamesUrl: String = json["certificate_names"]["url"].string!!
    /** The most blocks of it to open in one file. */
    val certificateNamesBlocks: Int = json["certificate_names"]["blocks"].int!!

    fun timeoutMs(name: String): Int = json["timeouts_ms"][name].int!!
    fun limit(name: String): Int = json["limits"][name].int!!

    /** How many of a domain's servers are looked at. Each is a connection of its own, and one DNS reply can name thousands. */
    val servers: Int = limit("servers")
}
