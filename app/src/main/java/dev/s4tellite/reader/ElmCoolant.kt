package dev.s4tellite.reader

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

internal enum class Failure {
    NO_DATA, BUS, FORMAT, ADAPTER, UNSUPPORTED, PROTOCOL,
    CONFLICTING_SUPPORT, CONFLICTING_DATA, UNADVERTISED_SOURCE, INTERRUPTED_REPLY
}

internal enum class ReplyIssue { UNEXPECTED_BYTE, LENGTH_LIMIT }

internal data class InterruptedReply(val command: ElmCommand, val issue: ReplyIssue, val acceptedBytes: Int)

internal class ObdFailure(
    val reason: Failure, val sources: Set<String> = emptySet(), val interruption: InterruptedReply? = null
) : Exception() {
    // Report only known command names, counts and validated source IDs. Never echo adapter text.
    fun summary() = when {
        interruption != null -> with(interruption) { "$reason · ${command.wire} · $issue after $acceptedBytes bytes" }
        sources.isNotEmpty() -> "$reason · ${sources.sorted().joinToString()}"
        else -> reason.name
    }
}

// Closed command set. AT commands configure the adapter only.
internal sealed interface ElmCommand { val wire: String }

internal enum class Query(
    override val wire: String, val size: Int = 0, val liveOnly: Boolean = false
) : ElmCommand {
    WARM_START("ATWS"), ECHO_OFF("ATE0"), LINES_OFF("ATL0"), SPACES("ATS1"),
    HEADERS("ATH1"), FORMAT("ATCAF1"), MEMORY_OFF("ATM0"), AUTO("ATTP0"),
    AUTO_6("ATTPA6"), AUTO_8("ATTPA8"),
    SUPPORT("0100"), PROTOCOL("ATDPN"),
    PAGE20("0120"), PAGE40("0140"), PAGE60("0160"), PAGE80("0180"),
    PAGEA0("01A0"), PAGEC0("01C0"), PAGEE0("01E0"),
    COOLANT("0105", 1), OIL("015C", 1), INTAKE("010F", 1), OUTSIDE("0146", 1),
    COOLANT_SENSORS("0167", 3), CHARGE_COOLER("0177", 5),
    VOLTAGE("0142", 2), RPM("010C", 2), RANGES("014F", 4), MAF_RANGE("0150", 4),
    MANIFOLD("010B", 1), BAROMETER("0133", 1),
    AIR_FLOW("0110", 2), RAIL_GAUGE("0123", 2), RAIL_ABSOLUTE("0159", 2),
    INTAKE_SENSORS("0168", 7),
    MIL_STATUS("0101", 4), TRIM_SHORT_B1("0106", 1), TRIM_LONG_B1("0107", 1),
    TRIM_SHORT_B2("0108", 1), TRIM_LONG_B2("0109", 1), IGNITION_ADVANCE("010E", 1),
    O2_1_VOLTAGE_RATIO("0124", 4), O2_5_VOLTAGE_RATIO("0128", 4),
    O2_1_CURRENT_RATIO("0134", 4), O2_5_CURRENT_RATIO("0138", 4), TARGET_RATIO("0144", 2),
    RUNTIME("011F", 2), COMPRESSOR_INLET("016F", 3), BOOST_CONTROL("0170", 10),
    CAT_B1("013C", 2, liveOnly = true), CAT_B2("013D", 2, liveOnly = true),
    SPEED("010D", 1, liveOnly = true), LOAD("0104", 1, liveOnly = true),
    PEDAL("0149", 1, liveOnly = true), THROTTLE("0111", 1, liveOnly = true);

    val pid get() = wire.takeLast(2).toInt(16)
}

internal class ElmCoolant(input: InputStream, private val output: OutputStream) {
    private val source = input.buffered()
    private var responders: Set<String>? = null
    private var inventory: PidScan? = null
    private var header = AudiCommand.FUNCTIONAL
    private val ranges = mutableMapOf<Query, Map<String, List<Int>>>()

