package dev.s4tellite.reader

import java.security.MessageDigest
import java.util.Locale

// Fixed ELM addressing and default-session UDS reads only.
// Measurement definitions adapted from OBDb/Audi-S4 and OBDb/Audi-A7 (CC BY-SA 4.0).
internal enum class AudiCommand(override val wire: String, val label: String, val size: Int = 0) : ElmCommand {
    ENGINE("ATSH7E0", "Engine"), GEARBOX("ATSH7E1", "Gearbox"), FUNCTIONAL("ATSH7DF", "Restore OBD"),
    PART("22F187", "Part number"), REVISION("22F189", "Software revision"),
    OIL("2220A1", "Calculated oil", 1), GENERATOR("221024", "Alternator load", 1),
    TORQUE("22155A", "Engine torque", 2), POWER("22F442", "Module supply", 2),
    UPTIME("22F41F", "Engine runtime", 2),
    KNOCK_1("2213F2", "Knock correction C1", 1), KNOCK_2("2213F3", "Knock correction C2", 1),
    KNOCK_3("2213F4", "Knock correction C3", 1), KNOCK_4("2213F5", "Knock correction C4", 1),
    KNOCK_5("2213F6", "Knock correction C5", 1), KNOCK_6("2213F7", "Knock correction C6", 1),
    ATF("222104", "ATF candidate", 1), GEAR("22210F", "Gear index", 1);

    fun decode(data: List<Int>): String {
        if (size == 0 || data.size != size || data.any { it !in 0..255 }) throw ObdFailure(Failure.FORMAT)
        val n = data.fold(0) { word, byte -> word * 256 + byte }
        return when (this) {
            ATF, OIL -> "${n - 40} °C"
            GENERATOR -> "${n * 50} W"
            TORQUE -> "%.3f Nm".format(Locale.ROOT, n.toShort() / 32.0)
            POWER -> "%.3f V".format(Locale.ROOT, n / 1000.0)
            UPTIME -> "$n s"
            in knockCommands -> "%.3f °".format(Locale.ROOT, (n - 128) * 0.375)
            GEAR -> (n - 2).toString()
            else -> throw ObdFailure(Failure.FORMAT)
        }
    }
}

// Six-cylinder 2014 A7 candidates for Charge & timing only.
internal val knockCommands = listOf(
    AudiCommand.KNOCK_1, AudiCommand.KNOCK_2, AudiCommand.KNOCK_3,
    AudiCommand.KNOCK_4, AudiCommand.KNOCK_5, AudiCommand.KNOCK_6
)

// Compare part:version locally. Fingerprints avoid publishing the raw scan fields.
// These are reproducible model identifiers, not credentials or authentication.
internal fun versionFingerprint(part: List<Int>, version: List<Int>): String {
    fun ascii(data: List<Int>): String {
        val content = data.dropLastWhile { it == 0 || it == 32 }
        if (content.any { it !in 32..126 }) throw ObdFailure(Failure.FORMAT)
        return content.map { it.toChar() }.joinToString("")
    }
    val number = ascii(part).replace(" ", "")
    val revision = ascii(version)
    if (!number.matches(Regex("[A-Z0-9]{10}")) || !revision.matches(Regex("[0-9]{4}"))) {
        throw ObdFailure(Failure.FORMAT)
    }
    return MessageDigest.getInstance("SHA-256").digest("$number:$revision".toByteArray(Charsets.US_ASCII))
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal data class AudiTarget(
    val header: AudiCommand, val response: String, val expected: String, val readings: List<AudiCommand>
)

internal val s4Targets = listOf(
    AudiTarget(AudiCommand.ENGINE, "7E8",
        "5f38e5373e756d675c91ca7dad867929c2e9a1aa18cd958fc49e6aaccc33a3ea",
        listOf(AudiCommand.OIL, AudiCommand.POWER, AudiCommand.UPTIME, AudiCommand.GENERATOR, AudiCommand.TORQUE)),
    AudiTarget(AudiCommand.GEARBOX, "7E9",
        "3b2b904a1e15dad782a1198f751b8454cbdb819da5c16b8fc7341a6d9fbc67c0",
        listOf(AudiCommand.ATF, AudiCommand.GEAR))
)
