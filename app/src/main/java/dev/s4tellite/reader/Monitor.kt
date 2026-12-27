package dev.s4tellite.reader

import java.util.Locale
import kotlin.math.abs

internal enum class Page(val title: String) {
    HOME("Diagnostics"), OVERVIEW("S4 overview"),
    ENGINE("Oil & coolant"), GEARBOX("Gearbox & intake"), COOLERS("Charge coolers"),
    FUEL("Fuel & ignition"), FAULTS("Faults & catalysts"), STATUS("Session")
}

internal data class Line(val title: String, val text: String, val destination: Page? = null)

internal enum class Instrument(val label: String, val channel: Channel, val page: Page) {
    OIL("Engine oil", Channel.OIL, Page.ENGINE),
    COOLANT("Coolant", Channel.COOLANT, Page.ENGINE),
    GEARBOX("Gearbox", Channel.ATF, Page.GEARBOX),
    INTAKE("Intake", Channel.INTAKE, Page.GEARBOX),
    COOLER_1("Cooler B1", Channel.COOLER_1, Page.COOLERS),
    COOLER_2("Cooler B2", Channel.COOLER_2, Page.COOLERS),
    COOLANT_2("Coolant S2", Channel.COOLANT_2, Page.ENGINE),
    AMBIENT("Outside", Channel.AMBIENT, Page.GEARBOX)
}

internal data class Gauge(val instrument: Instrument, val value: Int?, val peak: Int?, val showPeaks: Boolean) {
    val display get() = if (showPeaks) peak else value
}

private const val FRESH_MS = 10_000L
private const val AMBIENT_FRESH_MS = 30_000L
private const val HISTORY_SECONDS = 20 * 60
private val historyChannels = setOf(Channel.OIL, Channel.COOLANT, Channel.ATF)
private val coolerChannels = setOf(Channel.COOLER_1, Channel.COOLER_2)
private val pressureChannels = setOf(Channel.PRESSURE_A, Channel.PRESSURE_B)
private val knockChannels = PollGroup.KNOCK.channels.toSet()
internal fun Channel.freshMs(incremental: Boolean = true) = when {
    incremental && (this == Channel.AMBIENT || this == Channel.BARO_KPA) -> AMBIENT_FRESH_MS
    this in pressureChannels -> 2_000L
    this in knockChannels -> 6_000L
    else -> FRESH_MS
}
private data class Measurement(val value: Int, val expiresAt: Long)
private data class SessionStatus(val compact: String, val description: String)

// One car session, shared by every screen. A reply updates only the channels it covers.
internal class Monitor {
    private val checks = ConnectionChecks()
    private val current = mutableMapOf<Channel, Measurement>()
    private val misfires = mutableMapOf<Int, Measurement>()
    private val peaks = mutableMapOf<Channel, Int>()
    private val history = ArrayDeque<ThermalPoint>()
    private var historySnapshot: List<ThermalPoint>? = null
    private val coolers = ArrayDeque<BankPoint>()
    private var hotterPeak: Int? = null
    private var boostPeak: Int? = null
    private var connectedAt: Long? = null
    private var state = SessionStatus("Off", "Off · Press to connect")
    private var cycles = 0
    private var duration = 0L
    private var incremental = false
    var showPeaks = false
    var setupFailed = false
        private set

    // Keep temperature history and peaks, but never replay old Track inputs on return.
    fun resume() {
        current.remove(Channel.RPM)
        current.remove(Channel.GEAR_INDEX)
        current.keys.removeAll(pressureChannels)
    }