    private fun firstPage(
        adapterReady: () -> Unit = {},
        protocolHint: Int? = null,
        protocolReady: (Int, Boolean) -> Unit = { _, _ -> }
    ): Map<String, List<Int>> {
        responders = null
        inventory = null
        ranges.clear()
        val banner = exchange(Query.WARM_START).singleOrNull()
        if (banner == null || !banner.startsWith("ELM327")) fail(Failure.ADAPTER)
        header = AudiCommand.FUNCTIONAL
        for (command in listOf(Query.ECHO_OFF, Query.LINES_OFF, Query.SPACES, Query.HEADERS,
            Query.FORMAT, Query.MEMORY_OFF)) {
            if (exchange(command) != listOf("OK")) fail(Failure.ADAPTER)
        }
        // TP Ah changes only the search order. Memory stays off and ATDPN must still pass.
        val hint = when (protocolHint) {
            6 -> Query.AUTO_6
            8 -> Query.AUTO_8
            else -> null
        }
        val hinted = if (hint == null) false else when (exchange(hint)) {
            listOf("OK") -> true
            listOf("?") -> false
            else -> fail(Failure.ADAPTER)
        }
        if (!hinted && exchange(Query.AUTO) != listOf("OK")) fail(Failure.ADAPTER)
        adapterReady()
        val support = exchange(Query.SUPPORT)
        // 11-bit ISO 15765-4 only. Never assume a vehicle-specific module address.
        val protocol = when (exchange(Query.PROTOCOL).singleOrNull()) {
            "6", "A6" -> 6
            "8", "A8" -> 8
            else -> fail(Failure.PROTOCOL)
        }
        return frames(support, "00", 4).also { protocolReady(protocol, hinted) }
    }

    fun initialize() {
        val replies = firstPage()
        // SAE J1979 support bitmap is MSB first. PID 05 is bit 3 of byte A.
        val candidates = replies.filterValues { it.first() and 0x08 != 0 }
        if (candidates.isEmpty()) fail(Failure.UNSUPPORTED)
        responders = candidates.keys.toSortedSet()
    }

    fun scan(
        adapterReady: () -> Unit = {},
        protocolHint: Int? = null,
        protocolReady: (Int, Boolean) -> Unit = { _, _ -> }
    ): PidScan {
        val first = firstPage(adapterReady, protocolHint, protocolReady)
        val pids = first.keys.toSortedSet().associateWith { mutableListOf<Int>() }
        val gaps = mutableListOf<String>()
        val unknownRanges = mutableSetOf<String>()
        var expected = first.keys
        val pages = listOf(Query.SUPPORT, Query.PAGE20, Query.PAGE40, Query.PAGE60,
            Query.PAGE80, Query.PAGEA0, Query.PAGEC0, Query.PAGEE0)
        for (page in pages) {
            if (expected.isEmpty()) break
            val pid = page.wire.takeLast(2)
            val replies = try {
                if (page == Query.SUPPORT) first else frames(exchange(page), pid, 4)
            } catch (error: ObdFailure) {
                if (error.reason == Failure.INTERRUPTED_REPLY || error.reason == Failure.BUS) throw error
                if (page.pid <= 0x40) unknownRanges += expected
                gaps += "Page $pid stopped (${error.summary()})"
                break
            }
            // Track each responder's chain separately. Never infer support from another ECU.
            val missing = expected - replies.keys
            if (page.pid <= 0x40) unknownRanges += missing
            val extra = replies.keys - expected
            if (missing.isNotEmpty()) gaps += "Page $pid missing from ${missing.sorted().joinToString()}"
            if (extra.isNotEmpty()) gaps += "Page $pid ignored from ${extra.sorted().joinToString()}"
            val next = mutableSetOf<String>()
            for (id in expected) {
                val bytes = replies[id] ?: continue
                // Bits 31..1 advertise data PIDs. Bit 0 only advertises the next page.
                for (offset in 0..30) {
                    if (bytes[offset / 8] and (0x80 shr (offset % 8)) != 0) {
                        pids.getValue(id) += pid.toInt(16) + offset + 1
                    }
                }
                if (bytes.last() and 1 != 0) next += id
            }
            expected = next
        }
        return PidScan(pids, gaps, unknownRanges).also { inventory = it }
    }

