package app.blinkengraphs.lookups

import app.blinkengraphs.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecogTest {
    /** Recog's own examples, through this engine. */
    @Test fun namesItsOwnExamples() {
        val wrong = mutableListOf<String>()
        for (family in Recog.Family.entries) {
            val examples = Spec.json("lookups/recog/examples.json")[family.name.lowercase()].items
            assertTrue(examples.isNotEmpty())
            for (e in examples) {
                val m = Recog.match(family, e["text"].string!!)
                if (m == null) wrong += "$family ${e["index"]}: nothing for ${e["text"]}"
                // An earlier, broader pattern may take an example; its values count only from its own.
                if (m == null || m.index != e["index"].int) continue
                for ((name, value) in e["expected"].fields) if (m.values[name] != value.string) wrong += "$family ${e["index"]} $name: ${m.values[name]}, not $value"
            }
        }
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
        assertEquals(emptyList<String>(), Recog.unread)
    }

    /** A stranger picks the text, so none may hold a pattern up. */
    @Test(timeout = 60_000) fun hostileTextEndsSoon() {
        for (piece in listOf("a", " ", "1.", "foo.bar SMTP NAVIEG 2.0.1; ", "x-", "(", "\r\n", "a b ", "Server ")) for (f in Recog.Family.entries) Recog.match(f, piece.repeat(1100))
    }
}
