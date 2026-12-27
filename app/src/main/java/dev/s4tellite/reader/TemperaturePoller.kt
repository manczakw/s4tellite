package dev.s4tellite.reader

import kotlin.math.roundToInt

// One poller per socket. No controller match or temperature survives a reconnect.
internal class TemperaturePoller(
    private val elm: ElmCoolant,
    private val before: () -> Unit,
    private val targets: List<AudiTarget> = s4Targets
) {
    private val standard = PollGroup.entries.filter { it.query != null }
        .associate { checkNotNull(it.query) to it.channels }
    private val matched = mutableListOf<AudiTarget>()
    private val misfires = MisfireScanner(elm, before)

    fun nextMisfire() = misfires.next(matched.singleOrNull { it.header == AudiCommand.ENGINE })
    val misfireSupport get() = misfires.support

    fun readFaults(kind: FaultKind): LiveEvent.Faults {
        checkNotNull(queries)
        before()
        return try {
            LiveEvent.Faults(kind, elm.readFaults(kind))
        } catch (e: ObdFailure) {
            // A complete unusable reply is local to this service. A broken stream ends the socket.
            when (e.reason) {
                Failure.FORMAT, Failure.NO_DATA, Failure.UNADVERTISED_SOURCE, Failure.UNSUPPORTED ->
                    LiveEvent.Faults(kind, emptyMap(), e.reason)
                else -> throw e
            }
        }
    }

    var knockRejection: Int? = null
        private set

    private val skipped = mutableMapOf<Channel, String>()
    private var queries: List<Query>? = null
    private var scanComplete = false
    // A group that fails partway through never publishes its partial results.
    var unavailable: Map<Channel, String> = emptyMap()
        private set

    val enabled: Set<PollGroup> get() = PollGroup.entries.filterTo(mutableSetOf()) { group ->
        when (group) {
            PollGroup.THERMAL -> matched.isNotEmpty()
            PollGroup.GEAR -> Channel.GEAR_INDEX !in skipped && matched.any { it.header == AudiCommand.GEARBOX }
            PollGroup.KNOCK -> group.channels.none { it in skipped } &&
                matched.singleOrNull { it.header == AudiCommand.ENGINE }?.response == "7E8"
            else -> queries?.contains(checkNotNull(group.query)) == true
        }
    }

    fun disabled(channel: Channel) = channel in skipped
    fun skipReason(channel: Channel) = skipped[channel]

    fun discover(
        adapterReady: () -> Unit = {},
        protocolHint: Int? = null,
        protocolReady: (Int, Boolean) -> Unit = { _, _ -> }
    ): Int? {
        misfires.reset()
        knockRejection = null
        scanComplete = false
        queries = null
        matched.clear()
        skipped.clear()
        unavailable = emptyMap()
        var protocol: Int? = null
        val scan = elm.scan(adapterReady, protocolHint) { number, hinted ->
            protocol = number
            protocolReady(number, hinted)
        }
        scanComplete = scan.gaps.isEmpty()
        // Only use default ratios when the engine reports no custom scaling.
        val defaultRatios = "7E8" !in scan.unknownRanges && "7E8" !in scan.sources(Query.RANGES.pid)
        queries = standard.keys.filter { query ->
            val sources = scan.sources(query.pid)
            if (!defaultRatios && "7E8" in sources && query in listOf(
                    Query.O2_1_CURRENT_RATIO, Query.O2_5_CURRENT_RATIO, Query.TARGET_RATIO)) {
                skipped[standard.getValue(query).single()] = "Scale unchecked"
                return@filter false
            }
            for (channel in standard.getValue(query)) {
                val source = if (channel == Channel.TCU_COOLANT) "7E9" else "7E8"
                if (source !in sources) {
                    skipped[channel] = if (scan.gaps.isEmpty()) "Not advertised" else "Incomplete scan"
                }
            }
            "7E8" in sources || (query == Query.COOLANT && "7E9" in sources)
        }
        return protocol.takeIf { scanComplete }
    }

    fun identify() {
        val supported = checkNotNull(queries)
        queries = null
        visit(targets) { target ->
            val part = read(target, AudiCommand.PART)
            val revision = read(target, AudiCommand.REVISION)
            if (versionFingerprint(part, revision) == target.expected) matched += target
            else disable(target, "Controller mismatch")
        }
        if (supported.isEmpty() && matched.isEmpty()) {
            throw ObdFailure(if (scanComplete) Failure.UNSUPPORTED else Failure.NO_DATA)
        }
        queries = supported
    }

    fun poll(
        groups: Set<PollGroup> = enabled - PollGroup.KNOCK - PollGroup.CAT_B1 - PollGroup.CAT_B2,
        allowEmpty: Boolean = false
    ): Map<Channel, Int> {
        val supported = checkNotNull(queries)
        require(groups.isNotEmpty() && enabled.containsAll(groups))
        queries = null // If a stream breaks, the next cycle requires fresh discovery.
        val values = mutableMapOf<Channel, Int>()
        val missing = mutableMapOf<Channel, String>()
        for (query in supported) {
            if (groups.none { it.query == query }) continue
            before()
            try {
                val replies = elm.readAdvertised(query)
                if (query == Query.COOLANT) {
                    replies["7E9"]?.let { values[Channel.TCU_COOLANT] = it.single() - 40 }
                }
                val data = replies["7E8"] ?: continue
                // Only temperature arrays use one presence bit per following byte.
                if ((query == Query.COOLANT_SENSORS || query == Query.INTAKE_SENSORS ||
                        query == Query.CHARGE_COOLER) && data.first() shr (data.size - 1) != 0) {
                    for (channel in standard.getValue(query)) missing[channel] = "Invalid reply"
                    continue
                }
                fun slot(index: Int, channel: Channel) {
                    if (data.first() and (1 shl index) != 0) values[channel] = data[index + 1] - 40
                    else missing[channel] = "Slot absent"
                }
                when (query) {
                    Query.COOLANT -> values[Channel.COOLANT] = data.single() - 40
                    Query.COOLANT_SENSORS -> {
                        slot(0, Channel.COOLANT_1)
                        slot(1, Channel.COOLANT_2)
                    }
                    Query.INTAKE_SENSORS -> slot(0, Channel.INTAKE)
                    Query.CHARGE_COOLER -> {
                        slot(0, Channel.COOLER_1)
                        slot(2, Channel.COOLER_2)
                    }
                    Query.OUTSIDE -> values[Channel.AMBIENT] = data.single() - 40
                    Query.VOLTAGE -> values[Channel.MODULE_MV] = data.word()
                    Query.RPM -> values[Channel.RPM] = (data.word() / 4.0).roundToInt()
                    Query.BAROMETER -> if (data.single() > 0) values[Channel.BARO_KPA] = data.single()
                        else missing[Channel.BARO_KPA] = "Invalid reply"
                    Query.BOOST_CONTROL -> {
                        val (a, b) = boostSensors(data)
                        if (a != null) values[Channel.PRESSURE_A] = a else missing[Channel.PRESSURE_A] = "No measurement"
                        if (b != null) values[Channel.PRESSURE_B] = b else missing[Channel.PRESSURE_B] = "No measurement"
                    }
                    Query.COMPRESSOR_INLET -> when {
                        data.first() > 3 -> missing[Channel.INLET_A] = "Invalid reply"
                        data.first() and 1 == 0 -> missing[Channel.INLET_A] = "Slot absent"
                        else -> values[Channel.INLET_A] = data[1]
                    }
                    Query.O2_1_CURRENT_RATIO, Query.O2_5_CURRENT_RATIO, Query.TARGET_RATIO ->
                        values[standard.getValue(query).single()] = data.word() // A:B only, C:D are current.
                    // J1979 B42/B43. Keep tenths of °C, including values below zero.
                    Query.CAT_B1, Query.CAT_B2 -> values[standard.getValue(query).single()] = data.word() - 400
                    // Keep these as native words. Apply scaling at display time.
                    Query.MIL_STATUS -> values[Channel.MIL] = data.first()
                    Query.RAIL_GAUGE -> values[Channel.RAIL] = data.word()
                    Query.IGNITION_ADVANCE, Query.TRIM_SHORT_B1, Query.TRIM_LONG_B1,
                    Query.TRIM_SHORT_B2, Query.TRIM_LONG_B2 -> values[standard.getValue(query).single()] = data.single()
                    else -> error("Unexpected live query")
                }
            } catch (e: ObdFailure) {
                // A complete, unusable reply leaves only this PID blank. Never continue on a broken stream.
                val reason = when (e.reason) {
                    Failure.NO_DATA -> "No data"
                    Failure.FORMAT, Failure.UNADVERTISED_SOURCE, Failure.CONFLICTING_DATA -> "Invalid reply"
                    else -> throw e
                }
                for (channel in standard.getValue(query)) missing[channel] = reason
            }
        }
        val thermal = PollGroup.THERMAL in groups
        val gear = PollGroup.GEAR in groups
        val knock = PollGroup.KNOCK in groups
        val controllers = matched.filter { target ->
            thermal || (gear && target.header == AudiCommand.GEARBOX) || (knock && target.header == AudiCommand.ENGINE)
        }
        visit(controllers) { target ->
            when (target.header) {
                AudiCommand.ENGINE -> {
                    if (thermal) values[Channel.OIL] = read(target, AudiCommand.OIL).single() - 40
                    if (knock) values.putAll(knockCorrections(target))
                }
                AudiCommand.GEARBOX -> {
                    if (thermal) values[Channel.ATF] = read(target, AudiCommand.ATF).single() - 40
                    if (gear) optionalByte(target, AudiCommand.GEAR, Channel.GEAR_INDEX)?.let {
                        values[Channel.GEAR_INDEX] = it - 2
                    }
                }
                else -> error("Unexpected controller")
            }
        }
        if (!allowEmpty && values.isEmpty()) throw ObdFailure(Failure.NO_DATA)
        unavailable = Channel.entries.filter { it !in values }.associateWith {
            skipped[it] ?: missing[it] ?: "No reply"
        }
        queries = supported
        return values
    }

    private fun List<Int>.word() = (this[0] shl 8) or this[1]

    // Other engine families use some of these IDs for different signals. Require six exact
    // one-byte replies before publishing signed steps of 3/8 degree, with 0x80 at zero.
    private fun knockCorrections(engine: AudiTarget): Map<Channel, Int> {
        val target = engine.copy(readings = knockCommands)
        val channels = PollGroup.KNOCK.channels
        val corrections = mutableMapOf<Channel, Int>()
        for ((index, command) in knockCommands.withIndex()) {
            val channel = channels[index]
            val raw = optionalByte(target, command, channel)
            if (raw == null) {
                for (earlier in corrections.keys) skipped[earlier] = "Set incomplete"
                for (other in channels) skipped.putIfAbsent(other, "Skipped")
                return emptyMap()
            }
            corrections[channel] = raw - 128
        }
        return corrections
    }

    // A complete rejection of an optional command leaves the controller's other reads active.
    // A broken stream still invalidates the entire sweep.
    private fun optionalByte(target: AudiTarget, command: AudiCommand, channel: Channel): Int? {
        if (command !in target.readings) {
            skipped[channel] = "Skipped"
            return null
        }
        try {
            return read(target, command).single()
        } catch (error: UdsRejected) {
            if (channel in PollGroup.KNOCK.channels) knockRejection = error.nrc
            skipped[channel] = "Rejected"
        } catch (e: ObdFailure) {
            if (e.reason != Failure.FORMAT && e.reason != Failure.NO_DATA) throw e
            skipped[channel] = if (e.reason == Failure.NO_DATA) "No data" else "Invalid reply"
        }
        return null
    }

    private fun read(target: AudiTarget, command: AudiCommand): List<Int> {
        before()
        return elm.readAudi(target, command)
    }

    private fun disable(target: AudiTarget, reason: String) {
        val wasMatched = matched.remove(target)
        when (target.header) {
            AudiCommand.ENGINE -> {
                skipped[Channel.OIL] = reason
                for (channel in PollGroup.KNOCK.channels) {
                    skipped.putIfAbsent(channel, if (wasMatched) "Skipped" else reason)
                }
            }
            AudiCommand.GEARBOX -> {
                skipped[Channel.ATF] = reason
                // A failed identity check blocks both reads. An ATF failure also disables gear.
                skipped.putIfAbsent(Channel.GEAR_INDEX, if (wasMatched) "Skipped" else reason)
            }
            else -> error("Unexpected controller")
        }
    }

    private fun visit(controllers: List<AudiTarget>, block: (AudiTarget) -> Unit) {
        if (controllers.isEmpty()) return
        for (target in controllers) {
            before()
            elm.selectHeader(target.header)
            val reason = try {
                block(target)
                continue
            } catch (_: UdsRejected) {
                "Rejected"
            } catch (e: ObdFailure) {
                if (e.reason != Failure.FORMAT && e.reason != Failure.NO_DATA) throw e
                if (e.reason == Failure.NO_DATA) "No data" else "Invalid reply"
            }
            disable(target, if (target in matched) reason else "Controller unchecked")
        }
        // Only restore after complete responses. No further commands on a socket with an outstanding reply.
        before()
        elm.selectHeader(AudiCommand.FUNCTIONAL)
    }
}
