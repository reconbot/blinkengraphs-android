package app.blinkengraphs.lookups

/** What a page's markup gives away about how it was made. Read from its tags, not searched as text: a page that only writes about a framework would match otherwise. */
internal class WebPage(html: String) {
    /** [module]: loaded by `<script type="module">`. */
    class Link(val url: String, val module: Boolean)

    /** Scripts and stylesheets the page loads. */
    val links = mutableListOf<Link>()
    /** Pictures and frames it shows, and addresses its inline scripts name, which is how most services are loaded. */
    val mentions = mutableListOf<String>()
    /** Of each `<meta name>`, the name in lower case. */
    val metas = mutableListOf<Pair<String, String>>()
    /** The first value of each attribute, over all tags. */
    val attributes = mutableMapOf<String, String>()
    val ids = mutableSetOf<String>()
    val classes = mutableSetOf<String>()
    /** Names of form fields. */
    val fields = mutableSetOf<String>()
    /** The first of each inline script. A framework's own comes with its name at the start; further in, one may carry the page's text. */
    val scripts = mutableListOf<String>()
    val styles = mutableListOf<String>()
    val comments = mutableListOf<String>()
    /** An inline script or style that names its source map. */
    var hasSourceMap = false
        private set

    // One pass, so its time grows only with the page's length: the text is a stranger's.
    init {
        val scan = Scanner(html)
        while (scan.skipPast('<')) {
            if (scan.takes("!--")) { comments += excerpt(scan.until("-->")); continue }
            val name = scan.tagName() ?: continue
            val tag = scan.attributes()
            add(name, tag)
            if (name != "script" && name != "style") continue
            val body = scan.raw(name)
            // Data is the page's text again.
            if (name == "script" && tag["type"]?.contains("json") == true) continue
            val start = excerpt(body.take(EXCERPT))
            if (start.isEmpty()) continue
            if (name == "script") {
                scripts += start
                // A framework's state is the page's text again.
                if (!start.startsWith("self.__next_f") && !start.startsWith("window.__")) addresses(body)
            } else styles += start
            if ("# sourceMappingURL=" in body.takeLast(EXCERPT)) hasSourceMap = true
        }
    }

    private fun add(tag: String, found: Map<String, String>) {
        for ((name, value) in found) attributes.putIfAbsent(name, value)
        found["id"]?.let(ids::add)
        found["class"]?.let { list -> classes += list.split(' ', '\t', '\n', '\r', '\u000C').filter { it.isNotEmpty() } }
        when (tag) {
            "meta" -> found["name"]?.let { name -> found["content"]?.let { metas += name.lowercase() to it } }
            "input" -> found["name"]?.let(fields::add)
            // Some hold a script back until the page is used, or until cookies are agreed to.
            "script" -> listOf("src", "data-src", "data-rocket-src", "data-litespeed-src").mapNotNull { found[it] }.firstOrNull(::isAddress)?.let { links += Link(it, found["type"] == "module") }
            "iframe", "img" -> found["src"]?.takeIf(::isAddress)?.let(mentions::add)
            // Others, such as "canonical", name pages and not parts of this one.
            "link" -> found["href"]?.takeIf { url -> isAddress(url) && found["rel"].orEmpty().lowercase().split(' ').any { it in listOf("stylesheet", "preload", "modulepreload") } }
                ?.let { links += Link(it, false) }
        }
    }

    /** Each `//host/path` in a script, `\/\/` in JSON included. */
    private fun addresses(script: String) {
        var at = 0
        while (true) {
            at = script.indexOf('/', at)
            if (at < 0) return
            var next = at + 1
            if (script.getOrNull(next) == '\\') next++
            // Not a comment: an address follows a quote or a scheme.
            var before = at - 1
            if (script.getOrNull(before) == '\\') before--
            if (script.getOrNull(next) != '/' || (script.getOrNull(before) ?: ' ') !in ":\"'`") { at++; continue }
            val address = StringBuilder("//")
            at = next + 1
            while (at < script.length && address.length < 300 && script[at] > ' ' && script[at] !in "\"'`<") {
                if (script[at] != '\\') address.append(script[at])
                at++
            }
            mentions += address.toString()
        }
    }

    private companion object {
        const val EXCERPT = 256
        /** A longer address is no file's, and is passed over. */
        const val LONGEST = 2048
        fun isAddress(url: String) = url.isNotEmpty() && url.length <= LONGEST && !url.startsWith("data:")
        fun excerpt(text: String) = text.trimStart { isSpace(it) }.take(EXCERPT)
        fun isSpace(c: Char) = c == ' ' || c in '\t'..'\r'
    }

    private class Scanner(private val text: String) {
        private var at = 0

        /** False at the end. */
        fun skipPast(c: Char): Boolean {
            val found = text.indexOf(c, at)
            at = if (found < 0) text.length else found + 1
            return found >= 0
        }

        fun takes(mark: String): Boolean = text.startsWith(mark, at).also { if (it) at += mark.length }

        /** To the end where [mark] never comes, as a browser reads it. */
        fun until(mark: String): String {
            val start = at
            val end = text.indexOf(mark, at).let { if (it < 0) text.length else it }
            at = minOf(end + mark.length, text.length)
            return text.substring(start, end)
        }

        /** The inside of a script or style, up to its closing tag. */
        fun raw(name: String): String {
            val start = at
            at = text.indexOf("</$name", at, ignoreCase = true).let { if (it < 0) text.length else it }
            return text.substring(start, at)
        }

        /** In lower case; null for a closing tag or a stray `<`. */
        fun tagName(): String? = if (text.getOrNull(at)?.isAsciiLetter() == true) word { !isSpace(it) && it != '>' && it != '/' }.lowercase() else null

        /** Up to the tag's end; names in lower case, and the first of two with one name. */
        fun attributes(): Map<String, String> {
            val found = mutableMapOf<String, String>()
            while (at < text.length) {
                val c = text[at]
                if (c == '>') { at++; break }
                if (isSpace(c) || c == '/') { at++; continue }
                // A name may start with "=", so this always moves on.
                val start = at++
                word { !isSpace(it) && it !in "=>/" }
                val name = text.substring(start, at).lowercase()
                found.putIfAbsent(name, value().orEmpty())
            }
            return found
        }

        private fun value(): String? {
            var next = at
            while (next < text.length && isSpace(text[next])) next++
            if (text.getOrNull(next) != '=') return null
            at = next + 1
            while (at < text.length && isSpace(text[at])) at++
            val quote = text.getOrNull(at) ?: return null
            if (quote != '"' && quote != '\'') return word { !isSpace(it) && it != '>' }
            at++
            return word { it != quote }.also { at = minOf(at + 1, text.length) }
        }

        private inline fun word(holds: (Char) -> Boolean): String {
            val start = at
            while (at < text.length && holds(text[at])) at++
            return text.substring(start, at)
        }
    }
}
