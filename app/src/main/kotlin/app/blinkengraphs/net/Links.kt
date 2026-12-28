package app.blinkengraphs.net

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.HandlerThread
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.core.Link
import app.blinkengraphs.core.LinkKind
import java.net.Inet4Address
import java.net.Inet6Address

/** A Link and the OS's handle on it. */
data class Route(
    val link: Link,
    /** What to hold a socket to; null leaves it to the OS, as other apps' traffic is. */
    val network: Network?,
    /** Under a VPN, the network that carries it: its Gateway is the one to ask. */
    val carrier: Network? = null,
)

/** Watches the networks the device is on. */
class LinkWatcher(context: Context, private val changed: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val packages = context.packageManager
    private data class Seen(val capabilities: NetworkCapabilities? = null, val properties: LinkProperties? = null)

    private val seen = LinkedHashMap<Network, Seen>()
    private var default: Network? = null
    private var asked: Callback? = null
    private var thread: HandlerThread? = null
    private val callbacks = mutableListOf<Callback>()

    /** The first report has come: before it nothing says there is no network. */
    @Volatile var reported = false
        private set

    private open inner class Callback : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = update { seen[network] = (seen[network] ?: Seen()).copy(capabilities = networkCapabilities) }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = update { seen[network] = (seen[network] ?: Seen()).copy(properties = linkProperties) }
        override fun onLost(network: Network) = update { seen -= network }
    }

    private inner class DefaultCallback : Callback() {
        override fun onAvailable(network: Network) = update { default = network }
        override fun onLost(network: Network) = update { if (default == network) default = null; seen -= network }
    }

    private fun update(change: () -> Unit) {
        synchronized(this) { change() }
        reported = true
        changed()
    }

    fun start() {
        val thread = HandlerThread("links").also { it.start(); thread = it }
        val handler = Handler(thread.looper)
        callbacks += DefaultCallback().also { manager.registerDefaultNetworkCallback(it, handler) }
        callbacks += Callback().also {
            manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), it, handler)
        }
        // With no network at all, no callback comes.
        handler.postDelayed({ if (!reported) update {} }, 500)
    }

    fun stop() {
        (callbacks + listOfNotNull(asked)).forEach { quietly { manager.unregisterNetworkCallback(it) } }
        callbacks.clear()
        asked = null
        thread?.quitSafely()
        thread = null
        synchronized(this) { seen.clear(); default = null; reported = false }
    }

    /** Android leaves mobile data down while Wi-Fi is up, unless an app asks for it. */
    fun want(kind: String) {
        asked?.let { quietly { manager.unregisterNetworkCallback(it) } }
        asked = null
        val looper = thread?.looper ?: return
        if (kind != LinkKind.CELLULAR.label) return
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR).build()
        asked = Callback().also { manager.requestNetwork(request, it, Handler(looper)) }
    }

    /** The connections this device can have, for the person to pick from. */
    val kinds: List<LinkKind>
        get() = listOfNotNull(
            LinkKind.WIFI,
            LinkKind.CELLULAR.takeIf { packages.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA) || packages.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) },
            LinkKind.ETHERNET.takeIf { packages.hasSystemFeature(PackageManager.FEATURE_ETHERNET) || synchronized(this) { seen.values.any { kind(it.capabilities) == LinkKind.ETHERNET } } },
        )

    /** Where a Probe set to [via] goes out: the default route for `auto`. Null when that isn't connected. */
    fun route(via: String): Route? = synchronized(this) {
        if (via != app.blinkengraphs.core.Probe.AUTO) {
            val (network, it) = seen.entries.firstOrNull { !isVpn(it.value) && kind(it.value.capabilities).label == via } ?: return null
            return Route(link(network, it, it) ?: return null, network)
        }
        val network = default ?: return null
        val own = seen[network] ?: return null
        if (!isVpn(own)) return Route(link(network, own, own) ?: return null, null)
        val carrier = seen.entries.filter { !isVpn(it.value) }.minByOrNull { kind(it.value.capabilities) != LinkKind.WIFI && kind(it.value.capabilities) != LinkKind.ETHERNET }
        Route(link(network, own, carrier?.value) ?: return null, null, carrier?.key)
    }

    /** Which Wi-Fi network, where the OS lets the app know. */
    val wifiName: String?
        get() = synchronized(this) { seen.values.toList() }.firstNotNullOfOrNull { (it.capabilities?.transportInfo as? android.net.wifi.WifiInfo)?.ssid }
            ?.takeIf { it != "<unknown ssid>" }?.removeSurrounding("\"")

    private fun isVpn(s: Seen) = s.capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    private fun kind(c: NetworkCapabilities?): LinkKind = when {
        c == null -> LinkKind.OTHER
        c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> LinkKind.VPN
        c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> LinkKind.WIFI
        c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> LinkKind.ETHERNET
        c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> LinkKind.CELLULAR
        else -> LinkKind.OTHER
    }

    private fun link(network: Network, own: Seen, carrier: Seen?): Link? {
        val c = own.capabilities ?: return null
        val p = own.properties ?: return null
        val kind = if (carrier == null) LinkKind.VPN else kind(carrier.capabilities)
        val addresses = p.linkAddresses.map { it.address }.filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }
        fun routed(v6: Boolean) = p.routes.any { it.isDefaultRoute && (it.destination.address is Inet6Address) == v6 }
        // A mobile network has no router to ask: the address there is made up by the modem.
        val gateway = if (kind == LinkKind.CELLULAR) null else (carrier?.properties ?: p).routes.firstNotNullOfOrNull { r ->
            r.gateway.takeIf { r.isDefaultRoute && it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress
        }
        return Link(
            id = network.toString(), kind = kind, gateway = gateway,
            ipv4 = addresses.any { it is Inet4Address } && routed(false), ipv6 = addresses.any { it is Inet6Address } && routed(true),
            vpn = isVpn(own), captivePortal = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            addresses = addresses.mapNotNull { a -> a.hostAddress?.substringBefore('%')?.let(IpAddress::canonical) },
        )
    }
}
