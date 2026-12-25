package dev.s4tellite.reader

import dev.s4tellite.reader.Channel.*
import dev.s4tellite.reader.Ink.*
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class Ink(val hex: String) {
    WHITE("#fbfbfc"), SILVER("#ccd0d5"), GREY("#9ea6b0"), EDGE("#363a40"), BLACK("#000000"),
    SENSOR_OIL("#ff5261"), SENSOR_COOLANT("#67ceff"), SENSOR_ATF("#f4c578"),
    BLUE("#339aff"), GREEN("#55e6a3"), YELLOW("#ffd33d"), RED("#ff3946"), DIM_RED("#64171d"),
    PANEL("#181a20"), GRID("#2c2e34")
}

internal enum class Anchor { LEFT, CENTER, RIGHT }

// Design coordinates are relative to the application area. Android Auto supplies its own system bar.
internal abstract class PanelDesign {
    protected open val atfBands get() = TemperatureBands.ATF

    companion object {
        const val WIDTH = 800
        const val HEIGHT = 366
        const val STRIP_HEIGHT = 52
        private const val CX = 200
        private const val CY = 169
        private const val RADIUS = 122
        // The small G-meter can redraw between RPM updates. Keep the 64 slats fixed.
        val ribbon = List(64) { i ->
            val height = 14 + (54 * minOf(i, 40) / 40f).roundToInt()
            val x = (26 + i * 11.5f).roundToInt()
            val skew = (height * .16f).roundToInt()
            "M$x 111l$skew -$height h9l-$skew $height Z"
        }
        // Generate the fixed compass bezel once. The longer marks are 30 degrees apart.
        val dialTicks = buildString {
            repeat(60) { index ->
                val angle = index * Math.PI / 30
                fun point(r: Int) = "${CX + (sin(angle) * r).roundToInt()} ${CY - (cos(angle) * r).roundToInt()}"
                append("M${point(if (index % 5 == 0) 126 else 133)}L${point(137)}")
            }
        }
    }

    protected abstract fun label(
        x: Int, y: Int, text: String, size: Int, ink: Ink = WHITE, anchor: Anchor = Anchor.LEFT,
        bold: Boolean = false, maxWidth: Int = 800
    )
    protected abstract fun box(x: Int, y: Int, width: Int, height: Int, ink: Ink, radius: Int = 0)
    protected abstract fun path(data: String, ink: Ink, stroke: Float = 0f, alpha: Int = 255)
    protected open fun slat(index: Int, ink: Ink) = path(ribbon[index], ink)
    protected abstract fun car(x: Int, y: Int, width: Int)
    protected abstract fun drive(x: Int, y: Int, width: Int, state: Drivetrain)
    protected abstract fun symbol(index: Int, x: Int, y: Int, size: Int)

    private fun center(x: Int, y: Int, value: String, size: Int, ink: Ink = WHITE, bold: Boolean = false, width: Int = 800) =
        label(x, y, value, size, ink, Anchor.CENTER, bold, width)
    private fun right(x: Int, y: Int, value: String, size: Int, ink: Ink = WHITE, bold: Boolean = false, width: Int = 800) =
        label(x, y, value, size, ink, Anchor.RIGHT, bold, width)

    private val fluids = listOf(OIL, COOLANT, ATF)
    private fun Int?.degrees() = this?.let { "$it°C" } ?: "—"
    private fun PanelFrame.reading(c: Channel, peak: Boolean = false, unit: String = "°C"): String {
        if (values[c] == null) return "—"
        return (if (peak) peaks else values)[c]?.let { "$it$unit" } ?: "—"
    }

    private fun signed(value: Int?) = value?.let { (if (it > 0) "+" else "") + it + "°" } ?: "—"

