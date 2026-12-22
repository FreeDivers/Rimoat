package org.qinyan.rimoat.widget

import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.audio.AudioConnection

internal class WidgetAction(
    val widgetId: Int,
    val shortcut: WidgetShortcut,
    val binding: WidgetConfiguration?,
    val version: Long?,
    val route: TransmitterType,
    val audioConnection: AudioConnection?,
    val power: Boolean,
    val requestedAt: Long
) {
    fun conflictsWith(other: WidgetAction): Boolean {
        if (shortcut.remoteId != other.shortcut.remoteId) return false
        if (power && other.power) return true
        val minutes = shortcut.explicitTimerPresetMinutes() ?: return false
        return minutes == other.shortcut.explicitTimerPresetMinutes()
    }
}

/** One callback owns the drain. All operations run under the scheduler's admission lock. */
internal class WidgetActionQueue {
    enum class Admission { START, WAIT, REJECT }

    private var active: WidgetAction? = null
    private val waiting = ArrayDeque<WidgetAction>()
    val firstWaiting get() = waiting.firstOrNull()
    private var closed = false
    var rejected = false
        private set

    fun offer(action: WidgetAction): Admission {
        val running = active
        if (running == null) {
            active = action
            rejected = false
            closed = false
            return Admission.START
        }
        if (running.widgetId != action.widgetId) return Admission.REJECT
        if (closed || waiting.size >= MAX_WAITING || action.conflictsWith(running) || waiting.any(action::conflictsWith)) {
            rejected = true
            return Admission.REJECT
        }
        waiting.addLast(action)
        return Admission.WAIT
    }

    fun expire(first: WidgetAction): Boolean {
        if (firstWaiting !== first) return false
        waiting.clear()
        closed = true
        rejected = true
        return true
    }

    fun finish(action: WidgetAction, succeeded: Boolean): WidgetAction? {
        check(active === action)
        if (!succeeded) waiting.clear()
        active = waiting.removeFirstOrNull()
        return active
    }

    companion object {
        // One active command plus four quick adjustments. Older presses no longer reflect current intent.
        private const val MAX_WAITING = 4
        const val MAX_WAIT_MS = 1_500L
    }
}
