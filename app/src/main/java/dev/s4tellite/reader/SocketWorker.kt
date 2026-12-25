package dev.s4tellite.reader

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal interface Link : Closeable {
    fun connect()
    val input: InputStream
    val output: OutputStream
}

// Each session owns one socket at a time. Closing it interrupts blocking Bluetooth reads.
internal class SocketWorker {
    private val timer = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    @Volatile var cancelled = false
        private set
    @Volatile var current: Link? = null

    fun cancel() {
        cancelled = true
        current?.abort()
    }

    private fun Link.abort() {
        try { close() } catch (_: IOException) { /* Already disconnected. */ }
    }

    fun <T> bounded(link: Link, ms: Long, block: () -> T): T {
        if (cancelled) throw InterruptedException()
        val finished = AtomicBoolean()
        val timeout = timer.schedule({
            if (finished.compareAndSet(false, true)) link.abort()
        }, ms, TimeUnit.MILLISECONDS)
        try {
            val result = block()
            if (!finished.compareAndSet(false, true)) throw IOException()
            if (cancelled) throw InterruptedException()
            return result
        } finally {
            timeout.cancel(false)
        }
    }

    fun shutdown() { timer.shutdownNow() }
}
