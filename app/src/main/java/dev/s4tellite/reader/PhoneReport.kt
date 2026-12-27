package dev.s4tellite.reader

import android.content.Context
import androidx.lifecycle.MutableLiveData
import dev.s4tellite.reader.MeasurementSummary.Stats
import org.json.JSONArray
import org.json.JSONObject

// Publish the active run. Only a visible Diagnostics tab or a save needs formatted data.
internal val activeReport = MutableLiveData<PhoneReport?>(null)
private val Context.reportSettings get() = getSharedPreferences("mmiReports", Context.MODE_PRIVATE)
private const val SNAPSHOT = "diagnostics.v1"

// One bounded summary alongside the full text. Do not parse the human-readable report.
private fun PhoneSnapshot.encode() = JSONObject().apply {
    put("run", run)
    put("seconds", seconds)
    put("first", firstMs)
    put("retries", retries)
    put("finished", finished)
    put("checks", JSONObject(checks.mapKeys { it.key.name }))
    put("codes", JSONArray(codes))
    put("samples", JSONObject(samples.mapValues { (_, v) ->
        JSONArray(listOf(v.last, v.min, v.max, v.peak))
    }))
}.toString()

internal fun Context.savedSnapshot(): PhoneSnapshot? {
    val saved = reportSettings.getString(SNAPSHOT, null) ?: return null
    // Older or incompatible installs retain the full text and copy action.
    return runCatching {
        val data = JSONObject(saved)
        val checks = data.getJSONObject("checks")
        val samples = data.getJSONObject("samples")
        PhoneSnapshot(
            data.getLong("run"), data.getLong("seconds"),
            if (data.has("first")) data.getLong("first") else null,
            data.getInt("retries"), data.getBoolean("finished"),
            Channel.entries.filter { checks.has(it.name) }.associateWith { safeReason(checks.getString(it.name)) },
            List(4) { data.getJSONArray("codes").getString(it) },
            samples.keys().asSequence().associateWith { key ->
                val a = samples.getJSONArray(key)
                Stats(a.getInt(0), a.getInt(1), a.getInt(2), a.getInt(3))
            }
        )
    }.getOrNull()
}

internal fun Context.hasLaterAttempt() = reportSettings.contains("attempt")

private fun Context.reports() = SavedReports(
    reportSettings.getString("readings", null), reportSettings.getString("attempt", null)
)

internal fun Context.savedReport(compact: Boolean = false) = reports().text(compact)

internal fun Context.clearReport() {
    if (activeReport.value == null) reportSettings.edit().clear().apply()
}

// Main thread only. Decoded values and emissions codes stay local. No adapter text or identifiers.
internal class PhoneReport(private val context: Context, automatic: Boolean) {
    private val summary = SessionReport()
    private val run = context.reportSettings.getLong("run", 0L) + 1
    private val previousTiming = context.reportSettings.getString("timing", null)
    private val header = "s4tellite ${BuildConfig.VERSION_NAME} · MMI · UNVERIFIED · Run $run\n" +
        (if (automatic) "Auto-connect" else "Manual connect") + " · "
    private var lastSaveMs: Long? = null
    private var lastRefreshMs: Long? = null
    private var lastStop = context.reportSettings.getLong("lastStop", 0L)

    init {
        context.reportSettings.edit().putLong("run", run).apply()
        activeReport.value = this
    }

    fun snapshot() = summary.phoneSnapshot(run, lastRefreshMs ?: 0L)

    fun text() = header + summary.text() +
        (if (lastStop > 0) "\nLast manual Stop · run $lastStop" else "") +
        (if (summary.hasReadings && previousTiming != null) "\n\nPrevious run with readings · timing only\n$previousTiming" else "")

    fun pause(nowMs: Long) = summary.pause(nowMs)

    fun resume(nowMs: Long) = summary.resume(nowMs)

    fun recordFrame(panel: Panel, frame: PanelFrame, layout: StripSpace, nowMs: Long) =
        summary.recordFrame(panel, frame, layout, nowMs)

    fun record(event: LiveEvent, nowMs: Long) {
        val firstSweep = event is LiveEvent.Sample && !summary.hasReadings
        summary.record(event, nowMs)
        val finished = event is LiveEvent.Stopped
        val data = event is LiveEvent.Sample || event is LiveEvent.Reading || event is LiveEvent.Misfire
        val checkpoint = finished || event is LiveEvent.Retry || firstSweep || event is LiveEvent.Faults ||
            (data && summary.hasReadings && nowMs - (lastSaveMs ?: 0) >= 30_000L)
        // Keep counting replies when the phone is asleep, without building any phone UI.
        if (data && !checkpoint && nowMs - (lastRefreshMs ?: -1000L) < 1000L) return
        if (event is LiveEvent.Stopped && event.reason == "Stopped by user") lastStop = run
        lastRefreshMs = nowMs
        if (checkpoint) {
            val report = text()
            val saved = context.reports().store(
                if (finished) report else "Unfinished snapshot\n$report", summary.hasReadings
            )
            val editor = context.reportSettings.edit().putString("readings", saved.withReadings)
                .putLong("lastStop", lastStop)
                .putString("attempt", saved.laterAttempt)
            if (summary.hasReadings) {
                editor.putString("timing", summary.timingSummary(run))
                editor.putString(SNAPSHOT, snapshot().encode())
            }
            editor.apply()
            lastSaveMs = nowMs
        }
        activeReport.value = if (finished) null else this
    }
}
