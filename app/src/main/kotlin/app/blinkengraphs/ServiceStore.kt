package app.blinkengraphs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.blinkengraphs.core.ChosenTarget
import app.blinkengraphs.core.IpAddress
import app.blinkengraphs.lookups.LookupLog
import app.blinkengraphs.lookups.ServicePort
import app.blinkengraphs.lookups.ServiceSweep
import app.blinkengraphs.net.ServiceSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The services found on one target, looked for only when asked. */
class ServiceStore(private val scope: CoroutineScope, private val lanAllowed: () -> Boolean) {
    /** What was swept, with its target. */
    var found by mutableStateOf<Pair<ChosenTarget, ServiceSweep>?>(null)
    var isRunning by mutableStateOf(false)
        private set
    private var job: Job? = null

    /** The sweep, if it was of [target]. */
    fun sweep(target: ChosenTarget) = found?.takeIf { it.first == target }?.second

    /** [address] is where to connect: the target's host, or the router's own address. */
    fun start(target: ChosenTarget, address: String): Job {
        job?.cancel()
        val ports = ServicePort.list(target.port)
        found = target to ServiceSweep(ports.size)
        isRunning = true
        return scope.launch(LookupLog.about(TargetView.SERVICES.label, target.host)) {
            val gate = Semaphore(AT_ONCE)
            for (port in ports) launch {
                gate.withPermit {
                    val reading = ServiceSockets.read(port, address) { !lanAllowed() && (target.isLocal || IpAddress.isPrivate(address)) }
                    found = found?.let { (t, s) -> t to s.copy(readings = s.readings + (port.port to reading)) }
                }
            }
        }.also { job = it; it.invokeOnCompletion { _ -> scope.launch { if (job === it) isRunning = false } } }
    }

    fun stop() { job?.cancel(); isRunning = false; found = null }

    companion object {
        const val ALLOW_LAN = "Allow the local network in Android's settings for this app."

        /** Few enough that a home router keeps up. */
        private const val AT_ONCE = 10
    }
}