    fun paintStrip(panel: Panel, f: PanelFrame) {
        if (panel == Panel.TRACK && f.demo && f.flashOn != null) {
            repeat(10) { box(24 + it * 76, 11, 68, 30, if (f.flashOn) RED else EDGE, 5) }
            return
        }
        val v = f.values
        val outside = "OUTSIDE" to f.reading(AMBIENT)
        fun diff(a: Int?, b: Int?) = if (a == null || b == null) null else a - b
        val slots = when (panel) {
            Panel.EXTERIOR, Panel.DRIVETRAIN -> listOf(outside,
                "ECU SUPPLY" to (v[MODULE_MV]?.let { String.format(Locale.ROOT, "%.1f V", it / 1000.0) } ?: "—"),
                "CHARGE − OUT" to signed(diff(f.hotter, v[AMBIENT])))
            Panel.SIDE -> listOf("COOLANT" to f.reading(COOLANT),
                "BOOST" to if (f.demo) "+0.74 bar" else f.boost.asBar(),
                "BANK GAP" to (diff(v[COOLER_1], v[COOLER_2])?.let { "${kotlin.math.abs(it)}°" } ?: "—"))
            Panel.WARM -> listOf(outside, "CHARGE AIR" to f.hotter.degrees(),
                "OIL − COOLANT" to signed(diff(v[OIL], v[COOLANT])))
            Panel.TRACK -> listOf("PEAK BOOST" to if (f.demo) "+0.86 bar" else f.boostPeak.asBar(),
                "PEAK CHARGE AIR" to f.hotterPeak.degrees())
        }
        val width = WIDTH / slots.size
        slots.forEachIndexed { index, (name, value) ->
            val x = index * width
            if (index > 0) box(x, 12, 1, 28, EDGE)
            if (panel == Panel.EXTERIOR && index == 2) {
                phoneStrip(x, f.instruments)
                return@forEachIndexed
            }
            // Reserve room for units and keep the label anchored while values change.
            val split = x + width / 2 + when (name) {
                "BOOST", "PEAK BOOST" -> -29
                "CHARGE − OUT", "OIL − COOLANT", "PEAK CHARGE AIR" -> 28
                "CHARGE AIR", "ECU SUPPLY" -> 5
                else -> -5
            }
            right(split, 33, name, 16, SILVER, true, split - x - 12)
            label(split + 11, 36, value, 26, WHITE, bold = true, maxWidth = x + width - split - 23)
        }
    }

    private fun phoneStrip(x: Int, data: MotionPanel) {
        val phone = data.phone
        val charging = phone.status == "Charging"
        val battery = when {
            charging -> GREEN
            phone.low -> YELLOW
            phone.status == "—" -> GREY
            else -> WHITE
        }
        // The tint reports Android's device-wide thermal state, independent of the battery °C.
        val temperature = when (phone.thermal) {
            "Light", "Moderate" -> YELLOW
            "Severe", "Critical", "Emergency", "Shutdown" -> RED
            else -> WHITE
        }
        label(x + 12, 33, "PHONE", 16, SILVER, bold = true, maxWidth = 63)
        box(x + 82, 16, 33, 22, battery, 4)
        box(x + 117, 22, 3, 10, battery, 1)
        if (charging) {
            path("M${x + 101} 18l-10 11h7l-2 7 11-12h-7Z", BLACK)
        } else {
            box(x + 85, 19, 27, 16, BLACK, 2)
            phone.percent?.let { box(x + 87, 21, (23 * it / 100f).roundToInt(), 12, battery, 1) }
        }
        center(x + 160, 36, data.battery, 23, if (phone.percent == null) GREY else battery, true, 70)
        center(x + 227, 36, phone.batteryC?.roundToInt().degrees(), 23,
            if (phone.batteryC == null) GREY else temperature, true, 58)
    }

    fun paintPanel(panel: Panel, frame: PanelFrame) {
        box(0, 0, WIDTH, HEIGHT, BLACK)
        when (panel) {
            Panel.EXTERIOR, Panel.DRIVETRAIN -> exterior(frame, cutaway = panel == Panel.DRIVETRAIN)
            Panel.SIDE -> side(frame)
            Panel.WARM -> history(frame)
            Panel.TRACK -> track(frame)
        }
        val state = if (frame.demo) "DEMO" else frame.status.uppercase(Locale.ROOT) + " · UNVERIFIED"
        center(WIDTH / 2, HEIGHT - 5, state, 17, SILVER, true, 388)
    }

    fun paintPhoneTest(data: MotionPanel) {
        motionDial(data)
        motionStatus(data, WIDTH / 2)
    }

    protected fun motionDial(data: MotionPanel) = dial(data, CX, CY, RADIUS)

