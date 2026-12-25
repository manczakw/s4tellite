package dev.s4tellite.reader

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

// The phone and projected panel share these listeners. Never feed them into the vehicle session.
internal class MotionSensors(context: Context, private val onChange: (MotionReading) -> Unit) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var sensor: Sensor? = null
    private var gravitySensor: Sensor? = null
    private var gravity: Vec3? = null
    private var gravityTime = 0L
    private var meter = GMeter()
    private var displayed: MotionReading? = null
    private val refresh = object : Runnable {
        override fun run() {
            if (sensor == null) return
            main.postDelayed(this, 50L)
            val reading = meter.reading(SystemClock.elapsedRealtimeNanos())
            if (reading != displayed) {
                displayed = reading
                onChange(reading)
            }
        }
    }

    fun start(saved: MountAxes?) {
        if (sensor != null) return
        fun listen(type: Int): Sensor? {
            val candidate = manager?.getDefaultSensor(type) ?: return null
            return candidate.takeIf { manager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, main) }
        }
        gravitySensor = listen(Sensor.TYPE_GRAVITY)
        if (gravitySensor != null) sensor = listen(Sensor.TYPE_LINEAR_ACCELERATION)
        if (sensor == null) {
            manager?.unregisterListener(this)
            gravitySensor = null
            sensor = listen(Sensor.TYPE_ACCELEROMETER)
        }
        if (sensor == null) onChange(MotionReading(status = "Unavailable")) else align(saved)
    }

    fun align(saved: MountAxes?) {
        meter = GMeter(rawAccelerometer = gravitySensor == null, holder = saved)
        zero()
    }

    fun zero() {
        if (sensor == null) return
        meter.zero(SystemClock.elapsedRealtimeNanos())
        main.removeCallbacks(refresh)
        refresh.run()
    }

    fun stop() {
        sensor = null
        gravitySensor = null
        gravity = null
        gravityTime = 0L
        main.removeCallbacks(refresh)
        manager?.unregisterListener(this)
        displayed = null
        meter.zero(SystemClock.elapsedRealtimeNanos())
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (sensor == null || event.values.size < 3) return
        if (event.timestamp > SystemClock.elapsedRealtimeNanos()) return
        val vector = Vec3(event.values[0], event.values[1], event.values[2])
        if (event.sensor == gravitySensor && event.timestamp > gravityTime) {
            gravityTime = event.timestamp
            gravity = vector
        } else if (event.sensor == sensor) {
            if (gravitySensor != null && kotlin.math.abs(event.timestamp - gravityTime) > 250_000_000L) return
            meter.sample(event.timestamp, vector, gravity)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
