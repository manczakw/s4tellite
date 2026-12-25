package dev.s4tellite.reader

// First whole degree in each band. These colours never trigger alerts.
internal class TemperatureBands private constructor(val green: Int, val yellow: Int, val red: Int) {
    fun colour(celsius: Int?) = when {
        celsius == null -> Ink.GREY
        celsius < green -> Ink.BLUE
        celsius < yellow -> Ink.GREEN
        celsius < red -> Ink.YELLOW
        else -> Ink.RED
    }

    fun encode() = "$green,$yellow,$red"

    // Keep one sample in each band even with a narrow personal scale.
    fun atfDemoTemperatures() = listOf(
        minOf(40, green - 1), 90.coerceIn(green, yellow - 1), 115.coerceIn(yellow, red - 1), red
    )

    companion object {
        // Audi's reference range includes 120 °C.
        val OIL = TemperatureBands(80, 121, 130)

        // DL501 service reference and wet 02E oil recording bands.
        val ATF = TemperatureBands(60, 110, 120)

        fun atfFor(saved: String?) = personalAtf(saved) ?: ATF

        fun personalAtf(input: String?): TemperatureBands? {
            val fields = input?.split(',') ?: return null
            if (fields.size != 3) return null
            val (green, yellow, red) = fields.map { it.trim().toIntOrNull() ?: return null }
            // ATF decodes as one unsigned byte minus 40. Leave room for all four colours.
            if (green <= -40 || green >= yellow || yellow >= red || red > 215) return null
            return TemperatureBands(green, yellow, red)
        }
    }
}

internal data class Drivetrain(val engine: Ink, val gearbox: Ink) {
    companion object {
        fun from(f: PanelFrame, atf: TemperatureBands = TemperatureBands.ATF) = Drivetrain(
            TemperatureBands.OIL.colour(f.values[Channel.OIL]),
            atf.colour(f.values[Channel.ATF])
        )
    }
}

// Shading channels: red for oil, green for ATF,
// blue for the fixed green front axle and rear differential.
internal class DriveArtwork(private val pixels: IntArray, private val front: IntArray, differential: IntArray) {
    companion object {
        const val WIDTH = 1672
        const val HEIGHT = 941
        const val FRONT_WIDTH = 480
        const val FRONT_HEIGHT = 400
        const val DIFF_WIDTH = 160
        const val DIFF_HEIGHT = 144
        private const val DIFF_LEFT = 1040 - DIFF_WIDTH / 2
        private const val DIFF_TOP = 600 - DIFF_HEIGHT / 2
        private const val LEFT = 240
        private const val TOP = 32
    }

    private val fixed = Ink.GREEN.rgb()
    private val background: IntArray

    init {
        require(pixels.size == WIDTH * HEIGHT && front.size == FRONT_WIDTH * FRONT_HEIGHT)
        require(differential.size == DIFF_WIDTH * DIFF_HEIGHT)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = p.channel(16)
            val g = p.channel(8)
            val b = p.channel(0)
            if (r < g || g * 2 <= r || g <= b + 12) continue
            // Retire the old front blocks. Leave the existing propshaft and rear axle in place.
            val x = i % WIDTH
            val y = i / WIDTH
            pixels[i] = if (x >= 563 && y >= 293 && x + y >= 865) {
                fun tint(shift: Int) = (fixed.channel(shift) * r / 255) shl shift
                0xff000000.toInt() or tint(16) or tint(8) or tint(0)
            } else 0xff141416.toInt()
        }
        // Only the new casing overlaps the rear artwork. It never needs a temperature update.
        for (i in differential.indices) {
            if (differential[i] ushr 24 == 0) continue
            val x = DIFF_LEFT + i % DIFF_WIDTH
            val y = DIFF_TOP + i / DIFF_WIDTH
            // Preserve the original 20 px axle strips, slope −2/3 through each flange.
            if (x <= 1010 && onAxle(x - 1010, y - 623)) continue
            if (x >= 1070 && onAxle(x - 1074, y - 578)) continue
            val index = y * WIDTH + x
            pixels[index] = shade(differential[i], pixels[index], 0, 0)
        }
        // Reuse the same background for antialiased edges on every colour change.
        background = IntArray(front.size) { pixels[project(it)] }
    }

    private fun onAxle(dx: Int, dy: Int) = 2 * dx + 3 * dy in -30..30
    private fun project(i: Int) = (TOP + i / FRONT_WIDTH) * WIDTH + LEFT + i % FRONT_WIDTH
    private fun Ink.rgb() = hex.drop(1).toInt(16)
    private fun Int.channel(shift: Int) = (this ushr shift) and 255

    private fun shade(layer: Int, background: Int, oil: Int, atf: Int): Int {
        val alpha = layer ushr 24
        fun blend(shift: Int): Int {
            val lit = (layer.channel(16) * oil.channel(shift) + layer.channel(8) * atf.channel(shift) +
                layer.channel(0) * fixed.channel(shift)) / 255
            val value = (alpha * lit + (255 - alpha) * background.channel(shift)) / 255
            return minOf(value, 255) shl shift
        }
        return 0xff000000.toInt() or blend(16) or blend(8) or blend(0)
    }

    fun render(state: Drivetrain): IntArray {
        val oil = state.engine.rgb()
        val atf = state.gearbox.rgb()
        for (i in front.indices) {
            val layer = front[i]
            if (layer ushr 24 != 0) pixels[project(i)] = shade(layer, background[i], oil, atf)
        }
        return pixels
    }
}
