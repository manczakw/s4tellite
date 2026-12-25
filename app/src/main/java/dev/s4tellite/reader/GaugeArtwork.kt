package dev.s4tellite.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.PathParser

// One image per visible instrument. Native row details keep the reading available as text.
internal class GaugeArtwork {
    private val cache = mutableMapOf<Instrument, Pair<Gauge, CarIcon>>()

    fun icon(gauge: Gauge): CarIcon {
        val sensor = gauge.instrument
        val reading = gauge.display
        cache[sensor]?.let { if (it.first == gauge) return it.second }
        val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(0f, 0f, 0f, 200f, 0xff272c32.toInt(), 0xff090b0f.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(2f, 2f, 198f, 198f, 26f, 26f, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = 0xff535860.toInt()
        canvas.drawRoundRect(2f, 2f, 198f, 198f, 26f, 26f, paint)
        // Fixed branding, never a warning scale or a threshold.
        paint.color = 0xffef3046.toInt()
        paint.strokeWidth = 5f
        canvas.drawLine(65f, 4f, 135f, 4f, paint)
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 1.8f
        paint.color = 0xffe4e6eb.toInt()
        if (!gauge.showPeaks || reading == null) {
            canvas.save()
            val scale = if (reading == null) 3.2f else 2.45f
            canvas.translate(100f - 12 * scale, (if (reading == null) 75f else 53f) - 12 * scale)
            canvas.scale(scale, scale)
            canvas.drawPath(symbol(sensor), paint)
            canvas.restore()
        }
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        if (reading == null) {
            paint.textSize = 52f
            canvas.drawText("—", 100f, 162f, paint)
        } else {
            if (gauge.showPeaks) {
                paint.textSize = 34f
                canvas.drawText("MAX", 100f, 65f, paint)
            }
            paint.color = Color.WHITE
            paint.textSize = 91f
            val number = "$reading°"
            paint.textSize *= minOf(1f, 174f / paint.measureText(number))
            val center = 134f - (paint.ascent() + paint.descent()) / 2
            canvas.drawText(number, 100f, center, paint)
        }
        val icon = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
        cache[sensor] = gauge to icon
        return icon
    }

    private fun symbol(sensor: Instrument): Path = PathParser.createPathFromPathData(when (sensor) {
        Instrument.OIL -> "M3 9H14L17 12L22 9L20 14L15 18H6L3 15Z M3 9L1 11V13L3 15 M9 9V6 M6 6H12 M22 17V18"
        Instrument.COOLANT, Instrument.COOLANT_2 -> "M9 14V4A2 2 0 0 1 13 4V14 M11 9V15 M16 5H19 M16 9H18 M2 16Q4 14 7 16T12 16T17 16T22 16 M2 20Q4 18 7 20T12 20T17 20T22 20"
        Instrument.GEARBOX -> "M2 12A10 10 0 1 1 22 12A10 10 0 1 1 2 12 M7 8V16 M12 8V16 M17 8V12H7"
        Instrument.COOLER_1, Instrument.COOLER_2 -> "M4 5H20V19H4Z M1 9H4 M20 15H23 M8 8V16 M12 8V16 M16 8V16"
        Instrument.AMBIENT -> "M7 12A5 5 0 1 1 17 12A5 5 0 1 1 7 12 M12 2V4 M12 20V22 M2 12H4 M20 12H22 M5 5L6 6 M18 18L19 19 M5 19L6 18 M18 6L19 5"
        Instrument.INTAKE -> "M3 8H12A3 3 0 1 0 9 5 M2 12H19A3 3 0 1 0 16 9 M4 16H13A3 3 0 1 1 10 19"
    })
}
