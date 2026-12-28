package app.blinkengraphs

import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.blinkengraphs.core.Defaults
import app.blinkengraphs.core.Snapshot
import app.blinkengraphs.core.Role
import app.blinkengraphs.core.SpeedGrade
import app.blinkengraphs.core.SpeedMeter
import app.blinkengraphs.net.Blocking
import app.blinkengraphs.net.msSince
import app.blinkengraphs.net.quietly
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A download from Cloudflare and then an upload to it, run only when asked for (spec rules/speed-test.md). */
class SpeedTest(private val scope: CoroutineScope, private val defaults: Defaults) {
    enum class Direction { DOWN, UP }

    data class Result(
        val down: SpeedGrade, val up: Double?, val at: Double, val linkKey: String, val linkName: String,
        /** The router's median ping before the test and during it. */
        val router: Pair<Double, Double>?,
    )

    sealed interface State {
        data object Idle : State
        /** The rates so far; each null until there is one. */
        data class Running(val direction: Direction, val down: Double? = null, val up: Double? = null) : State
        data class Done(val result: Result) : State
        data class Failed(val why: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
    val isRunning get() = state is State.Running
    val megabytes = ((defaults.speed.downBytes + defaults.speed.upBytes) / 1_000_000).toInt()
    private var job: Job? = null

    /** [read] gives the live measurements, for the router's pings. [network] is where the checks go out. */
    fun start(network: Network?, read: () -> Snapshot) {
        if (isRunning) return
        val began = read()
        val link = began.link ?: return run { state = State.Failed("Not connected") }
        state = State.Running(Direction.DOWN)
        job = scope.launch {
            try {
                val (down, refusal) = measure(Direction.DOWN, network) { state = State.Running(Direction.DOWN, it) }
                // Upload's failure doesn't take the download's result with it.
                val up = if (down == null) null else measure(Direction.UP, network) { state = State.Running(Direction.UP, down, it) }.first
                val after = read()
                state = when {
                    after.link?.key != link.key -> State.Failed("The network changed during the test")
                    down == null -> State.Failed(refusal ?: "Nothing arrived")
                    else -> State.Done(Result(SpeedGrade(down, defaults.speed.hdMbps, defaults.speed.uhdMbps), up, after.now, link.key, link.name, router(after, began.now)))
                }
            } catch (e: CancellationException) { state = State.Idle; throw e }
        }
    }

    fun cancel() { job?.cancel() }

    private fun router(after: Snapshot, began: Double): Pair<Double, Double>? {
        val probe = after.plan.diagnostics.firstOrNull { it.first.role == Role.GATEWAY }?.second?.firstOrNull() ?: return null
        val pings = after.results[probe].orEmpty().filter { it.rttMs != null && it.at > began - 30 }
        fun median(during: Boolean) = pings.filter { (it.at >= began) == during }.map { it.rttMs!! }.sorted().let { if (it.size < 3) null else it[it.size / 2] }
        return (median(false) ?: return null) to (median(true) ?: return null)
    }

    /** One direction's rate, or why there is none. */
    private suspend fun measure(direction: Direction, network: Network?, progress: (Double?) -> Unit): Pair<Double?, String?> = coroutineScope {
        val limit = if (direction == Direction.DOWN) defaults.speed.downBytes else defaults.speed.upBytes
        val transfer = Transfer(direction, network)
        val meter = SpeedMeter(defaults.speed.rampS)
        val start = System.nanoTime()
        val work = List(AT_ONCE) { launch(Blocking) { transfer.run(limit) } }
        try {
            var elapsed = 0.0
            while (elapsed < defaults.speed.seconds && transfer.moved.get() < limit && transfer.refused == null) {
                delay(250)
                elapsed = msSince(start) / 1000
                meter.add(elapsed, transfer.moved.get())
                progress(meter.mbps)
            }
        } finally { transfer.stop(); work.forEach { it.cancel() } }
        transfer.refused?.let { null to it } ?: (meter.mbps to null)
    }

    /** One request after another, on a few connections at once. */
    private inner class Transfer(private val direction: Direction, private val network: Network?) {
        val moved = AtomicLong()
        @Volatile var refused: String? = null
        @Volatile private var stopped = false
        private val open = ConcurrentHashMap.newKeySet<HttpURLConnection>()

        fun stop() { stopped = true; open.forEach { quietly { it.disconnect() } } }

        fun run(limit: Long) {
            val buffer = ByteArray(65_536)
            while (!stopped && refused == null && moved.get() < limit) {
                val url = URL(if (direction == Direction.DOWN) defaults.speed.downUrl else defaults.speed.upUrl)
                val c = (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
                open += c
                try {
                    c.connectTimeout = TIMEOUT_MS
                    c.readTimeout = TIMEOUT_MS
                    c.useCaches = false
                    c.setRequestProperty("User-Agent", "blinkengraphs")
                    if (direction == Direction.UP) {
                        c.doOutput = true
                        c.requestMethod = "POST"
                        c.setRequestProperty("Content-Type", "application/octet-stream")
                        c.setFixedLengthStreamingMode(UPLOAD_BYTES)
                        // All zeros: nothing of the person's is sent.
                        c.outputStream.use { out ->
                            var left = UPLOAD_BYTES
                            while (left > 0 && !stopped) { val n = minOf(left, buffer.size); out.write(buffer, 0, n); left -= n; moved.addAndGet(n.toLong()) }
                        }
                    }
                    if (c.responseCode != 200) {
                        refused = if (c.responseCode == 429) "Cloudflare asks to wait before another test" else "Cloudflare refused the test (${c.responseCode})"
                        return
                    }
                    c.inputStream.use { input ->
                        while (!stopped) { val n = input.read(buffer); if (n < 0) break; if (direction == Direction.DOWN) moved.addAndGet(n.toLong()) }
                    }
                } catch (_: Exception) {
                    if (!stopped && moved.get() == 0L) refused = "speed.cloudflare.com can't be reached"
                    return
                } finally { open -= c; quietly { c.disconnect() } }
            }
        }
    }

    private companion object {
        const val AT_ONCE = 4
        const val TIMEOUT_MS = 8000
        const val UPLOAD_BYTES = 10_000_000
    }
}
