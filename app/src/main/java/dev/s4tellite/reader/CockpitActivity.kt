package dev.s4tellite.reader

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Observer

// Older versions used the last panel as the start preference, even after a single dial turn.
internal const val LAST_PANEL = "startPanel"
internal const val START_PANEL = "launchPanel"
internal const val AUTO_CONNECT = "autoConnect"
internal const val BESIDE_BUTTONS = "besideButtons"
internal const val ATF_BANDS = "atfBands"

internal val Context.cockpitSettings get() = getSharedPreferences("cockpit", Context.MODE_PRIVATE)

internal fun preferredPanel(context: Context): Panel = with(context.cockpitSettings) {
    Panel.starting(getString(START_PANEL, null), getString(LAST_PANEL, null))
}

internal fun choosePanel(context: Context, title: Int, current: Int, labels: List<String>, onPick: (Int) -> Unit) {
    AlertDialog.Builder(context)
        .setTitle(title)
        .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, index ->
            onPick(index)
            dialog.dismiss()
        }
        .show()
}

// The phone can mirror the current car session. It never starts a second Vgate reader.
class CockpitActivity : ComponentActivity() {
    companion object {
        internal const val EXTRA_DEMO = "demo"
        internal const val EXTRA_PANEL = "previewPanel"
    }

    private lateinit var panel: Panel
    private lateinit var instruments: View
    private lateinit var picker: Button
    private lateinit var count: TextView
    private lateinit var panelAction: Button
    private lateinit var atfAction: Button
    private val source by lazy { MotionSource.get(this) }
    private val redraw = Observer<MotionPanel> { instruments.invalidate() }
    private val phone by lazy { PhoneSource.get(this) }
    private val redrawPhone = Observer<PhoneVitals> { instruments.invalidate() }
    private var frame: PanelFrame? = null
    private var cutawayPreview: PanelFrame? = null
    private var flashStep = 0
    private val flash = object : Runnable {
        override fun run() {
            val current = frame ?: return
            if (!current.demo || panel != Panel.TRACK) return
            if (flashStep >= 12 || !ValueAnimator.areAnimatorsEnabled()) {
                stopFlash()
                return
            }
            show(current.copy(flashOn = flashStep++ % 2 == 0))
            instruments.postDelayed(this, 200L)
        }
    }

    private fun stopFlash() {
        instruments.removeCallbacks(flash)
        if (frame?.flashOn != null) show(checkNotNull(frame).copy(flashOn = null))
        panelAction.isEnabled = true
    }

    private fun previewRpm() {
        val current = frame?.takeIf { it.demo && panel == Panel.TRACK } ?: return
        val rpm = listOf(3260, 5000, 6000, 6500)
        AlertDialog.Builder(this).setTitle("DEMO · Ribbon colours")
            .setItems(arrayOf("3,260 · White", "5,000 · Yellow", "6,000 · Red", "6,500 · Flash red for 2.4 s")) { _, i ->
                show(current.copy(values = current.values + (Channel.RPM to rpm[i])))
                if (i == rpm.lastIndex && ValueAnimator.areAnimatorsEnabled()) {
                    panelAction.isEnabled = false
                    flashStep = 0
                    flash.run()
                }
            }.show()
    }

