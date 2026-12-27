package dev.s4tellite.reader

import java.util.Locale

// Keep the full 1/32 kPa resolution until the last formatting step. A and B have no verified bank order.
internal fun gaugePressure(a: Int?, b: Int?, baroKpa: Int?): Int? {
    if (a == null || b == null || baroKpa == null || baroKpa <= 0) return null
    return maxOf(a, b) - 32 * baroKpa
}

// Half of 0.01 bar in 1/32 kPa counts. Never show signed zero or call it vacuum.
internal const val HALF_BAR_DIGIT = 16

internal fun Int?.asBar(unit: Boolean = true): String {
    if (this == null) return "—"
    val number = if (this > -HALF_BAR_DIGIT && this < HALF_BAR_DIGIT) "0.00" else String.format(Locale.ROOT, "%+.2f", this / 3200.0)
    return if (unit) "$number bar" else number
}

internal enum class Panel(val title: String) {
    // Keep DRIVETRAIN as the stored name so existing preferences open the new cutaway.
    DRIVETRAIN("Exterior Cutaway"), EXTERIOR("Exterior Plus"), WARM("Warm-up history"),
    SIDE("Charge & timing"), TRACK("Track ribbon");

    val usesMotion get() = this == TRACK
    val showsPhone get() = this == DRIVETRAIN || this == EXTERIOR

    fun step(delta: Int): Panel = entries[Math.floorMod(ordinal + delta % entries.size, entries.size)]

    companion object {
        const val LAST_USED = "lastUsed"
        val first get() = entries.first()
        fun saved(name: String?, fallback: Panel = first) = entries.firstOrNull { it.name == name } ?: fallback
        fun starting(choice: String?, last: String?) = saved(if (choice == LAST_USED) last else choice)
    }
}

// Only an established link can wait for a brief return to the same host session.
internal class CockpitLaunch(val first: Panel, val automatic: Boolean) {
    enum class Action { CONNECT, RESUME, IDLE }

    val pauseLimitMs = Channel.OIL.freshMs()
    private var pending = automatic
    private var resumeBefore = 0L

    fun onShow(nowMs: Long, running: Boolean): Action {
        val action = when {
            running && nowMs < resumeBefore -> Action.RESUME
            pending -> Action.CONNECT
            else -> Action.IDLE
        }
        clear()
        return action
    }

    fun clear() {
        pending = false
        resumeBefore = 0L
    }

    fun onHide(nowMs: Long, running: Boolean, polling: Boolean): Boolean {
        pending = automatic && running
        resumeBefore = if (running && polling) nowMs + pauseLimitMs else 0L
        return resumeBefore > 0
    }
}

// Monotonic time since this connection began. A null channel breaks its trace.
internal const val CHANGE_SECONDS = 5 * 60
internal interface HistoryPoint { val seconds: Int }
internal data class ThermalPoint(override val seconds: Int, val oil: Int?, val coolant: Int?, val atf: Int?) : HistoryPoint
internal data class BankPoint(override val seconds: Int, val bank1: Int?, val bank2: Int?) : HistoryPoint

