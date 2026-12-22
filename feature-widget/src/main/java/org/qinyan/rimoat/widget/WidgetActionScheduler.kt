package org.qinyan.rimoat.widget

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The first callback drains the queue. Only feedback bookkeeping runs under the admission lock. */
internal class WidgetActionScheduler(
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long,
    private val execute: suspend (action: WidgetAction, queued: Boolean) -> Boolean,
    private val feedback: (WidgetAction, Event) -> Boolean,
    private val refresh: suspend (widgetId: Int, touched: Set<String>, failed: Boolean) -> Unit
) {
    enum class Event { COMPLETED, BUSY, INTERRUPTED }

    private val lock = Any()
    private val queue = WidgetActionQueue()
    private var deadline: Job? = null

    suspend fun perform(request: WidgetAction) {
        currentCoroutineContext().ensureActive()
        val widgetId = request.widgetId
        val rejected = synchronized(lock) {
            when (queue.offer(request)) {
                WidgetActionQueue.Admission.START -> false
                WidgetActionQueue.Admission.WAIT -> {
                    if (queue.firstWaiting === request) watchDeadlineLocked()
                    return
                }
                WidgetActionQueue.Admission.REJECT -> {
                    if (!feedback(request, Event.BUSY)) return
                    true
                }
            }
        }
        if (rejected) {
            withContext(NonCancellable) { refresh(widgetId, emptySet(), true) }
            return
        }
        val touched = linkedSetOf<String>()
        var current = request
        var finished = false
        var failed = false
        try {
            while (true) {
                touched += current.shortcut.remoteId
                currentCoroutineContext().ensureActive()
                val success = execute(current, current !== request)
                failed = !success
                val next = synchronized(lock) {
                    if (success && !queue.rejected) feedback(current, Event.COMPLETED)
                    val waiting = queue.firstWaiting
                    if (waiting != null && expired(waiting)) {
                        queue.expire(waiting)
                        feedback(waiting, Event.INTERRUPTED)
                        failed = true
                    }
                    val next = queue.finish(current, success)
                    watchDeadlineLocked()
                    finished = next == null
                    next
                } ?: break
                current = next
            }
        } finally {
            if (!finished) synchronized(lock) {
                queue.finish(current, succeeded = false)
                watchDeadlineLocked()
                feedback(current, Event.INTERRUPTED)
                failed = true
            }
            withContext(NonCancellable) { refresh(widgetId, touched, failed) }
        }
    }

    private fun remainingMillis(action: WidgetAction) =
        WidgetActionQueue.MAX_WAIT_MS - (elapsedMillis() - action.requestedAt)

    fun expired(action: WidgetAction) = remainingMillis(action) <= 0L

    // Only the oldest waiting action needs a deadline. Never interrupt a physical transmission.
    private fun watchDeadlineLocked() {
        deadline?.cancel()
        deadline = null
        val first = queue.firstWaiting ?: return
        deadline = scope.launch {
            delay(remainingMillis(first))
            val changed = synchronized(lock) {
                queue.expire(first) && feedback(first, Event.INTERRUPTED)
            }
            if (changed) refresh(first.widgetId, emptySet(), true)
        }
    }
}
