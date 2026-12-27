package dev.s4tellite.reader

import java.util.Locale

internal enum class Channel(val isTemperature: Boolean = true) {
    COOLANT, TCU_COOLANT, COOLANT_1, COOLANT_2, OIL, ATF, INTAKE, COOLER_1, COOLER_2, AMBIENT,
    RPM(false), MODULE_MV(false), GEAR_INDEX(false),
    BARO_KPA(false), PRESSURE_A(false), PRESSURE_B(false), // Actual pressures in 1/32 kPa
    KNOCK_1(false), KNOCK_2(false), KNOCK_3(false), KNOCK_4(false), KNOCK_5(false), KNOCK_6(false), // Signed 3/8°
    ADVANCE(false), RAIL(false), SHORT_B1(false), LONG_B1(false), SHORT_B2(false), LONG_B2(false), MIL(false),
    INLET_A(false), RATIO_1(false), RATIO_5(false), RATIO_TARGET(false),
    CAT_B1, CAT_B2 // Catalyst temperatures in tenths of a degree Celsius.
}

internal fun formatCatalyst(tenths: Int): String = "%.1f °C".format(Locale.ROOT, tenths / 10.0)
