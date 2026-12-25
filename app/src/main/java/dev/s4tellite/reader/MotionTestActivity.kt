package dev.s4tellite.reader

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.car.app.connection.CarConnection

// Direct, live phone test. Opening it doesn't change the dashboard saved for the car.
class MotionTestActivity : ComponentActivity() {
    private lateinit var alignment: MountDialog

    override fun onStop() {
        alignment.dismiss()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = MotionSource.get(this)
        val renderer = CockpitRenderer(this)
        var data = MotionPanel()
        val panel = object : View(this) {
            private val bounds = Rect()

            override fun onDraw(canvas: Canvas) {
                bounds.set(0, 0, width, height)
                renderer.drawPhoneTest(canvas, bounds, data)
            }
        }
        val hint = TextView(this).apply {
            setTextColor(0xffccd0d5.toInt())
            gravity = Gravity.CENTER
            val padding = (10 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        fun showHint() {
            val id = when {
                source.snapshot.motion.status == "Check mount" -> R.string.motion_check
                source.hasHolder -> R.string.motion_saved
                else -> R.string.motion_hint
            }
            if (hint.tag != id) {
                hint.tag = id
                hint.setText(id)
            }
        }
        alignment = MountDialog(this) { next ->
            source.setAlignment(next)
            showHint()
        }
        val controls = LinearLayout(this).apply {
            setBackgroundColor(0xff141518.toInt())
            fun action(title: Int, weight: Float, click: () -> Unit) {
                addView(Button(context, null, android.R.attr.borderlessButtonStyle).apply {
                    isAllCaps = false
                    setText(title)
                    setTextColor(Color.WHITE)
                    setOnClickListener { click() }
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, weight))
            }
            action(R.string.close_panel, 1f) { finish() }
            action(R.string.motion_mount, 1f) { alignment.show() }
            action(R.string.motion_zero, 2f) { source.zero() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(hint, MATCH_PARENT, WRAP_CONTENT)
            addView(controls, MATCH_PARENT, WRAP_CONTENT)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                WindowInsets.CONSUMED
            }
        })
        // Only the standalone test needs the detailed phone and connection labels.
        fun update(next: MotionPanel) {
            if (data == next) return
            data = next
            panel.invalidate()
        }
        PhoneSource.get(this).observe(this) { update(data.copy(phone = it)) }
        CarConnection(this).type.observe(this) {
            update(data.copy(projecting = it == CarConnection.CONNECTION_TYPE_PROJECTION))
        }
        projectedFrame.observe(this) {
            val status = it?.takeUnless { frame -> frame.demo }?.status ?: "Off"
            if (data.vgate != status) update(data.copy(vgate = status))
        }
        source.observe(this) {
            showHint()
            update(data.copy(motion = it.motion))
        }
    }
}
