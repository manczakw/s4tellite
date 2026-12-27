package dev.s4tellite.reader

import java.util.Locale

// Keep only the last successful sample and extrema per signal. Never replay a coverage round.
internal class MeasurementSummary {
    internal data class Stats(val last: Int, val min: Int = last, val max: Int = last, val peak: Int = last) {

        fun add(value: Int) = Stats(value, minOf(min, value), maxOf(max, value),
            if (kotlin.math.abs(value) >= kotlin.math.abs(peak)) value else peak)

        fun text(format: (Int) -> String): String {
            val current = format(last)
            if (min == max) return current
            val low = format(min)
            val high = format(max)
            return if (low == high) current else "$current ($low … $high)"
        }
    }

    private val samples = mutableMapOf<Channel, Stats>()
    private val misfires = mutableMapOf<Int, Stats>()
    private var referenceUntil = 0L
    private var boost: Stats? = null
    private var chargeAir: Stats? = null
    private var boostInputs = ""

    fun snapshot() = buildMap {
        samples.forEach { (channel, stats) -> put(channel.name, stats) }
        misfires.forEach { (cylinder, stats) -> put("misfires$cylinder", stats) }
        boost?.let { put("boost", it) }
        chargeAir?.let { put("chargeAir", it) }
    }

    fun record(event: LiveEvent, nowMs: Long) {
        when (event) {
            LiveEvent.Connecting -> {
                samples.clear()
                misfires.clear()
                referenceUntil = 0
                boost = null
                chargeAir = null
                boostInputs = ""
            }
            is LiveEvent.Misfire -> {
                val count = event.count ?: return
                if (event.cylinder in 1..6 && count in 0..65535 && event.elapsedMs in 0 until 10_000L) {
                    misfires[event.cylinder] = misfires[event.cylinder]?.add(count) ?: Stats(count)
                }
            }
            is LiveEvent.Reading -> accept(event, nowMs)
            else -> Unit
        }
    }

    private fun accept(event: LiveEvent.Reading, nowMs: Long) {
        val values = event.values
        val knock = PollGroup.KNOCK.channels
        val complete = knock.all { channel -> values[channel]?.let { it in -128..127 } == true }
        val baro = Channel.BARO_KPA
        if (baro in values || baro in event.unavailable) referenceUntil = 0
        for ((channel, value) in values) {
            if (event.elapsedMs !in 0 until channel.freshMs()) continue
            if (channel in knock && !complete) continue
            if (channel == baro) {
                if (value <= 0) continue
                referenceUntil = nowMs - event.elapsedMs + baro.freshMs()
            }
            samples[channel] = samples[channel]?.add(value) ?: Stats(value)
        }

        // Compute the hotter side before accumulating extrema. A partial reply cannot form a pair.
        val first = values[Channel.COOLER_1]
        val second = values[Channel.COOLER_2]
        if (first != null && second != null && event.elapsedMs in 0 until Channel.COOLER_1.freshMs()) {
            val hotter = maxOf(first, second)
            chargeAir = chargeAir?.add(hotter) ?: Stats(hotter)
        }

        // The pair must come from this same 01 70 reply. Keep the actual reference that
        // went into the estimate even if the next 01 33 reading changes or fails.
        if (nowMs >= referenceUntil || event.elapsedMs !in 0 until Channel.PRESSURE_A.freshMs()) return
        val a = values[Channel.PRESSURE_A] ?: return
        val b = values[Channel.PRESSURE_B] ?: return
        val reference = samples.getValue(baro).last
        val estimate = gaugePressure(a, b, reference) ?: return
        boost = boost?.add(estimate) ?: Stats(estimate)
        boostInputs = "Last boost inputs · A ${pressure(a)} · B ${pressure(b)} · atmosphere $reference kPa"
    }

    fun text(label: String = "Latest connection"): String = buildString {
        if (samples.isEmpty() && misfires.isEmpty()) return@buildString
        appendLine("$label · historical readings")
        appendLine("Last valid (min … max) · sampled separately")
        boost?.let {
            appendLine("Estimated boost · ${it.text { value -> value.asBar() }}")
            appendLine(boostInputs)
        }
        val knock = PollGroup.KNOCK.channels
        if (misfires.isNotEmpty() || knock.any { it in samples }) {
            appendLine("Cylinder · timing test · cycle misfires")
            for ((i, channel) in knock.withIndex()) {
                val angle = samples[channel]?.text { steps ->
                    val decoded = knockCommands[i].decode(listOf(steps + 128))
                    if (steps > 0) "+$decoded" else decoded
                }
                val counts = misfires[i + 1]?.text(Int::toString)
                appendLine("C${i + 1} · ${angle ?: "—"} · ${counts ?: "—"}")
            }
        }
        for (channel in Channel.entries) {
            val stats = samples[channel] ?: continue
            if (channel in knock) continue
            val text = when (channel) {
                Channel.GEAR_INDEX -> stats.last.toString()
                Channel.MIL -> reportValue(channel, stats.last)
                else -> stats.text { value -> reportValue(channel, value) }
            }
            appendLine("${channel.label} · $text")
        }
    }.trimEnd()
}

private fun pressure(value: Int) = "%.2f kPa".format(Locale.ROOT, value / 32.0)

internal fun reportValue(channel: Channel, value: Int): String = when {
    channel == Channel.GEAR_INDEX -> value.takeIf { it > 0 }?.toString() ?: "—"
    channel == Channel.MIL -> "MIL ${if (value and 128 != 0) "on" else "off"} · Stored DTCs ${value and 127}"
    channel in PollGroup.KNOCK.channels -> "%.3f°".format(Locale.ROOT, value * 3 / 8.0)
    channel == Channel.CAT_B1 || channel == Channel.CAT_B2 -> formatCatalyst(value)
    channel.isTemperature -> "$value °C"
    channel == Channel.RPM -> "$value rpm"
    channel == Channel.PRESSURE_A || channel == Channel.PRESSURE_B -> pressure(value)
    channel == Channel.INLET_A || channel == Channel.BARO_KPA -> "$value kPa"
    channel == Channel.RATIO_1 || channel == Channel.RATIO_5 || channel == Channel.RATIO_TARGET ->
        ratioNumber(value, 2)
    else -> {
        // These Mode 01 readings retain the scalar byte or word from the validated reply.
        val query = checkNotNull(PollGroup.entries.single { channel in it.channels }.query)
        val bytes = if (query.size == 2) listOf(value shr 8, value and 255) else listOf(value)
        decodeScalar(query.pid, bytes)
    }
}
