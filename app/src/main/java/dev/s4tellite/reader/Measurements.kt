package dev.s4tellite.reader

import java.util.Locale

internal data class PidScan(
    val bySource: Map<String, List<Int>>, val gaps: List<String>,
    val unknownRanges: Set<String> = emptySet()
) {
    fun sources(pid: Int) = bySource.filterValues { pid in it }.keys

    fun summary() = buildString {
        appendLine(if (gaps.isEmpty()) "Mode 01 advertised PIDs" else "Partial Mode 01 scan")
        for ((id, pids) in bySource) {
            appendLine("$id (${pids.size})  " + pids.joinToString(" ") { it.hex() })
        }
        gaps.forEach { appendLine(it) }
    }

    fun catalogue() = bySource.values.flatten().toSortedSet().joinToString("\n\n") { pid ->
        "${pid.hex()}  ${pidLabel(pid) ?: "Unlabelled PID"}\n${sources(pid).joinToString()}"
    }
}

private fun Int.hex() = toString(16).uppercase().padStart(2, '0')

// Called after header, length, service and requested PID validation.
// SAE J1979, Annex B: https://yabb.autonerdz.com/yabbfiles/Attachments/1979v3.pdf#page=115
private fun scalarWord(pid: Int, bytes: List<Int>): Int {
    if (bytes.any { it !in 0..255 } ||
        Query.entries.none { it.size > 0 && it.wire.startsWith("01") && it.pid == pid && it.size == bytes.size }
    ) throw ObdFailure(Failure.FORMAT)
    val a = bytes.first()
    // Wideband ratios use A,B only. C,D carry voltage or current.
    return if (bytes.size == 1) a else (a shl 8) or bytes[1]
}

internal fun ratioNumber(n: Int, maximum: Int) = "%.3f".format(Locale.ROOT, n * maximum / 65535.0)
private fun ratio(n: Int, maximum: Int) = "Ratio " + ratioNumber(n, maximum)

// J1979 B60/B61. Configuration must come from the same responder as the measurement.
internal fun scaledMeasurement(pid: Int, bytes: List<Int>, config: List<Int>): String {
    if (config.size != 4 || config.any { it !in 0..255 } ||
        (pid == 0x10 && config.drop(1).any { it != 0 })
    ) throw ObdFailure(Failure.FORMAT)
    val maximum = when (pid) {
        0x0B -> config[3]
        0x10, 0x24, 0x28, 0x34, 0x38, 0x44 -> config[0]
        else -> throw ObdFailure(Failure.FORMAT)
    }
    if (maximum == 0) return decodeScalar(pid, bytes)
    val n = scalarWord(pid, bytes)
    return when (pid) {
        0x0B -> "%.1f kPa".format(Locale.ROOT, n * maximum * 10.0 / 255)
        0x10 -> "%.2f g/s".format(Locale.ROOT, n * maximum * 10.0 / 65535)
        else -> ratio(n, maximum)
    }
}

internal fun decodeScalar(pid: Int, bytes: List<Int>): String {
    val n = scalarWord(pid, bytes)
    val a = bytes.first()
    fun scaled(divisor: Int) = (n.toDouble() / divisor).toString().removeSuffix(".0")
    return when (pid) {
        0x01 -> "MIL ${if (a and 0x80 != 0) "on" else "off"} · Stored emissions DTCs ${a and 0x7F}"
        0x05, 0x0F, 0x46, 0x5C -> "${n - 40} °C"
        in 0x06..0x09 -> "%.2f %%".format(Locale.ROOT, (a - 128) * 100.0 / 128)
        0x0B, 0x33 -> "$n kPa"
        0x0C -> "${scaled(4)} rpm"
        0x0E -> "${(a - 128) / 2.0} °BTDC"
        0x10 -> "${scaled(100)} g/s"
        0x1F -> "$n s"
        0x23, 0x59 -> "${n * 10} kPa"
        // Default equivalence ratio scale only. PID 4F may override this per source.
        0x24, 0x28, 0x34, 0x38, 0x44 -> ratio(n, 2)
        0x42 -> "${scaled(1000)} V"
        else -> throw ObdFailure(Failure.FORMAT)
    }
}

internal fun decodeMeasurement(pid: Int, bytes: List<Int>): String {
    if (pid == 0x6F || pid == 0x70) return pressureSlots(pid, bytes)
    // SAE J1979 tables B83, B84, B99. Byte A selects fixed slots, including absent sensors.
    val slots = when (pid) {
        0x67 -> listOf("S1", "S2")
        0x68 -> listOf("B1S1", "B1S2", "B1S3", "B2S1", "B2S2", "B2S3")
        0x77 -> listOf("B1S1", "B1S2", "B2S1", "B2S2")
        else -> return decodeScalar(pid, bytes)
    }
    if (bytes.size != slots.size + 1 || bytes.first() shr slots.size != 0) throw ObdFailure(Failure.FORMAT)
    return slots.indices.filter { bytes.first() and (1 shl it) != 0 }
        .joinToString(", ") { "${slots[it]} ${bytes[it + 1] - 40} °C" }.ifEmpty { "No active slots" }
}

// J1979 B92. Each channel has its own command, measurement and optional status.
private data class BoostChannel(val status: Int?, val commanded: Int?, val measured: Int?)

private fun boostChannels(bytes: List<Int>): Pair<BoostChannel, BoostChannel> {
    if (bytes.size != 10 || bytes.any { it !in 0..255 } || bytes[0] > 0x3F || bytes[9] > 0x0F) {
        throw ObdFailure(Failure.FORMAT)
    }
    fun channel(i: Int): BoostChannel {
        val flags = (bytes[0] shr (3 * i)) and 7
        val status = if (flags and 4 != 0) (bytes[9] shr (2 * i)) and 3 else null
        if (status == 0) throw ObdFailure(Failure.FORMAT)
        if (status == 3) return BoostChannel(status, null, null)
        fun word(index: Int) = 256 * bytes[index] + bytes[index + 1]
        val commanded = if (flags and 1 != 0) word(1 + 4 * i) else null
        val measured = if (flags and 2 != 0) word(3 + 4 * i) else null
        return BoostChannel(status, commanded, measured)
    }
    return channel(0) to channel(1)
}

// Sensor A and B in 1/32 kPa counts. No rounding or barometric subtraction here.
internal fun boostSensors(bytes: List<Int>): Pair<Int?, Int?> {
    val (a, b) = boostChannels(bytes)
    return a.measured to b.measured
}

private fun pressureSlots(pid: Int, bytes: List<Int>): String {
    if (pid == 0x6F) {
        if (bytes.size != 3 || bytes.any { it !in 0..255 } || bytes.first() > 3) throw ObdFailure(Failure.FORMAT)
        val channels = "AB"
        return channels.indices.filter { bytes.first() and (1 shl it) != 0 }
            .joinToString(", ") { "${channels[it]} ${bytes[it + 1]} kPa" }.ifEmpty { "No active slots" }
    }
    val (a, b) = boostChannels(bytes)
    fun pressure(raw: Int) = "%.2f kPa".format(Locale.ROOT, raw / 32.0)
    return buildList<String> {
        fun appendChannel(channel: String, data: BoostChannel) {
            when (data.status) {
                1 -> add("$channel open loop")
                2 -> add("$channel closed loop")
                3 -> add("$channel fault · unreliable")
            }
            data.commanded?.let { add("$channel commanded ${pressure(it)}") }
            data.measured?.let { add("$channel measured ${pressure(it)}") }
        }
        appendChannel("A", a)
        appendChannel("B", b)
    }.joinToString(", ").ifEmpty { "No active slots" }
}
