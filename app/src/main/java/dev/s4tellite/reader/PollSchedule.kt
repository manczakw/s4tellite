package dev.s4tellite.reader

// One standard request or a set of physical reads sharing header changes.
internal enum class PollGroup(val query: Query?, vararg val channels: Channel) {
    COOLANT(Query.COOLANT, Channel.COOLANT, Channel.TCU_COOLANT),
    SENSORS(Query.COOLANT_SENSORS, Channel.COOLANT_1, Channel.COOLANT_2),
    INTAKE(Query.INTAKE_SENSORS, Channel.INTAKE),
    COOLERS(Query.CHARGE_COOLER, Channel.COOLER_1, Channel.COOLER_2),
    OUTSIDE(Query.OUTSIDE, Channel.AMBIENT),
    VOLTAGE(Query.VOLTAGE, Channel.MODULE_MV),
    RPM(Query.RPM, Channel.RPM),
    BARO(Query.BAROMETER, Channel.BARO_KPA),
    BOOST(Query.BOOST_CONTROL, Channel.PRESSURE_A, Channel.PRESSURE_B),
    KNOCK(null, Channel.KNOCK_1, Channel.KNOCK_2, Channel.KNOCK_3, Channel.KNOCK_4, Channel.KNOCK_5, Channel.KNOCK_6),
    ADVANCE(Query.IGNITION_ADVANCE, Channel.ADVANCE),
    RAIL(Query.RAIL_GAUGE, Channel.RAIL),
    SHORT_B1(Query.TRIM_SHORT_B1, Channel.SHORT_B1),
    LONG_B1(Query.TRIM_LONG_B1, Channel.LONG_B1),
    SHORT_B2(Query.TRIM_SHORT_B2, Channel.SHORT_B2),
    LONG_B2(Query.TRIM_LONG_B2, Channel.LONG_B2),
    MIL(Query.MIL_STATUS, Channel.MIL),
    CAT_B1(Query.CAT_B1, Channel.CAT_B1),
    CAT_B2(Query.CAT_B2, Channel.CAT_B2),
    INLET(Query.COMPRESSOR_INLET, Channel.INLET_A),
    RATIO_1(Query.O2_1_CURRENT_RATIO, Channel.RATIO_1),
    RATIO_5(Query.O2_5_CURRENT_RATIO, Channel.RATIO_5),
    RATIO_TARGET(Query.TARGET_RATIO, Channel.RATIO_TARGET),
    THERMAL(null, Channel.OIL, Channel.ATF),
    GEAR(null, Channel.GEAR_INDEX);

    // Scheduling targets in milliseconds. One slow reply can delay any of these.
    fun interval(panel: Panel) = when (this) {
        // Keep a low-rate sample for the phone mirror. Gear can share every fifth ATF read.
        RPM -> if (panel == Panel.TRACK) 100L else 5_500L
        GEAR -> if (panel == Panel.TRACK) 500L else 5_500L
        BARO -> 12_000L
        BOOST -> if (panel == Panel.TRACK) 250L else 1_000L
        KNOCK -> 2_000L
        ADVANCE, RAIL, RATIO_1, RATIO_5, RATIO_TARGET -> 1_000L
        SHORT_B1, LONG_B1, SHORT_B2, LONG_B2, MIL, CAT_B1, CAT_B2 -> 4_000L
        THERMAL, COOLANT -> if (panel == Panel.TRACK) 1_800L else 1_100L
        COOLERS -> when (panel) {
            Panel.SIDE, Panel.EXTERIOR, Panel.DRIVETRAIN -> 900L
            Panel.TRACK -> 1_800L
            else -> 3_000L
        }
        SENSORS, INTAKE, INLET -> 4_000L
        OUTSIDE -> 15_000L
        VOLTAGE -> if (panel == Panel.TRACK) 4_000L else 3_000L
    }
}

// One immutable selection crosses from the car UI to the socket worker.
internal class PollProfile private constructor(val panel: Panel?, val groups: Set<PollGroup>, val page: Page? = null) {
    val channels = groups.flatMapTo(mutableSetOf()) { it.channels.toList() }

