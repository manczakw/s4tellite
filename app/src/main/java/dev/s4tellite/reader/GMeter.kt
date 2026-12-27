package dev.s4tellite.reader

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

internal data class MotionReading(
    val rightG: Float? = null,
    val forwardG: Float? = null,
    val peakG: Float? = null,
    val status: String = "Waiting"
)

private operator fun Vec3.minus(other: Vec3) = Vec3(x - other.x, y - other.y, z - other.z)
private fun Vec3.length() = sqrt(dot(this))
private fun Vec3.average(next: Vec3, n: Int) =
    Vec3(x + (next.x - x) / n, y + (next.y - y) / n, z + (next.z - z) / n)

// Device axes stay fixed to the phone. Learn the resting plane once, then project
// every 3D sample onto the mounted right and forward axes, independent of screen rotation.
internal class GMeter(private val rawAccelerometer: Boolean = false, private val holder: MountAxes? = null) {
    private companion object {
        const val G = 9.80665f
        const val STALE_NS = 500_000_000L
        const val ZERO_NS = 600_000_000L
        const val SMOOTH_NS = 70_000_000.0
        // Ignore transient tilts over 6°. A swivel cannot be detected here.
        const val RELEVEL_COSINE = 0.994522f
    }

    private var since = 0L
    private var lastEvent = -1L
    private var lastAccepted = -1L
    private var steadySince = 0L
    private var samples = 0
    private var baseline = Vec3(0f, 0f, 0f)
    private var vertical = Vec3(0f, 0f, 0f)
    private var axes: MountAxes? = null
    private var mismatch = false
    private var right = 0f
    private var forward = 0f
    private var peak = 0f

    fun zero(now: Long) {
        since = now
        lastAccepted = -1L
        samples = 0
        axes = null
        mismatch = false
        right = 0f
        forward = 0f
        peak = 0f
    }

    fun sample(at: Long, acceleration: Vec3, gravity: Vec3?) {
        if (at < since || at <= lastEvent || !acceleration.length().isFinite()) return
        val up = if (rawAccelerometer) acceleration else gravity ?: return
        val magnitude = up.length()
        if (!rawAccelerometer && (!magnitude.isFinite() || abs(magnitude - G) > 0.06f * G)) return
        lastEvent = at
        if (lastAccepted >= 0 && at - lastAccepted >= STALE_NS) zero(at)
        // Only a separate gravity sensor may trigger re-levelling during use.
        // On the raw fallback, sustained acceleration must never be treated as tilt.
        val calibratedUp = axes?.up
        if (!rawAccelerometer && calibratedUp != null) {
            val cosine = calibratedUp.dot(up) / magnitude
            // A bump must neither erase the peak nor extend the last good sample's lifetime.
            if (cosine < MountAxes.MIN_LEVEL_COSINE) zero(at)
            else if (cosine < RELEVEL_COSINE) return
        }
        val elapsed = at - lastAccepted
        lastAccepted = at
        val mount = axes
        if (mount == null) {
            mismatch = false
            if (abs(magnitude - G) > 0.06f * G || (!rawAccelerometer && acceleration.length() > 0.06f * G)) {
                samples = 0
                return
            }
            if (samples > 0 && ((acceleration - baseline).length() > 0.025f * G ||
                    (up - vertical).length() > 0.025f * G)) samples = 0
            if (samples == 0) steadySince = at
            samples++
            baseline = baseline.average(acceleration, samples)
            vertical = vertical.average(up, samples)
            if (samples >= 8 && at - steadySince >= ZERO_NS) {
                axes = if (holder == null) MountAxes.auto(vertical) else holder.levelled(vertical)
                mismatch = holder != null && axes == null
            }
            return
        }
        // Use event spacing so devices sampling at different rates have the same response.
        val delta = acceleration - baseline
        val alpha = (1.0 - exp(-elapsed / SMOOTH_NS)).toFloat()
        right += alpha * (delta.dot(mount.right) / G - right)
        forward += alpha * (delta.dot(mount.forward) / G - forward)
        peak = maxOf(peak, hypot(right, forward))
    }

    fun reading(now: Long): MotionReading = when {
        now - maxOf(lastAccepted, since) >= STALE_NS -> MotionReading(status = "Stale")
        mismatch -> MotionReading(status = "Check mount")
        axes == null -> MotionReading(status = "Hold still")
        else -> MotionReading(right, forward, peak, if (rawAccelerometer) "Live · accel" else "Live")
    }
}
