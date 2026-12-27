package dev.s4tellite.reader

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt

internal class PhoneGarage(
    private val activity: SetupActivity, body: LinearLayout, cutaway: Boolean, yaw: Float
) {
    companion object {
        const val DEFAULT_YAW = 52f
    }

    var cutaway = cutaway
        private set
    var yaw = yaw
        private set
    private var resumed = false
    private var canRotate = true
    private val model = GarageModelView(activity).also {
        it.onFailure = ::useIllustration
        it.angle(yaw)
    }
    private var frame: PanelFrame? = null
    private val car = object : ImageView(activity) {
        private val glow = Paint().apply {
            shader = RadialGradient(0f, 0f, 1f, 0xff424a56.toInt(), PHONE_BG, Shader.TileMode.CLAMP)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            glow.shader.setLocalMatrix(Matrix().apply {
                setScale(w / 2f, h / 2f)
                postTranslate(w / 2f, h / 2f)
            })
        }

        override fun onDraw(canvas: Canvas) {
            if (!this@PhoneGarage.cutaway) canvas.drawPaint(glow)
            super.onDraw(canvas)
        }
    }
    private val toggle = activity.phoneText("", 13, PHONE_MUTED)
    private val hint = activity.phoneText(activity.getString(R.string.phone_drag), 12, PHONE_MUTED)
    private val dots = activity.phoneBox(horizontal = true).apply { gravity = Gravity.CENTER }
    private val tiles = PhoneTemperature.entries.map { Tile(it) }
    private val accessButton = activity.phoneButton("", primary = true) { activity.allowAccess() }
    private val launch = activity.phoneText("", 14, bold = true)
    private val launchPanel = activity.phoneText("", 12, PHONE_MUTED).apply { gravity = Gravity.END }
    private var lastDrive: Drivetrain? = null
    private var lastAccess = 0

    init {
        val rings = object : View(activity) {
            private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.65f
                color = PHONE_MUTED
            }
            override fun onDraw(canvas: Canvas) {
                val scale = width / 64f
                canvas.scale(scale, scale)
                repeat(4) { canvas.drawCircle(11f + 14f * it, 12f, 10f, pen) }
            }
        }
        val emblem = activity.phoneBox()
        emblem.addView(rings, activity.dp(62), activity.dp(24))
        body.phoneHeader("Audi S4", "B8.5    /    3.0 TFSI    /    S tronic", emblem)
        val stage = Stage()
        // The same space holds the exterior fallback, the model and the fixed cutaway.
        stage.item(object : FrameLayout(activity) {
            init {
                addView(car)
                addView(model)
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val h = minOf(MeasureSpec.getSize(widthMeasureSpec) * 710 / 1086, activity.dp(264))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            }
        })
        stage.item(activity.phoneBox(horizontal = true).apply {
            gravity = Gravity.CENTER
            minimumHeight = activity.dp(38)
            item(dots)
            toggle.compoundDrawablePadding = activity.dp(6)
            toggle.setCompoundDrawablesWithIntrinsicBounds(null, null, activity.phoneIcon(PhoneIcon.LAYERS, size = 15), null)
            toggle.setPadding(activity.dp(8), 0, 0, 0)
            item(toggle)
            hint.setPadding(activity.dp(12), 0, 0, 0)
            item(hint)
        })
        body.item(stage, top = 5)
        switchCar(stage)
        body.item(activity.connectionRow())
        body.item(accessButton, top = 4)
        accessButton.visibility = View.GONE
        val grid = activity.phoneBox(card = true)
        fun divider() = View(activity).apply { setBackgroundColor(PHONE_LINE) }
        for (pair in tiles.chunked(2)) {
            if (grid.childCount > 0) grid.item(divider(), height = 1)
            grid.item(activity.phoneBox(horizontal = true).apply {
                item(pair[0].view, weight = 1f)
                addView(divider(), activity.dp(1), LinearLayout.LayoutParams.MATCH_PARENT)
                item(pair[1].view, weight = 1f)
            })
        }
        body.item(grid, top = 5)
        body.item(activity.phoneBox(horizontal = true, card = true).apply {
            minimumHeight = activity.dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(activity.dp(14), activity.dp(6), activity.dp(14), activity.dp(6))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xff291b21.toInt(), PHONE_CARD)).apply { cornerRadius = activity.dp(14).toFloat() }
            launch.compoundDrawablePadding = activity.dp(8)
            launch.setCompoundDrawablesWithIntrinsicBounds(activity.phoneIcon(PhoneIcon.MMI, PHONE_TEXT), null, null, null)
            item(launch, weight = 1f)
            item(launchPanel)
            setOnClickListener { activity.viewMmi() }
        }, top = 8)
        body.item(activity.phoneText(activity.getString(R.string.phone_parked), 12, PHONE_MUTED).apply {
            gravity = Gravity.CENTER
        }, top = 10)
    }

    fun active(enabled: Boolean) {
        resumed = enabled
        model.active(enabled && !cutaway && canRotate)
    }

    private fun useIllustration() {
        canRotate = false
        model.active(false)
        model.visibility = View.GONE
        hint.visibility = View.GONE
    }

    private fun rotate(degrees: Float) {
        val next = degrees.mod(360f)
        if (next == yaw) return
        yaw = next
        model.angle(yaw)
    }

    private enum class Gesture { TAP, ROTATE, IGNORE }

    private inner class Stage : LinearLayout(activity) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var gesture = Gesture.IGNORE
        private var startX = 0f
        private var startY = 0f
        private var startAngle = 0f

        init {
            orientation = VERTICAL
            isClickable = true
        }

        override fun performClick(): Boolean {
            super.performClick()
            cutaway = !cutaway
            switchCar(this)
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    startAngle = yaw
                    gesture = Gesture.TAP
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> gesture = Gesture.IGNORE
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    val dx = event.x - startX
                    val dy = event.y - startY
                    if (gesture == Gesture.TAP && maxOf(abs(dx), abs(dy)) > slop) {
                        // Leave vertical scrolling with the parent. A drag can never become a tap.
                        gesture = if (canRotate && !cutaway && abs(dx) > abs(dy)) Gesture.ROTATE else Gesture.IGNORE
                        if (gesture == Gesture.ROTATE) parent.requestDisallowInterceptTouchEvent(true)
                    }
                    if (gesture == Gesture.ROTATE) rotate(startAngle + dx * 180f / width.coerceAtLeast(1))
                    if (event.actionMasked == MotionEvent.ACTION_UP && gesture == Gesture.TAP) performClick()
                }
            }
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (cutaway || !canRotate) return
            info.stateDescription = context.getString(R.string.phone_angle, yaw.roundToInt() % 360)
            info.addAction(AccessibilityAction(AccessibilityAction.ACTION_SCROLL_LEFT.id,
                context.getString(R.string.phone_rotate_left)))
            info.addAction(AccessibilityAction(AccessibilityAction.ACTION_SCROLL_RIGHT.id,
                context.getString(R.string.phone_rotate_right)))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (cutaway || !canRotate) return super.performAccessibilityAction(action, arguments)
            when (action) {
                AccessibilityAction.ACTION_SCROLL_LEFT.id -> rotate(yaw - 30f)
                AccessibilityAction.ACTION_SCROLL_RIGHT.id -> rotate(yaw + 30f)
                else -> return super.performAccessibilityAction(action, arguments)
            }
            return true
        }
    }

    private fun switchCar(stage: View) {
        stage.contentDescription = activity.getString(R.string.phone_switch,
            activity.getString(if (cutaway) R.string.phone_exterior else R.string.phone_cutaway))
        toggle.setText(if (cutaway) R.string.phone_cutaway else R.string.phone_exterior)
        dots.removeAllViews()
        for (on in listOf(!cutaway, cutaway)) {
            dots.addView(View(activity).apply {
                background = activity.phoneSurface(if (on) PHONE_RED else 0xff575e68.toInt(), 3)
            }, LinearLayout.LayoutParams(activity.dp(if (on) 18 else 6), activity.dp(6)).apply {
                marginEnd = activity.dp(5)
            })
        }
        model.visibility = if (cutaway || !canRotate) View.GONE else View.VISIBLE
        hint.visibility = model.visibility
        active(resumed)
        car.background = if (cutaway) activity.phoneSurface(Color.BLACK) else null
        lastDrive = null
        if (cutaway) tint() else car.setImageBitmap(activity.renderer.garageBitmap(null))
    }

    private fun tint() {
        val state = frame?.let {
            Drivetrain.from(it, TemperatureBands.atfFor(activity.cockpitSettings.getString(ATF_BANDS, null)))
        } ?: Drivetrain(Ink.GREY, Ink.GREY)
        if (state != lastDrive) {
            lastDrive = state
            car.setImageBitmap(activity.renderer.garageBitmap(state))
        }
    }

    fun access(label: Int) {
        if (lastAccess == label) return
        lastAccess = label
        accessButton.visibility = if (label == 0) View.GONE else View.VISIBLE
        if (label != 0) accessButton.setText(label)
    }

    fun update(next: PanelFrame?) {
        frame = next?.takeUnless { it.demo }
        if (cutaway) tint()
        tiles.forEach { it.update(frame) }
        val live = !frame?.values.isNullOrEmpty()
        val name = if (live) Panel.saved(activity.cockpitSettings.getString(LAST_PANEL, null)).title else "DEMO"
        val action = if (live) "View MMI" else "Preview MMI"
        if (launch.text != action) launch.text = action
        val label = "$name   ›"
        if (launchPanel.text != label) launchPanel.text = label
    }

    private inner class Tile(private val type: PhoneTemperature) {
        private val value = activity.phoneText("", 31, bold = true).apply {
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(13, 31, 1, TypedValue.COMPLEX_UNIT_SP)
        }
        private val peak = activity.phoneText("", 12, PHONE_MUTED)
        val view = activity.phoneBox().apply {
            val edge = activity.dp(13)
            setPadding(edge, edge, edge, activity.dp(10))
            item(activity.phoneText(type.label, 11, 0xffc7ccd4.toInt(), true).apply {
                letterSpacing = .055f
                compoundDrawablePadding = activity.dp(6)
                setCompoundDrawablesWithIntrinsicBounds(activity.phoneIcon(type.icon, PHONE_RED, 17), null, null, null)
            })
            item(activity.phoneBox(horizontal = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                item(value, height = 38, weight = 1f)
                item(peak)
            }, top = 3)
            setOnClickListener { activity.temperature(type.ordinal) }
        }
        fun update(frame: PanelFrame?) {
            val now = type.current(frame)
            val max = type.peak(frame)
            val label = now?.let { "$it°C" } ?: "—"
            val higher = max?.let { "↗ $it°" } ?: ""
            if (value.text.toString() == label && peak.text == higher) return
            value.text = if (now == null) label else SpannableString(label).apply {
                setSpan(RelativeSizeSpan(.56f), length - 2, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            peak.text = higher
            view.contentDescription = activity.getString(R.string.phone_temp, type.label, label, max.celsius())
        }
    }
}
