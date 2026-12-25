package dev.s4tellite.reader

// ATH1 preserves the CAN ID and ISO-TP framing, even when replies interleave.
// https://www.elmelectronics.com/wp-content/uploads/2017/04/ELM327L_DSB.pdf#page=45
// SAE J1979 B84 and B92. First frame holds four data bytes after service and PID.
internal fun twoFrameMeasurement(query: Query, lines: List<String>): Map<String, List<Int>> {
    val prefix = when (query) {
        Query.INTAKE_SENSORS -> "10094168"
        Query.BOOST_CONTROL -> "100C4170"
        else -> throw IllegalArgumentException("Expected a two-frame measurement")
    }
    val tail = (query.size - 4) * 2
    val firstFrame = Regex("7E[89A-F]${prefix}[0-9A-F]{8}")
    val lastFrame = Regex("7E[89A-F]21[0-9A-F]{${tail}}(?:[0-9A-F]{${14 - tail}})?")
    fun invalid(): Nothing = throw ObdFailure(Failure.FORMAT)
    val pending = mutableMapOf<String, String>()
    val complete = mutableMapOf<String, List<Int>>()
    for (line in lines) {
        val id = line.take(3)
        if (id in complete) invalid()
        when {
            firstFrame.matches(line) -> {
                if (id in pending) invalid()
                pending[id] = line.takeLast(8)
            }
            lastFrame.matches(line) -> {
                val first = pending.remove(id) ?: invalid()
                val bytes = first + line.substring(5, 5 + tail)
                complete[id] = bytes.chunked(2).map { it.toInt(16) }
            }
            else -> invalid()
        }
    }
    if (pending.isNotEmpty() || complete.isEmpty()) invalid()
    return complete
}