    fun update(event: LiveEvent, now: Long) {
        if (event is LiveEvent.Retry || event is LiveEvent.Stopped) checks.clear()
        else checks.record(event)
        setupFailed = event is LiveEvent.Stopped && event.needsSetup
        if (event == LiveEvent.Connecting || event is LiveEvent.Retry || event is LiveEvent.Stopped) {
            connectedAt = if (event == LiveEvent.Connecting) now else null
            current.clear()
            misfires.clear()
            history.clear()
            historySnapshot = null
            coolers.clear()
            hotterPeak = null
            boostPeak = null
            peaks.clear()
            cycles = 0
            duration = 0
            incremental = false
        }
        state = when (event) {
            LiveEvent.Connecting -> SessionStatus("Connecting", "Connecting…")
            LiveEvent.Checking -> SessionStatus("Checking", "Setting up adapter…")
            LiveEvent.Discovery -> SessionStatus("Discovery", "Checking supported sensors…")
            is LiveEvent.Protocol -> state
            LiveEvent.FirstCoolant -> SessionStatus("Reading", "Reading coolant…")
            LiveEvent.Identifying -> SessionStatus("Checking", "Checking controllers…")
            LiveEvent.FirstSweep -> SessionStatus("Reading", "Reading sensors…")
            is LiveEvent.Monitors, is LiveEvent.Inventory, is LiveEvent.Faults -> state
            is LiveEvent.Retry -> SessionStatus("Retry", "Reconnecting in ${event.seconds} s")
            is LiveEvent.Stopped -> {
                showPeaks = false
                val compact = when {
                    event.needsSetup -> "Setup"
                    event.reason.startsWith("Off") -> "Off"
                    else -> "Stopped"
                }
                SessionStatus(compact, event.reason)
            }
            is LiveEvent.Misfire -> {
                if (event.cylinder in 1..6) {
                    if (event.count == null || event.count < 0 || event.elapsedMs !in 0 until FRESH_MS) {
                        misfires.remove(event.cylinder)
                    } else {
                        misfires[event.cylinder] = Measurement(event.count, now - event.elapsedMs + FRESH_MS)
                    }
                }
                state
            }
            is LiveEvent.Reading -> {
                incremental = true
                if (Channel.OIL in event.unavailable) {
                    misfires.clear()
                    current.keys.removeAll(knockChannels)
                    peaks.keys.removeAll(knockChannels)
                }
                accept(now, event.elapsedMs, event.values, event.unavailable.keys)
                if (event.values.isNotEmpty() && state.compact != "Live") SessionStatus("Live", "Live · Press to stop")
                else state
            }
            is LiveEvent.Sample -> {
                // A summary cannot revive a missing or expired value. Full-snapshot sources
                // without individual Reading events retain the original batch semantics.
                if (!incremental) accept(now, event.elapsedMs, event.values, current.keys - event.values.keys)
                duration = event.elapsedMs
                cycles++
                SessionStatus("Live", "Live · Press to stop")
            }
        }
    }

    private fun accept(now: Long, elapsedMs: Long, values: Map<Channel, Int>, missing: Set<Channel>) {
        val startedAt = now - elapsedMs
        if (connectedAt == null) connectedAt = startedAt
        // Mark expired traces before applying the next reply, even after a silent gap.
        var gapAt: Long? = null
        var coolerGapAt: Long? = null
        current.entries.removeAll { (channel, sample) ->
            val expired = sample.expiresAt <= now
            if (expired) when (channel) {
                in historyChannels -> gapAt = maxOf(gapAt ?: sample.expiresAt, sample.expiresAt)
                in coolerChannels -> coolerGapAt = sample.expiresAt
                else -> Unit
            }
            expired
        }
        gapAt?.let { record(it) }
        coolerGapAt?.let { coolers.addLast(BankPoint(seconds(it), null, null)) }
        fun touched(channel: Channel) = channel in values || channel in missing
        val coolerReply = coolerChannels.any(::touched)
        if (coolerReply) current.keys.removeAll(coolerChannels)
        // Never join two partial pressure responses or combine separate cylinder scans.
        val pressureReply = pressureChannels.any(::touched)
        if (pressureReply || (touched(Channel.BARO_KPA) && current[Channel.BARO_KPA]?.value != values[Channel.BARO_KPA])) {
            current.keys.removeAll(pressureChannels)
        }
        if (knockChannels.any(::touched)) current.keys.removeAll(knockChannels)
        for (channel in missing) current.remove(channel)
        for ((channel, value) in values) {
            val lifetime = channel.freshMs(incremental)
            if (elapsedMs >= lifetime) {
                current.remove(channel)
                continue
            }
            current[channel] = Measurement(value, startedAt + lifetime)
            if (channel.isTemperature) peaks[channel] = maxOf(peaks[channel] ?: value, value)
            if (channel in knockChannels && abs(value) >= abs(peaks[channel] ?: 0)) peaks[channel] = value
        }
        if (pressureReply) {
            gaugePressure(reading(Channel.PRESSURE_A, now), reading(Channel.PRESSURE_B, now),
                reading(Channel.BARO_KPA, now))?.let { boostPeak = maxOf(boostPeak ?: it, it) }
        }
        if (historyChannels.any(::touched)) record(now)
        val second = seconds(now)
        if (coolerReply) {
            val bank1 = current[Channel.COOLER_1]?.value
            val bank2 = current[Channel.COOLER_2]?.value
            coolers.addLast(BankPoint(second, bank1, bank2))
            if (bank1 != null && bank2 != null) hotterPeak = maxOf(hotterPeak ?: bank1, bank1, bank2)
        }

        // Keep one sample on or before the five-minute boundary for the change calculation.
        while (coolers.size > 1 && coolers[1].seconds <= second - CHANGE_SECONDS) coolers.removeFirst()
        val cutoff = second - HISTORY_SECONDS
        while (history.isNotEmpty() && history.first().seconds < cutoff) {
            history.removeFirst()
            historySnapshot = null
        }
    }