    // Both the parked report and live monitor must reject an unadvertised responder.
    fun readAdvertised(query: Query): Map<String, List<Int>> {
        require(query.size > 0)
        check(header == AudiCommand.FUNCTIONAL)
        val scan = checkNotNull(inventory)
        val expected = scan.sources(query.pid)
        if (expected.isEmpty()) fail(Failure.UNSUPPORTED)
        ranges.remove(query)
        val lines = exchange(query)
        val values = if (query.size > 5) twoFrameMeasurement(query, lines)
            else frames(lines, query.wire.takeLast(2), query.size)
        if (!expected.containsAll(values.keys)) throw ObdFailure(Failure.UNADVERTISED_SOURCE, values.keys - expected)
        return values
    }

    fun measure(query: Query): Map<String, String?> {
        require(!query.liveOnly)
        val values = readAdvertised(query)
        val scan = checkNotNull(inventory)
        val expected = scan.sources(query.pid)
        if (query == Query.RANGES || query == Query.MAF_RANGE) {
            ranges[query] = values
            return expected.associateWith { id -> values[id]?.let { "Scaling received" } }
        }
        val rangePid = when (query.pid) {
            0x0B, 0x24, 0x28, 0x34, 0x38, 0x44 -> Query.RANGES
            0x10 -> Query.MAF_RANGE
            else -> null
        }
        return expected.associateWith { id ->
            val data = values[id] ?: return@associateWith null
            if (rangePid != null && id in scan.unknownRanges) "Withheld · scale support unknown"
            else if (rangePid == null || id !in scan.sources(rangePid.pid)) decodeMeasurement(query.pid, data)
            else ranges[rangePid]?.get(id)?.let { scaledMeasurement(query.pid, data, it) }
                ?: "Withheld · missing ${rangePid.wire} scaling"
        }
    }

    fun readCelsius(): Map<String, Int?> {
        val expected = checkNotNull(responders)
        // A bad exchange invalidates this session. Recovery needs a fresh connection.
        responders = null
        val values = frames(exchange(Query.COOLANT), "05", 1)
        if (!expected.containsAll(values.keys)) fail(Failure.UNADVERTISED_SOURCE)
        // A missing source gets a blank row on this poll, never the previous reading.
        val celsius = expected.associateWith { values[it]?.single()?.minus(40) }
        responders = expected
        return celsius
    }

    fun readMisfire(command: MisfireCommand): List<Int> {
        check(inventory != null && header == AudiCommand.FUNCTIONAL)
        return isoTpPayload(exchange(command), "7E8")
    }

    fun readFaults(kind: FaultKind): Map<String, List<String>> {
        check(header == AudiCommand.FUNCTIONAL)
        val responders = checkNotNull(inventory).bySource.keys.intersect(setOf("7E8", "7E9"))
        if (responders.isEmpty()) fail(Failure.UNSUPPORTED)
        val lines = try {
            exchange(kind)
        } catch (e: ObdFailure) {
            // A completed '?' rejection is local to this optional service.
            if (e.reason == Failure.ADAPTER) fail(Failure.UNSUPPORTED)
            throw e
        }
        return decodeFaults(kind, lines, responders)
    }

    // Last operation on this connection. A new Mode 01 scan requires a fresh adapter setup.
    fun beginAudiCheck(): (AudiCommand) -> List<String> {
        checkNotNull(inventory)
        inventory = null
        return ::exchange
    }

