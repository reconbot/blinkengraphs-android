package app.blinkengraphs.core

import java.util.Locale

/** How a download rate is graded and written (spec rules/speed-test.md). */
data class SpeedGrade(val mbps: Double, private val hd: Double, private val uhd: Double) {
    val isSlow: Boolean get() = mbps < hd
    val grade: String get() = if (isSlow) "Too slow for HD video" else if (mbps < uhd) "Enough for HD video, not for 4K" else "Enough for 4K video"
    val text: String get() = text(mbps)

    companion object {
        fun text(mbps: Double) = if (mbps < 10) String.format(Locale.ROOT, "%.1f Mbps", Math.round(mbps * 10) / 10.0) else "${Math.round(mbps)} Mbps"
    }
}

/** Turns bytes moved so far into a rate, leaving out the start, when TCP is still speeding up. */
class SpeedMeter(private val rampS: Double) {
    private val samples = mutableListOf(0.0 to 0L)

    /** [t] is seconds since the test began. */
    fun add(t: Double, bytes: Long) { samples += t to bytes }

    val mbps: Double?
        get() {
            val (end, total) = samples.last()
            if (total <= 0 || end <= 0) return null
            val (start, before) = samples.last { it.first <= minOf(rampS, end / 3) }
            return if (end > start) (total - before) * 8 / 1e6 / (end - start) else null
        }
}