    private fun seconds(now: Long) = ((now - checkNotNull(connectedAt)) / 1000).toInt()

    // Coalesce updates within each second, without interpolating across a failed reading.
    private fun record(now: Long) {
        val point = ThermalPoint(seconds(now), current[Channel.OIL]?.value,
            current[Channel.COOLANT]?.value, current[Channel.ATF]?.value)
        val last = history.lastOrNull()
        if (point.oil == null && point.coolant == null && point.atf == null &&
            last?.oil == null && last?.coolant == null && last?.atf == null) return
        if (last?.seconds == point.seconds) {
            val earlier = history.getOrNull(history.lastIndex - 1)
            val breakNeeded = earlier?.oil != null && last.oil == null && point.oil != null ||
                earlier?.coolant != null && last.coolant == null && point.coolant != null ||
                earlier?.atf != null && last.atf == null && point.atf != null
            if (!breakNeeded) history.removeLast()
        }
        history.addLast(point)
        historySnapshot = null
    }

    fun frame(now: Long): PanelFrame {
        val values = buildMap {
            for ((channel, sample) in current) if (sample.expiresAt > now) put(channel, sample.value)
        }
        if (values.isEmpty()) {
            val status = if (state.compact == "Live") "Stale" else state.compact
            return PanelFrame(emptyMap(), emptyMap(), emptyList(), status)
        }
        val points = historySnapshot ?: history.toList().also { historySnapshot = it }
        return PanelFrame(
            values, peaks.filterKeys { it in values }, points, state.compact,
            seconds = seconds(now), coolers = coolers.toList(),
            hotterPeak = hotterPeak?.takeIf { values.keys.containsAll(coolerChannels) },
            boostPeak = boostPeak?.takeIf { Channel.BARO_KPA in values && values.keys.containsAll(pressureChannels) },
            misfires = buildMap {
                for ((cylinder, sample) in misfires) if (sample.expiresAt > now) put(cylinder, sample.value)
            }
        )
    }

    // Wake the display at the first pending expiry, then schedule the remaining ones.
    fun expiresIn(now: Long): Long {
        var remaining = 0L
        for (sample in current.values) {
            val ageLeft = sample.expiresAt - now
            if (ageLeft > 0 && (remaining == 0L || ageLeft < remaining)) remaining = ageLeft
        }
        // A counter may expire before the next primary value but cannot keep a stale link live.
        for (sample in misfires.values) {
            val ageLeft = sample.expiresAt - now
            if (ageLeft in 1 until remaining) remaining = ageLeft
        }
        return remaining
    }

    fun status(now: Long): String =
        if (state.compact == "Live" && expiresIn(now) == 0L) "Stale · Waiting for data" else state.description

    private fun reading(key: Channel, now: Long) = current[key]?.takeIf { it.expiresAt > now }?.value

    fun gauges(now: Long): List<Gauge> {
        return Instrument.entries.map { instrument ->
            val currentValue = reading(instrument.channel, now)
            val peak = if (currentValue != null) peaks[instrument.channel] else null
            Gauge(instrument, currentValue, peak, showPeaks)
        }
    }

