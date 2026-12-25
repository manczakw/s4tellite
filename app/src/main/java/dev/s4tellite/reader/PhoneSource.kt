package dev.s4tellite.reader

import android.content.Context
import androidx.lifecycle.LiveData

// Share one receiver between the live MMI, the phone mirror and the standalone phone test.
// The last observer releases the listeners and drops the sample, independently of Vgate.
internal class PhoneSource private constructor(app: Context) : LiveData<PhoneVitals>(PhoneVitals()) {
    companion object {
        private var shared: PhoneSource? = null
        fun get(context: Context) = shared ?: PhoneSource(context.applicationContext).also { shared = it }
    }

    val snapshot get() = checkNotNull(value)
    private val health = PhoneHealth(app) { value = it }
    override fun onActive() = health.start()
    override fun onInactive() {
        health.stop()
        value = PhoneVitals()
    }
}

internal fun PhoneVitals.applyTo(panel: Panel, car: PanelFrame): PanelFrame =
    if (panel == Panel.EXTERIOR && !car.demo) car.copy(instruments = MotionPanel(phone = this)) else car
