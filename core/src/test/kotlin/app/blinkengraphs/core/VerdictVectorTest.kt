package app.blinkengraphs.core

import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Test

class VerdictVectorTest {
    private fun timing(j: JsonElement) = SettlingTiming(j["sustain_s"].double!!, j["hold_s"].double!!)

    @Test fun verdict() = Spec.each("verdict") { name, j ->
        val input = j["input"]
        val members = input["diagnostics"].items.map { m ->
            val last = m["last"]
            Verdict.Reading(
                Role.named(m["role"].string)!!, Probe.of(m["url"].string!!)!!, stats(m["stat"]),
                last?.let {
                    ProbeDetails(
                        it["http_status"].int, it["body_bytes"].int, it["busy"].double, it["pressure"].string, it["page_ins"].double,
                        it["disks"].items.map { d -> ProbeDetails.Disk(d["busy"].double!!, d["response_ms"].double!!) }, it["up"].double,
                    )
                },
            )
        }
        val got = Verdict.evaluate(Verdict.Input(members, input["upload_peak_bps"].double ?: 0.0, input["via_vpn"].bool ?: false, input["captive_portal"].bool ?: false))
        assertEquals(name, findings(j["expected"]), got.unruled())
    }

    @Test fun settling() = Spec.each("verdict-settling") { name, j ->
        val settler = Settler()
        for (s in j["steps"].items) {
            if (s["after_pause"].bool == true) settler.reset()
            assertEquals("$name at ${s["at"]}", findings(s["expected"]), settler.settle(s["at"].double!!, findings(s["firing"]), timing(j)).unruled())
        }
    }

    @Test fun state() = Spec.each("verdict-state") { name, j ->
        val machine = VerdictMachine()
        var link = ""
        for (s in j["steps"].items) {
            s["link"].string?.let { link = it }
            val got = machine.run(s["at"].double!!, VerdictMachine.Input(
                s["diagnostics_on"].bool ?: true, s["paused"].bool ?: false, s["offline"].string, link, s["evidence"].bool ?: false, findings(s["firing"]),
            ), timing(j))
            assertEquals("$name at ${s["at"]}", s["expected"]["state"].string, machine.state.let { if (it is VerdictState.Offline) "Offline" else it.toString() })
            assertEquals("$name at ${s["at"]}", findings(s["expected"]["verdict"]), got.unruled())
        }
    }
}
