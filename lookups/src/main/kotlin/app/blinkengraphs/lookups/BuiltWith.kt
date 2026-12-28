package app.blinkengraphs.lookups

import app.blinkengraphs.core.fields
import app.blinkengraphs.core.get
import app.blinkengraphs.core.items
import app.blinkengraphs.core.string

/** What came of reading a site's front page. */
sealed interface PageReading {
    /** [host]: where the page was in the end, after any redirect. */
    data class Read(val made: BuiltWith, val host: String) : PageReading
    /** The status it answered with instead of a page. */
    data class Refused(val status: Int) : PageReading
    data object NotHtml : PageReading
    data object Unanswered : PageReading
}

/**
 * What a website was made with, told from its front page and the headers and cookies that came with it (spec rules/domain.md, "Built with").
 * A site can hide or fake any of it, so each finding carries what it was told from.
 */
data class BuiltWith(val tools: List<Tool>) {
    /** In the order shown. */
    enum class Kind { SITE, PLUGIN, FRAMEWORK, BUILD, LIBRARY, SERVICE, SERVER, LEFTOVER }

    data class Tool(
        val name: String, val version: String?, val kind: Kind,
        /** What says so. */
        val evidence: String,
        /** False where it is only likely. */
        val sure: Boolean = true,
    )

    companion object {
        /** [headers]: their names in lower case. [cookies]: the names of those it set. [host]: the page's own. */
        fun of(html: String, headers: Map<String, String>, cookies: List<String>, host: String): BuiltWith {
            val page = WebPage(html)
            // WordPress names a plugin by its folder, and the plugin itself its own way, so case is ignored.
            val found = linkedMapOf<String, Tool>()
            fun add(tool: Tool) {
                val old = found[tool.name.lowercase()]
                // Something sure beats a guess, and a version beats none.
                if (old == null || (tool.sure && !old.sure) || (tool.sure == old.sure && old.version == null && tool.version != null)) found[tool.name.lowercase()] = tool
            }
            // Limits, because a page could name any number of made-up ones.
            page.metas.filter { it.first == "generator" }.take(40).flatMap { generators(it.second.take(300)) }.forEach(::add)
            val traces = Traces(page, headers, cookies, host)
            Catalogue.marks.mapNotNull(traces::read).forEach(::add)
            traces.wordPress().forEach(::add)
            tailwind(page)?.let(::add)
            vite(page, host)?.let(::add)
            if (page.hasSourceMap) add(Tool("Source map", null, Kind.LEFTOVER, "Named in an inline script or style"))
            // Each may bring another, which may bring one more: VitePress, Vue, Vite.
            val waiting = ArrayDeque(found.keys.toList())
            while (waiting.isNotEmpty()) {
                val tool = found.getValue(waiting.removeFirst())
                for ((name, kind) in Catalogue.parts[tool.name].orEmpty()) {
                    if (name.lowercase() !in found) waiting += name.lowercase()
                    add(Tool(name, null, kind, "${tool.name} is built on it", tool.sure))
                }
            }
            return BuiltWith(found.values.sortedBy { it.kind })
        }

        /** The tag HTML has for this: https://html.spec.whatwg.org/multipage/semantics.html#meta-generator */
        private fun generators(content: String): List<Tool> =
            // MkDocs lists its theme after a comma; Elementor its settings after a semicolon.
            content.split(';').firstOrNull { it.isNotEmpty() }.orEmpty().split(',').mapNotNull { part ->
                var text = part.trim().substringBefore(" - ").substringBefore(" (")
                if (text.isEmpty()) return@mapNotNull null
                val evidence = "Its generator tag"
                val lower = text.lowercase()
                Catalogue.generators.firstOrNull { lower.startsWith(it.start) }?.let { return@mapNotNull Tool(it.name, version(text.drop(it.start.length)), it.kind, evidence) }
                // One the table doesn't know still names itself.
                if (lower.startsWith("powered by ")) text = text.drop(11)
                val words = text.take(60).split(' ').filter { it.isNotEmpty() }
                val name = words.takeWhile { w -> w.none { it.isDigit() } }
                val shown = name.joinToString(" ").tidy.printable(60).ifEmpty { return@mapNotNull null }
                Tool(shown, words.getOrNull(name.size)?.let(::version), Kind.SITE, evidence)
            }

        /** The version [text] opens with, as in " v7.5.2", "/8.3" or "-1.6.1"; null where it is something else, such as a build's hash. */
        fun version(text: String): String? {
            var rest = text.trimStart(' ', '-', '/', '@')
            if (rest.startsWith("v", ignoreCase = true)) rest = rest.drop(1)
            val digits = rest.takeWhile { it.isAsciiDigit() || it == '.' }
            if (digits.firstOrNull()?.isAsciiDigit() != true || digits.length >= 16) return null
            // "3ee48c3" is a hash; "3.7.1.min.js" ends at its dot.
            if (!digits.endsWith(".") && rest.getOrNull(digits.length)?.isLetter() == true) return null
            val number = digits.trim('.')
            val after = rest.drop(number.length)
            // "-alpha.21" belongs to it.
            if (!after.startsWith("-")) return number
            return (number + after.take(24).takeWhile { it.isAsciiLetter() || it.isAsciiDigit() || it == '.' || it == '-' }).trim('.', '-')
        }

        /** On the page's own site, `cdn.example.com` for `www.example.com` included. */
        internal fun isOwn(url: String, host: String): Boolean {
            val start = url.indexOf("//")
            if (start < 0 || !url.take(start).all { it.isLetter() || it == ':' }) return true
            return owningDomain(url.drop(start + 2).takeWhile { it !in "/:?#" }.lowercase()) == owningDomain(host.lowercase())
        }

        /** Its class names, such as `hover:underline`. UnoCSS copies them, so it is only likely. `md:` and its like alone aren't enough: Bootstrap 6 has those too. */
        private fun tailwind(page: WebPage): Tool? {
            val plain = page.classes.filter { n -> ':' in n && n.all { it.isAsciiLetter() || it.isAsciiDigit() || it == ':' || it == '-' } }
            val states = plain.filter { n -> listOf("hover:", "focus:", "dark:").any(n::startsWith) }
            val sizes = plain.count { n -> listOf("sm:", "md:", "lg:", "xl:").any(n::startsWith) }
            if (states.isEmpty() || states.size + sizes < 8) return null
            return Tool("Tailwind CSS", null, Kind.LIBRARY, "Class names such as ${states.min()}", sure = false)
        }

        private val viteFile = Regex("/assets/[^/?]+-([^/?]{8})\\.js(?:\\?.*)?$")

        /** Names built files `assets/index-DsVsDXnX.js` unless told otherwise, and loads them as modules. */
        private fun vite(page: WebPage, host: String): Tool? {
            // A word of eight letters isn't a hash.
            val named = page.links.any { l -> l.module && isOwn(l.url, host) && viteFile.find(l.url)?.groupValues?.get(1)?.any { it.isDigit() || it.isUpperCase() } == true }
            return if (named) Tool("Vite", null, Kind.BUILD, "Its files are named the way Vite names them", sure = false) else null
        }
    }
}

