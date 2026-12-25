package dev.s4tellite.reader

// SAE J1979 CAN service 06. Only the six CTUB cylinders can be queried.
internal enum class MisfireCommand(override val wire: String) : ElmCommand {
    SUPPORT("06A0"), C1("06A2"), C2("06A3"), C3("06A4"), C4("06A5"), C5("06A6"), C6("06A7");

    val mid get() = wire.takeLast(2).toInt(16)
    val cylinder get() = mid - 0xA1
}

internal data class MisfireReading(val cylinder: Int, val count: Int?)
internal data class MisfireSupport(val advertised: Int?)

// Each call performs at most one exchange. A missing count never means zero misfires.
internal class MisfireScanner(private val elm: ElmCoolant, private val before: () -> Unit) {
    private var pending: ArrayDeque<MisfireCommand>? = null
    var support: MisfireSupport? = null
        private set

    fun reset() {
        pending = null
        support = null
    }

    fun next(matchedEngine: AudiTarget?): MisfireReading? {
        if (matchedEngine?.header != AudiCommand.ENGINE || matchedEngine.response != "7E8") {
            reset()
            return null
        }
        val queue = pending
        if (queue == null) {
            val reply = read(MisfireCommand.SUPPORT)
            pending = ArrayDeque<MisfireCommand>().apply {
                if (reply != null && reply.size == 6) {
                    // A1 (bit 7) is general data. A2..A7 are bits 6..1.
                    MisfireCommand.entries.filterTo(this) {
                        it != MisfireCommand.SUPPORT && reply[2] and (0x80 shr it.cylinder) != 0
                    }
                }
                support = MisfireSupport(size.takeIf { reply?.size == 6 })
            }
            return null
        }
        val command = queue.removeFirstOrNull() ?: return null
        val count = read(command)?.let { cycleCount(it, command.mid) }
        // A complete, unusable reply retires just this cylinder until the next scan.
        if (count != null) queue.addLast(command)
        return MisfireReading(command.cylinder, count)
    }

    private fun read(command: MisfireCommand): List<Int>? {
        before()
        return try {
            elm.readMisfire(command).takeIf { it[0] == 0x46 && it[1] == command.mid }
        } catch (e: ObdFailure) {
            if (e.reason != Failure.FORMAT && e.reason != Failure.NO_DATA) throw e
            null
        }
    }

    private fun cycleCount(payload: List<Int>, mid: Int): Int? {
        // Each record has MID, TID, scale, value, minimum and maximum. TID 0B is an average.
        val records = payload.drop(1).chunked(9)
        if (records.any { it.size != 9 || it[0] != mid }) return null
        val cycle = records.singleOrNull { it[1] == 0x0C } ?: return null
        if (cycle[2] != 0x24 || cycle.drop(5) != listOf(0, 0, 0xFF, 0xFF)) return null
        return (cycle[3] shl 8) or cycle[4]
    }
}