internal data class PanelFrame(
    val values: Map<Channel, Int>,
    val peaks: Map<Channel, Int>,
    val history: List<ThermalPoint>,
    val status: String,
    val demo: Boolean = false,
    val seconds: Int = history.lastOrNull()?.seconds ?: 0,
    val coolers: List<BankPoint> = emptyList(),
    val hotterPeak: Int? = null,
    val boostPeak: Int? = null,
    val misfires: Map<Int, Int> = emptyMap(),
    val flashOn: Boolean? = null,
    val instruments: MotionPanel = MotionPanel()
) {
    val boost: Int? get() = gaugePressure(values[Channel.PRESSURE_A], values[Channel.PRESSURE_B], values[Channel.BARO_KPA])
    // Use the display precision so a rounded zero is never labelled vacuum.
    val pressureLabel get() = if (!demo && (boost ?: 0) <= -HALF_BAR_DIGIT) "VACUUM" else "BOOST"
    val hasKnock get() = PollGroup.KNOCK.channels.all { it in values && it in peaks }

    fun withDemoTemperature(channel: Channel, celsius: Int): PanelFrame {
        require(demo && (channel == Channel.OIL || channel == Channel.ATF))
        return copy(
            values = values + (channel to celsius),
            peaks = peaks + (channel to maxOf(peaks.getValue(channel), celsius))
        )
    }

    // Monitor replaces both slots with each 01 77 reply, including partial replies.
    val hotterBank: Int? get() {
        val first = values[Channel.COOLER_1] ?: return null
        val second = values[Channel.COOLER_2] ?: return null
        return when {
            first > second -> 1
            second > first -> 2
            else -> 0
        }
    }

    val hotter: Int? get() = when (hotterBank) {
        0, 1 -> values[Channel.COOLER_1]
        2 -> values[Channel.COOLER_2]
        else -> null
    }

    fun change5m(channel: Channel): Int? {
        if (seconds < CHANGE_SECONDS) return null
        val now = values[channel] ?: return null
        fun <P : HistoryPoint> change(points: List<P>, read: (P) -> Int?): Int? {
            for (index in points.indices.reversed()) {
                val point = points[index]
                val then = read(point) ?: return null
                if (point.seconds <= seconds - CHANGE_SECONDS) return now - then
            }
            return null
        }
        return when (channel) {
            Channel.OIL -> change(history) { it.oil }
            Channel.COOLANT -> change(history) { it.coolant }
            Channel.ATF -> change(history) { it.atf }
            Channel.COOLER_1 -> change(coolers) { it.bank1 }
            Channel.COOLER_2 -> change(coolers) { it.bank2 }
            else -> null
        }
    }

    companion object {
        // The 18-minute desktop fixture is a finished frame. Never send it through LiveSession or Monitor.
        fun demo(): PanelFrame {
            val oil = listOf(5, 9, 15, 21, 28, 35, 43, 51, 60, 67, 74, 80, 85, 90, 94, 97, 98, 97, 96)
            val coolant = listOf(5, 12, 22, 33, 45, 54, 62, 70, 78, 84, 89, 92, 94, 92, 90, 91, 93, 92, 91)
            val atf = listOf(8, 10, 13, 16, 20, 25, 30, 35, 40, 47, 51, 55, 59, 63, 66, 70, 73, 76, 78)
            val bank1 = listOf(31, 33, 35, 34, 36, 39, 43, 42, 40, 39, 37, 36, 37)
            val bank2 = listOf(33, 34, 36, 37, 39, 41, 44, 43, 42, 40, 38, 38, 39)
            return PanelFrame(
                values = mapOf(
                    Channel.OIL to oil.last(), Channel.COOLANT to coolant.last(), Channel.ATF to atf.last(),
                    Channel.INTAKE to 34, Channel.COOLER_1 to 37, Channel.COOLER_2 to 39,
                    Channel.COOLANT_2 to 86, Channel.AMBIENT to 16, Channel.RPM to 3260,
                    Channel.GEAR_INDEX to 3, Channel.MODULE_MV to 14_100
                ),
                peaks = mapOf(
                    Channel.OIL to oil.max(), Channel.COOLANT to coolant.max(), Channel.ATF to atf.max(),
                    Channel.INTAKE to 41, Channel.COOLER_1 to 43, Channel.COOLER_2 to 44,
                    Channel.COOLANT_2 to 88, Channel.AMBIENT to 17
                ),
                history = oil.indices.map { ThermalPoint(it * 60, oil[it], coolant[it], atf[it]) },
                status = "DEMO",
                demo = true,
                coolers = bank1.indices.map { BankPoint(780 + it * 25, bank1[it], bank2[it]) },
                hotterPeak = 44,
                misfires = mapOf(1 to 0, 2 to 1, 3 to 0, 4 to 2, 5 to 0, 6 to 0),
                instruments = MotionPanel(MotionReading(.28f, .34f, .62f, "Live"),
                    phone = PhoneVitals(78, 34f, "Charging", "Wireless", "None"))
            )
        }
    }
}
