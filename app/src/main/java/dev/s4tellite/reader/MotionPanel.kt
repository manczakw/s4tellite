package dev.s4tellite.reader

import android.content.Context
import androidx.lifecycle.LiveData
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val TRACK_DIAL_RADIUS = 43

internal data class MotionPanel(
    val motion: MotionReading = MotionReading(),
    val phone: PhoneVitals = PhoneVitals(),
    val projecting: Boolean? = null,
    val vgate: String = "Off"
) {
    val totalG: Float? get() = if (motion.rightG != null && motion.forwardG != null)
        hypot(motion.rightG, motion.forwardG) else null
    val projection get() = when (projecting) {
        true -> "Connected"
        false -> "Disconnected"
        null -> "—"
    }
    val battery get() = phone.percent?.let { "$it%" } ?: "—"
    val temperature get() = phone.batteryC?.let { String.format(Locale.ROOT, "%.1f°C", it) } ?: "—"
    val trackLabel get() = totalG?.asG() ?: motion.status

    fun dot(radius: Int): Pair<Int, Int>? {
        val g = totalG ?: return null
        val pixels = radius / maxOf(1f, g)
        return (checkNotNull(motion.rightG) * pixels).roundToInt() to
            (checkNotNull(motion.forwardG) * pixels).roundToInt()
    }

    // A subpixel movement or a new hidden peak does not change the Track dashboard.
    fun sameTrackDial(other: MotionPanel) = dot(TRACK_DIAL_RADIUS) == other.dot(TRACK_DIAL_RADIUS) &&
        trackLabel == other.trackLabel

    // Track keeps the car's own values, freshness and status even when a phone sample expires.
    fun applyTo(panel: Panel, car: PanelFrame): PanelFrame =
        if (panel.usesMotion && !car.demo) car.copy(instruments = this) else car
}

internal fun Float?.asG() = this?.let {
    String.format(Locale.ROOT, "%.2f g", it)
} ?: "—"

// Both displays see the same zero and peak. Only active live panels own a subscription.
// Access, LiveData delivery and the Android sensor callbacks all run on the main thread.
internal class MotionSource private constructor(app: Context) : LiveData<MotionPanel>(MotionPanel()) {
    companion object {
        private var shared: MotionSource? = null
        fun get(context: Context) = shared ?: MotionSource(context.applicationContext).also { shared = it }
    }

    val snapshot get() = checkNotNull(value)
    private val saved = app.getSharedPreferences("motionMount", Context.MODE_PRIVATE)
    private fun axis(key: String) = Vec3(saved.getFloat(key + "X", 0f), saved.getFloat(key + "Y", 0f),
        saved.getFloat(key + "Z", 0f))
    private var holder = MountAxes.restore(axis("right"), axis("forward"))
    val hasHolder get() = holder != null
    private val acceleration = MotionSensors(app) { value = MotionPanel(it) }

    override fun onActive() {
        acceleration.start(holder)
    }

    override fun onInactive() {
        acceleration.stop()
        value = MotionPanel()
    }

    fun zero() = acceleration.zero()

    // Store only the holder geometry in device coordinates. Never save a heading or samples.
    fun setAlignment(next: MountAxes?) {
        val edit = saved.edit().clear()
        fun put(key: String, axis: Vec3) {
            edit.putFloat(key + "X", axis.x).putFloat(key + "Y", axis.y).putFloat(key + "Z", axis.z)
        }
        if (next != null) {
            put("right", next.right)
            put("forward", next.forward)
        }
        edit.apply()
        holder = next
        acceleration.align(next)
    }
}
