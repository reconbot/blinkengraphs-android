package app.blinkengraphs.core

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementsTest {
    private val spec = File(System.getProperty("spec")!!)
    private fun read(name: String) = File(spec, name).readText()
    private val defaults = Defaults(parseJson(read("defaults.json")), parseJson(read("check-up.json")))
    private val wifi = Link("1", LinkKind.WIFI, "192.168.1.1", ipv4 = true, ipv6 = true)
    private fun plan(text: String, options: TargetOptions = TargetOptions()) = TargetPlan(ChosenTarget.of(text, defaults.presets)!!, options, defaults)

    /** Seconds of Rounds in which [lost] fail and everything else answers in 10 ms. */
    private fun Measurements.run(from: Int, to: Int, lost: (Probe) -> Boolean = { false }): Snapshot {
        var last: Snapshot? = null
        for (t in from..to) {
            for (s in plan.schedule.filter { s -> s.probe.scheme != Probe.Scheme.TRACE && s.probe.scheme != Probe.Scheme.PUBLIC && t * 1000 % s.intervalMs == 0 }) {
                val details = ProbeDetails(httpStatus = 204, bodyBytes = 0)
                commit(s.probe, t.toDouble(), t + 0.1, link?.key.orEmpty(), if (lost(s.probe)) Outcome.Failure else Outcome.Success(10.0, details))
            }
            last = judge(t + 0.5, t + 0.5)
        }
        return last!!
    }

    private fun started(text: String = "example.com") = Measurements(defaults, plan(text), 2.0).apply { setLink(wifi, null, 100.0); resume(100.0) }

    @Test fun `says nothing until it has measured, then all clear`() {
        val m = started()
        assertEquals("Taking measurements", m.judge(100.5, 100.5).title)
        assertNull(m.judge(101.0, 101.0).severity)
        val s = m.run(103, 110)
        assertEquals("All clear", s.title)
        assertEquals("Wi-Fi to example.com", s.note)
        assertEquals(Severity.OK, s.severity)
    }

    @Test fun `a silent target is not all clear`() {
        val s = started().run(103, 110) { it.host == "example.com" }
        assertEquals("No answer from example.com yet", s.title)
        assertEquals("Your internet is fine. Every check keeps trying.", s.note)
        assertNull(s.severity)
    }

    @Test fun `a target that stops is its own fault`() {
        val m = started()
        m.run(103, 110)
        val s = m.run(111, 150) { it.host == "example.com" }
        assertEquals("example.com stopped answering", s.title)
        assertEquals(Severity.CRIT, s.severity)
        assertNotNull(s.path)
    }

    @Test fun `the step that finds the provider's loss tells the headline's number, and the least loss when it passes`() {
        val m = started()
        fun step(s: Snapshot) = s.steps(defaults).single { it.check == "Internet works" }.detail.substringBefore(" lost")
        assertEquals("0%", step(m.run(103, 110)))
        val rounds = mutableMapOf<Probe, Int>()
        val s = m.run(111, 160) { p -> !p.isGateway && rounds.merge(p, 1, Int::plus)!! % (if (p.scheme == Probe.Scheme.ICMP) 3 else 5) == 0 }
        assertEquals("Your provider is losing ${step(s)} of packets", s.title)
    }

    @Test fun `a new Link starts over, and marks the graph`() {
        val m = started()
        m.run(103, 120) { it.isGateway }
        assertTrue(m.setLink(wifi.copy(id = "2", kind = LinkKind.CELLULAR, gateway = null), null, 121.0))
        val s = m.judge(121.1, 121.1)
        assertEquals("Taking measurements", s.title)
        assertTrue(s.stats.isEmpty())
        assertEquals(listOf(121.0 to "Cellular"), s.changes)
        // The graph keeps what the old Link measured.
        assertTrue(s.points(s.plan.items[0].probe, 60.0, 1.0).isNotEmpty())
    }

    @Test fun `offline, and an adapter that isn't connected`() {
        val m = started()
        m.setLink(null, null, 104.0)
        assertEquals("No network connection", m.judge(105.0, 105.0).title)
        m.setLink(null, "Ethernet", 105.0)
        assertEquals("Ethernet not connected", m.judge(106.0, 106.0).title)
    }

    @Test fun `a Pause records nothing and is no loss`() {
        val m = started()
        m.run(103, 110)
        m.pause(111.0)
        m.commit(m.plan.items[0].probe, 111.5, 112.0, wifi.key, Outcome.Failure)
        assertEquals("Taking measurements", m.judge(112.0, 112.0).title)
        m.resume(200.0)
        val s = m.run(202, 206)
        assertEquals(0.0, s.stats.getValue(s.plan.items[0].probe).loss, 0.0)
        assertTrue(s.points(s.plan.items[0].probe, 120.0, 1.0).any { it.paused })
    }

    @Test fun `a changed target drops only its own results`() {
        val m = started()
        m.run(103, 110)
        m.setPlan(plan("other.example"))
        val s = m.judge(110.6, 110.6)
        assertEquals("other.example", s.target.name)
        assertTrue(s.reading.rows.all { it.stats == null })
        assertNotNull(s.judged[Role.GATEWAY])
    }

    @Test fun `graph runs break at a gap and the end trails the clock`() {
        val results = listOf(0.0, 1.0, 2.0, 5.0, 6.0).map { ProbeResult(it, 10 + it) } + ProbeResult(7.0, null)
        val runs = Graph.runs(Graph.points(results, emptyList(), 8.0, 60.0, 1.0))
        assertEquals(listOf(3, 2), runs.map { it.size })
        assertEquals(1.5 to 11.5, ChartMotion.cut(runs[0], 1.5).last())
        assertEquals(emptyList<Any>(), ChartMotion.cut(runs[1], 4.0))
    }

    @Test fun `hop graphs join up sweep by sweep`() {
        val motion = HopMotion()
        motion.update(mapOf(1 to listOf(1.0, 2.0)), 0.0, 1.0, 3)
        motion.update(mapOf(1 to listOf(1.0, 2.0, 3.0)), 1.0, 1.0, 3)
        assertEquals(1.0, motion.lag(1.0), 1e-9)
        assertEquals(0.5, motion.lag(2.0), 1e-9)
        motion.update(mapOf(1 to listOf(2.0, 3.0, 4.0)), 2.0, 1.0, 3)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), motion.rtts[1])
        assertNull(HopMotion.added(mapOf(1 to List(9) { 9.0 }), mapOf(1 to List(9) { 1.0 })))
    }

    @Test fun `every shipped Theme reads, and a stranger's is refused or cleaned`() {
        val files = File(spec, "tokens/themes").listFiles()!!.map { it.readText() }
        val base = Theme.blinkengraphs(read("tokens/blinkengraphs.tokens.json"), read("tokens/blinkengraphs.light.tokens.json"))
        val catalog = ThemeCatalog.of(base, files)
        assertEquals(files.size + 1, catalog.themes.size)
        assertFalse(catalog.offered(true).any { it.id == "crt" })
        assertTrue(catalog.theme("hacker").style.monospace)
        assertEquals(0xff12151c.toInt(), base.colors(true).color("color.surface.background"))
        assertEquals(base.id, catalog.theme("gone").id)
        for (t in catalog.themes) for (dark in listOf(true, false)) assertNotNull(t.id, t.colors(dark).color("color.surface.accent"))
        assertThrows(Theme.Refused::class.java) { catalog.adding(files[0]) }
        assertThrows(Theme.Refused::class.java) { catalog.adding("{}") }
        val mine = """{"${'$'}extensions":{"app.blinkengraphs.theme":{"format":1,"id":"mine","name":"a\u202Eb\n c"}},"dark":{"color":{"loss":{"${'$'}value":"#010203"}}}}"""
        val (with, theme) = catalog.adding(mine)
        assertEquals("a b c", theme.name)
        assertEquals(0xff010203.toInt(), theme.colors(false).color("color.loss"))
        assertEquals(listOf("mine"), with.added.map { it.id })
        assertEquals(catalog.themes.size, with.without("mine").themes.size)
        assertThrows(Theme.Refused::class.java) { catalog.adding(mine.replace("\"mine\"", "\"../mine\"")) }
    }

    @Test fun `a redacted report hides addresses and names`() {
        val trace = Probe.of("trace://1.1.1.1")!!
        val rows = listOf(HopRow(1, "192.168.1.1", 5, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0), HopRow(2, "203.0.113.9", 5, 0.2, 9.0, 8.0, 9.0, 9.0, 12.0),
            HopRow(3, null, 5, 1.0, null, null, null, null, null), HopRow(4, null, 5, 1.0, null, null, null, null, null))
        val report = Report(Instant.EPOCH, listOf("app 1"), listOf(Finding.ALL_CLEAR), listOf("Address" to "2001:db8:1:2::3"),
            listOf(Report.Row(trace, ProbeStats(0.5, 10.0), null)), listOf(trace to rows), mapOf("203.0.113.9" to "home.example"), setOf("1.1.1.1"))
        val hidden = report.text(true)
        assertTrue(hidden, "203.0.113.x" in hidden && "home.example" !in hidden && "2001:db8::x" in hidden && "192.168.1.1" in hidden)
        assertTrue("hops 3–4 · no reply" in hidden)
        assertTrue("home.example (203.0.113.9)" in report.text(false))
    }
}
