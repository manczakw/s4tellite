package dev.s4tellite.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import kotlin.math.roundToInt

internal data class PhoneVitals(
    val percent: Int? = null,
    val batteryC: Float? = null,
    val status: String = "—",
    val power: String = "—",
    val thermal: String = "—",
    val low: Boolean = false
) {
    // Replace the previous battery fields together. A charger can be connected while charging is paused.
    fun withBattery(level: Int, scale: Int, tenthsC: Int?, state: Int, plugged: Int, low: Boolean = false) = copy(
        percent = if (scale > 0 && level in 0..scale) (level * 100.0 / scale).roundToInt() else null,
        batteryC = tenthsC?.div(10f),
        low = low,
        status = when (state) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            else -> "—"
        },
        power = when (plugged) {
            0 -> "Unplugged"
            BatteryManager.BATTERY_PLUGGED_AC -> "AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "Dock"
            else -> "—"
        }
    )

    fun withThermal(state: Int) = copy(thermal = when (state) {
        PowerManager.THERMAL_STATUS_NONE -> "None"
        PowerManager.THERMAL_STATUS_LIGHT -> "Light"
        PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
        else -> "—"
    })
}

// Main thread only. Each visible period has its own listeners so late callbacks cannot revive old data.
internal class PhoneHealth(context: Context, private val onChange: (PhoneVitals) -> Unit) {
    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)
    private var active: Listener? = null

    fun start() {
        if (active != null) return
        val listener = Listener()
        active = listener
        // ACTION_BATTERY_CHANGED is a protected, sticky system broadcast.
        val battery = app.registerReceiver(listener, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        power?.addThermalStatusListener(listener)
        listener.begin(battery)
    }

    fun stop() {
        val listener = active ?: return
        active = null
        app.unregisterReceiver(listener)
        power?.removeThermalStatusListener(listener)
    }

    private inner class Listener : BroadcastReceiver(), PowerManager.OnThermalStatusChangedListener {
        private var current = PhoneVitals()

        fun begin(battery: Intent?) {
            current = current.withThermal(power?.currentThermalStatus ?: -1)
            if (battery != null) current = readBattery(battery)
            onChange(current)
        }

        override fun onThermalStatusChanged(status: Int) = publish(current.withThermal(status))

        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) publish(readBattery(intent))
        }

        private fun readBattery(intent: Intent): PhoneVitals {
            fun value(key: String) = intent.getIntExtra(key, -1)
            val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            return current.withBattery(
                value(BatteryManager.EXTRA_LEVEL), value(BatteryManager.EXTRA_SCALE),
                temperature.takeUnless { it == Int.MIN_VALUE },
                value(BatteryManager.EXTRA_STATUS), value(BatteryManager.EXTRA_PLUGGED),
                intent.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)
            )
        }

        private fun publish(next: PhoneVitals) {
            if (active !== this || current == next) return
            current = next
            onChange(next)
        }
    }
}
