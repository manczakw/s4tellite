package dev.s4tellite.reader

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.PathShape
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.PathParser
import kotlin.math.roundToInt

internal const val PHONE_BG = 0xff0c0e11.toInt()
internal const val PHONE_CARD = 0xff181b20.toInt()
internal const val PHONE_TEXT = 0xfff9fafc.toInt()
internal const val PHONE_MUTED = 0xffadb4bf.toInt()
internal const val PHONE_RED = 0xffff5166.toInt()
internal const val PHONE_BLUE = 0xff94d0ff.toInt()
internal const val PHONE_GREEN = 0xff6fe1ae.toInt()
internal const val PHONE_LINE = 0xff2a2d33.toInt()

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.phoneSurface(color: Int, radius: Int = 16) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
}

internal fun Context.phoneText(label: CharSequence, size: Int = 14, color: Int = PHONE_TEXT, bold: Boolean = false) =
    TextView(this).apply {
        text = label
        textSize = size.toFloat()
        includeFontPadding = false
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

internal fun Context.phoneButton(label: CharSequence, primary: Boolean = false, click: () -> Unit) =
    phoneText(label, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(9), dp(8), dp(9), dp(8))
        background = RippleDrawable(ColorStateList.valueOf(0x33ffffff),
            phoneSurface(if (primary) 0xffd81a36.toInt() else 0xff21242a.toInt(), 13), null)
        setOnClickListener { click() }
    }

internal fun Context.phoneBox(horizontal: Boolean = false, card: Boolean = false) = LinearLayout(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    if (card) background = phoneSurface(PHONE_CARD)
}

internal fun LinearLayout.item(view: View, top: Int = 0, height: Int = WRAP_CONTENT, weight: Float = 0f) {
    val width = when {
        orientation == LinearLayout.VERTICAL -> MATCH_PARENT
        weight > 0 -> 0
        else -> WRAP_CONTENT
    }
    addView(view, LinearLayout.LayoutParams(width, if (height > 0) context.dp(height) else height, weight).apply {
        topMargin = context.dp(top)
    })
}

internal fun LinearLayout.phoneHeader(title: String, subtitle: String, end: View? = null) {
    item(context.phoneBox(horizontal = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(54)
        item(context.phoneBox().apply {
            item(context.phoneText(title, 28, bold = true).apply {
                letterSpacing = -.035f
                isAccessibilityHeading = true
            })
            item(context.phoneText(subtitle, 12, PHONE_MUTED), top = 3)
        }, weight = 1f)
        if (end != null) item(end)
    })
}

internal fun Context.phoneSegments(labels: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
    val row = phoneBox(horizontal = true, card = true)
    row.setPadding(dp(3), dp(3), dp(3), dp(3))
    fun mark(index: Int) {
        for (i in labels.indices) {
            val label = row.getChildAt(i) as TextView
            label.isSelected = i == index
            label.background = if (label.isSelected) phoneSurface(0xff343941.toInt(), 11) else null
            label.setTextColor(if (label.isSelected) PHONE_TEXT else PHONE_MUTED)
        }
    }
    labels.forEachIndexed { i, label ->
        row.item(phoneText(label, 13, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(44)
            setOnClickListener { mark(i); onSelect(i) }
        }, height = MATCH_PARENT, weight = 1f)
    }
    mark(selected)
    return row
}

internal enum class PhoneIcon(val path: String, val viewport: Float = 24f) {
    CAR("M4 10l2-6h12l2 6 2 2v7h-3v-2H5v2H2v-7ZM4 10h16M6 13h2m8 0h2"),
    TRACK("M3 18a10.5 10.5 0 1 1 18 0ZM12 14l5-6M5 12h1m1-5 1 1m4-4v1m6 7h1"),
    REPORT("M6 2h8l5 5v15H5V2ZM14 2v5h5M8 11h8m-8 4h6m-6 3h4"),
    MMI("M4 4h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V6q0-2 2-2ZM8 21h8M8 14l4-7 4 7-4-2Z"),
    LAYERS("m2 7 10-5 10 5-10 5ZM2 12l10 5 10-5M2 17l10 5 10-5"),
    BLUETOOTH("m5 6 14 12-7 4V2l7 4L5 18"),
    INFO("M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0M12 11v6M12 7v.5"),
    OIL(sensorSymbols[0], 32f), COOLANT(sensorSymbols[1], 32f),
    ATF(sensorSymbols[2], 32f), AIR(sensorSymbols[3], 32f)
}

internal fun Context.phoneIcon(icon: PhoneIcon, color: Int = PHONE_MUTED, size: Int = 20): Drawable =
    ShapeDrawable(PathShape(PathParser.createPathFromPathData(icon.path), icon.viewport, icon.viewport)).apply {
        intrinsicWidth = dp(size)
        intrinsicHeight = dp(size)
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = icon.viewport * .07f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
    }
