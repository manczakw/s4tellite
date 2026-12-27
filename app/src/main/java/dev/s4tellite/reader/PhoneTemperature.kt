package dev.s4tellite.reader

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import kotlin.math.ceil
import kotlin.math.floor

internal fun Int?.celsius() = this?.let { "$it °C" } ?: "—"

internal enum class PhoneTemperature(
    val label: String, val icon: PhoneIcon, val color: Int, val hint: String, private val channel: Channel?
) {
    OIL("OIL", PhoneIcon.OIL, PHONE_RED, "The ECU estimate can differ from the Audi cluster.", Channel.OIL),
    COOLANT("COOLANT", PhoneIcon.COOLANT, PHONE_BLUE, "Engine coolant.", Channel.COOLANT),
    ATF("ATF", PhoneIcon.ATF, 0xfff8bc6f.toInt(), "Transmission fluid source unverified.", Channel.ATF),
    AIR("CHARGE AIR", PhoneIcon.AIR, 0xff88dfcc.toInt(), "Hotter bank from each complete pair of readings.", null);

    fun current(frame: PanelFrame?): Int? = when {
        frame == null || frame.demo -> null
        channel == null -> frame.hotter
        else -> frame.values[channel]
    }

    fun peak(frame: PanelFrame?): Int? = when {
        current(frame) == null -> null
        channel == null -> frame?.hotterPeak
        else -> frame?.peaks?.get(channel)
    }

    // Missing values break the line. Never join separate bank replies.
    fun history(frame: PanelFrame): List<Pair<Int, Int?>> {
        if (frame.demo) return emptyList()
        if (this == AIR) return frame.coolers.map {
            it.seconds to if (it.bank1 == null || it.bank2 == null) null else maxOf(it.bank1, it.bank2)
        }
        return frame.history.map { it.seconds to when (this) {
            OIL -> it.oil
            COOLANT -> it.coolant
            ATF -> it.atf
            AIR -> error("Handled above")
        } }
    }
}

internal fun showTemperature(activity: SetupActivity, type: PhoneTemperature, closed: () -> Unit): (PanelFrame?) -> Unit {
    val reading = activity.phoneText("", 17, bold = true).apply { gravity = Gravity.CENTER }
    val chart = TemperatureChart(activity).also { it.type = type }
    val note = activity.phoneText("", 14, PHONE_MUTED)
    val content = activity.phoneBox().apply {
        val edge = activity.dp(20)
        setPadding(edge, edge, edge, edge)
        item(reading)
        item(chart, top = 14, height = 172)
        item(note, top = 12)
    }
    AlertDialog.Builder(activity).setTitle(type.label).setView(content)
        .setPositiveButton(android.R.string.ok, null)
        .setOnDismissListener { closed() }.show()
    return { frame ->
        val value = type.current(frame)
        val message = activity.getString(R.string.phone_temp_summary, value.celsius(), type.peak(frame).celsius())
        if (reading.text != message) reading.text = message
        chart.update(frame)
        val detail = when {
            value == null -> activity.getString(R.string.phone_no_data)
            chart.visibility == View.GONE -> activity.getString(R.string.phone_no_history)
            else -> type.hint
        }
        if (note.text != detail) note.text = detail
    }
}

private class TemperatureChart(context: Context) : View(context) {
    lateinit var type: PhoneTemperature
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.dp(12).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private var points = emptyList<Pair<Int, Int?>>()
    private var start = 0
    private var end = 0
    private var low = 0
    private var high = 0

    fun update(frame: PanelFrame?) {
        if (frame == null || type.current(frame) == null) {
            visibility = GONE
            points = emptyList()
            return
        }
        if (isShown && end == frame.seconds && points.isNotEmpty()) return
        points = type.history(frame)
        val values = points.mapNotNull { it.second }
        visibility = if (values.isEmpty()) GONE else VISIBLE
        if (values.isEmpty()) return
        start = points.first().first
        end = frame.seconds
        low = floor(values.min() / 10.0).toInt() * 10
        high = maxOf(low + 10, ceil(values.max() / 10.0).toInt() * 10)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) return
        val left = pen.textSize * 3.2f
        val bottom = height - pen.textSize * 2.1f
        val span = maxOf(1, end - start)
        fun y(value: Int) = bottom - (bottom - pen.textSize) * (value - low) / (high - low)
        for (degree in listOf(low, (high + low) / 2, high)) {
            pen.color = PHONE_MUTED
            canvas.drawText("$degree°", 0f, y(degree) + pen.textSize / 3, pen)
            pen.color = 0xff434750.toInt()
            pen.strokeWidth = context.dp(1).toFloat()
            canvas.drawLine(left, y(degree), width.toFloat(), y(degree), pen)
        }
        pen.color = PHONE_MUTED
        canvas.drawText(if (span < 120) "−$span s" else "−" + span / 60 + " min", left, height - 4f, pen)
        canvas.drawText("Now", width - pen.measureText("Now"), height - 4f, pen)
        pen.color = type.color
        pen.strokeWidth = context.dp(2).toFloat()
        var last: Float? = null
        var px = left
        for ((time, value) in points) {
            val x = left + (width - left - pen.strokeWidth * 2) * (time - start) / span
            val v = value?.let(::y)
            if (v != null) {
                if (last == null) canvas.drawPoint(x, v, pen) else canvas.drawLine(px, last, x, v, pen)
            }
            last = v
            px = x
        }
        last?.let { canvas.drawCircle(px, it, pen.strokeWidth, pen) }
    }
}