    protected open fun dial(data: MotionPanel, cx: Int, cy: Int, radius: Int) {
        val small = radius < RADIUS
        fun disc(x: Int, y: Int, r: Int, ink: Ink) = box(x - r, y - r, 2 * r, 2 * r, ink, r)
        disc(cx, cy, radius, GREY)
        disc(cx, cy, radius - 2, PANEL)
        disc(cx, cy, radius / 2, EDGE)
        disc(cx, cy, radius / 2 - 2, PANEL)
        path("M${cx - radius} ${cy}H${cx + radius}M$cx ${cy - radius}V${cy + radius}", EDGE, 2f)
        if (small) {
            path("M${cx - 5} ${cy - radius - 3}h10l-5 9Z", RED)
        } else {
            path(dialTicks, SILVER, 2f)
            path("M194 30H206L200 44Z", RED)
            center(CX, 21, "ACCEL", 18, WHITE, true)
            center(CX, 337, "BRAKE", 18, WHITE, true)
            center(39, 177, "L", 23, SILVER, true)
            center(361, 177, "R", 23, SILVER, true)
            label(209, 98, "0.5", 16, GREY, bold = true)
            label(209, 283, "1 g", 16, SILVER, bold = true)
        }
        val (right, forward) = data.dot(radius) ?: return
        val x = cx + right
        val y = cy - forward
        val dot = if (small) 2 else 4
        disc(cx, cy, dot, SILVER)
        path("M$cx $cy L$x $y", RED, if (small) 3f else 4f)
        disc(x, y, dot * 4, DIM_RED)
        disc(x, y, dot * 3, RED)
        disc(x, y, dot * 3 / 2, WHITE)
    }

    protected fun motionStatus(data: MotionPanel, footerX: Int) {
        fun pair(y: Int, left: String, right: String, size: Int, ink: Ink = WHITE) {
            center(497, y, left, size, ink, true, 182)
            center(691, y, right, size, ink, true, 182)
        }
        fun rule(y: Int) = box(412, y, 364, 1, EDGE)
        pair(25, "G-FORCE", "PEAK", 17, SILVER)
        center(497, 79, data.totalG.asG(), 49, WHITE, true, 182)
        center(691, 79, data.motion.peakG.asG(), 40, SILVER, true, 182)
        rule(97)
        pair(127, "BATTERY", "BATTERY TEMP", 17, SILVER)
        pair(169, data.battery, data.temperature, 36)
        center(594, 200, "${data.phone.status} · ${data.phone.power}", 21, SILVER, true, 364)
        rule(216)
        fun row(y: Int, key: String, value: String, connected: Boolean = false) {
            label(416, y, key, 18, SILVER, bold = true, maxWidth = 162)
            right(772, y, value, 22, if (connected) GREEN else WHITE, true, 188)
        }
        row(249, "THROTTLING", data.phone.thermal)
        row(287, "ANDROID AUTO", data.projection, data.projecting == true)
        row(325, "VGATE", data.vgate, data.vgate == "Live")
        val state = "PHONE · ${data.motion.status.uppercase(Locale.ROOT)} · UNVERIFIED"
        center(footerX, HEIGHT - 5, state, 17, SILVER, true, 388)
    }

    private fun exterior(f: PanelFrame, cutaway: Boolean) {
        if (cutaway) drive(110, 2, 604, Drivetrain.from(f, atfBands)) else car(155, 15, 490)
        repeat(4) { i ->
            val x = if (i < 2) 81 else 719
            val y = if (i % 2 == 0) 7 else 177
            val channel = fluids.getOrNull(i)
            val name = channel?.name ?: "CHARGE AIR"
            val reading = channel?.let { f.reading(it) } ?: f.hotter.degrees()
            val peak = if (channel != null) "Peak " + f.reading(channel, true) else {
                val bank = when (f.hotterBank) { 0 -> "Tie"; 1 -> "B1"; 2 -> "B2"; else -> "—" }
                "$bank · Peak " + (f.hotterPeak?.let { "$it°" } ?: "—")
            }
            symbol(if (i == 3) 4 else i, x - 15, y + 5, 30)
            center(x, y + 57, name, 20, SILVER, true, 146)
            center(x, y + 113, reading, 52, WHITE, true, 146)
            center(x, y + 144, peak, 18, SILVER, width = 145)
            if (i % 2 == 0) box(x - 58, 173, 116, 1, EDGE)
        }
    }

    // A real-time x axis for both rolling charts. A missing sample starts a new path.
    private fun <P : HistoryPoint> trace(
        points: List<P>, end: Int, span: Int, left: Int, right: Int, bottom: Int,
        ink: Ink, ordinate: (Int) -> Int, value: (P) -> Int?
    ) {
        val line = StringBuilder()
        var last: Pair<Int, Int>? = null
        var start: Int? = null
        var gap = false
        for (point in points) {
            val age = end - point.seconds
            if (age !in 0..span) continue
            val v = value(point)
            if (v == null) {
                last = null
                gap = true
                continue
            }
            val x = right - (age * (right - left).toFloat() / span).roundToInt()
            val y = ordinate(v)
            if (start == null) start = x
            line.append(if (last == null) "M" else "L").append(x).append(' ').append(y)
            last = x to y
        }
        if (line.isEmpty()) return
        if (!gap && last != null && span == 60) path("${line}V${bottom}H${start}Z", ink, alpha = 32)
        path(line.toString(), BLACK, 6f)
        path(line.toString(), ink, 3.5f)
        last?.let { (x, y) -> marker(x, y, ink) }
    }

