package dev.s4tellite.reader

internal class UdsRejected(val nrc: Int) : Exception()

// ATH1 retains the three-digit CAN ID and ISO-TP framing. Accept just one reply.
internal fun isoTpPayload(lines: List<String>, responseId: String, minSingleSize: Int = 3): List<Int> {
    fun invalid(): Nothing = throw ObdFailure(Failure.FORMAT)
    fun String.isHex() = all { it in '0'..'9' || it in 'A'..'F' }
    if (responseId != "7E8" && responseId != "7E9") invalid()
    if (lines.size !in 1..7) invalid()

    fun frame(line: String): List<Int> {
        if (line.length !in 7..19 || line.length % 2 == 0 || !line.startsWith(responseId) ||
            !line.isHex()) invalid()
        return line.drop(3).chunked(2).map { it.toInt(16) }
    }

    val first = frame(lines.first())
    val payload = mutableListOf<Int>()
    if (first[0] in minSingleSize..7) {
        val size = first[0]
        if (lines.size != 1 || (first.size != size + 1 && first.size != 8)) invalid()
        payload.addAll(first.subList(1, size + 1))
    } else {
        // Up to 48 payload bytes fit in a first frame plus six consecutive frames.
        if (first.size != 8 || first[0] != 0x10 || first[1] !in 8..48) invalid()
        val size = first[1]
        payload.addAll(first.drop(2))
        for (index in 1 until lines.size) {
            val next = frame(lines[index])
            val count = minOf(7, size - payload.size)
            if (count == 0 || next[0] != 0x20 + index) invalid()
            if (next.size != count + 1 && next.size != 8) invalid()
            payload.addAll(next.subList(1, count + 1))
        }
        if (payload.size != size) invalid()
    }

    return payload
}

internal fun udsPayload(lines: List<String>, responseId: String, did: String): List<Int> {
    fun invalid(): Nothing = throw ObdFailure(Failure.FORMAT)
    if (did.length != 4 || did.any { it !in '0'..'9' && it !in 'A'..'F' }) invalid()
    val payload = isoTpPayload(lines, responseId)
    if (payload.size == 3 && payload[0] == 0x7F && payload[1] == 0x22) throw UdsRejected(payload[2])
    if (payload.size < 4 || payload[0] != 0x62 || payload[1] * 256 + payload[2] != did.toInt(16)) invalid()
    return payload.drop(3)
}
