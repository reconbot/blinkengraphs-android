package app.blinkengraphs.lookups

import java.lang.reflect.Modifier
import java.util.Locale

/** A reading written out field by field for the debug report, whatever its type, so that a new field is in the report without anyone adding it. The release build keeps the fields' names for this (`app/proguard-rules.pro`). */
object Outline {
    /** Of one list. A domain can have thousands of names. */
    private const val MOST_ITEMS = 100
    private const val DEEPEST = 10

    /** `-` stands for what is absent or not known yet. No longer than about [limit] characters. */
    fun text(value: Any?, limit: Int = 25_000): String = Writer(limit).run { add(null, value, 1); out.toString().removeSuffix("\n") }

    private class Writer(private val limit: Int) {
        val out = StringBuilder()
        private var isCut = false

        private fun line(depth: Int, text: String) {
            if (isCut) return
            isCut = out.length + text.length > limit
            out.append("  ".repeat(depth)).append(if (isCut) "… cut here" else text).append('\n')
        }

        fun add(label: String?, value: Any?, depth: Int) {
            if (isCut) return
            val name = label?.let { "$it: " }.orEmpty()
            short(value)?.let { return line(depth, name + it) }
            if (depth >= DEEPEST) return line(depth, "$name…")
            when (value) {
                is Map<*, *> -> list(label, value.entries.map { "${it.key}".printable(300, lines = 1) to it.value }, depth)
                is Collection<*> -> list(label, value.map { "•" to it }, depth)
                else -> {
                    line(depth, name + kind(value!!))
                    for ((field, inner) in fields(value)) add(field, inner, depth + 1)
                }
            }
        }

        private fun list(label: String?, items: List<Pair<String, Any?>>, depth: Int) {
            if (label != null) line(depth, "$label: ${items.size}")
            val inner = if (label == null) depth else depth + 1
            for ((name, item) in items.take(MOST_ITEMS)) add(name, item, inner)
            if (items.size > MOST_ITEMS) line(inner, "and ${items.size - MOST_ITEMS} more")
        }
    }

    /** Not `simpleName`, which is `Outer$Inner` once R8 has dropped the nesting. */
    private fun kind(value: Any) = value.javaClass.name.substringAfterLast('.').substringAfterLast('$')

    /** By name, since Android doesn't keep the order they were written in. */
    private fun fields(value: Any): List<Pair<String, Any?>> = value.javaClass.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && '$' !in it.name }.sortedBy { it.name }
        .map { it.isAccessible = true; it.name to it.get(value) }

    /** Null for what takes more than one line. */
    private fun short(value: Any?): String? = when (value) {
        null -> "-"
        is String -> if (value.isEmpty()) "\"\"" else value.printable(1000, lines = 1)
        is Double -> String.format(Locale.ROOT, "%.1f", value)
        is ByteArray -> "${value.size} bytes"
        is Enum<*> -> value.name
        is Collection<*> -> if (value.isEmpty()) "none" else null
        is Map<*, *> -> if (value.isEmpty()) "none" else null
        else -> if (value.javaClass.name.startsWith("app.blinkengraphs.") && fields(value).isNotEmpty()) null
            else if (value.javaClass.name.startsWith("app.blinkengraphs.")) kind(value) else "$value".printable(1000, lines = 1)
    }
}
