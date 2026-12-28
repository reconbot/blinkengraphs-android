package app.blinkengraphs.core

import kotlinx.serialization.json.JsonElement

/** Design tokens by path, such as `color.loss` (spec tokens/README.md). */
class Tokens(internal val values: Map<String, JsonElement>) {
    fun number(path: String) = values[path].double
    fun string(path: String) = values[path].string

    /** `0xAARRGGBB`; null for a value that is no `#rrggbb`. */
    fun color(path: String): Int? = string(path)?.takeIf { it.length == 7 && it[0] == '#' }?.drop(1)?.toIntOrNull(16)?.or(0xff shl 24)

    /** These over [base]: a path these lack keeps the base's. */
    fun over(base: Tokens) = Tokens(base.values + values)

    companion object {
        /** Deeper than any real token file, so a hostile one can't exhaust the stack. */
        private const val MAX_DEPTH = 16

        fun of(root: JsonElement?): Tokens {
            val out = mutableMapOf<String, JsonElement>()
            fun walk(node: JsonElement, path: String, depth: Int) {
                node["\$value"]?.let { out[path] = it; return }
                if (depth < MAX_DEPTH) for ((k, v) in node.fields) if (!k.startsWith("$")) walk(v, if (path.isEmpty()) k else "$path.$k", depth + 1)
            }
            root?.let { walk(it, "", 0) }
            return Tokens(out)
        }
    }
}

/** spec tokens/README.md, "Themes": colors for one Appearance or both, and how graphs and cards are drawn. */
class Theme private constructor(val id: String, val name: String, val style: Style, private val dark: Tokens?, private val light: Tokens?) {
    enum class Stroke { SOLID, DASHED, DOTTED }

    /** Lengths in dp. Values outside the spec's ranges are clamped to them. */
    class Style internal constructor(private val t: Tokens) {
        private fun n(key: String, least: Double, most: Double, fallback: Double) = (t.number("style.$key") ?: fallback).coerceIn(least, most)
        val lineWidth = n("line-width", 0.5, 4.0, 1.5)
        val fillOpacity = n("fill-opacity", 0.0, 1.0, 0.18)
        val glow = n("glow", 0.0, 12.0, 0.0)
        val textGlow = n("text-glow", 0.0, 12.0, 0.0)
        val crt = n("crt", 0.0, 1.0, 0.0)
        val cornerRadius = n("corner-radius", 0.0, 16.0, 6.0)
        val borderWidth = n("border-width", 0.0, 3.0, 1.0)
        val monospace = t.string("style.font") == "monospace"
        fun stroke(section: String) = Stroke.entries.firstOrNull { it.name.lowercase() == t.string("style.stroke.$section") } ?: Stroke.SOLID
    }

    /** Why a Theme file isn't taken, in words for the person. */
    class Refused(message: String) : Exception(message)

    fun has(isDark: Boolean) = (if (isDark) dark else light) != null

    /** A Theme lacking an Appearance draws its only one. */
    fun colors(isDark: Boolean): Tokens = (if (isDark) dark ?: light else light ?: dark)!!
    fun drawsDark(isDark: Boolean) = if (has(isDark)) isDark else !isDark

    companion object {
        const val BUILT_IN = "blinkengraphs"
        const val FORMAT = 2
        /** The shipped ones are a few KB. */
        const val MAX_BYTES = 1 shl 20

        fun blinkengraphs(tokens: String, light: String): Theme {
            val base = Tokens.of(parseJson(tokens))
            return Theme(BUILT_IN, BUILT_IN, Style(base), base, Tokens.of(parseJson(light)).over(base))
        }

        fun decode(text: String, base: Theme): Theme {
            val root = (if (text.length <= MAX_BYTES) parseJsonOrNull(text) else null)
            val meta = root["\$extensions"]["app.blinkengraphs.theme"]
            val id = meta["id"].string.orEmpty()
            if (root == null || meta["format"].int !in 1..FORMAT || id.isEmpty() || !id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
                throw Refused("Not a blinkengraphs Theme file, or a format this version doesn't know.")
            }
            fun colors(key: String, isDark: Boolean) = root[key]?.let { Tokens.of(it).over(base.colors(isDark)) }
            val dark = colors("dark", true)
            val light = colors("light", false)
            if (dark == null && light == null) throw Refused("The file has neither a dark nor a light color set.")
            val style = Tokens(Tokens.of(root).over(base.colors(true)).values.filterKeys { it.startsWith("style.") })
            return Theme(id, meta["name"].string?.let(::shown) ?: shown(id) ?: "Unnamed", Style(style), dark, light)
        }

        /** A name from someone else's file as a menu can show it: one short line that nothing in it reorders. */
        private fun shown(text: String): String? {
            val cps = text.codePoints().limit(200).toArray()
            val line = buildString { cps.forEach { if (HopName.prints(it)) appendCodePoint(it) else append(' ') } }.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
            if (line.isEmpty() || HopName.pilesAccents(line)) return null
            return if (line.codePointCount(0, line.length) <= 60) line else line.substring(0, line.offsetByCodePoints(0, 60))
        }
    }
}

/** The Themes on offer: blinkengraphs, the shipped ones by name, then the person's own. */
class ThemeCatalog private constructor(val themes: List<Theme>, private val shipped: Set<String>) {
    val added: List<Theme> get() = themes.filter { it.id !in shipped }

    /** With [file], which replaces an earlier one with the same id. */
    fun adding(file: String): Pair<ThemeCatalog, Theme> {
        val theme = Theme.decode(file, themes[0])
        if (theme.id in shipped) throw Theme.Refused("A built-in Theme is already called ${theme.id}.")
        return ThemeCatalog(themes.filter { it.id != theme.id } + theme, shipped) to theme
    }

    fun without(id: String) = if (id in shipped) this else ThemeCatalog(themes.filter { it.id != id }, shipped)

    /** Android draws no picture tube, so a shipped Theme that is one would look like another here. */
    fun offered(isDark: Boolean) = themes.filter { it.has(isDark) && (it.style.crt == 0.0 || it.id !in shipped) }

    /** A setting naming a Theme that is gone draws blinkengraphs. */
    fun theme(id: String) = themes.firstOrNull { it.id == id } ?: themes[0]

    companion object {
        fun of(base: Theme, shipped: List<String>): ThemeCatalog {
            val all = listOf(base) + shipped.map { Theme.decode(it, base) }.sortedBy { it.name }
            return ThemeCatalog(all, all.map { it.id }.toSet())
        }
    }
}
