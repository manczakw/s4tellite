package dev.s4tellite.reader

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal sealed interface LiveEvent {
    data object Connecting : LiveEvent
    data object Checking : LiveEvent
    data object Discovery : LiveEvent
    data class Protocol(val number: Int, val hintUsed: Boolean) : LiveEvent
    data object FirstCoolant : LiveEvent
    data object Identifying : LiveEvent
    data object FirstSweep : LiveEvent
    data class Inventory(val disabled: Map<Channel, String>) : LiveEvent
    data class Faults(
        val kind: FaultKind,
        val codes: Map<String, List<String>>,
        val failure: Failure? = null
    ) : LiveEvent
    data class Monitors(val support: MisfireSupport) : LiveEvent
    data class Misfire(val cylinder: Int, val count: Int?, val elapsedMs: Long) : LiveEvent
    data class Reading(
        val values: Map<Channel, Int>,
        val unavailable: Map<Channel, String> = emptyMap(),
        val elapsedMs: Long = 0L,
        val profile: PollProfile = PollProfile.dashboard(Panel.first),
        val knockRejection: Int? = null
    ) : LiveEvent
    data class Sample(
        val values: Map<Channel, Int>,
        val elapsedMs: Long,
        val unavailable: Map<Channel, String> = emptyMap()
    ) : LiveEvent
    data class Retry(val seconds: Int, val reason: String = "Interrupted") : LiveEvent
    data class Stopped(val reason: String, val needsSetup: Boolean = false) : LiveEvent
}