    private fun marker(x: Int, y: Int, ink: Ink) {
        if (ink == WHITE) path("M$x ${y - 7}l7 7-7 7-7-7z", ink)
        else box(x - 6, y - 6, 12, 12, ink, 6)
    }

    private fun side(f: PanelFrame) {
        label(20, 32, "CHARGE AIR", 21, SILVER, bold = true)
        right(365, 32, "Last 5 min", 19, SILVER)
        val points = f.coolers.filter { it.seconds >= f.seconds - 300 }
        val temps = points.flatMap { listOfNotNull(it.bank1, it.bank2) }
        val low = Math.floorDiv((temps.minOrNull() ?: 0) - 1, 5) * 5
        val step = maxOf(5, ((temps.maxOrNull() ?: low) - low + 9) / 10 * 5)
        fun y(t: Int) = 220 - (74f * (t - low) / step).roundToInt()
        repeat(3) { i ->
            val t = low + i * step
            if (temps.isNotEmpty()) right(59, y(t) + 6, "$t°", 18, SILVER, width = 55)
            box(68, y(t), 291, 1, GRID)
        }
        repeat(6) { box(68 + it * 58, 72, 1, 148, GRID) }
        trace(points, f.seconds, 300, 68, 358, 220, SENSOR_COOLANT, ::y) { it.bank1 }
        trace(points, f.seconds, 300, 68, 358, 220, WHITE, ::y) { it.bank2 }
        listOf(COOLER_1, COOLER_2).forEachIndexed { i, channel ->
            val x = 99 + i * 184
            val ink = if (i == 0) SENSOR_COOLANT else WHITE
            marker(x - 49, 260, ink)
            center(x + 11, 267, "BANK ${i + 1}", 19, ink, true)
            center(x, 319, f.reading(channel), 44, ink, true, 162)
        }
        box(384, 10, 1, 319, EDGE)
        // The live table requires a complete, fresh six-cylinder comparison. Never use spark advance here.
        val channels = PollGroup.KNOCK.channels
        if (!f.demo && !f.hasKnock) return coolingAndMisfires(f)
        center(422, 55, "CYL", 16, SILVER, true)
        center(559, 26, if (f.demo) "KNOCK RETARD" else "KNOCK ADJ · TEST", 17, SILVER, true)
        center(559, 55, "NOW", 16, SILVER, true)
        center(639, 55, "PEAK", 16, SILVER, true)
        center(737, 26, "MISFIRES", 17, SILVER, true)
        center(737, 55, "CYCLE", 16, SILVER, true)
        val current = if (f.demo) listOf(0, 8, 15, 30, 0, 8) else channels.map { f.values.getValue(it) }
        val peak = if (f.demo) listOf(15, 23, 23, 38, 8, 15) else channels.map { f.peaks.getValue(it) }
        fun angle(v: Int) = if (f.demo) "${v / 10}.${v % 10}°" else
            String.format(Locale.ROOT, if (v > 0) "%+.1f°" else "%.1f°", v * 3 / 8.0)
        val scale = peak.maxOf { kotlin.math.abs(it) }.coerceAtLeast(1)
        repeat(6) { i ->
            val row = 96 + 45 * i
            box(403, row - 30, 382, 1, GRID)
            center(422, row, (i + 1).toString(), 22, SILVER)
            box(450, row - 13, 61, 6, GRID, 3)
            val width = (kotlin.math.abs(current[i]) * 61 / scale).coerceAtMost(61)
            if (width > 0) box(450, row - 13, width, 6, SENSOR_COOLANT, 3)
            center(559, row, angle(current[i]), 24, WHITE, true, 75)
            center(639, row, angle(peak[i]), 23, SILVER, width = 74)
            center(737, row, f.misfires[i + 1]?.toString() ?: "—", 25, WHITE, true, 98)
        }
    }

