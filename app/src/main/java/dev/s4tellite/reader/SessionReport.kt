package dev.s4tellite.reader

import java.util.Locale

private const val DETAILS = "\nRun diagnostics\n"
internal fun String.reportPreview() = substringBefore(DETAILS).trimEnd()

// Accumulate intervals between successes on one socket. Keep totals across reconnects.
private class Cadence {
    var previousAt: Long? = null
    private var count = 0
    private var totalMs = 0L

    fun record(nowMs: Long) {
        previousAt?.let { previous ->
            if (previous < nowMs) {
                totalMs += nowMs - previous
                count++
            }
        }
        previousAt = nowMs
    }

    fun text(): String? {
        if (count == 0) return null
        val hz = String.format(Locale.ROOT, "%.2f", 1000.0 * count / totalMs)
        return "${totalMs / count} ms · $hz Hz"
    }
}

// Compare changed numbers with changed numbers. The motion dot can redraw the same RPM many times.
private class RpmChanges {
    private var previous: Int? = null
    private val cadence = Cadence()
    private var seen = false
    private var changes = 0
    private var longest = 0L

    fun reset() {
        previous = null
        cadence.previousAt = null
    }

    fun record(value: Int?, now: Long) {
        if (value == null) return reset()
        if (value == previous) return
        seen = true
        cadence.previousAt?.let {
            changes++
            longest = maxOf(longest, now - it)
        }
        previous = value
        cadence.record(now)
    }

    fun text(): String? {
        if (!seen) return null
        val rate = cadence.text() ?: return "$changes changes · interval unavailable"
        return "$changes changes · $rate · longest gap $longest ms"
    }
}

private class ChannelResult {
    val cadence = Cadence()
    var successes = 0
    var attempts = 0
    var status = "Pending"
    var trailingMisses = 0

    fun success(nowMs: Long) {
        successes++
        trailingMisses = 0
        attempts++
        status = "OK"
        cadence.record(nowMs)
    }

    fun unavailable(reason: String, attempted: Boolean = true) {
        // A failed support or identity check skipped this channel without issuing a read.
        when (reason) {
            "Not advertised", "Incomplete scan", "Controller unchecked", "Controller mismatch", "Skipped", "Scale unchecked" -> {
                status = reason
                return
            }
        }
        status = safeReason(reason)
        if (attempted) {
            attempts++
            trailingMisses++
        }
    }
}

// Each attempt starts its own clock, excluding time spent waiting for a retry.
private class Startup(val start: Long) {
    private var stageStart = start
    private val stages = mutableListOf<String>()
    var firstReading: Long? = null
        private set
    private var firstSweep: Long? = null
    private var search: String? = null
    private var protocolAt: Long? = null
    private var followingPages: Long? = null
    private var coolantPosted: Long? = null
    private var cornersPosted: Long? = null
    private var firstFrame: String? = null
    private var unfinished: String? = null

    fun protocol(event: LiveEvent.Protocol, now: Long) {
        protocolAt = now
        val mode = if (event.hintUsed) "preferred first" else "automatic"
        search = "CAN ${event.number} · $mode · first page and protocol ${now - stageStart} ms"
    }

    fun posted(panel: Panel, frame: PanelFrame, now: Long) {
        if (firstFrame == null && frame.values.isNotEmpty()) firstFrame = "${panel.title} ${now - start} ms"
        if (panel != Panel.EXTERIOR && panel != Panel.DRIVETRAIN) return
        if (Channel.COOLANT !in frame.values) return
        if (coolantPosted == null) coolantPosted = now - start
        if (cornersPosted == null && Channel.OIL in frame.values && Channel.ATF in frame.values &&
            frame.hotter != null) cornersPosted = now - start
    }

    fun finishStage(name: String, nowMs: Long) {
        if (name == "discovery") followingPages = protocolAt?.let { nowMs - it }
        stages += "$name ${nowMs - stageStart} ms"
        stageStart = nowMs
    }

    fun reading(nowMs: Long) {
        if (firstReading == null) firstReading = nowMs - start
    }

    fun sweep(nowMs: Long) {
        if (firstSweep == null) firstSweep = nowMs - start
    }

    fun end(phase: String, nowMs: Long) {
        if (firstSweep == null && unfinished == null) {
            unfinished = "$phase after ${nowMs - stageStart} ms · total ${nowMs - start} ms"
        }
    }

