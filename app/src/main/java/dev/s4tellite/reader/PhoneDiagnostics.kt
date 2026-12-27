package dev.s4tellite.reader

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.s4tellite.reader.MeasurementSummary.Stats
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

// All numbers in this tab are historical. Neither tapping a row nor opening the tab polls the car.
internal class PhoneDiagnostics(
    private val activity: SetupActivity, private val body: LinearLayout, group: Int
) {
    var group = group.coerceIn(0, 2)
        private set
    private var dashboard: PhoneSnapshot? = null
    private var full = ""
    private var summary = ""
    private val title = activity.phoneText("", 27, bold = true).apply {
        isAccessibilityHeading = true
        letterSpacing = -.035f
    }
    private val subtitle = activity.phoneText("", 12, PHONE_MUTED)
    private val run = activity.phoneText("", 13, PHONE_BLUE)
    private val metrics = List(3) {
        activity.phoneText("", 21, bold = true).apply { gravity = Gravity.CENTER }
    }
    private val detail = activity.phoneBox()
    private val note = activity.phoneText("", 12, PHONE_MUTED)
    private val faults = activity.phoneText("", 12, PHONE_MUTED)
    private val actions = activity.phoneBox(horizontal = true).apply {
        item(activity.phoneButton("Details") { showReport() }, weight = 1f)
        addView(View(activity), activity.dp(8), 1)
        item(activity.phoneButton(activity.getString(R.string.copy_report)) { copyReport() }.apply {
            background?.setTint(PHONE_BLUE)
            setTextColor(PHONE_BG)
        }, weight = 1f)
    }
    private val clear = activity.phoneButton(activity.getString(R.string.clear_report)) {
        AlertDialog.Builder(activity).setMessage(R.string.confirm_clear)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.clear_report) { _, _ ->
                activity.clearReport()
                update(activeReport.value)
            }.show()
    }
    private val stats = activity.phoneBox(horizontal = true, card = true).apply {
        inset(5, 14)
        listOf("Sensors  ›", "First data", "Retries").forEachIndexed { index, label ->
            item(activity.phoneBox().apply {
                item(metrics[index])
                item(activity.phoneText(label, 12, PHONE_MUTED).apply { gravity = Gravity.CENTER }, top = 4)
            }, weight = 1f)
        }
        setOnClickListener { sensors() }
    }
    private val codeRow = activity.phoneBox(horizontal = true, card = true).apply {
        inset(14, 12)
        minimumHeight = activity.dp(54)
        gravity = Gravity.CENTER_VERTICAL
        item(activity.phoneText("Emissions codes", bold = true), weight = 1f)
        faults.gravity = Gravity.END
        item(faults, weight = .85f)
        setOnClickListener { emissions() }
    }
    private val segments = activity.phoneSegments(listOf("Temperatures", "Ignition", "Pressure"), this.group) {
        this.group = it
        select()
    }
    private var bindDetails: (PhoneSnapshot?) -> Unit = {}

    init {
        body.item(activity.phoneBox(horizontal = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            item(activity.phoneBox().apply {
                item(title)
                item(subtitle, top = 3)
            }, weight = 1f)
            addView(run)
        })
        body.item(note, top = 8)
        body.item(stats, top = 10)
        body.item(segments, top = 10)
        body.item(detail, top = 10)
        body.item(codeRow, top = 10)
        body.item(actions, top = 8)
        body.item(activity.phoneText(activity.getString(R.string.report_hint), 12, PHONE_MUTED), top = 10)
        body.item(clear, top = 10)
        select()
    }

    fun update(current: PhoneReport?) {
        val saved = current == null
        full = current?.text() ?: activity.savedReport()
        summary = if (saved) activity.savedReport(compact = true) else full.reportPreview()
        val data = current?.snapshot() ?: activity.savedSnapshot()
        dashboard = data
        title.text = when {
            !saved -> "Current run"
            data != null -> "Last run"
            else -> "Diagnostics"
        }
        run.text = data?.let { "Run ${it.run}" } ?: ""
        val state = when {
            !saved -> "In progress"
            data?.finished == true -> "Stopped"
            else -> "Snapshot"
        }
        subtitle.text = if (data == null) "Audi S4  ·  MMI" else {
            val duration = if (data.seconds < 60) "${data.seconds} s" else "${data.seconds / 60} min"
            "Audi S4  ·  $duration  ·  $state"
        }
        note.text = when {
            full.isEmpty() -> activity.getString(R.string.no_report)
            data == null -> "Open Details for the saved report. A new complete run will populate the charts."
            saved && activity.hasLaterAttempt() -> "Later attempt incomplete. See Details. Showing the last run with readings."
            else -> "Latest connection  ·  Last valid readings  ·  Unverified"
        }
        clear.visibility = if (saved && full.isNotEmpty()) View.VISIBLE else View.GONE
        actions.visibility = if (full.isEmpty()) View.GONE else View.VISIBLE
        metrics[0].text = data?.let { "${it.decoded} / ${Channel.entries.size}" } ?: "—"
        metrics[1].text = data?.firstMs?.let { "%.1f s".format(Locale.ROOT, it / 1000.0) } ?: "—"
        metrics[2].text = data?.retries?.toString() ?: "—"
        faults.text = activity.getString(R.string.phone_faults, data?.faultResult ?: "—")
        bindDetails(data)
    }

    // Keep the view tree and focus intact on the once-per-second report updates.
    private fun select() {
        detail.removeAllViews()
        bindDetails = when (group) {
            1 -> ignition()
            2 -> pressure()
            else -> temperatures()
        }
        bindDetails(dashboard)
    }

    private fun temperatures(): (PhoneSnapshot?) -> Unit {
        detail.item(activity.phoneText("Temperature range  ·  Min – max", 12, PHONE_MUTED))
        val names = listOf("Oil", "Coolant", "ATF", "Charge air")
        val keys = listOf(Channel.OIL.name, Channel.COOLANT.name, Channel.ATF.name, "chargeAir")
        val tracks = PhoneTemperature.entries.map { TemperatureRange(activity).apply { colour = it.color } }
        val labels = names.mapIndexed { index, name ->
            val label = activity.phoneText("", bold = true).apply { gravity = Gravity.END }
            detail.item(activity.phoneBox().apply {
                inset(0, 5)
                minimumHeight = activity.dp(48)
                gravity = Gravity.CENTER_VERTICAL
                item(activity.phoneBox(horizontal = true).apply {
                    item(activity.phoneText(name).apply {
                        compoundDrawablePadding = activity.dp(6)
                        setCompoundDrawablesRelativeWithIntrinsicBounds(
                            activity.phoneIcon(PhoneTemperature.entries[index].icon, PHONE_TEXT, 17), null, null, null
                        )
                    }, weight = 1f)
                    item(label, weight = 1.4f)
                })
                item(tracks[index], top = 7, height = 5)
                setOnClickListener {
                    val sample = dashboard?.samples?.get(keys[index])
                    val extra = PhoneTemperature.entries[index].hint
                    val values = sample?.let { "Min ${it.min} °C   ·   Last ${it.last} °C   ·   Max ${it.max} °C" }
                    message(name, (values ?: "No paired or valid reading.") + "\n\n" + extra)
                }
            })
            label
        }
        val ticks = (0..4).map { activity.phoneText("", 11, PHONE_MUTED) }
        detail.item(activity.phoneBox(horizontal = true).apply {
            ticks.forEachIndexed { i, tick ->
                if (i > 0) item(View(activity), height = 1, weight = 1f)
                addView(tick)
            }
        }, top = 3)
        return { data ->
            val readings = keys.map { data?.samples?.get(it) }
            val (lo, step) = rangeScale(readings.filterNotNull())
            ticks.forEachIndexed { i, tick -> tick.text = activity.getString(R.string.phone_degree, lo + step * i) }
            readings.forEachIndexed { i, value ->
                labels[i].text = value?.let { activity.getString(R.string.phone_range, it.min, it.max) } ?: "—"
                tracks[i].setRange(value, lo, step)
            }
        }
    }

    private fun ignition(): (PhoneSnapshot?) -> Unit {
        fun line(text: List<String>, header: Boolean = false) = activity.phoneBox(horizontal = true).apply {
            minimumHeight = activity.dp(30)
            gravity = Gravity.CENTER_VERTICAL
            text.forEachIndexed { i, value ->
                val cell = if (header) activity.phoneText(value, 11, PHONE_MUTED) else activity.phoneText(value, 13)
                cell.gravity = if (i == 0) Gravity.START else Gravity.END
                item(cell, weight = if (i == 0) .55f else 1f)
            }
            detail.item(this)
        }
        line(listOf("CYL", "LAST", "PEAK", "MISFIRES"), header = true)
        val rows = (1..6).map { line(listOf("C$it", "", "", "")) }
        detail.item(activity.phoneText("Timing test  ·  Signed peak  ·  Cycle counts", 12, PHONE_MUTED), top = 6)
        fun angle(value: Int?) = value?.let {
            String.format(Locale.ROOT, if (it > 0) "%+.1f°" else "%.1f°", it * 3 / 8.0)
        } ?: "—"
        return { data ->
            rows.forEachIndexed { i, row ->
                val sample = data?.samples?.get(PollGroup.KNOCK.channels[i].name)
                (row.getChildAt(1) as TextView).text = angle(sample?.last)
                (row.getChildAt(2) as TextView).text = angle(sample?.peak)
                (row.getChildAt(3) as TextView).text = data?.samples?.get("misfires${i + 1}")?.last?.toString() ?: "—"
            }
        }
    }

    private fun pressure(): (PhoneSnapshot?) -> Unit {
        detail.item(activity.phoneText("Last valid values  ·  Sampled separately", 12, PHONE_MUTED))
        val table = activity.phoneBox(card = true)
        val labels = listOf("Gauge pressure", "Peak boost", "Atmosphere", "Measured A", "Measured B").map { name ->
            val output = activity.phoneText("", bold = true).apply { gravity = Gravity.END }
            table.item(activity.phoneBox(horizontal = true).apply {
                inset(12, 9)
                minimumHeight = activity.dp(42)
                gravity = Gravity.CENTER_VERTICAL
                item(activity.phoneText(name, 14, PHONE_MUTED), weight = 1.2f)
                item(output, weight = 1f)
            })
            output
        }
        detail.item(table, top = 7)
        return { data ->
            labels[0].text = data?.pressure?.last.asBar()
            labels[1].text = data?.peakBoost.asBar()
            labels[2].text = data?.last(Channel.BARO_KPA) ?: "—"
            labels[3].text = data?.last(Channel.PRESSURE_A) ?: "—"
            labels[4].text = data?.last(Channel.PRESSURE_B) ?: "—"
        }
    }

    private fun sensors() {
        val data = dashboard
        val runLabel = data?.let { "  ·  Run ${it.run}" } ?: ""
        val groups = sensorGroups.entries.toList()
        val items = groups.map { (name, channels) ->
            val decoded = data?.let { s -> channels.count { s.checks[it] == "OK" } }
            "$name   ·   ${decoded ?: "—"} / ${channels.size}"
        }
        AlertDialog.Builder(activity).setTitle("Sensor checks$runLabel")
            .setItems(items.toTypedArray()) { _, i ->
                val (name, channels) = groups[i]
                val rows = channels.joinToString("\n\n") { channel ->
                    if (data == null) channel.label else {
                        val check = data.checks[channel] ?: "Untested"
                        "${channel.label}  ·  $check\nLast valid  ${data.last(channel)}"
                    }
                }
                message("$name$runLabel", rows)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun emissions() {
        val data = dashboard ?: return message("Emissions codes",
            "While parked, open Diagnostics on the MMI and choose Faults & catalysts. The phone never starts a scan.")
        val titles = listOf("Stored · engine", "Stored · gearbox", "Pending · engine", "Pending · gearbox")
        val rows = titles.zip(data.codes).joinToString("\n\n") { (title, state) ->
            "$title\n" + if (state == "—") "Not scanned" else state
        }
        message("Emissions  ·  Run ${data.run}", "$rows\n\nRead once on the MMI under Faults & catalysts.")
    }

    private fun message(title: String, text: String) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(text)
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun showReport() {
        // Freeze both views together so Copy cannot unexpectedly switch runs while this dialog is open.
        val text = full
        val compact = summary
        val content = activity.phoneText(compact, 13).apply {
            setTextIsSelectable(true)
            inset(20, 12)
        }
        val scroll = ScrollView(activity).apply { addView(content) }
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.report_title).setView(scroll)
            .setNegativeButton(R.string.close_panel, null)
            .setPositiveButton(R.string.copy_report) { _, _ -> copyReport(text) }
        if (compact != text) dialog.setNeutralButton(R.string.expand_report, null)
        val shown = dialog.show()
        var expanded = false
        shown.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            expanded = !expanded
            content.text = if (expanded) text else compact
            shown.getButton(AlertDialog.BUTTON_NEUTRAL).setText(
                if (expanded) R.string.collapse_report else R.string.expand_report
            )
            scroll.scrollTo(0, 0)
        }
    }

    private fun copyReport(text: String = full) {
        if (text.isEmpty()) return
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText(activity.getString(R.string.report_title), text)
        )
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(activity, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun View.inset(x: Int, y: Int) = setPadding(activity.dp(x), activity.dp(y), activity.dp(x), activity.dp(y))
}

// Extend the common display scale below zero and above 120 °C without clipping extrema.
internal fun rangeScale(readings: List<Stats>): Pair<Int, Int> {
    val min = minOf(0, readings.minOfOrNull { it.min } ?: 0)
    val max = maxOf(120, readings.maxOfOrNull { it.max } ?: 120)
    val lo = floor(min / 10.0).toInt() * 10
    return lo to ceil((max - lo) / 20.0).toInt() * 5
}

private class TemperatureRange(context: Context) : View(context) {
    var colour = PHONE_BLUE
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var low: Float? = null
    private var high = 0f

    fun setRange(stats: Stats?, lo: Int, step: Int) {
        low = stats?.let { (it.min - lo) / (4f * step) }
        high = stats?.let { (it.max - lo) / (4f * step) } ?: 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        val span = width - height
        pen.strokeWidth = height.toFloat()
        pen.color = 0xff26303b.toInt()
        canvas.drawLine(r, r, width - r, r, pen)
        val left = low ?: return
        pen.color = colour
        if (left == high) canvas.drawPoint(r + left * span, r, pen)
        else canvas.drawLine(r + left * span, r, r + high * span, r, pen)
    }
}
