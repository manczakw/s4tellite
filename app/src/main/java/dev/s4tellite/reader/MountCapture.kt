package dev.s4tellite.reader

import kotlin.math.cos

// Keep both poses in one uninterrupted game rotation frame. Its yaw can drift over time.
internal class MountCapture(private var since: Long) {
    private companion object {
        const val STALE_NS = 250_000_000L
        const val STILL_NS = 600_000_000L
        const val TIMEOUT_NS = 30_000_000_000L
        val stillTrace = 1 + 2 * cos(Math.toRadians(2.0))
    }

    private val anchor = FloatArray(9)
    private val latest = FloatArray(9)
    private var first = 0L
    private var last = -1L
    private var forward: Vec3? = null
    val inHolderStep get() = forward != null
    var restarted = false
        private set

    private fun expire(now: Long) {
        if (inHolderStep && (now - since >= TIMEOUT_NS || now - last >= STALE_NS)) {
            forward = null
            restarted = true
            since = now
            last = -1L
        }
    }

    fun sample(at: Long, matrix: FloatArray) {
        if (at < since || at <= last || matrix.size != 9) return
        expire(at)
        // trace(anchorᵀ × current) = 1 + 2 cos(angle). Compare with the window
        // start so even a sequence of small rotations prevents a capture.
        val trace = matrix.indices.sumOf { (matrix[it] * anchor[it]).toDouble() }
        if (last < 0 || at - last >= STALE_NS || !trace.isFinite() || trace < stillTrace) {
            matrix.copyInto(anchor)
            first = at
        }
        matrix.copyInto(latest)
        last = at
    }

    fun ready(now: Long): Boolean {
        expire(now)
        if (last < 0 || now - last !in 0 until STALE_NS || last - first < STILL_NS) return false
        val heading = forward ?: return MountAxes.heading(latest) != null
        return MountAxes.fromPose(heading, latest) != null
    }

    fun capture(now: Long): MountAxes? {
        if (!ready(now)) return null
        forward?.let { return MountAxes.fromPose(it, latest) }
        forward = MountAxes.heading(latest)
        restarted = false
        since = now
        first = now
        return null
    }
}