    fun text() = buildString {
        stages.forEach { append(" · $it") }
        firstReading?.let { append(" · first reading $it ms") }
        firstSweep?.let { append(" · first round $it ms") }
        unfinished?.let { append(" · ended during $it") }
        firstFrame?.let { append("\n  First data frame posted · $it") }
        search?.let { append("\n  $it") }
        followingPages?.let { append(" · remaining support pages $it ms") }
        coolantPosted?.let { append("\n  Exterior posted · coolant $it ms") }
        cornersPosted?.let { append(" · all corners $it ms") }
    }
}

// One monitoring run. Store compact historical measurements separately from live Monitor state.
internal class SessionReport {
    private val measurements = MeasurementSummary()
    private val checks = ConnectionChecks()
    private val trackDelay = TrackDelay()
    private var previousConnection: String? = null
    private var completedOnSocket = false
    private var phase = "Starting"
    private var ended = false
    private val startups = mutableListOf<Startup>()
    private val retries = mutableListOf<String>()
    private var awaitingRecovery = false
    private var recoveries = 0
    private var interruptions = 0
    private var sweeps = 0
    // A partial startup is useful evidence but must not replace the previous complete report.
    val hasReadings get() = sweeps > 0
    private var lastDuration = 0L
    private var totalDuration = 0L
    private val roundCadence = Cadence()
    private val results = Channel.entries.associateWith { ChannelResult() }
    private val byPanel = mutableMapOf<Panel, Map<Channel, Cadence>>()
    private var profile: Panel? = null
    private var individualReads = false
    private var anyChannelResult = false
    private var lastCoverage = 0
    private var lastUnavailable = 0
    private var gearIndex: Int? = null
    private val misfireReplies = mutableMapOf<Int, Boolean>()
    private var monitors: MisfireSupport? = null
    private val stripModes = mutableSetOf<StripMode>()
    private var largestGap: StripSpace? = null
    private val rpmReads = RpmChanges()
    private val rpmPosts = RpmChanges()
    private var minPostedPressure: Int? = null
    private var maxPostedPressure: Int? = null
    private var pausedAt: Long? = null
    private var resumes = 0
    private var lastPauseMs = 0L
    private var closedWhileHidden = false
    private var knockPosted = false

    fun pause(nowMs: Long) {
        if (!ended && pausedAt == null) pausedAt = nowMs
    }

    fun resume(nowMs: Long) {
        val start = pausedAt ?: return
        if (ended || nowMs < start) return
        pausedAt = null
        lastPauseMs = nowMs - start
        resumes++
        // Exclude the hidden interval even if one in-flight request finished after pause.
        profile = null
        rpmReads.reset()
        rpmPosts.reset()
        trackDelay.reset()
        roundCadence.previousAt = null
        for (result in results.values) result.cadence.previousAt = null
    }

    fun recordFrame(panel: Panel, frame: PanelFrame, layout: StripSpace, nowMs: Long) {
        if (ended || pausedAt != null || frame.demo) return
        if (panel == Panel.TRACK) frame.boost?.let {
            minPostedPressure = minOf(minPostedPressure ?: it, it)
            maxPostedPressure = maxOf(maxPostedPressure ?: it, it)
        }
        if (panel == Panel.SIDE && frame.hasKnock) knockPosted = true
        stripModes += layout.mode
        if (layout.gap >= (largestGap?.gap ?: 0)) largestGap = layout
        startups.lastOrNull()?.posted(panel, frame, nowMs)
        if (panel == Panel.TRACK) {
            rpmPosts.record(frame.values[Channel.RPM], nowMs)
            trackDelay.posted(frame.values[Channel.RPM], nowMs)
        } else {
            rpmPosts.reset()
            trackDelay.reset()
        }
    }