    companion object {
        private val continuous = setOf(PollGroup.COOLANT, PollGroup.THERMAL, PollGroup.COOLERS,
            PollGroup.OUTSIDE, PollGroup.VOLTAGE)
        private val dashboardInputs = setOf(PollGroup.RPM, PollGroup.GEAR)
        // No hidden reads. LiveSession waits between checks until a visible profile returns.
        val paused = PollProfile(null, emptySet())
        val menu = PollProfile(null, continuous)
        private val pressure = setOf(PollGroup.BARO, PollGroup.BOOST)
        fun dashboard(panel: Panel) = PollProfile(panel, continuous + dashboardInputs + when (panel) {
            Panel.TRACK -> pressure
            Panel.SIDE -> pressure + PollGroup.KNOCK
            else -> emptySet()
        })

        // A null page is the original eight-gauge grid. Only request the extra PIDs it displays.
        fun diagnostics(page: Page?) = PollProfile(null, continuous + when (page) {
            null -> setOf(PollGroup.SENSORS, PollGroup.INTAKE)
            Page.ENGINE -> setOf(PollGroup.SENSORS)
            Page.OVERVIEW, Page.HOME, Page.GEARBOX -> setOf(PollGroup.INTAKE)
            Page.COOLERS -> pressure + PollGroup.INTAKE + PollGroup.INLET
            Page.FUEL -> setOf(PollGroup.ADVANCE, PollGroup.RAIL, PollGroup.SHORT_B1, PollGroup.LONG_B1,
                PollGroup.SHORT_B2, PollGroup.LONG_B2, PollGroup.MIL,
                PollGroup.RATIO_1, PollGroup.RATIO_5, PollGroup.RATIO_TARGET)
            Page.FAULTS -> setOf(PollGroup.MIL, PollGroup.CAT_B1, PollGroup.CAT_B2)
            Page.STATUS -> emptySet()
        }, page = page)
    }
}

internal class PollSchedule {
    private val lastStart = mutableMapOf<PollGroup, Long>()
    private var lastWasRpm = false

    fun retain(groups: Set<PollGroup>) {
        lastStart.keys.retainAll(groups)
    }

    fun started(groups: Set<PollGroup>, now: Long) {
        lastWasRpm = PollGroup.RPM in groups
        for (group in groups) lastStart[group] = now
    }

    // Fill the dashboard first. Thereafter use earliest deadlines so slower channels
    // still get a turn on busy adapters. Recompute deadlines when the dial changes panels.
    fun next(enabled: Set<PollGroup>, panel: Panel, now: Long): Set<PollGroup> {
        fun due(group: PollGroup) = lastStart[group]?.plus(group.interval(panel)) ?: Long.MIN_VALUE
        val first = startup.getValue(panel)
        val next = first.filter { it in enabled }.minBy { due(it) }
        if (due(next) > now) return emptySet()
        // Interleave RPM during startup too. When a full RPM slot is missed allow one
        // catch-up read, but never repeatedly jump the queue on a slow adapter.
        if (panel == Panel.TRACK && !lastWasRpm && PollGroup.RPM in enabled && due(PollGroup.RPM) <= now) {
            val missed = due(PollGroup.RPM) <= now - PollGroup.RPM.interval(panel)
            val pressureLate = PollGroup.BOOST in lastStart &&
                due(PollGroup.BOOST) <= now - 2 * PollGroup.BOOST.interval(panel)
            if (due(next) > now - 200 || (missed && !pressureLate)) return setOf(PollGroup.RPM)
        }
        if (next.query != null || next == PollGroup.KNOCK) return setOf(next)
        // Share three header switches when the other physical group is nearly due.
        return enabled.filterTo(mutableSetOf()) {
            (it == PollGroup.GEAR || it == PollGroup.THERMAL) && due(it) <= now + 150
        }
    }

    // Unseen groups tie on their first deadline. Only enabled groups can win.
    private val startup = Panel.entries.associateWith { panel ->
        val visible = when (panel) {
            Panel.EXTERIOR, Panel.DRIVETRAIN ->
                listOf(PollGroup.THERMAL, PollGroup.COOLERS, PollGroup.VOLTAGE, PollGroup.OUTSIDE)
            Panel.SIDE -> listOf(PollGroup.COOLERS, PollGroup.COOLANT, PollGroup.BARO, PollGroup.BOOST, PollGroup.KNOCK)
            Panel.WARM -> listOf(PollGroup.THERMAL, PollGroup.COOLERS, PollGroup.OUTSIDE)
            Panel.TRACK -> listOf(PollGroup.RPM, PollGroup.GEAR, PollGroup.BARO, PollGroup.BOOST, PollGroup.COOLERS)
        }
        (visible + PollGroup.entries).distinct()
    }
}
