package dev.s4tellite.reader

import android.content.Context
import androidx.lifecycle.MutableLiveData

internal val activeReport = MutableLiveData<String?>(null)
private val Context.reportSettings get() = getSharedPreferences("mmiReports", Context.MODE_PRIVATE)

private fun Context.reports() = SavedReports(
    reportSettings.getString("readings", null), reportSettings.getString("attempt", null)
)

internal fun Context.savedReport() = reports().text()

internal fun Context.clearReport() {
    if (activeReport.value == null) reportSettings.edit().clear().apply()
}

// Main thread only. The report retains the decoded gear index but no raw replies or identifiers.
internal class PhoneReport(private val context: Context, automatic: Boolean) {
    private val summary = SessionReport()
    private val run = context.reportSettings.getLong("run", 0L) + 1
    private val header = "s4tellite ${BuildConfig.VERSION_NAME} · MMI · UNVERIFIED · Run $run\n" +
        (if (automatic) "Auto-connect" else "Manual connect") + " · "
    private var lastSaveMs: Long? = null
    private var lastRefreshMs: Long? = null

    init {
        context.reportSettings.edit().putLong("run", run).apply()
        activeReport.value = header + summary.text()
    }

    fun recordFrame(panel: Panel, frame: PanelFrame, layout: StripSpace, nowMs: Long) =
        summary.recordFrame(panel, frame, layout, nowMs)

    fun record(event: LiveEvent, nowMs: Long) {
        val firstSweep = event is LiveEvent.Sample && !summary.hasReadings
        summary.record(event, nowMs)
        val finished = event is LiveEvent.Stopped
        val data = event is LiveEvent.Sample || event is LiveEvent.Reading || event is LiveEvent.Misfire
        val checkpoint = finished || event is LiveEvent.Retry || firstSweep ||
            (data && summary.hasReadings && nowMs - (lastSaveMs ?: 0) >= 30_000L)
        // Count every response but avoid formatting the entire report on the dashboard's draw path.
        if (data && !checkpoint && nowMs - (lastRefreshMs ?: -1000L) < 1000L) return
        val userStop = event is LiveEvent.Stopped && event.reason == "Stopped by user"
        val lastStop = if (userStop) run else context.reportSettings.getLong("lastStop", 0L)
        val snapshot = header + summary.text() +
            if (lastStop > 0) "\nLast manual Stop · run $lastStop" else ""
        lastRefreshMs = nowMs
        if (checkpoint) {
            val saved = context.reports().store(
                if (finished) snapshot else "Unfinished snapshot\n$snapshot", summary.hasReadings
            )
            context.reportSettings.edit().putString("readings", saved.withReadings)
                .putLong("lastStop", lastStop)
                .putString("attempt", saved.laterAttempt).apply()
            lastSaveMs = nowMs
        }
        activeReport.value = if (finished) null else snapshot
    }
}