    // Unlike the one-shot parked comparison, live polling returns to Mode 01 on the same socket.
    fun selectHeader(next: AudiCommand) {
        require(next == AudiCommand.ENGINE || next == AudiCommand.GEARBOX || next == AudiCommand.FUNCTIONAL)
        val scan = checkNotNull(inventory)
        inventory = null
        if (exchange(next) != listOf("OK")) fail(Failure.ADAPTER)
        header = next
        inventory = scan
    }

    fun readAudi(target: AudiTarget, command: AudiCommand): List<Int> {
        check(inventory != null && header == target.header)
        require(command == AudiCommand.PART || command == AudiCommand.REVISION || command in target.readings)
        val data = udsPayload(exchange(command), target.response, command.wire.takeLast(4))
        if (command.size > 0 && data.size != command.size) fail(Failure.FORMAT)
        return data
    }

    private fun exchange(query: ElmCommand): List<String> {
        output.write((query.wire + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
        val response = StringBuilder()
        while (true) {
            val b = source.read()
            if (b == -1) throw EOFException()
            if (b == '>'.code) break
            val issue = when {
                response.length >= 2048 -> ReplyIssue.LENGTH_LIMIT
                b !in 32..126 && b != 10 && b != 13 -> ReplyIssue.UNEXPECTED_BYTE
                else -> null
            }
            if (issue != null) {
                // No prompt consumed. Discard the stream before any recovery attempt.
                throw ObdFailure(Failure.INTERRUPTED_REPLY,
                    interruption = InterruptedReply(query, issue, response.length))
            }
            response.append(b.toChar())
        }
        val lines = response.toString().uppercase().lines()
            .map { it.trim().replace(" ", "") }.filter { it.isNotEmpty() }.toMutableList()
        if (lines.firstOrNull() == query.wire) lines.removeAt(0)
        if (query == Query.SUPPORT && lines.firstOrNull()?.startsWith("SEARCHING...") == true) {
            val rest = lines.removeAt(0).removePrefix("SEARCHING...")
            if (rest.isNotEmpty()) lines.add(0, rest)
        }
        if ("NODATA" in lines) fail(Failure.NO_DATA)
        if (lines.any { it in setOf("UNABLETOCONNECT", "STOPPED", "CANERROR", "BUSERROR",
                "BUSINIT:ERROR", "BUFFERFULL", "DATAERROR", "ERR") }) fail(Failure.BUS)
        // Only a complete, standalone rejection of a preference allows an ATTP0 fallback.
        if ((query == Query.AUTO_6 || query == Query.AUTO_8) && lines == listOf("?")) return lines
        if ("?" in lines) fail(Failure.ADAPTER)
        if (lines.isEmpty()) fail(Failure.FORMAT)
        return lines
    }

    private fun frames(lines: List<String>, pid: String, dataBytes: Int): Map<String, List<Int>> {
        val result = mutableMapOf<String, List<Int>>()
        for (line in lines) {
            // Header, PCI length, positive service, PID, data and optional full CAN padding.
            if (line.length !in setOf(9 + 2 * dataBytes, 19) ||
                !line.all { it in '0'..'9' || it in 'A'..'F' }) fail(Failure.FORMAT)
            val id = line.take(3)
            if (id.toInt(16) !in 0x7E8..0x7EF ||
                !line.startsWith("0${2 + dataBytes}41$pid", 3)) fail(Failure.FORMAT)
            val bytes = line.substring(9, 9 + 2 * dataBytes).chunked(2).map { it.toInt(16) }
            val previous = result.put(id, bytes)
            if (previous != null && previous != bytes) {
                val issue = if (pid.toInt(16) % 32 == 0) Failure.CONFLICTING_SUPPORT else Failure.CONFLICTING_DATA
                throw ObdFailure(issue, setOf(id))
            }
        }
        return result
    }

    private fun fail(reason: Failure): Nothing = throw ObdFailure(reason)
}
