package dev.s4tellite.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.PathParser
import java.io.IOException

private fun Bitmap.halfSize() = Bitmap.createScaledBitmap(this, width / 2, height / 2, true)

// The cutout retains the original crop's framing. All three displays share it.
internal fun vehicleBitmap(context: Context, small: Boolean = false): Bitmap? = try {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.assets, "s4.png")) { decoder, info, _ ->
        if (info.size.width != 1086 || info.size.height != 710) throw IOException()
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    if (small) bitmap.halfSize() else bitmap
} catch (_: IOException) {
    null
}

internal class CockpitRenderer(context: Context) : PanelDesign() {
    private val settings = context.cockpitSettings
    override val atfBands get() = TemperatureBands.atfFor(settings.getString(ATF_BANDS, null))
    private val vehicle by lazy { vehicleBitmap(context) }
    private val halfVehicle by lazy { vehicle?.halfSize() }
    private val quarterVehicle by lazy { halfVehicle?.halfSize() }
    private val drivetrain by lazy {
        fun pixels(name: String, w: Int, h: Int): IntArray {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.assets, name)) { decoder, info, _ ->
                require(info.size.width == w && info.size.height == h)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            return IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        }
        DriveArtwork(
            pixels("drivetrain-rear.png", DriveArtwork.WIDTH, DriveArtwork.HEIGHT),
            pixels("front-drive.png", DriveArtwork.FRONT_WIDTH, DriveArtwork.FRONT_HEIGHT),
            pixels("rear-diff.png", DriveArtwork.DIFF_WIDTH, DriveArtwork.DIFF_HEIGHT)
        )
    }
    private var lastDrive: Drivetrain? = null
    private var tinted: Bitmap? = null
    private val symbols = sensorSymbols.map { PathParser.createPathFromPathData(it) }
    private val ticks by lazy { PathParser.createPathFromPathData(dialTicks) }
    private val slats by lazy { ribbon.map { PathParser.createPathFromPathData(it) } }
    private val colors = Ink.entries.associateWith { Color.parseColor(it.hex) }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var target: Canvas? = null
    private val canvas get() = checkNotNull(target)
    private var stretch = 1f
    private var scale = 1f

    fun draw(canvas: Canvas, bounds: Rect, panel: Panel, frame: PanelFrame, strip: Rect? = null) {
        drawArea(canvas, bounds, HEIGHT) { paintPanel(panel, frame) }
        if (strip != null) drawArea(canvas, strip, STRIP_HEIGHT) { paintStrip(panel, frame) }
    }

    // Keep the 1 g circle round. Stack the two halves on portrait phones.
    fun drawPhoneTest(canvas: Canvas, bounds: Rect, data: MotionPanel) {
        if (bounds.width() >= bounds.height()) {
            drawArea(canvas, bounds, HEIGHT, widen = false) { paintPhoneTest(data) }
            return
        }
        val half = minOf(bounds.height() / 2, bounds.width() * HEIGHT / WIDTH * 2)
        val mid = bounds.centerY()
        val top = Rect(bounds.left, mid - half, bounds.right, mid)
        drawArea(canvas, top, HEIGHT, WIDTH / 2, false) { motionDial(data) }
        top.offset(0, half)
        drawArea(canvas, top, HEIGHT, WIDTH / 2, false) {
            canvas.translate(-WIDTH / 2f, 0f)
            motionStatus(data, 3 * WIDTH / 4)
        }
    }

    private inline fun drawArea(
        canvas: Canvas, bounds: Rect, height: Int, width: Int = WIDTH, widen: Boolean = true, paint: () -> Unit
    ) {
        if (bounds.isEmpty) return
        // Widen the column spacing while keeping the vehicle and text in proportion.
        scale = minOf(bounds.width().toFloat() / width, bounds.height().toFloat() / height)
        stretch = if (widen) (bounds.width() / (width * scale)).coerceIn(1f, 1.36f) else 1f
        val save = canvas.save()
        target = canvas
        try {
            canvas.clipRect(bounds)
            canvas.drawColor(Color.BLACK)
            canvas.translate(bounds.exactCenterX() - width * scale * stretch / 2, bounds.exactCenterY() - height * scale / 2)
            canvas.scale(scale * stretch, scale)
            paint()
        } finally {
            canvas.restoreToCount(save)
            target = null
        }
    }

    private fun fill(ink: Ink) {
        pen.style = Paint.Style.FILL
        pen.color = colors.getValue(ink)
        pen.shader = null
    }

    override fun label(x: Int, y: Int, text: String, size: Int, ink: Ink, anchor: Anchor, bold: Boolean, maxWidth: Int) {
        fill(ink)
        pen.textAlign = when (anchor) {
            Anchor.LEFT -> Paint.Align.LEFT
            Anchor.CENTER -> Paint.Align.CENTER
            Anchor.RIGHT -> Paint.Align.RIGHT
        }
        pen.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val boost = if (size >= 70) 0f else if (size >= 38) .29f else .43f
        pen.textSize = size * (1f + (stretch - 1f) * boost)
        pen.textScaleX = (if (bold) 1.07f else 1.02f) / stretch
        pen.textScaleX *= minOf(1f, maxWidth / pen.measureText(text))
        canvas.drawText(text, x.toFloat(), y.toFloat(), pen)
    }

    override fun box(x: Int, y: Int, width: Int, height: Int, ink: Ink, radius: Int) {
        fill(ink)
        if (ink == Ink.PANEL) pen.shader = LinearGradient(
            0f, y.toFloat(), 0f, (y + height).toFloat(), 0xff202328.toInt(), 0xff101114.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat(),
            radius.toFloat(), radius.toFloat(), pen)
    }

    override fun path(data: String, ink: Ink, stroke: Float, alpha: Int) {
        fill(ink)
        pen.alpha = alpha
        if (stroke > 0) {
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = stroke
        }
        canvas.drawPath(if (data === dialTicks) ticks else PathParser.createPathFromPathData(data), pen)
    }

    override fun slat(index: Int, ink: Ink) {
        fill(ink)
        canvas.drawPath(slats[index], pen)
    }

    override fun dial(data: MotionPanel, cx: Int, cy: Int, radius: Int) {
        // Keep the 1 g circle round even when the host widens the Track columns.
        val save = canvas.save()
        canvas.scale(1f / stretch, 1f, cx.toFloat(), cy.toFloat())
        super.dial(data, cx, cy, radius)
        canvas.restoreToCount(save)
    }

    override fun car(x: Int, y: Int, width: Int) {
        val source = vehicle ?: return
        val enlarge = minOf(stretch, 1.15f)
        val pixelWidth = width * scale * enlarge
        // A single bilinear sample can skip fine spokes and highlights. Average in
        // 2× steps first, and reuse those levels for every subsequent live frame.
        val bitmap = when {
            pixelWidth <= source.width / 4 -> quarterVehicle
            pixelWidth <= source.width / 2 -> halfVehicle
            else -> source
        } ?: return
        fill(Ink.WHITE)
        val height = width * source.height / source.width
        val save = canvas.save()
        canvas.clipRect(x, y, x + width, y + height)
        canvas.scale(enlarge / stretch, enlarge, x + width / 2f, y + height / 2f)
        canvas.drawBitmap(bitmap, null, Rect(x, y, x + width, y + height), pen)
        canvas.restoreToCount(save)
    }

    // The phone garage and MMI preview share the same scaled artwork and colour cache.
    fun garageBitmap(state: Drivetrain?): Bitmap? {
        if (state == null) return vehicle
        if (lastDrive != state) {
            val bitmap = Bitmap.createBitmap(drivetrain.render(state),
                DriveArtwork.WIDTH, DriveArtwork.HEIGHT, Bitmap.Config.ARGB_8888)
            tinted = bitmap.halfSize()
            lastDrive = state
        }
        return tinted
    }

    override fun drive(x: Int, y: Int, width: Int, state: Drivetrain) {
        val bitmap = checkNotNull(garageBitmap(state))
        val height = width * DriveArtwork.HEIGHT / DriveArtwork.WIDTH
        val save = canvas.save()
        canvas.scale(1f / stretch, 1f, WIDTH / 2f, 0f)
        fill(Ink.WHITE)
        canvas.drawBitmap(bitmap, null, Rect(x, y, x + width, y + height), pen)
        canvas.restoreToCount(save)
    }

    override fun symbol(index: Int, x: Int, y: Int, size: Int) {
        val save = canvas.save()
        canvas.translate(x + size * (1 - 1 / stretch) / 2, y.toFloat())
        canvas.scale(size / (32f * stretch), size / 32f)
        fill(Ink.SILVER)
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = 2f
        canvas.drawPath(symbols[index], pen)
        canvas.restoreToCount(save)
    }
}
