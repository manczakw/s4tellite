package dev.s4tellite.reader

// Last check on this socket. "OK" means a reply was decoded, even after leaving that page.
internal class ConnectionChecks {
    private val status = mutableMapOf<Channel, String>()
    private val faults = mutableMapOf<FaultKind, LiveEvent.Faults>()
    private var rejection: Int? = null

    fun clear() {
        status.clear()
        faults.clear()
        rejection = null
    }

    fun record(event: LiveEvent) {
        when (event) {
            LiveEvent.Connecting -> clear()
            is LiveEvent.Inventory -> status.putAll(event.disabled)
            is LiveEvent.Reading -> {
                status.putAll(event.unavailable)
                for (channel in event.values.keys) status[channel] = "OK"
                // Losing the physical controller disables dependent requests. Keep any more
                // specific rejection already seen on this socket, even after ignition off.
                fun disable(group: PollGroup) {
                    for (channel in group.channels) {
                        if (status[channel] == null || status[channel] == "OK") status[channel] = "Skipped"
                    }
                }
                if (Channel.OIL in event.unavailable) disable(PollGroup.KNOCK)
                if (Channel.ATF in event.unavailable) disable(PollGroup.GEAR)
                event.knockRejection?.let { rejection = it }
            }
            is LiveEvent.Faults -> faults[event.kind] = event
            else -> Unit
        }
    }

    fun overview(): String {
        if (status.isEmpty()) return "—"
        val ok = status.values.count { it == "OK" }
        return "$ok OK · ${status.size - ok} unavailable · ${Channel.entries.size - status.size} untested"
    }

    fun channelResults() = status.mapValues { safeReason(it.value) }

    fun faultText(kind: FaultKind, source: String, compact: Boolean): String {
        val result = faults[kind] ?: return "—"
        val codes = result.codes[source] ?: return when (result.failure) {
            Failure.FORMAT, Failure.UNADVERTISED_SOURCE -> "Invalid reply"
            Failure.UNSUPPORTED -> "Unsupported"
            Failure.NO_DATA -> "No data"
            else -> "No reply"
        }
        if (codes.isEmpty()) return "None reported"
        if (compact && codes.size > 1) return codes.take(2).joinToString(" · ") +
            if (codes.size > 2) " · +${codes.size - 2} on phone" else ""
        return codes.joinToString(", ") { code ->
            faultDescription(code)?.let { "$code $it" } ?: code
        }
    }

    fun text(): String = buildString {
        if (status.isNotEmpty()) {
            appendLine("Sensor checks · ${overview()}")
            val issues = status.filterValues { it != "OK" }.entries.groupBy({ safeReason(it.value) }, { it.key.label })
            for ((reason, labels) in issues) appendLine("  $reason · ${labels.joinToString()}")
            val untested = Channel.entries.filter { it !in status }
            if (untested.isNotEmpty()) appendLine("  Untested · ${untested.joinToString { it.label }}")
            val cylinders = PollGroup.KNOCK.channels
            if (cylinders.any { it in status }) {
                appendLine("Ignition correction · TEST")
                for ((i, channel) in cylinders.withIndex()) {
                    val result = status[channel]?.let(::safeReason) ?: "Untested"
                    val nrc = rejection?.takeIf { result == "Rejected" && it in 0..255 }
                    val suffix = nrc?.let { " · NRC ${it.toString(16).uppercase().padStart(2, '0')}" } ?: ""
                    appendLine("  C${i + 1} · ${knockCommands[i].wire} · $result$suffix")
                }
            }
        }
        if (faults.isNotEmpty()) {
            appendLine("Emissions codes · one scan per connection")
            for (kind in FaultKind.entries) {
                val label = if (kind == FaultKind.STORED) "Stored" else "Pending"
                appendLine("  $label · engine · ${faultText(kind, "7E8", false)}")
                appendLine("  $label · gearbox · ${faultText(kind, "7E9", false)}")
            }
        }
    }.trimEnd()
}

// No raw adapter or exception text in either report.
internal fun safeReason(reason: String) = when (reason) {
    "OK", "Not advertised", "Incomplete scan", "Controller unchecked", "Controller mismatch", "Skipped",
    "Scale unchecked", "No reply", "No data", "Invalid reply", "Slot absent", "Rejected", "No measurement",
    "Set incomplete" -> reason
    else -> "Unavailable"
}
