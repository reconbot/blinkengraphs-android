package app.blinkengraphs.core

import kotlinx.serialization.json.JsonElement
import java.io.File

/** The pinned spec, whose vectors are the authority. */
object Spec {
    private val root = File(System.getProperty("spec"))
    fun json(path: String): JsonElement = parseJson(root.resolve(path).readText())

    /** Every vector of a directory with its name. */
    fun each(dir: String, check: (String, JsonElement) -> Unit) {
        val files = root.resolve("vectors/$dir").listFiles { f -> f.extension == "json" }!!.sorted()
        check(files.isNotEmpty())
        for (f in files) check("$dir/${f.name}", parseJson(f.readText()))
    }

    fun cases(path: String, check: (String, JsonElement) -> Unit) =
        json("vectors/$path").let { it["cases"].items.also { c -> check(c.isNotEmpty()) }.forEachIndexed { i, c -> check("$path #$i $c", c) } }

    val defaults = Defaults(json("defaults.json"), json("check-up.json"))
}

fun stats(j: JsonElement?): ProbeStats? = j["loss"].double?.let { ProbeStats(it, j["rtt_ms"].double, j["baseline_ms"].double, j["jitter_ms"].double) }

fun finding(j: JsonElement) = Finding(
    Rule.named(j["rule"].string), FaultDomain.entries.first { it.text == j["domain"].string },
    Severity.entries.first { it.text == j["severity"].string }, j["headline"].string!!,
)
/** The vectors' `expected` leave out each Finding's rule. */
fun findings(j: JsonElement?) = j.items.map(::finding)
fun List<Finding>.unruled() = map { it.copy(rule = null) }
