package org.qinyan.rimoat.hardware.usb

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import org.qinyan.rimoat.hardware.UsbSessionAccess
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class UsbDeviceKey(
    val deviceName: String,
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int
) {
    companion object {
        fun from(device: UsbDevice): UsbDeviceKey = UsbDeviceKey(
            deviceName = device.deviceName,
            deviceId = device.deviceId,
            vendorId = device.vendorId,
            productId = device.productId
        )
    }
}

internal interface ManagedUsbSession {
    val deviceKey: UsbDeviceKey
    fun closeQuietly()
}

internal open class BaseManagedUsbSession(
    override val deviceKey: UsbDeviceKey,
    val connection: UsbDeviceConnection,
    val claimedInterface: UsbInterface
) : ManagedUsbSession {
    private val closed = AtomicBoolean(false)

    override fun closeQuietly() {
        if (!closed.compareAndSet(false, true)) return
        try {
            connection.releaseInterface(claimedInterface)
        } catch (_: Throwable) {
        } finally {
            try {
                connection.close()
            } catch (_: Throwable) {
            }
        }
    }
}

internal interface IdleTimerScheduler {
    fun schedule(delayMs: Long, action: () -> Unit): () -> Unit
}

internal object SharedDaemonIdleScheduler : IdleTimerScheduler {
    private val executor = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "rimoat-usb-keepalive").apply { isDaemon = true }
    }.apply {
        removeOnCancelPolicy = true
    }

    override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
        val future = executor.schedule(action, delayMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        return { future.cancel(false) }
    }
}

/**
 * Thread-safe short-lived lease cache for USB IR transmitter sessions.
 *
 * Keeps one verified USB connection open across rapid-fire button presses (e.g. 180ms repeats),
 * releases it automatically after [idleTimeoutMs] of inactivity, and immediately closes it on
 * device detach, permission loss, I/O failure, or when USB learning requests the device.
 */
internal class UsbKeepAliveCache<S : ManagedUsbSession>(
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val nanoTime: () -> Long = System::nanoTime,
    private val scheduler: IdleTimerScheduler = SharedDaemonIdleScheduler
) {
    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS: Long = 5_000L
    }

    private val lock = Any()
    private var idleSession: S? = null
    private var idleLastUsedNanos: Long = 0L
    private var generation: Long = 0L
    private var invalidationVersion: Long = 0L
    private var lastAuthorizedKey: UsbDeviceKey? = null
    private var activeSession: S? = null
    private var invalidateActive: Boolean = false
    private var cancelTimer: (() -> Unit)? = null

    /**
     * Borrows a cached idle session matching [deviceKey] if it has not expired.
     * Any stale or mismatched cached session is closed immediately.
     */
    fun borrow(deviceKey: UsbDeviceKey): S? {
        var expiredOrMismatched: S? = null
        val reused: S? = synchronized(lock) {
            cancelTimer?.invoke()
            cancelTimer = null
            invalidateActive = false
            val candidate = idleSession
            idleSession = null
            if (candidate == null) {
                null
            } else {
                val ageNanos = nanoTime() - idleLastUsedNanos
                val expired = idleTimeoutMs <= 0L || ageNanos >= idleTimeoutMs * 1_000_000L
                if (!expired && candidate.deviceKey == deviceKey && !UsbSessionAccess.isLearningActive()) {
                    activeSession = candidate
                    candidate
                } else {
                    expiredOrMismatched = candidate
                    null
                }
            }
        }
        expiredOrMismatched?.closeQuietly()
        return reused
    }

    /** Returns a monotonic version incremented whenever invalidation occurs. */
    fun invalidationVersion(): Long = synchronized(lock) { invalidationVersion }

    /** Marks a newly opened session as currently executing a transfer. */
    fun markActive(session: S, expectedInvalidationVersion: Long? = null) {
        synchronized(lock) {
            activeSession = session
            invalidateActive = expectedInvalidationVersion != null &&
                invalidationVersion != expectedInvalidationVersion
        }
    }

    /**
     * Completes a transfer on [session]. When [keepAlive] is true and no invalidation or
     * learning session intervened, stores [session] as idle and arms the idle timeout;
     * otherwise closes [session] immediately.
     */
    fun release(session: S, keepAlive: Boolean) {
        var toClose: S? = null
        synchronized(lock) {
            val invalidated = activeSession === session && invalidateActive
            if (activeSession === session) {
                activeSession = null
                invalidateActive = false
            }
            val shouldCache = keepAlive && idleTimeoutMs > 0L && !invalidated && !UsbSessionAccess.isLearningActive()
            if (shouldCache) {
                if (idleSession != null && idleSession !== session) {
                    toClose = idleSession
                }
                idleSession = session
                idleLastUsedNanos = nanoTime()
                val token = ++generation
                cancelTimer?.invoke()
                cancelTimer = scheduler.schedule(idleTimeoutMs) { evictIfGenerationMatches(token) }
            } else {
                toClose = session
            }
        }
        toClose?.closeQuietly()
    }

    /**
     * Immediately closes any matching idle session, and flags an in-flight active session
     * so it closes as soon as the current transfer finishes without racing active I/O.
     */
    fun invalidate(deviceName: String? = null) {
        val toClose: S? = synchronized(lock) {
            invalidationVersion++
            if (deviceName == null) {
                lastAuthorizedKey = null
            }
            val active = activeSession
            if (active != null && (deviceName == null || active.deviceKey.deviceName == deviceName)) {
                invalidateActive = true
            }
            val idle = idleSession
            if (idle != null && (deviceName == null || idle.deviceKey.deviceName == deviceName)) {
                idleSession = null
                generation++
                cancelTimer?.invoke()
                cancelTimer = null
                idle
            } else {
                null
            }
        }
        toClose?.closeQuietly()
    }

    /** Invalidates the cached session unless [currentDeviceKey] still matches it. */
    fun invalidateIfDeviceChanged(currentDeviceKey: UsbDeviceKey?) {
        val toClose: S? = synchronized(lock) {
            if (currentDeviceKey != lastAuthorizedKey) {
                lastAuthorizedKey = currentDeviceKey
                invalidationVersion++
            }
            val active = activeSession
            if (active != null && active.deviceKey != currentDeviceKey) {
                invalidateActive = true
            }
            val idle = idleSession
            if (idle != null && idle.deviceKey != currentDeviceKey) {
                idleSession = null
                generation++
                cancelTimer?.invoke()
                cancelTimer = null
                idle
            } else {
                null
            }
        }
        toClose?.closeQuietly()
    }

    fun hasCachedSession(): Boolean = synchronized(lock) { idleSession != null }

    private fun evictIfGenerationMatches(expectedGeneration: Long) {
        val toClose: S? = synchronized(lock) {
            if (generation == expectedGeneration && idleSession != null) {
                val expired = idleSession
                idleSession = null
                cancelTimer = null
                expired
            } else {
                null
            }
        }
        toClose?.closeQuietly()
    }
}