    private fun previewTemperature(channel: Channel) {
        val current = frame?.takeIf { it.demo && panel == Panel.DRIVETRAIN } ?: return
        val atf = channel == Channel.ATF
        val samples = if (atf) {
            TemperatureBands.atfFor(cockpitSettings.getString(ATF_BANDS, null)).atfDemoTemperatures()
        } else listOf(60, 96, 125, 130)
        AlertDialog.Builder(this).setTitle(if (atf) R.string.preview_atf else R.string.preview_oil)
            .setItems(samples.map { "$it °C" }.toTypedArray()) { _, i ->
                cutawayPreview = (cutawayPreview ?: current).withDemoTemperature(channel, samples[i])
                instruments.invalidate()
            }.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val renderer = CockpitRenderer(this)
        instruments = object : View(this) {
            private val bounds = Rect()
            private val strip = Rect()

            override fun onDraw(canvas: Canvas) {
                val top = height * PanelDesign.STRIP_HEIGHT / (PanelDesign.STRIP_HEIGHT + PanelDesign.HEIGHT)
                bounds.set(0, top, width, height)
                strip.set(0, 0, width, top)
                frame?.let {
                    val view = when {
                        it.demo && panel == Panel.DRIVETRAIN -> cutawayPreview ?: it
                        panel.showsPhone && !it.demo -> phone.snapshot.applyTo(panel, it)
                        panel.usesMotion && !it.demo -> source.snapshot.applyTo(panel, it)
                        else -> it
                    }
                    renderer.draw(canvas, bounds, panel, view, strip)
                }
            }
        }
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xff141518.toInt())
        }
        fun button(label: String, weight: Float, action: () -> Unit): Button {
            val item = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                isAllCaps = false
                text = label
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.WHITE)
                setOnClickListener { action() }
            }
            controls.addView(item, LinearLayout.LayoutParams(0, WRAP_CONTENT, weight))
            return item
        }
        button(getString(R.string.close_panel), 1.4f) { finish() }
        button("‹", 1f) { select(panel.step(-1)) }.apply {
            contentDescription = getString(R.string.prev_panel)
            textSize = 24f
        }
        picker = button("", 3f) {
            choosePanel(this, R.string.choose_panel, panel.ordinal, Panel.entries.map { it.title }) {
                select(Panel.entries[it])
            }
        }
        button("›", 1f) { select(panel.step(1)) }.apply {
            contentDescription = getString(R.string.next_panel)
            textSize = 24f
        }
        count = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(0xffff7580.toInt())
        }
        controls.addView(count, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1.4f))
        panelAction = button("", 1.4f) {
            if (panel == Panel.DRIVETRAIN) previewTemperature(Channel.OIL) else previewRpm()
        }.apply { visibility = View.GONE }
        atfAction = button(getString(R.string.preview_atf_button), 1.4f) {
            previewTemperature(Channel.ATF)
        }.apply { visibility = View.GONE }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(instruments, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(controls, MATCH_PARENT, WRAP_CONTENT)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(root)
        window.insetsController?.apply {
            systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsets.Type.systemBars())
        }
        val demo = intent.getBooleanExtra(EXTRA_DEMO, false)
        select(Panel.saved(savedInstanceState?.getString(LAST_PANEL),
            if (demo) Panel.saved(intent.getStringExtra(EXTRA_PANEL))
            else Panel.saved(cockpitSettings.getString(LAST_PANEL, null))))
        if (demo) {
            show(PanelFrame.demo())
        } else {
            projectedFrame.observe(this) { current: PanelFrame? ->
                if (current == null || current.demo) finish() else show(current)
            }
            if (projectedFrame.value == null) finish()
        }
    }

    private fun select(next: Panel) {
        stopFlash()
        cutawayPreview = null
        panel = next
        if (!intent.getBooleanExtra(EXTRA_DEMO, false)) {
            if (next.usesMotion) source.observe(this, redraw) else source.removeObserver(redraw)
            if (next.showsPhone) phone.observe(this, redrawPhone) else phone.removeObserver(redrawPhone)
        }
        picker.text = getString(R.string.panel_picker, next.title)
        count.text = getString(R.string.panel_number, next.ordinal + 1, Panel.entries.size)
        frame?.let(::show)
    }

    private fun show(next: PanelFrame) {
        frame = next
        val action = next.demo && (panel == Panel.TRACK || panel == Panel.DRIVETRAIN)
        if (action) panelAction.setText(if (panel == Panel.TRACK) R.string.preview_rpm_button else R.string.preview_oil_button)
        panelAction.visibility = if (action) View.VISIBLE else View.GONE
        atfAction.visibility = if (next.demo && panel == Panel.DRIVETRAIN) View.VISIBLE else View.GONE
        count.visibility = if (action) View.GONE else View.VISIBLE
        instruments.contentDescription = getString(R.string.panel_description, panel.title, next.status)
        instruments.invalidate()
    }

    override fun onStop() {
        stopFlash()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(LAST_PANEL, panel.name)
        super.onSaveInstanceState(outState)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> return picker.performClick()
            else -> return super.onKeyDown(keyCode, event)
        }
        select(panel.step(direction))
        return true
    }
}