/** `built-with.txt`, read; the file explains its own format. */
internal object Catalogue {
    class Mark(val name: String, val kind: BuiltWith.Kind, val sign: String, val value: String, val sure: Boolean)
    class Generator(val start: String, val name: String, val kind: BuiltWith.Kind)

    val marks = mutableListOf<Mark>()
    /** In lower case, the longest first. */
    val generators: List<Generator>
    /** WordPress folders, and what they hold. */
    val plugins = mutableMapOf<String, Pair<String, BuiltWith.Kind>>()
    val themes = mutableMapOf<String, String>()
    val parts: Map<String, List<Pair<String, BuiltWith.Kind>>> = Tables.json("built-with-parts.json")["parts"].fields.mapValues { (_, list) -> list.items.map { it["name"].string!! to kind(it["kind"].string!!)!! } }
    /** Lines that say nothing; empty, as a test makes sure. */
    val unread = mutableListOf<String>()

    private val signs = setOf("file", "path", "link", "attr", "id", "class", "field", "meta", "script", "style", "comment", "header", "cookie")
    private fun kind(name: String) = BuiltWith.Kind.entries.firstOrNull { it.name.lowercase() == name }

    init {
        val starts = mutableListOf<Generator>()
        val names = mutableSetOf<String>()
        var kind: BuiltWith.Kind? = null
        for (line in Tables.text("built-with.txt").lines().filter { it.isNotEmpty() && it[0] != '#' }) {
            if (line.startsWith("[")) { kind = kind(line.trim('[', ']')); continue }
            val cells = line.split('|').map { it.trim() }
            val name = cells[0]
            val of = kind
            if (of == null || cells.size < 2 || !names.add(name)) { unread += line; continue }
            for (cell in cells.drop(1)) {
                val sign = cell.trimStart('?').substringBefore(' ')
                val value = cell.substringAfter(' ', "")
                when {
                    value.isEmpty() || (sign == "meta" && '=' !in value) -> unread += line
                    sign == "generator" -> starts += Generator(value.lowercase(), name, of)
                    sign == "plugin" -> plugins[value] = name to of
                    sign == "theme" -> themes[value] = name
                    sign in signs -> marks += Mark(name, of, sign, value, !cell.startsWith("?"))
                    else -> unread += line
                }
            }
        }
        generators = starts.sortedByDescending { it.start.length }
    }
}

