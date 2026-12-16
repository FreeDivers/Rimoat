package org.qinyan.rimoat.hardware

import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** Holder of an idle USB transmit session that must yield before learning or on detach. */
@androidx.annotation.VisibleForTesting
interface UsbKeepAliveHolder {
    fun releaseKeepAlive(deviceName: String? = null)
}

/** Learning and transmission must never claim the same dongle simultaneously. */
@androidx.annotation.VisibleForTesting
object UsbSessionAccess {
    val mutex = Mutex()
    class LearningSession {
        val released = CompletableDeferred<Unit>()
        @Volatile var cancelling = false
    }
    private val learning = AtomicReference<LearningSession?>(null)
    private val keepAliveHolders = CopyOnWriteArrayList<WeakReference<UsbKeepAliveHolder>>()

    fun registerKeepAliveHolder(holder: UsbKeepAliveHolder) {
        pruneClearedHolders()
        if (keepAliveHolders.none { it.get() === holder }) {
            keepAliveHolders.add(WeakReference(holder))
        }
    }

    fun releaseTransmitSessions(deviceName: String? = null) {
        for (ref in keepAliveHolders) {
            val holder = ref.get()
            if (holder == null) {
                keepAliveHolders.remove(ref)
                continue
            }
            try {
                holder.releaseKeepAlive(deviceName)
            } catch (_: Throwable) {
            }
        }
    }

    private fun pruneClearedHolders() {
        for (ref in keepAliveHolders) {
            if (ref.get() == null) keepAliveHolders.remove(ref)
        }
    }

    fun isLearningActive(): Boolean = learning.get() != null
    fun beginLearning(): LearningSession = LearningSession().also { learning.set(it) }
    fun cancelLearning(session: LearningSession) { session.cancelling = true }
    fun finishLearning(session: LearningSession) {
        learning.compareAndSet(session, null)
        session.released.complete(Unit)
    }
    suspend fun awaitCancelledLearning() {
        val session = learning.get() ?: return
        if (session.cancelling) withTimeoutOrNull(2_000) { session.released.await() }
    }
}