// One foreground monitoring session. A new Bluetooth connection always starts with fresh discovery.
internal class LiveSession(
    private val open: () -> Link,
    private val report: (LiveEvent) -> Unit,
    private val pause: ((Long) -> Unit)? = null,
    private val clock: () -> Long = System::nanoTime,
    private val cycleTimeoutMs: Long = 9000L,
    private val selection: () -> PollProfile = { PollProfile.dashboard(Panel.first) },
    private val targets: List<AudiTarget> = s4Targets,
    private val protocolHint: Int? = null,
    private val onProtocol: (Int) -> Unit = {}
) {
    private val worker = SocketWorker()
    private val stop = CountDownLatch(1)

    fun cancel() {
        worker.cancel()
        stop.countDown()
    }

    private fun waitFor(ms: Long) {
        if (worker.cancelled) throw InterruptedException()
        if (pause == null) stop.await(ms, TimeUnit.MILLISECONDS) else pause(ms)
        if (worker.cancelled) throw InterruptedException()
    }

    private fun stream(retrying: Boolean) {
        report(LiveEvent.Connecting)
        if (worker.cancelled) return
        open().use { link ->
            worker.current = link
            worker.bounded(link, 12000) { link.connect() }
            report(LiveEvent.Checking)
            // A retry uses conservative spacing through the first coolant and identity checks.
            // After startup every exchange still consumes its final '>' before the next command.
            var spacing = if (retrying) 150L else 5L
            val poller = TemperaturePoller(ElmCoolant(link.input, link.output), { waitFor(spacing) }, targets)
            val learned = worker.bounded(link, 30000) {
                poller.discover({ report(LiveEvent.Discovery) }, if (retrying) null else protocolHint) { number, hinted ->
                    report(LiveEvent.Protocol(number, hinted))
                }
            }
            learned?.let(onProtocol)
            poll(link, poller) { spacing = 5L }
        }
    }

    private fun poll(link: Link, poller: TemperaturePoller, onReady: () -> Unit) {
        fun now() = clock() / 1_000_000
        val schedule = PollSchedule()
        val covered = mutableSetOf<PollGroup>()
        val values = mutableMapOf<Channel, Int>()
        val missing = mutableMapOf<Channel, String>()
        var roundStart = now()
        var lastData = roundStart
        var gearSeen = false

        fun read(groups: Set<PollGroup>, profile: PollProfile) {
            val start = now()
            schedule.started(groups, start)
            // Report failures exactly once when a controller or its optional request drops out.
            val affected = groups.flatMap { it.channels.toList() }.filterNotTo(mutableSetOf(), poller::disabled)
            val result = worker.bounded(link, cycleTimeoutMs) { poller.poll(groups, allowEmpty = true) }
            val end = now()
            // Invalidate a previously displayed gear even if ATF fails in the menu.
            if (Channel.GEAR_INDEX in result) gearSeen = true
            if (gearSeen && Channel.ATF in affected &&
                poller.unavailable[Channel.GEAR_INDEX] == "Skipped") {
                affected += Channel.GEAR_INDEX
            }
            // A failed oil read disables the matched engine for the rest of the socket.
            // Discard any six-cylinder set already counted in this coverage round.
            if (Channel.OIL in affected && poller.disabled(Channel.OIL)) {
                PollGroup.KNOCK.channels.filterTo(affected) { it in values }
            }
            val absent = poller.unavailable.filterKeys { it in affected }
            if (result.isNotEmpty()) lastData = end
            if (end - lastData >= cycleTimeoutMs) throw ObdFailure(Failure.NO_DATA)
            report(LiveEvent.Reading(result, absent, end - start, profile,
                poller.knockRejection.takeIf { PollGroup.KNOCK in groups }))
            covered += groups
            values.keys.removeAll(affected)
            values.putAll(result)
            missing.keys.removeAll(affected)
            missing.putAll(absent)
        }

        // Get a validated temperature on screen before the slower Audi identity checks.
        if (PollGroup.COOLANT in poller.enabled) {
            report(LiveEvent.FirstCoolant)
            read(setOf(PollGroup.COOLANT), selection())
        }
        if (worker.cancelled) return
        report(LiveEvent.Identifying)
        worker.bounded(link, 30000) { poller.identify() }
        onReady()
        report(LiveEvent.FirstSweep)
        report(LiveEvent.Inventory(Channel.entries.mapNotNull { channel ->
            poller.skipReason(channel)?.let { channel to it }
        }.toMap()))
        lastData = now()
        var nextMisfire = lastData + 1000L
        var faultIndex = 0
        var previousGroups: Set<PollGroup>? = null
        while (!worker.cancelled) {
            val profile = selection()
            // Keep the continuous part of the current round across switches. Dropped groups
            // must neither delay completion nor contribute old readings on re-entry.
            if (previousGroups != profile.groups) {
                // The hidden profile dropped the entire round. Start its replacement on return.
                if (previousGroups == PollProfile.paused.groups) roundStart = now()
                schedule.retain(profile.groups)
                covered.retainAll(profile.groups)
                values.keys.retainAll(profile.channels)
                missing.keys.retainAll(profile.channels)
                previousGroups = profile.groups
            }
            val supported = poller.enabled
            if (supported.isEmpty()) throw ObdFailure(Failure.NO_DATA)
            // One parked snapshot per connection. Never issue the next service after leaving this page.
            if (profile.page == Page.FAULTS && faultIndex < FaultKind.entries.size) {
                val kind = FaultKind.entries[faultIndex++]
                report(worker.bounded(link, cycleTimeoutMs) { poller.readFaults(kind) })
                continue
            }
            val enabled = supported.intersect(profile.groups)
            val time = now()
            if (enabled.isEmpty()) {
                // A limited adapter may only have readings on another page. Stay idle until
                // selection changes without issuing hidden requests or counting a lost link.
                lastData = time
                waitFor(100)
                continue
            }
            if (covered.containsAll(enabled)) {
                if (values.isEmpty()) throw ObdFailure(Failure.NO_DATA)
                // This is a coverage counter only. Never replay old samples to the UI.
                val absent = profile.channels.filter { it !in values }.associateWith {
                    missing[it] ?: poller.skipReason(it) ?: "Unavailable"
                }
                report(LiveEvent.Sample(values.toMap(), time - roundStart, absent))
                covered.clear()
                values.clear()
                missing.clear()
                roundStart = time
                continue
            }
            // Separate from coverage rounds. Sample at most one supported monitor at a time
            // and always give the normal poller a turn, even on a slow reply.
            if (profile.panel == Panel.SIDE && time >= nextMisfire) {
                val previous = poller.misfireSupport
                val reading = worker.bounded(link, cycleTimeoutMs) { poller.nextMisfire() }
                val end = now()
                nextMisfire = end + 650L
                if (previous == null) poller.misfireSupport?.let { report(LiveEvent.Monitors(it)) }
                if (reading != null) report(LiveEvent.Misfire(reading.cylinder, reading.count, end - time))
                if (worker.cancelled) return
                if (selection().panel != Panel.SIDE) continue
            }
            val groups = schedule.next(enabled, profile.panel ?: Panel.EXTERIOR, if (profile.panel == Panel.SIDE) now() else time)
            if (groups.isEmpty()) waitFor(20) else read(groups, profile)
        }
    }

    private fun stopped(reason: String, needsSetup: Boolean = false) {
        if (!worker.cancelled) report(LiveEvent.Stopped(reason, needsSetup))
    }

    fun run() {
        val backoff = intArrayOf(2, 5, 15)
        var retries = 0
        try {
            while (!worker.cancelled) {
                val failure = try {
                    stream(retries > 0)
                    return
                } catch (e: ObdFailure) {
                    e.reason
                } catch (_: IOException) {
                    null
                } finally {
                    worker.current = null
                }
                if (worker.cancelled) return
                val reason = when (failure) {
                    null -> "Vgate disconnected"
                    Failure.BUS, Failure.NO_DATA -> "No vehicle data"
                    Failure.INTERRUPTED_REPLY -> "Interrupted reply"
                    Failure.ADAPTER -> return stopped("Check paired Vgate")
                    Failure.PROTOCOL, Failure.UNSUPPORTED -> return stopped("Unsupported vehicle")
                    else -> return stopped("Unexpected reply")
                }
                val seconds = backoff.getOrNull(retries++) ?: return stopped(reason)
                report(LiveEvent.Retry(seconds, reason))
                waitFor(seconds * 1000L)
            }
        } catch (_: InterruptedException) {
            if (!worker.cancelled) Thread.currentThread().interrupt()
        } catch (_: SecurityException) {
            stopped("Allow Nearby devices", needsSetup = true)
        } catch (_: IllegalStateException) {
            stopped("Check paired Vgate", needsSetup = true)
        } finally {
            worker.shutdown()
        }
    }
}