/** One page, laid out so that each mark is looked for quickly. */
private class Traces(private val page: WebPage, private val headers: Map<String, String>, private val cookies: List<String>, private val host: String) {
    /** Scripts and stylesheets by the package they are of, with its version. */
    private val files = mutableMapOf<String, String?>()
    private val loads = page.links.map { it.url }
    // Addresses, one a line: those of its own scripts and stylesheets, others', and everything it loads.
    private val ownList = loads.filter { BuiltWith.isOwn(it, host) }
    private val own = Lines(ownList)
    private val others = Lines(loads - ownList.toSet())
    private val all = Lines(loads + page.mentions)
    private val classes = Lines(page.classes)
    private val scripts = Lines(page.scripts)
    private val styles = Lines(page.styles)
    private val comments = Lines(page.comments)

    init { loads.forEach(::add) }

    fun read(mark: Catalogue.Mark): BuiltWith.Tool? {
        fun tool(evidence: String, version: String? = null, sure: Boolean = true) = BuiltWith.Tool(mark.name, version, mark.kind, evidence, sure && mark.sure)
        fun after(part: String, text: String) = text.indexOf(part, ignoreCase = true).takeIf { it >= 0 }?.let { BuiltWith.version(text.substring(it + part.length)) }
        val value = mark.value
        return when (mark.sign) {
            "file" -> value.lowercase().let { name -> if (name in files) BuiltWith.Tool(mark.name, files[name], mark.kind, "It loads $name", mark.sure || files[name] != null) else null }
            "path" -> if (value in own) tool("It loads files from $value") else if (value in others) tool("It loads files from $value", sure = false) else null
            "link" -> if (all.names(value)) tool("It loads $value") else null
            "attr" -> page.attributes.keys.filter { it.startsWith(value.lowercase()) }.minOrNull()
                ?.let { name -> tool("$name in its HTML", if (value == "ng-version") BuiltWith.version(page.attributes.getValue(name)) else null) }
            "id" -> if (value in page.ids) tool("An element named $value") else null
            "class" -> if (classes.anyStarts(value)) tool("Class names that start with $value") else null
            "field" -> if (value in page.fields) tool("A form field named $value") else null
            "meta" -> {
                val name = value.substringBefore('=').lowercase()
                if (page.metas.any { it.first == name && value.substringAfter('=') in it.second }) tool("Its $name tag") else null
            }
            "script" -> scripts.first(value)?.let { tool("$value in a script", after(value, it)) }
            "style" -> styles.first(value)?.let { tool("A note in its CSS", after(value, it)) }
            "comment" -> comments.first(value)?.let { tool("A comment in its HTML", after(value, it)) }
            "header" -> if ('=' !in value) headers.keys.filter { it.startsWith(value) }.minOrNull()?.let { tool("Its $it header") } else {
                val name = value.substringBefore('=')
                val part = value.substringAfter('=')
                headers[name]?.takeIf { part in it.lowercase() }?.let { tool("Its $name header", if (part.isEmpty()) BuiltWith.version(it) else after(part, it)) }
            }
            "cookie" -> cookies.firstOrNull { it.startsWith(value) }?.let { tool("A cookie named $it") }
            else -> null
        }
    }

