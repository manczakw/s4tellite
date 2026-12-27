package dev.s4tellite.reader

// SAE J1979 §§7.3 and 7.7, ISO 15765-4 only. Never send a clear request.
internal enum class FaultKind(override val wire: String) : ElmCommand {
    STORED("03"), PENDING("07")
}

// One positive message per responding controller. An explicit zero count is distinct
// from a missing controller. Never combine fragments from different responders.
internal fun decodeFaults(
    kind: FaultKind, lines: List<String>, responders: Set<String>
): Map<String, List<String>> {
    val replies = lines.groupBy { it.take(3) }
    if (!responders.containsAll(replies.keys)) throw ObdFailure(Failure.UNADVERTISED_SOURCE)
    val service = kind.wire.toInt(16)
    val results = mutableMapOf<String, List<String>>()
    for ((id, frames) in replies) {
        val bytes = isoTpPayload(frames, id, minSingleSize = 2)
        if (bytes.size == 3 && bytes[0] == 0x7F && bytes[1] == service) continue
        if (bytes[0] != service + 0x40 || bytes.size != 2 + 2 * bytes[1]) throw ObdFailure(Failure.FORMAT)
        results[id] = List(bytes[1]) { index ->
            val word = (bytes[2 + 2 * index] shl 8) or bytes[3 + 2 * index]
            if (word == 0) throw ObdFailure(Failure.FORMAT)
            "PCBU"[word shr 14] + (word and 0x3FFF).toString(16).uppercase().padStart(4, '0')
        }
    }
    if (results.isEmpty()) throw ObdFailure(Failure.NO_DATA)
    return results
}

// Generic meanings only. Manufacturer-specific codes keep their exact identifier.
internal fun faultDescription(code: String): String? = when (code) {
    "P0171" -> "Lean mixture B1"
    "P0172" -> "Rich mixture B1"
    "P0174" -> "Lean mixture B2"
    "P0175" -> "Rich mixture B2"
    "P0234" -> "Overboost"
    "P0299" -> "Underboost"
    "P0300" -> "Random or multiple misfires"
    "P0301", "P0302", "P0303", "P0304", "P0305", "P0306" -> "Cylinder ${code.last()} misfire"
    "P0420" -> "Low catalyst efficiency B1"
    "P0430" -> "Low catalyst efficiency B2"
    else -> null
}
