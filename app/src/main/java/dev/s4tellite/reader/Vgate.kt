package dev.s4tellite.reader

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import java.util.UUID

internal fun pairedVgate(context: Context): BluetoothDevice {
    if (context.checkSelfPermission(BLUETOOTH_CONNECT) != PERMISSION_GRANTED) throw SecurityException()
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    check(adapter?.isEnabled == true)
    return checkNotNull(adapter.bondedDevices.singleOrNull { it.name.equals("Android-Vlink", true) })
}

@SuppressLint("MissingPermission") // pairedVgate enforces CONNECT. Revocation is handled by LiveSession.
internal fun openVgate(context: Context): Link {
    val device = pairedVgate(context)
    val port = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    val socket = device.createRfcommSocketToServiceRecord(port)
    return object : Link {
        override fun connect() = socket.connect()
        override val input get() = socket.inputStream
        override val output get() = socket.outputStream
        override fun close() = socket.close()
    }
}