    // Keep a mixed-panel visit useful. Never time the gap spent on another panel or socket.
    private fun recordPanel(event: LiveEvent.Reading, nowMs: Long) {
        for ((channel, result) in results) {
            if (channel !in event.profile.channels) result.cadence.previousAt = null
        }
        val panel = event.profile.panel
        val changed = profile != panel
        profile = panel
        if (panel != Panel.TRACK) {
            rpmReads.reset()
            rpmPosts.reset()
            trackDelay.reset()
        } else if (Channel.RPM in event.values || Channel.RPM in event.unavailable) {
            rpmReads.record(event.values[Channel.RPM], nowMs)
            trackDelay.received(event.values[Channel.RPM], nowMs, event.elapsedMs)
        }
        if (panel == null) return
        val rates = byPanel.getOrPut(panel) {
            val channels = when (panel) {
                Panel.EXTERIOR, Panel.DRIVETRAIN ->
                    listOf(Channel.COOLANT, Channel.OIL, Channel.ATF, Channel.COOLER_1, Channel.COOLER_2)
                Panel.SIDE -> listOf(Channel.COOLER_1, Channel.COOLER_2, Channel.COOLANT,
                    Channel.PRESSURE_A, Channel.PRESSURE_B, Channel.KNOCK_1)
                Panel.WARM -> listOf(Channel.COOLANT, Channel.OIL, Channel.ATF, Channel.COOLER_1, Channel.COOLER_2)
                Panel.TRACK -> listOf(Channel.RPM, Channel.GEAR_INDEX, Channel.COOLER_1, Channel.COOLER_2,
                    Channel.PRESSURE_A, Channel.PRESSURE_B)
            }
            channels.associateWith { Cadence() }
        }
        if (changed) for (rate in rates.values) rate.previousAt = null
        for (channel in event.values.keys) rates[channel]?.record(nowMs)
    }

    private fun readings(values: Map<Channel, Int>, missing: Map<Channel, String>, nowMs: Long) {
        anyChannelResult = true
        if (values.isNotEmpty()) startups.lastOrNull()?.reading(nowMs)
        for (channel in values.keys) results.getValue(channel).success(nowMs)
        for ((channel, reason) in missing) {
            if (channel !in values) results.getValue(channel).unavailable(reason)
        }
        if (Channel.GEAR_INDEX in values || Channel.GEAR_INDEX in missing) {
            gearIndex = values[Channel.GEAR_INDEX]?.takeIf { it in -2..253 }
        }
    }

    fun record(event: LiveEvent, nowMs: Long) {
        if (ended || event == LiveEvent.Connecting && phase == "Connecting") return
        if (event == LiveEvent.Connecting && completedOnSocket) {
            // Keep one bounded, clearly separated snapshot if a retry loses a diagnostic page.
            previousConnection = "Before retry · connection ${startups.size}\n" +
                checks.text() + "\n" + measurements.text("Previous connection")
            completedOnSocket = false
        }
        measurements.record(event, nowMs)
        checks.record(event)
        when (event) {
            LiveEvent.Connecting -> {
                startups += Startup(nowMs)
                phase = "Connecting"
                profile = null
                rpmReads.reset()
                rpmPosts.reset()
                trackDelay.reset()
                individualReads = false
                gearIndex = null
                minPostedPressure = null
                maxPostedPressure = null
                knockPosted = false
                misfireReplies.clear()
                monitors = null
                roundCadence.previousAt = null
                for (result in results.values) {
                    result.cadence.previousAt = null
                    result.trailingMisses = 0
                }
            }
            LiveEvent.Checking -> {
                startups.lastOrNull()?.finishStage("link", nowMs)
                phase = "Setting up adapter"
            }
            LiveEvent.Discovery -> {
                startups.lastOrNull()?.finishStage("adapter", nowMs)
                phase = "Scanning supported PIDs"
            }
            is LiveEvent.Protocol -> startups.lastOrNull()?.protocol(event, nowMs)
            LiveEvent.FirstCoolant -> {
                startups.lastOrNull()?.finishStage("discovery", nowMs)
                phase = "Reading coolant"
            }
            LiveEvent.Identifying -> {
                startups.lastOrNull()?.finishStage(if (phase == "Reading coolant") "coolant" else "discovery", nowMs)
                phase = "Checking controllers"
            }
            LiveEvent.FirstSweep -> {
                startups.lastOrNull()?.finishStage("controllers", nowMs)
                phase = "First sweep"
            }
            is LiveEvent.Reading -> {
                individualReads = true
                recordPanel(event, nowMs)
                readings(event.values, event.unavailable, nowMs)
            }
            is LiveEvent.Monitors -> monitors = event.support
            is LiveEvent.Inventory, is LiveEvent.Faults -> Unit
            is LiveEvent.Misfire -> if (event.cylinder in 1..6) {
                // Preserve latest coverage on this socket separately from historical counts.
                misfireReplies[event.cylinder] = event.count != null
            }
            is LiveEvent.Sample -> {
                completedOnSocket = true
                if (awaitingRecovery) recoveries++
                awaitingRecovery = false
                phase = "Polling"
                // A summary repeats results already timed on arrival. It also names unqueried channels.
                if (individualReads) {
                    for ((channel, reason) in event.unavailable) {
                        results.getValue(channel).unavailable(reason, attempted = false)
                    }
                } else {
                    readings(event.values, event.unavailable, nowMs)
                }
                startups.lastOrNull()?.sweep(nowMs)
                roundCadence.record(nowMs)
                lastDuration = event.elapsedMs
                totalDuration += lastDuration
                sweeps++
                lastCoverage = event.values.size
                lastUnavailable = event.unavailable.size
            }
            is LiveEvent.Retry -> {
                startups.lastOrNull()?.end(phase, nowMs)
                trackDelay.reset()
                if (roundCadence.previousAt != null) interruptions++
                roundCadence.previousAt = null
                awaitingRecovery = true
                retries += "$phase · ${reason(event.reason)} · wait ${event.seconds} s"
                phase = "Waiting to retry"
            }
            is LiveEvent.Stopped -> {
                pausedAt?.let {
                    lastPauseMs = (nowMs - it).coerceAtLeast(0)
                    closedWhileHidden = true
                    pausedAt = null
                }
                startups.lastOrNull()?.end(phase, nowMs)
                val requested = event.reason == "Stopped by user" || event.reason == "MMI closed"
                if (!requested && roundCadence.previousAt != null) interruptions++
                phase = "${reason(event.reason)} · last stage $phase"
                ended = true
            }
        }
    }

