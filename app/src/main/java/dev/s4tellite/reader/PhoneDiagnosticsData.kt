package dev.s4tellite.reader

import dev.s4tellite.reader.Channel.*
import dev.s4tellite.reader.MeasurementSummary.Stats

// Keep coverage and measurements on the latest socket. Timing and retries describe this run.
internal data class PhoneSnapshot(
    val run: Long,
    val seconds: Long,
    val firstMs: Long?,
    val retries: Int,
    val finished: Boolean,
    val checks: Map<Channel, String>,
    val codes: List<String>,
    val samples: Map<String, Stats>
) {
    val decoded get() = checks.count { it.value == "OK" }
    val faultResult get() = when {
        codes.all { it == "—" } -> "Not scanned"
        codes.all { it == "None reported" } -> "None reported"
        else -> "View results"
    }

    fun last(channel: Channel) = samples[channel.name]?.let { reportValue(channel, it.last) } ?: "—"
    val pressure get() = samples["boost"]
    val peakBoost get() = pressure?.max?.takeIf { it >= HALF_BAR_DIGIT }
}

internal val sensorGroups = linkedMapOf(
    "Temperatures" to listOf(OIL, COOLANT, TCU_COOLANT, COOLANT_1, COOLANT_2, ATF, INTAKE, COOLER_1, COOLER_2, AMBIENT),
    "Engine & gearbox" to listOf(RPM, GEAR_INDEX, MODULE_MV),
    "Pressure" to listOf(BARO_KPA, PRESSURE_A, PRESSURE_B, INLET_A),
    "Ignition" to listOf(ADVANCE) + PollGroup.KNOCK.channels,
    "Fuel & mixture" to listOf(RAIL, SHORT_B1, LONG_B1, SHORT_B2, LONG_B2, RATIO_1, RATIO_5, RATIO_TARGET),
    "Emissions" to listOf(MIL, CAT_B1, CAT_B2)
)