    fun rows(page: Page, now: Long): List<Line> {
        val count = current.values.count { it.expiresAt > now }
        val fresh = count > 0
        fun temperature(key: Channel, peak: Boolean = false): String {
            val value = reading(key, now) ?: return "—"
            return (if (peak) peaks[key] else value)?.let { "$it °C" } ?: "—"
        }
        fun pair(destination: Page, a: Channel, b: Channel): Line {
            val label = if (showPeaks) "Peak" else "Now"
            return Line(destination.title, "$label   ${temperature(a, showPeaks)}   /   ${temperature(b, showPeaks)}", destination)
        }
        fun detail(name: String, key: Channel) =
            Line(name, "Now ${temperature(key)}   ·   Peak ${temperature(key, true)}")
        fun pressure(key: Channel) = reading(key, now)?.let { String.format(Locale.ROOT, "%.2f", it / 32.0) } ?: "—"
        fun boost() = gaugePressure(reading(Channel.PRESSURE_A, now), reading(Channel.PRESSURE_B, now),
            reading(Channel.BARO_KPA, now)).asBar()
        fun scalar(group: PollGroup): String {
            val word = reading(group.channels.single(), now) ?: return "—"
            val query = checkNotNull(group.query)
            val bytes = if (query.size == 2) listOf(word shr 8, word and 255) else listOf(word)
            return decodeScalar(query.pid, bytes)
        }
        fun trims(short: PollGroup, long: PollGroup) = "Short ${scalar(short)}   ·   Long ${scalar(long)}"
        fun ratio(key: Channel) = reading(key, now)?.let { ratioNumber(it, 2) } ?: "—"
        fun emissions() = Line("Engine emissions", reading(Channel.MIL, now)?.let {
            "MIL ${if (it and 128 != 0) "on" else "off"} · Stored DTCs ${it and 127}"
        } ?: "—")
        fun catalyst(key: Channel) = reading(key, now)?.let(::formatCatalyst) ?: "—"
        return when (page) {
            Page.HOME -> listOf(
                pair(Page.ENGINE, Channel.OIL, Channel.COOLANT),
                pair(Page.GEARBOX, Channel.ATF, Channel.INTAKE),
                pair(Page.COOLERS, Channel.COOLER_1, Channel.COOLER_2),
                Line(Page.FUEL.title, "Fuel trims, rail, ratios and C1 advance", Page.FUEL),
                Line(Page.FAULTS.title, "Emissions codes · once per connection", Page.FAULTS),
                Line(Page.STATUS.title, when {
                    !fresh -> "Connection details"
                    else -> "$count readings"
                }, Page.STATUS)
            )
            Page.OVERVIEW -> listOf(
                Line("Engine", "Oil ${temperature(Channel.OIL, showPeaks)}    ·    Coolant ${temperature(Channel.COOLANT, showPeaks)}"),
                Line("Gearbox", "Gearbox ${temperature(Channel.ATF, showPeaks)}    ·    Intake ${temperature(Channel.INTAKE, showPeaks)}")
            )
            Page.ENGINE -> listOf(
                detail("Engine oil · calculated", Channel.OIL),
                detail("Coolant · engine", Channel.COOLANT),
                detail("Coolant · gearbox reply", Channel.TCU_COOLANT),
                detail("Coolant · sensor 1", Channel.COOLANT_1),
                detail("Coolant · sensor 2", Channel.COOLANT_2)
            )
            Page.GEARBOX -> listOf(
                detail("Gearbox · ATF candidate", Channel.ATF),
                detail("Intake air · B1S1", Channel.INTAKE),
                detail("Outside air", Channel.AMBIENT)
            )
            Page.COOLERS -> listOf(
                Line("Pressure A / B · kPa", "${pressure(Channel.PRESSURE_A)}   /   ${pressure(Channel.PRESSURE_B)}"),
                Line("Atmosphere / inlet A / gauge",
                    "${reading(Channel.BARO_KPA, now) ?: "—"} kPa   /   ${reading(Channel.INLET_A, now) ?: "—"} kPa   /   ${boost()}"),
                detail("Charge cooler · bank 1", Channel.COOLER_1),
                detail("Charge cooler · bank 2", Channel.COOLER_2),
                detail("Intake air · B1S1", Channel.INTAKE),
                detail("Outside air", Channel.AMBIENT)
            )
            Page.FUEL -> listOf(
                Line("Ignition advance · cylinder 1", scalar(PollGroup.ADVANCE)),
                Line("Fuel rail · gauge", scalar(PollGroup.RAIL)),
                Line("Fuel trim · bank 1", trims(PollGroup.SHORT_B1, PollGroup.LONG_B1)),
                Line("Fuel trim · bank 2", trims(PollGroup.SHORT_B2, PollGroup.LONG_B2)),
                Line("O₂ ratio · sensor 1 / 5 / target", listOf(Channel.RATIO_1, Channel.RATIO_5,
                    Channel.RATIO_TARGET).joinToString("   /   ", transform = ::ratio)),
                emissions()
            )
            Page.FAULTS -> listOf(
                Line("Catalysts · B1 / B2", "${catalyst(Channel.CAT_B1)}   /   ${catalyst(Channel.CAT_B2)}"),
                emissions(),
                Line("Stored · engine", checks.faultText(FaultKind.STORED, "7E8", true)),
                Line("Pending · engine", checks.faultText(FaultKind.PENDING, "7E8", true)),
                Line("Stored · gearbox", checks.faultText(FaultKind.STORED, "7E9", true)),
                Line("Pending · gearbox", checks.faultText(FaultKind.PENDING, "7E9", true))
            )
            Page.STATUS -> listOf(
                Line("Vgate link", status(now).substringBefore(" · Press")),
                Line("Coverage rounds", cycles.toString()),
                Line("Last round · active sensors", if (fresh && cycles > 0) "$duration ms" else "—"),
                Line("Last sensor checks", checks.overview()),
                Line("Fresh temperatures", if (fresh) {
                    current.keys.count { it.isTemperature && reading(it, now) != null }.toString()
                } else "—")
            )
        }
    }
}
