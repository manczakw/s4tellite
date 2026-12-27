package dev.s4tellite.reader

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

private const val REV = 0
private const val PRESSURE = 1
private const val ACCELERATION = 2
private const val EDGE = 0xff343941.toInt()

// Only the needle is bounded by the artwork. Keep the actual reading, even beyond the scale.
internal class TrackReadings(frame: PanelFrame?) {
    val car = frame?.takeUnless { it.demo }
    val rpm = car?.values?.get(Channel.RPM)
    val gear = car?.values?.get(Channel.GEAR_INDEX)?.takeIf { it > 0 }?.toString() ?: "—"
    val pressure = car?.boost
    val peak = car?.boostPeak?.takeIf { pressure != null && it >= HALF_BAR_DIGIT }
    val rpmFraction = rpm?.let { (it / 8000f).coerceIn(0f, 1f) }
    // Pressure counts are 1/32 kPa. The dial covers −1 to +1.5 bar relative to atmosphere.
    val pressureFraction = pressure?.let { ((it / 3200f + 1f) / 2.5f).coerceIn(0f, 1f) }
    val pressureLabel = car?.pressureLabel ?: "BOOST"
    val temperatures = listOf(car?.values?.get(Channel.OIL), car?.values?.get(Channel.COOLANT),
        car?.values?.get(Channel.ATF), car?.hotter)
}

internal class PhoneTrack(private val activity: SetupActivity, private val body: LinearLayout, mode: Int) {
    var mode = mode.coerceIn(REV, ACCELERATION)
        private set
    private val dial = TrackDial(activity)
    private val status = activity.phoneText("", 12, PHONE_MUTED)
    private val mmi = activity.phoneButton("") { activity.viewMmi() }
    private val metrics = listOf("RPM", "BOOST", "G-FORCE", "PEAK BOOST").map { Metric(it, 24) }
    private val temperatures = listOf("OIL", "COOLANT", "ATF", "CHARGE").map { Metric(it, 20) }
    private var readings = TrackReadings(null)
    private var motion = MotionPanel()

    init {
        body.phoneHeader("Track", "Audi S4  ·  3.0 TFSI", status)
        body.item(dial)
        body.item(activity.phoneSegments(listOf("RPM", "Boost", "G-force"), this.mode) { select(it) })
        body.item(activity.phoneBox(horizontal = true).apply {
            metrics.forEach { item(it.box, weight = 1f) }
        }, top = 7)
        body.item(View(activity).apply { setBackgroundColor(EDGE) }, top = 7, height = 1)
        body.item(activity.phoneBox(horizontal = true).apply {
            temperatures.forEachIndexed { index, metric ->
                metric.box.setOnClickListener { activity.temperature(index) }
                item(metric.box, weight = 1f)
            }
        }, top = 3)
        body.item(activity.phoneBox(horizontal = true).apply {
            item(mmi, weight = 1f)
            addView(View(activity), activity.dp(8), 1)
            item(activity.phoneButton(activity.getString(R.string.track_motion)) { activity.phoneTest() }.apply {
                contentDescription = activity.getString(R.string.motion_test)
            }, weight = 1f)
        }, top = 6)
        body.item(activity.phoneText(activity.getString(R.string.track_hint), 12, PHONE_MUTED).apply {
            gravity = Gravity.CENTER
        }, top = 9)
        select(this.mode)
        showCar()
        metrics[ACCELERATION].value(motion.trackLabel)
    }

    private fun select(index: Int) {
        mode = index
        metrics.forEachIndexed { i, metric ->
            metric.box.visibility = if (index == i) View.GONE else View.VISIBLE
        }
        dial.show(mode, readings, motion)
    }

    fun update(frame: PanelFrame?, motion: MotionPanel) {
        val changed = readings.car !== frame?.takeUnless { it.demo }
        if (changed) {
            readings = TrackReadings(frame)
            showCar()
        }
        if (this.motion != motion) {
            this.motion = motion
            metrics[ACCELERATION].value(motion.trackLabel)
        }
        if (changed || mode == ACCELERATION) dial.show(mode, readings, motion)
    }

    private fun showCar() {
        val car = readings.car
        val live = car != null && car.values.isNotEmpty()
        status.replace(activity.getString(R.string.track_link, car?.status ?: "Off"))
        status.setTextColor(if (live) PHONE_GREEN else PHONE_MUTED)
        mmi.replace(activity.getString(if (live) R.string.track_mirror else R.string.track_preview))
        mmi.contentDescription = activity.getString(if (live) R.string.mirror else R.string.preview)
        metrics[REV].value(readings.rpm?.toString() ?: "—")
        metrics[PRESSURE].title.replace(readings.pressureLabel)
        metrics[PRESSURE].value(readings.pressure.asBar())
        metrics[3].value(readings.peak.asBar())
        readings.temperatures.forEachIndexed { i, value -> temperatures[i].value(value?.let { "$it°C" } ?: "—") }
    }

    private fun TextView.replace(next: String) {
        if (text.toString() != next) text = next
    }

