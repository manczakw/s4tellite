package dev.s4tellite.reader

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock

internal class MountDialog(private val activity: Activity, private val onSave: (MountAxes?) -> Unit) {
    private var dialog: AlertDialog? = null

    fun dismiss() {
        dialog?.dismiss()
    }

    fun show() {
        if (dialog?.isShowing == true) return
        val manager = activity.getSystemService(SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val capture = MountCapture(SystemClock.elapsedRealtimeNanos())
        val listener = object : SensorEventListener {
            private val matrix = FloatArray(9)

            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.size < 3 || event.timestamp > SystemClock.elapsedRealtimeNanos()) return
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                capture.sample(event.timestamp, matrix)
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        val window = AlertDialog.Builder(activity)
            .setTitle("Phone holder")
            .setMessage("Hold still")
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Use auto") { _, _ -> onSave(null) }
            .setPositiveButton("Set forward", null)
            .show()
        dialog = window
        val button = window.getButton(DialogInterface.BUTTON_POSITIVE)
        button.isEnabled = false
        if (sensor == null || !manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)) {
            window.setMessage("The game rotation sensor is unavailable. Use auto or cancel to keep your current setup.")
            button.visibility = android.view.View.GONE
            return
        }

        var previous = ""
        fun update() {
            val ready = capture.ready(SystemClock.elapsedRealtimeNanos())
            val prompt = when {
                capture.inHolderStep -> "2 of 2 · Put the phone in the holder at any angle. Save within 30 seconds."
                capture.restarted -> "Session expired. Start again while parked, face up with the top pointing forward."
                else -> "1 of 2 · While parked, lay the phone flat, screen up, with the top pointing straight ahead."
            }
            val message = prompt + if (ready) "\n\nReady" else "\n\nHold still"
            if (message == previous) return
            previous = message
            window.setMessage(message)
            button.text = if (capture.inHolderStep) "Save holder" else "Set forward"
            button.isEnabled = ready
        }
        // Check freshness even when sensor events stop. Recheck on tap before accepting either pose.
        val tick = object : Runnable {
            override fun run() {
                if (!window.isShowing) return
                update()
                button.postDelayed(this, 100L)
            }
        }
        window.setOnDismissListener {
            manager.unregisterListener(listener)
            button.removeCallbacks(tick)
            if (dialog === window) dialog = null
        }
        button.setOnClickListener {
            val axes = capture.capture(SystemClock.elapsedRealtimeNanos())
            if (axes == null) update() else {
                window.dismiss()
                onSave(axes)
            }
        }
        tick.run()
    }
}
