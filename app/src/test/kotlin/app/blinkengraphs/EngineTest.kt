package app.blinkengraphs

import android.net.Network
import androidx.test.core.app.ApplicationProvider
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.HopResult
import app.blinkengraphs.core.IpVersion
import app.blinkengraphs.core.Link
import app.blinkengraphs.core.LinkKind
import app.blinkengraphs.core.NotSent
import app.blinkengraphs.core.Outcome
import app.blinkengraphs.core.Probe
import app.blinkengraphs.core.ProbeDetails
import app.blinkengraphs.core.PublicAddressReading
import app.blinkengraphs.core.Role
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.TargetOptions
import app.blinkengraphs.core.TargetPlan
import app.blinkengraphs.net.Route
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EngineTest {
    /** A network where the hosts in [silent] never answer. */
    private class FakeWire(val silent: Set<String> = emptySet()) : Wire {
        val sent: MutableSet<String> = ConcurrentHashMap.newKeySet()
        override suspend fun probe(probe: Probe, address: String, network: Network?, timeoutMs: Int, role: Role?): Outcome {
            sent += address
            return if (address in silent) Outcome.Failure else Outcome.Success(10.0, if (role == Role.CAPTIVE_PORTAL) ProbeDetails(204, 0) else null)
        }
        override suspend fun systemDns(network: Network?, timeoutMs: Int) = Outcome.Success(12.0)
        override suspend fun sweep(address: String, ttls: IntRange, network: Network?, timeoutMs: Int) =
            listOf(HopResult(1, "192.168.1.1", 2.0, false), HopResult(2, address, 10.0, true)).filter { it.ttl in ttls }
        override suspend fun resolve(name: String, version: IpVersion?, network: Network?) = if (version == IpVersion.IP6) null else "192.0.2.10"
        override suspend fun reverse(address: String) = if (address == "192.168.1.1") "router.lan" else null
        override suspend fun publicAddress(version: IpVersion, network: Network?) = PublicAddressReading(PublicAddressReading.State.AGREE, "203.0.113.7", asn = "64500")
    }

    private val defaults = AppModel(ApplicationProvider.getApplicationContext(), live = false).defaults
    private val wifi = Link("1", LinkKind.WIFI, "192.168.1.1", ipv4 = true)

    private fun watch(target: String, wire: Wire = FakeWire(), link: () -> Link? = { wifi }, lanAllowed: Boolean = true, until: (Snapshot) -> Boolean): Pair<Engine, Snapshot> {
        val plan = TargetPlan(ChosenTarget.of(target, defaults.presets)!!, TargetOptions(), defaults)
        val engine = Engine(defaults, wire, plan, { link()?.let { Route(it, null) } }, { lanAllowed })
        engine.start()
        try { return engine to runBlocking { withTimeout(20_000) { engine.snapshot.first(until) } } } finally { engine.stop() }
    }

    private fun Snapshot.gatewayRefusal() = notSent.entries.firstOrNull { it.key.isGateway }?.value

    @Test fun `a target that answers is measured, traced and named`() {
        val wire = FakeWire()
        val (engine, s) = watch("shop.example.com", wire) { s -> s.stats.any { it.key.host == "shop.example.com" && it.value.rttMs != null } && s.hops.isNotEmpty() && s.public.isNotEmpty() }
        assertEquals(10.0, s.stats.entries.first { it.key.host == "shop.example.com" && it.value.rttMs != null }.value.rttMs!!, 0.01)
        assertTrue("the name's address is probed, not the name", "192.0.2.10" in wire.sent)
        assertTrue("the router is probed at its address", "192.168.1.1" in wire.sent)
        assertEquals(setOf("192.0.2.10"), engine.addresses.value)
        assertEquals("router.lan", runBlocking { withTimeout(5_000) { engine.names.first { it.isNotEmpty() } } }["192.168.1.1"])
    }

    @Test fun `IPv6 isn't sent on a network without it`() {
        val wire = FakeWire()
        // By address: a name has no IPv6 address to refuse where the system's resolver leaves it out.
        val (_, s) = watch("1.1.1.1", wire) { s -> s.notSent.any { it.key.family == IpVersion.IP6 } && s.stats.any { it.value.rttMs != null } }
        assertTrue(s.notSent.filter { it.key.family == IpVersion.IP6 }.values.all { it == NotSent.UNREACHABLE })
        assertFalse(wire.sent.any { ':' in it })
    }

    @Test fun `silence from the router without the permission is no loss`() {
        val (_, s) = watch("Cloudflare", FakeWire(setOf("192.168.1.1")), lanAllowed = false) { it.gatewayRefusal() != null }
        assertEquals(NotSent.DENIED, s.gatewayRefusal())
        assertNull(s.stats.entries.firstOrNull { it.key.isGateway }?.value?.takeIf { it.loss > 0 })
    }

    @Test fun `nothing is sent without a network`() {
        val wire = FakeWire()
        val (engine, s) = watch("Cloudflare", wire, link = { null }) { it.link == null }
        assertNull(s.link)
        Thread.sleep(1500)
        assertTrue(wire.sent.isEmpty())
        assertNull(engine.snapshot.value.link)
    }
}