    private fun reason(message: String) = when (message) {
        "Stopped by user", "MMI closed", "Allow Nearby devices", "Check paired Vgate",
        "Unsupported vehicle", "Unexpected reply", "No vehicle data", "Vgate disconnected",
        "Interrupted reply" -> message
        else -> "Interrupted"
    }

    private fun handoff(): String? {
        val outcome = when {
            pausedAt != null -> "paused"
            closedWhileHidden -> "closed after $lastPauseMs ms"
            resumes > 0 -> "last pause $lastPauseMs ms"
            else -> return null
        }
        return "MMI hidden · resumes $resumes · $outcome"
    }

    fun phoneSnapshot(run: Long, now: Long) = PhoneSnapshot(
        run, startups.firstOrNull()?.let { (now - it.start).coerceAtLeast(0) / 1000 } ?: 0,
        startups.lastOrNull()?.firstReading, retries.size, ended, checks.channelResults(),
        listOf(FaultKind.STORED, FaultKind.PENDING).flatMap { kind ->
            listOf("7E8", "7E9").map { checks.faultText(kind, it, false) }
        }, measurements.snapshot()
    )

    // One bounded comparison for the next run. Never include old readings or earlier summaries.
    fun timingSummary(run: Long): String = buildString {
        appendLine("Run $run · $phase · attempts ${startups.size} · retries ${retries.size}")
        handoff()?.let { appendLine(it) }
        byPanel[Panel.TRACK]?.get(Channel.RPM)?.text()?.let { appendLine("Track RPM polls · $it") }
        trackDelay.text()?.let { appendLine(it) }
    }.trimEnd()