    private fun coolingAndMisfires(f: PanelFrame) {
        center(520, 31, "PEAK", 17, SILVER, true)
        center(624, 31, "Δ 5 MIN", 17, SILVER, true)
        center(734, 31, "Δ OUTSIDE", 17, SILVER, true)
        listOf(COOLER_1, COOLER_2).forEachIndexed { i, c ->
            val y = 75 + i * 44
            val ink = if (i == 0) SENSOR_COOLANT else WHITE
            val delta = f.values[c]?.let { t -> f.values[AMBIENT]?.let { t - it } }
            marker(416, y - 8, ink)
            label(432, y, "B${i + 1}", 21, ink, bold = true)
            center(520, y, f.reading(c, true, "°"), 28, ink, true, 86)
            center(624, y, signed(f.change5m(c)), 28, ink, true, 96)
            center(734, y, signed(delta), 28, ink, true, 96)
        }
        box(404, 140, 378, 1, EDGE)
        center(593, 173, "MISFIRES · DRIVE CYCLE", 19, SILVER, true)
        repeat(6) { i ->
            val x = 413 + (i % 3) * 128
            val y = 224 + (i / 3) * 55
            label(x, y, "C${i + 1}", 18, SILVER)
            center(x + 72, y + 1, f.misfires[i + 1]?.toString() ?: "—", 31, WHITE, true, 80)
        }
        center(593, 325, "Knock retard unavailable", 18, GREY)
    }

    private fun PanelFrame.gear() = values[GEAR_INDEX]?.takeUnless { it == 0 }?.toString() ?: "—"

    private fun track(f: PanelFrame) {
        repeat(9) { i -> center(32 + 92 * i, 33, if (i == 0) "0" else "${i}k", 19, SILVER, true) }
        val rpm = f.values[RPM]
        val segments = rpm?.let { (it * 64 / 8000f).roundToInt().coerceIn(0, 64) } ?: 0
        // Display boundaries. No assumption about a rev limit or selector mode.
        val color = when {
            rpm == null || rpm < 5000 -> WHITE
            rpm < 6000 -> YELLOW
            f.demo && f.flashOn == false -> DIM_RED
            else -> RED
        }
        repeat(ribbon.size) { i ->
            val fill = when {
                i >= segments -> EDGE
                i == segments - 1 -> WHITE
                else -> color
            }
            slat(i, fill)
        }
        center(133, 145, "RPM", 19, SILVER, true)
        center(133, 232, rpm?.toString() ?: "—", 76, WHITE, true, 220)
        box(252, 137, 1, 99, EDGE)
        center(330, 145, "GEAR INDEX", 18, SILVER, true, 143)
        center(330, 240, f.gear(), 108, WHITE, true, 140)
        box(409, 137, 1, 99, EDGE)
        center(523, 145, "BOOST · bar", 19, SILVER, true)
        center(523, 229, if (f.demo) "+0.74" else f.boost.asBar(unit = false), 62, WHITE, true, 210)
        box(637, 137, 1, 99, EDGE)
        center(712, 145, f.instruments.trackLabel, 20, SILVER, true, 140)
        dial(f.instruments, 712, 202, TRACK_DIAL_RADIUS)
        box(26, 259, 748, 1, EDGE)
        val count = 4
        repeat(count) { i ->
            val x = (2 * i + 1) * WIDTH / (count * 2)
            val channel = fluids.getOrNull(i)
            center(x, 287, channel?.name ?: "CHARGE AIR", 19, SILVER, true)
            center(x, 329, channel?.let { f.reading(it) } ?: f.hotter.degrees(), 39, WHITE, true, 185)
        }
    }

