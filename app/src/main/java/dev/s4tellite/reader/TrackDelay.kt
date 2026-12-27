package dev.s4tellite.reader

// The worker timestamps each decoded reply before posting it to the UI thread.
// The second interval ends at unlockCanvasAndPost. The head unit presents it later.
internal class TrackDelay {
    private class Timing {
        private var samples = 0
        private var total = 0L
        private var max = 0L

        fun add(ms: Long) {
            samples++
            total += ms
            max = maxOf(max, ms)
        }

        fun text() = if (samples > 0) "${total / samples} ms mean · $max ms max · n=$samples" else null
    }

    private val request = Timing()
    private val post = Timing()
    private var previous: Int? = null
    private var pendingAt: Long? = null
    private var replaced = 0

    fun reset() {
        previous = null
        pendingAt = null
    }

    fun received(rpm: Int?, now: Long, elapsed: Long) {
        if (rpm == null) return reset()
        if (elapsed > 0) request.add(elapsed)
        if (previous == rpm) return
        if (pendingAt != null) replaced++
        previous = rpm
        pendingAt = now
    }

    fun posted(rpm: Int?, now: Long) {
        val start = pendingAt ?: return
        if (rpm != previous || now < start) return
        post.add(now - start)
        pendingAt = null
    }

    fun text(): String? {
        val read = request.text()
        val frame = post.text()
        if (read == null && frame == null) return null
        return buildString {
            read?.let { appendLine("Track RPM request to reply · $it") }
            append("Track RPM reply to surface · ${frame ?: "no matched post"} · $replaced superseded")
        }
    }
}
