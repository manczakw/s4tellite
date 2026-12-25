package dev.s4tellite.reader

internal enum class StripMode { UNKNOWN, RESERVED, EXPOSED, COVERED, BESIDE }

internal data class StripSpace(
    val mode: StripMode, val height: Int, val width: Int, val safeHeight: Int, val gap: Int,
    val stripWidth: Int = width
)

// The main instruments always stay within the intersection of the known host bounds.
internal class SurfaceStrip {
    private var expands = false

    // The host gives us no button rectangle. Recognise the full-width two-arrow layout
    // by its three equal margins and tall top inset.
    // Unknown, cropped or side-by-side surfaces keep the in-bounds layout.
    fun buttonBand(left: Int, top: Int, right: Int, bottom: Int): Int {
        if (left <= 0 || kotlin.math.abs(left - right) > 2 || kotlin.math.abs(left - bottom) > 2) return 0
        return if (top in 6 * left..9 * left) top else 0
    }

    fun layout(width: Int, height: Int, gap: Int, known: Boolean, buttonBand: Int = 0): StripSpace {
        val row = PanelDesign.STRIP_HEIGHT
        val fit = minOf(width * row / PanelDesign.WIDTH, height * row / (PanelDesign.HEIGHT + row))
        fun result(mode: StripMode, pixels: Int = 0) = StripSpace(mode, pixels, width, height, gap)
        if (!known || fit <= 0) return result(StripMode.UNKNOWN)
        // Keep two square button slots clear, including while the host hides them.
        // This space is drawable but overlays can obscure it. Only auxiliary readings go here.
        if (buttonBand > 0 && buttonBand * 3 <= height && buttonBand * 8 <= width) {
            val available = width - 2 * buttonBand
            if (buttonBand * PanelDesign.WIDTH >= available * row) {
                return StripSpace(StripMode.BESIDE, buttonBand, width, height, gap, available)
            }
        }
        if (gap >= fit) {
            expands = true
            return result(StripMode.EXPOSED, gap)
        }
        // Once the arrows reclaim a known gap, leave the instruments in place.
        return if (expands) result(StripMode.COVERED) else result(StripMode.RESERVED, fit)
    }
}