    fun text(): String = buildString {
        appendLine(phase)
        val availability = checks.text()
        val history = measurements.text()
        if (availability.isNotEmpty()) appendLine(availability)
        if (history.isNotEmpty()) appendLine(history)
        previousConnection?.let { appendLine("\n$it") }
        if (availability.isNotEmpty() || history.isNotEmpty() || previousConnection != null) {
            append(DETAILS)
        }
        val stripSeen = stripModes.any { it == StripMode.EXPOSED || it == StripMode.RESERVED || it == StripMode.BESIDE }
        appendLine("Idle strip rendered · ${if (stripSeen) "yes" else "not observed"}")
        largestGap?.let {
            appendLine("Surface · ${stripModes.joinToString()} · bounds ${it.width}×${it.safeHeight} · max top gap ${it.gap} px")
        }
        appendLine("Attempts ${startups.size} · retries ${retries.size} · recoveries $recoveries")
        startups.forEachIndexed { index, startup ->
            val timings = startup.text()
            if (timings.isNotEmpty()) appendLine("Startup ${index + 1}$timings")
        }
        retries.forEach { appendLine("Retry · $it") }
        handoff()?.let { appendLine(it) }
        rpmReads.text()?.let { appendLine("Track RPM reads · $it") }
        rpmPosts.text()?.let { appendLine("Track RPM posted · $it") }
        trackDelay.text()?.let { appendLine(it) }
        fun posted(observed: Boolean) = if (observed) "yes" else "not observed"
        appendLine("Latest connection · Track boost posted · ${posted(minPostedPressure != null)} · six knock candidates posted · ${posted(knockPosted)}")
        if (minPostedPressure != null) {
            appendLine("Track gauge pressure posted · ${minPostedPressure.asBar()} … ${maxPostedPressure.asBar()}")
        }
        monitors?.let { support ->
            val label = support.advertised?.let { "$it/6 cylinders advertised" } ?: "No usable support reply"
            appendLine("Mode 06 support · $label")
        }
        if (misfireReplies.isNotEmpty()) {
            val valid = misfireReplies.values.count { it }
            appendLine("Mode 06 replies · $valid/6 cylinders · ${misfireReplies.size} checked")
        }
        append("Complete coverage rounds $sweeps · polling interruptions $interruptions")
        if (!anyChannelResult) return@buildString
        appendLine()
        if (sweeps > 0) {
            appendLine("A round covers all scheduled channels, including slow sensors.")
            appendLine("Round duration · last $lastDuration ms · mean ${totalDuration / sweeps} ms")
            roundCadence.text()?.let { appendLine("Mean round interval · $it") }
            appendLine("Last round · $lastCoverage read · $lastUnavailable unavailable")
        }
        gearIndex?.let { appendLine("Last decoded gear index · $it") }
        for ((panel, rates) in byPanel) {
            val intervals = rates.mapNotNull { (channel, rate) -> rate.text()?.let { "${channel.label} $it" } }
            if (intervals.isNotEmpty()) {
                appendLine()
                appendLine("${panel.title} · polling intervals")
                intervals.forEach { appendLine("  $it") }
            }
        }
        appendLine()
        append("All panels · successful reads / attempts · last result · mean interval")
        for ((channel, result) in results) {
            if (result.status == "Pending") continue
            append("\n${channel.label} ${result.successes}/${result.attempts} · ${result.status}")
            result.cadence.text()?.let { append(" · $it") }
            if (result.trailingMisses > 0) append(" · trailing misses ${result.trailingMisses}")
        }
    }
}

// Keep the useful report even if the MMI subsequently opens with the ignition off.
internal data class SavedReports(val withReadings: String? = null, val laterAttempt: String? = null) {
    fun store(snapshot: String, hasReadings: Boolean) =
        if (hasReadings) SavedReports(snapshot) else copy(laterAttempt = snapshot)

    fun text(compact: Boolean = false): String {
        fun view(text: String) = if (compact) text.reportPreview() else text
        return listOfNotNull(
            laterAttempt?.let { "Last attempt · no complete round\n${view(it)}" },
            withReadings?.let { "Last run with readings\n${view(it)}" }
        ).joinToString("\n\n")
    }
}

internal val Channel.label: String get() = when (this) {
    Channel.COOLANT -> "Engine coolant"
    Channel.TCU_COOLANT -> "Coolant (gearbox reply)"
    Channel.COOLANT_1 -> "Coolant S1"
    Channel.COOLANT_2 -> "Coolant S2"
    Channel.OIL -> "Calculated oil"
    Channel.ATF -> "ATF candidate"
    Channel.INTAKE -> "Intake air"
    Channel.COOLER_1 -> "Cooler B1"
    Channel.COOLER_2 -> "Cooler B2"
    Channel.AMBIENT -> "Outside air"
    Channel.RPM -> "Engine speed"
    Channel.MODULE_MV -> "Module supply"
    Channel.GEAR_INDEX -> "Gear index"
    Channel.BARO_KPA -> "Atmospheric pressure"
    Channel.PRESSURE_A -> "Measured pressure A"
    Channel.PRESSURE_B -> "Measured pressure B"
    Channel.KNOCK_1, Channel.KNOCK_2, Channel.KNOCK_3, Channel.KNOCK_4,
    Channel.KNOCK_5, Channel.KNOCK_6 -> "Knock candidate C${name.last()}"
    Channel.ADVANCE -> "Ignition advance C1"
    Channel.RAIL -> "Fuel rail gauge pressure"
    Channel.SHORT_B1 -> "Short trim B1"
    Channel.LONG_B1 -> "Long trim B1"
    Channel.SHORT_B2 -> "Short trim B2"
    Channel.LONG_B2 -> "Long trim B2"
    Channel.MIL -> "Emissions status"
    Channel.CAT_B1 -> "Catalyst B1 S1"
    Channel.CAT_B2 -> "Catalyst B2 S1"
    Channel.INLET_A -> "Compressor inlet A"
    Channel.RATIO_1 -> "O2 ratio sensor 1"
    Channel.RATIO_5 -> "O2 ratio sensor 5"
    Channel.RATIO_TARGET -> "Target ratio"
}