    private fun history(f: PanelFrame) {
        val series = fluids
        val samples = f.history
        val first = samples.firstOrNull { it.oil != null || it.coolant != null || it.atf != null }?.seconds ?: 0
        val elapsed = (samples.lastOrNull()?.seconds ?: 0) - first
        val minutes = when {
            elapsed <= 300 -> 5
            elapsed <= 600 -> 10
            else -> 20
        }
        var min = Int.MAX_VALUE
        var max = Int.MIN_VALUE
        fun include(value: Int?) {
            if (value == null) return
            min = minOf(min, value)
            max = maxOf(max, value)
        }
        samples.forEach {
            include(it.oil)
            include(it.coolant)
            include(it.atf)
        }
        val empty = min > max
        // Five evenly spaced intervals. Tighten the scale during a cold start.
        fun lowerBound(step: Int) = Math.floorDiv(min - 1, step) * step
        val step = if (empty) 20 else listOf(2, 5, 10, 20, 25, 30, 40, 50, 60).first {
            lowerBound(it) + 5 * it >= max
        }
        val low = if (empty) 0 else lowerBound(step)
        val span = 60 * minutes
        fun x(t: Int) = 64 + ((t - first) * 444f / span).roundToInt()
        fun y(degrees: Int) = 288 - ((degrees - low) * 256f / (step * 5)).roundToInt()
        repeat(6) { i ->
            val degrees = low + i * step
            box(64, y(degrees), 444, 1, GRID)
            right(53, y(degrees) + 6, "$degrees°", 18, SILVER, width = 51)
        }
        repeat(6) { i ->
            val minute = i * minutes / 5
            val px = x(first + minute * 60)
            box(px, 32, 1, 256, GRID)
            if (i == 5) center(px - 10, 323, "$minute min", 18, SILVER, width = 68)
            else center(px, 323, minute.toString(), 18, SILVER)
        }
        box(542, 13, 1, 319, EDGE)
        series.forEachIndexed { i, c ->
            val ink = listOf(SENSOR_OIL, SENSOR_COOLANT, SENSOR_ATF)[i]
            val top = 36 + i * 112
            fun point(px: Int, py: Int) {
                when (c) {
                    OIL -> box(px - 6, py - 6, 12, 12, ink, 6)
                    COOLANT -> path("M$px ${py - 7}l7 7-7 7-7-7z", ink)
                    else -> box(px - 5, py - 5, 10, 10, ink)
                }
            }
            val trace = StringBuilder()
            var connected = false
            var baseline: Int? = null
            val markers = mutableListOf<Pair<Int, Int>>()
            samples.forEachIndexed { index, sample ->
                val v = when (c) { OIL -> sample.oil; COOLANT -> sample.coolant; else -> sample.atf }
                if (v == null) {
                    connected = false
                    baseline = null
                } else {
                    if (baseline == null) baseline = v
                    val px = x(sample.seconds)
                    val py = y(v)
                    trace.append(if (connected) "L" else "M").append(px).append(' ').append(py)
                    if (!connected || index == samples.lastIndex || index % maxOf(1, samples.size / 3) == 0)
                        markers.add(px to py)
                    connected = true
                }
            }
            if (trace.isNotEmpty()) {
                if (c == OIL && samples.size > 1 && samples.all { it.oil != null }) {
                    path("${trace}V288H${x(samples.first().seconds)}Z", ink, alpha = 18)
                }
                path(trace.toString(), BLACK, 7f)
                path(trace.toString(), ink, 3.5f)
                markers.forEach { (px, py) -> point(px, py) }
            }
            point(572, top - 6)
            label(590, top, c.name, 22)
            val v = f.values[c]
            label(564, top + 54, v?.toString() ?: "—", 48, bold = true, maxWidth = 78)
            if (v != null) label(if (v in 0..99) 633 else 644, top + 53, "°C", 23)
            val delta = if (elapsed < 300) "Δ " + signed(baseline?.let { v?.minus(it) })
                else "5 min " + signed(f.change5m(c))
            right(785, top + 32, delta, 18, ink, bold = true, width = 108)
            right(778, top + 56, "Peak " + f.reading(c, true, "°"), 18, SILVER, width = 96)
            if (i != 2) box(564, top + 78, 214, 1, EDGE)
        }
        if (empty) {
            box(142, 134, 288, 52, PANEL, 8)
            center(286, 167, "No temperature data", 21)
        }
    }
}

internal val sensorSymbols = listOf(
    "M2 11h6l6 5 10-5 3 2-12 11H8L2 17ZM7 7h9m-4.5 0v7M28 17q-5 7 0 7t0-7Z",
    "M13 16V5a3 3 0 0 1 6 0v11a5 5 0 1 1-6 0ZM16 9v11m6-14h4m-4 5h4M2 27q3-3 7 0t7 0t7 0t7 0",
    "M12 5l1-3h6l1 3 4 2 3-1 3 5-2 3v4l2 3-3 5-3-1-4 2-1 3h-6l-1-3-4-2-3 1-3-5 2-3v-4l-2-3 3-5 3 1ZM22 16a6 6 0 1 1-12 0 6 6 0 1 1 12 0",
    "M2 11h13a4 4 0 1 0-4-4M2 16h23a4 4 0 1 0-4-4M5 21h14a4 4 0 1 1-4 4",
    "M4 7h24v18H4zM1 12h3m24 8h3M9 10v12m5-12v12m5-12v12m5-12v12"
)
