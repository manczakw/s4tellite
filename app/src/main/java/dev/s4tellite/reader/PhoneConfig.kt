package dev.s4tellite.reader

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.util.Locale

// The local carousel only changes the launch preference on an explicit selection.
// The last dashboard visited in the car belongs to the MMI session.
internal class PhoneConfig(private val activity: SetupActivity, private val body: LinearLayout, panel: Panel) {
    var panel = panel
        private set
    private val settings = activity.cockpitSettings
    private val choices = Panel.entries.map { it.name to it.title } +
        (Panel.LAST_USED to activity.getString(R.string.last_used))
    private val preview = object : View(activity) {
        private val demo = PanelFrame.demo()
        private val bounds = Rect()
        private val strip = Rect()
        private val inset = activity.dp(5)

        init {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = activity.dp(12).toFloat()
                setStroke(activity.dp(1), 0xff2a2d33.toInt())
            }
            clipToOutline = true
            setOnClickListener { activity.preview(this@PhoneConfig.panel) }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = (w - inset * 2) * (PanelDesign.STRIP_HEIGHT + PanelDesign.HEIGHT) / PanelDesign.WIDTH
            setMeasuredDimension(w, resolveSize(h + inset * 2, heightMeasureSpec))
        }

        override fun onDraw(canvas: Canvas) {
            val top = inset + (height - 2 * inset) * PanelDesign.STRIP_HEIGHT /
                (PanelDesign.STRIP_HEIGHT + PanelDesign.HEIGHT)
            bounds.set(inset, top, width - inset, height - inset)
            strip.set(inset, inset, width - inset, top)
            activity.renderer.draw(canvas, bounds, this@PhoneConfig.panel, demo, strip)
        }
    }
    private val caption = activity.phoneText("", bold = true).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val dots = activity.phoneBox(horizontal = true).apply { gravity = Gravity.CENTER }
    private val current = activity.phoneText("", 12, PHONE_MUTED).apply { gravity = Gravity.END }
    private val selected = activity.phoneText(activity.getString(R.string.config_starting), 13, PHONE_GREEN)
        .apply { gravity = Gravity.CENTER }
    private val use = activity.phoneButton(activity.getString(R.string.config_set_start), primary = true) {
        saveStart(this@PhoneConfig.panel.ordinal)
    }

    init {
        val icon = ImageView(activity).apply { setImageDrawable(activity.phoneIcon(PhoneIcon.MMI, PHONE_TEXT, 26)) }
        body.phoneHeader(activity.getString(R.string.config_title), activity.getString(R.string.config_subtitle), icon)
        body.item(activity.connectionRow(), top = 8)
        body.item(preview, top = 8)
        body.item(activity.phoneBox(horizontal = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(arrow(-1, R.drawable.ic_panel_previous, R.string.prev_panel))
            item(activity.phoneBox().apply {
                item(caption)
                item(dots, top = 5)
            }, weight = 1f)
            addView(arrow(1, R.drawable.ic_panel_next, R.string.next_panel))
        })
        body.item(selected, height = 48)
        body.item(use)
        val controls = activity.phoneBox(card = true)
        controls.item(option(R.string.config_start, PhoneIcon.LAYERS, current) {
            choosePanel(activity, R.string.choose_start, startIndex(), choices.map { it.second }, ::saveStart)
        })
        controls.addToggle(AUTO_CONNECT, R.string.config_auto)
        if (BuildConfig.COCKPIT_SURFACE) controls.addToggle(BESIDE_BUTTONS, R.string.config_beside)
        body.item(controls, top = 8)
        val colours = activity.phoneBox(horizontal = true).apply {
            for (colour in listOf(Ink.BLUE, Ink.GREEN, Ink.YELLOW, Ink.RED)) {
                addView(mark(10, Color.parseColor(colour.hex)))
            }
        }
        body.item(option(R.string.config_colours, PhoneIcon.COOLANT, colours, true, ::editAtfColours), top = 8)
        showPanel(panel)
    }

    private fun arrow(step: Int, icon: Int, label: Int) = ImageButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
        layoutParams = LinearLayout.LayoutParams(activity.dp(48), activity.dp(48))
        setImageResource(icon)
        contentDescription = activity.getString(label)
        setOnClickListener { showPanel(panel.step(step)) }
    }

    private fun mark(size: Int, colour: Int) = View(activity).apply {
        background = GradientDrawable().apply {
            cornerRadius = activity.dp(size / 2).toFloat()
            setColor(colour)
        }
        layoutParams = LinearLayout.LayoutParams(activity.dp(size), activity.dp(size)).apply {
            marginStart = activity.dp(4)
        }
    }

    private fun showPanel(next: Panel) {
        panel = next
        preview.contentDescription = activity.getString(R.string.panel_description, panel.title, activity.getString(R.string.preview))
        preview.invalidate()
        caption.text = activity.getString(R.string.config_preview, panel.title)
        dots.removeAllViews()
        for (page in Panel.entries) {
            val active = page == panel
            val mark = mark(5, if (active) PHONE_RED else 0xff565d67.toInt())
            if (active) mark.layoutParams.width = activity.dp(16)
            dots.addView(mark)
        }
        val start = startIndex()
        current.text = choices[start].second
        selected.visibility = if (panel.ordinal == start) View.VISIBLE else View.GONE
        use.visibility = if (panel.ordinal == start) View.GONE else View.VISIBLE
    }

    private fun startIndex(): Int {
        val saved = settings.getString(START_PANEL, null)
        return choices.indexOfFirst { it.first == saved }.coerceAtLeast(0)
    }

    private fun saveStart(index: Int) {
        settings.edit().putString(START_PANEL, choices[index].first).apply()
        showPanel(preferredPanel(activity))
    }

    private fun option(label: Int, icon: PhoneIcon, detail: View, card: Boolean = false, click: () -> Unit) =
        activity.phoneBox(horizontal = true, card = card).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = activity.dp(48)
            setPadding(activity.dp(14), 0, activity.dp(14), 0)
            item(activity.phoneText(activity.getText(label), bold = true).apply {
                setCompoundDrawablesWithIntrinsicBounds(activity.phoneIcon(icon, PHONE_TEXT), null, null, null)
                compoundDrawablePadding = activity.dp(9)
            }, weight = 1f)
            if (detail === current) item(detail, weight = 1.15f) else addView(detail)
            addView(activity.phoneText("›", 20, PHONE_MUTED).apply { setPadding(activity.dp(12), 0, 0, 0) })
            setOnClickListener { click() }
        }

    private fun LinearLayout.addToggle(key: String, label: Int) {
        item(View(activity).apply { setBackgroundColor(0xff2a2d33.toInt()) }, height = 1)
        item(Switch(activity).apply {
            minimumHeight = activity.dp(48)
            setPadding(activity.dp(14), 0, activity.dp(14), 0)
            switchPadding = activity.dp(8)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(0xffe32944.toInt(), 0xff535962.toInt())
            )
            textSize = 14f
            setTextColor(PHONE_TEXT)
            setText(label)
            isChecked = settings.getBoolean(key, true)
            setOnCheckedChangeListener { _, checked -> settings.edit().putBoolean(key, checked).apply() }
        })
    }

    private fun editAtfColours() {
        val bands = TemperatureBands.atfFor(settings.getString(ATF_BANDS, null))
        val row = activity.phoneBox(horizontal = true).apply {
            val inset = activity.dp(20)
            setPadding(inset, 0, inset, 0)
        }
        fun field(label: Int, value: Int) = EditText(activity).apply {
            val column = activity.phoneBox()
            row.item(column, weight = 1f)
            id = View.generateViewId()
            column.addView(TextView(context).also {
                it.setText(label)
                it.labelFor = id
            })
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.ROOT, "%d", value))
            column.addView(this)
        }
        val fields = listOf(field(R.string.atf_green, bands.green), field(R.string.atf_yellow, bands.yellow),
            field(R.string.atf_red, bands.red))
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.atf_colours)
            .setMessage(R.string.atf_hint).setView(row)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.atf_reset) { _, _ ->
                settings.edit().remove(ATF_BANDS).apply()
                preview.invalidate()
            }
            .setPositiveButton(R.string.save, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val personal = TemperatureBands.personalAtf(fields.joinToString(",") { it.text.toString() })
            if (personal == null) {
                dialog.setMessage(activity.getString(R.string.atf_error))
            } else {
                settings.edit().putString(ATF_BANDS, personal.encode()).apply()
                preview.invalidate()
                dialog.dismiss()
            }
        }
    }
}