    /** WordPress loads each plugin's files, and its theme's, from a folder with that name. */
    fun wordPress(): List<BuiltWith.Tool> {
        fun folders(parent: String) = ownList.mapNotNull { url ->
            val rest = url.substringAfter(parent, "")
            rest.substringBefore('/').takeIf { '/' in rest && it.length in 1..60 && it.all { c -> c.isAsciiLetter() || c.isAsciiDigit() || c == '-' || c == '_' } }
        }.distinct().take(100)
        val plugins = "/wp-content/plugins/"
        val themes = "/wp-content/themes/"
        return folders(plugins).map { Catalogue.plugins[it].let { p -> BuiltWith.Tool(p?.first ?: it, null, p?.second ?: BuiltWith.Kind.PLUGIN, "It loads files from $plugins$it") } } +
            folders(themes).map { BuiltWith.Tool(Catalogue.themes[it] ?: "$it theme", null, BuiltWith.Kind.PLUGIN, "It loads files from $themes$it") }
    }

    /** `/js/jquery-3.7.1.min.js`, `/npm/swiper@11/dist/…` and `/libs/moment.js/2.30.1/…` name a package and its version. */
    private fun add(url: String) {
        fun note(name: String, version: String?) { if (files[name] == null) files[name] = version }
        val path = url.takeWhile { it != '?' && it != '#' }.lowercase().split('/').filter { it.isNotEmpty() }
        path.forEachIndexed { i, part ->
            // No file system holds a longer name.
            if (part.length > 255) return@forEachIndexed
            val at = part.lastIndexOf('@')
            if (at > 0) note(part.take(at).removeSuffix(".js"), BuiltWith.version(part.drop(at)))
            val next = path.getOrNull(i + 1)
            if (next != null) {
                if ('.' in next && next.all { it.isDigit() || it == '.' }) note(part.removeSuffix(".js"), next)
                return@forEachIndexed
            }
            for (cut in part.indices) {
                if (part[cut] != '.' && part[cut] != '-') continue
                val stem = part.take(cut)
                val rest = part.drop(cut + 1)
                val word = rest.takeWhile { it.isLetterOrDigit() }
                if (rest.firstOrNull()?.isDigit() == true) {
                    val version = rest.takeWhile { it.isDigit() || it == '.' }
                    note(stem, version.trim('.').takeIf { '.' in version.dropLast(1) })
                } else if (word in endings || isHash(word)) {
                    note(stem, null)
                    // "jquery3.js", though "d3.js" is all name.
                    if (stem.lastOrNull()?.isDigit() == true) stem.trimEnd { it.isDigit() }.takeIf { it.isNotEmpty() }?.let { note(it, null) }
                }
            }
        }
    }

    private companion object {
        val endings = setOf("min", "js", "css", "mjs", "bundle", "all", "core", "slim", "pack", "pkgd", "umd", "esm", "prod", "production", "global", "full", "lc")

        /** What a build puts in a name to tell its versions apart. */
        fun isHash(word: String) = word.length >= 6 && word.any { it.isDigit() } && word.any { it.isLetter() }
    }
}

/** Many short texts, searched as one run, since there are hundreds of signs a page. */
private class Lines(private val list: Collection<String>) {
    private val text = "\n" + list.joinToString("\n")

    operator fun contains(part: String) = part in text
    fun first(part: String): String? = if (part in this) list.firstOrNull { part in it } else null
    fun anyStarts(part: String) = "\n$part" in text

    /** Whether any has [part], but not in the middle of a word: `kit.com` isn't `toolkit.com`. `*` is anything but a slash. */
    fun names(part: String): Boolean {
        val first = part.substringBefore('*')
        val second = part.substringAfter('*', "")
        var at = text.indexOf(first)
        while (at >= 0) {
            val end = at + first.length
            val midWord = isWord(first[0]) && isWord(text[at - 1])
            if (!midWord && (second.isEmpty() || follows(second, end))) return true
            at = text.indexOf(first, end)
        }
        return false
    }

    /** Only so far, or a page that repeats the first half would have each looked past to the end. */
    private fun follows(part: String, from: Int): Boolean {
        val near = text.substring(from, minOf(from + 64, text.length))
        val at = near.indexOf(part)
        return at >= 0 && near.take(at).none { it == '/' || it == '\n' }
    }

    private fun isWord(c: Char) = c.isAsciiLetter() || c.isAsciiDigit()
}