    private inner class Metric(name: String, size: Int) {
        val title = activity.phoneText(name, 11, PHONE_MUTED, true).apply { gravity = Gravity.CENTER }
        private val number = activity.phoneText("", size, bold = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(11, size, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        val box = activity.phoneBox().apply {
            minimumHeight = activity.dp(56)
            gravity = Gravity.CENTER
            item(title)
            item(number, top = 2, height = size + 5)
        }

        fun value(label: String) {
            if (number.text.toString() == label) return
            val units = label.indexOf(' ')
            number.text = if (!label.endsWith(" bar") && !label.endsWith(" g")) label
            else SpannableString(label).apply {
                setSpan(RelativeSizeSpan(.58f), units, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}

private class TrackDial(context: Context) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val pointer = Path().apply {
        moveTo(-4f, -151f)
        lineTo(4f, -151f)
        lineTo(0f, -78f)
        close()
    }
    private var mode = REV
    private var readings = TrackReadings(null)
    private var motion = MotionPanel()
    private var digits = "—"
    private var caption = "RPM"

    fun show(mode: Int, readings: TrackReadings, motion: MotionPanel) {
        this.mode = mode
        this.readings = readings
        this.motion = motion
        digits = when (mode) {
            REV -> readings.rpm?.toString() ?: "—"
            PRESSURE -> readings.pressure.asBar(unit = false)
            else -> motion.trackLabel
        }
        caption = when (mode) {
            REV -> "RPM"
            PRESSURE -> readings.pressureLabel + " · BAR"
            else -> "G-force"
        }
        val description = if (mode == ACCELERATION) "$caption $digits"
            else "$caption $digits, gear index ${readings.gear}"
        if (contentDescription != description) contentDescription = description
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, resolveSize(minOf(context.dp(300), width * 279 / 312), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val scale = height / 279f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        if (mode == ACCELERATION) compass(canvas) else dial(canvas)
        canvas.restore()
    }

    private fun stroke(color: Int = EDGE, thickness: Float = 1f) {
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = thickness
        pen.color = color
    }

    private fun Canvas.label(text: String, y: Float, size: Float, color: Int = PHONE_TEXT,
                             x: Float = 0f, maxWidth: Float = 180f) {
        pen.style = Paint.Style.FILL
        pen.typeface = if (size >= 14f) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        pen.color = color
        pen.textSize = size
        if (pen.measureText(text) > maxWidth) pen.textSize *= maxWidth / pen.measureText(text)
        drawText(text, x, y, pen)
    }

    private fun dial(c: Canvas) = with(c) {
        translate(0f, 16.5f)
        val rpm = mode == REV
        val fraction = if (rpm) readings.rpmFraction else readings.pressureFraction
        val marks = if (rpm) 80 else 50
        stroke()
        drawArc(-152f, -152f, 152f, 152f, 144f, 252f, false, pen)
        drawArc(-84f, -84f, 84f, 84f, 144f, 252f, false, pen)
        for (i in 0..marks) {
            val angle = 144f + 252f * i / marks
            val active = fraction != null && i < fraction * marks
            val color = when {
                rpm && i >= 60 -> PHONE_RED
                rpm && i >= 50 -> 0xffffd33d.toInt()
                !active -> EDGE
                !rpm && i < 20 -> PHONE_BLUE
                else -> PHONE_TEXT
            }
            if (i < marks) {
                stroke(color, if (active) 15f else 10f)
                drawArc(-139f, -139f, 139f, 139f, angle, 252f * .84f / marks, false, pen)
            }
            if (i % 2 != 0) continue
            val radians = Math.toRadians(angle.toDouble())
            val x = cos(radians).toFloat()
            val y = sin(radians).toFloat()
            val major = i % 10 == 0
            val inner = if (major) 117f else 123f
            stroke(if (major) PHONE_TEXT else PHONE_MUTED, 1.4f)
            drawLine(127f * x, 127f * y, inner * x, inner * y, pen)
            if (major) {
                val tick = if (rpm) (i / 10).toString() else PRESSURE_TICKS[i / 10]
                label(tick, 103f * y + 5f, 15f, if (rpm && i >= 60) PHONE_RED else PHONE_TEXT, 103f * x)
            }
        }
        if (fraction != null) {
            save()
            rotate(-126f + fraction * 252f)
            pen.style = Paint.Style.FILL
            pen.color = PHONE_RED
            drawPath(pointer, pen)
            restore()
        }
        label(digits, 1f, 49f, maxWidth = 147f)
        label(caption, 28f, 12f, PHONE_MUTED)
        stroke()
        drawCircle(0f, 63f, 20f, pen)
        label(readings.gear, 71f, 23f, maxWidth = 32f)
        label("GEAR INDEX", 103f, 11f, PHONE_MUTED)
    }

    private fun compass(c: Canvas) = with(c) {
        stroke()
        drawCircle(0f, 0f, 118f, pen)
        drawCircle(0f, 0f, 59f, pen)
        drawLine(-118f, 0f, 118f, 0f, pen)
        drawLine(0f, -118f, 0f, 118f, pen)
        stroke(PHONE_MUTED)
        repeat(36) {
            drawLine(0f, -117f, 0f, if (it % 3 == 0) -109f else -113f, pen)
            rotate(10f)
        }
        label("ACCEL", -125f, 11f, PHONE_MUTED)
        label("BRAKE", 134f, 11f, PHONE_MUTED)
        label("L", 4f, 11f, PHONE_MUTED, -130f)
        label("R", 4f, 11f, PHONE_MUTED, 130f)
        // Keep the label steady through small movements around zero, clear of the dot under braking.
        val dot = motion.dot(118)
        label(digits, if ((dot?.second ?: 0) < -16) -31f else 46f, 23f)
        drawCircle(0f, 0f, 3f, pen)
        dot?.let { (right, forward) ->
            val x = right.toFloat()
            val y = -forward.toFloat()
            stroke(PHONE_RED, 3f)
            drawLine(0f, 0f, x, y, pen)
            pen.style = Paint.Style.FILL
            drawCircle(x, y, 10f, pen)
            pen.color = PHONE_TEXT
            drawCircle(x, y, 4f, pen)
        }
    }

    private companion object {
        val PRESSURE_TICKS = listOf("-1", "-0.5", "0", "0.5", "1", "1.5")
    }
}
