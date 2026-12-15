package org.qinyan.rimoat.widget

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.ui.graphics.vector.ImageVector
import java.util.Date
import java.util.TimeZone
import org.qinyan.rimoat.data.AcTimerDirection
import org.qinyan.rimoat.data.AcTimerRecordState
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.evaluateTimerRecord
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.TimerCalendarDay
import org.qinyan.rimoat.i18n.localizedAcTimerSummary
import org.qinyan.rimoat.i18n.localizedDateTimeFormatter
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.i18n.localizedTimerEpochLabel
import org.qinyan.rimoat.i18n.timerCalendarDay

/** Presentation of an evaluated dynamic AC timer record for Glance widgets and configuration previews. */
data class WidgetTimerPresentation(
    val recordState: AcTimerRecordState,
    val displayText: String,
    val accessibleDescription: String,
    val icon: ImageVector,
    val simulated: Boolean
)

internal fun widgetEvaluationNowMillis(snapshot: WidgetSnapshot): Long =
    snapshot.evaluatedAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis()

fun widgetAcTimerRecordState(
    profile: RemoteProfile,
    snapshot: WidgetSnapshot
): AcTimerRecordState = widgetAcSettings(profile, snapshot).evaluateTimerRecord(widgetEvaluationNowMillis(snapshot))

fun widgetAcTimerPresentation(
    profile: RemoteProfile,
    snapshot: WidgetSnapshot,
    context: Context,
    compact: Boolean,
    timeZone: TimeZone = TimeZone.getDefault(),
    use24HourClock: Boolean = DateFormat.is24HourFormat(context)
): WidgetTimerPresentation? {
    if (!profile.isWidgetDynamicAc) return null
    val nowEpochMs = widgetEvaluationNowMillis(snapshot)
    val recordState = widgetAcSettings(profile, snapshot).evaluateTimerRecord(nowEpochMs)
    if (recordState is AcTimerRecordState.None) return null
    val timeFormatter = localizedDateTimeFormatter(
        context = context,
        includeDate = false,
        use24HourClock = use24HourClock,
        timeZone = timeZone
    )
    val dateTimeFormatter = localizedDateTimeFormatter(
        context = context,
        includeDate = true,
        use24HourClock = use24HourClock,
        timeZone = timeZone
    )
    val summary = localizedAcTimerSummary(
        state = recordState,
        nowEpochMs = nowEpochMs,
        context = context,
        timeFormatter = timeFormatter,
        dateTimeFormatter = dateTimeFormatter
    ) ?: return null

    fun conciseEpoch(targetEpochMs: Long): Pair<TimerCalendarDay, String> {
        val day = timerCalendarDay(nowEpochMs, targetEpochMs, timeZone)
        val label = if (day == TimerCalendarDay.TODAY) {
            timeFormatter.format(Date(targetEpochMs))
        } else {
            localizedTimerEpochLabel(context, nowEpochMs, targetEpochMs, timeFormatter, dateTimeFormatter)
        }
        return day to label
    }

    val baseDisplayText = when (recordState) {
        AcTimerRecordState.None -> return null
        is AcTimerRecordState.ActiveWithEta -> {
            val (_, etaLabel) = conciseEpoch(recordState.estimatedTriggerEpochMs)
            context.getString(
                if (recordState.direction == AcTimerDirection.TURN_OFF) R.string.widget_timer_eta_off
                else R.string.widget_timer_eta_on,
                etaLabel
            )
        }
        is AcTimerRecordState.PastEstimatedTime -> {
            val (day, etaLabel) = conciseEpoch(recordState.estimatedTriggerEpochMs)
            if (compact || day != TimerCalendarDay.TODAY) {
                summary.compactLabel
            } else {
                context.getString(R.string.widget_timer_past_time, etaLabel)
            }
        }
        is AcTimerRecordState.ActiveUnknownTimestamp -> {
            localizedTimerDurationLabel(recordState.durationMinutes, context)
        }
        is AcTimerRecordState.Uncertain -> {
            summary.compactLabel
        }
    }

    val displayText = if (snapshot.simulated && !compact) {
        context.getString(R.string.widget_timer_simulated_label, baseDisplayText)
    } else {
        baseDisplayText
    }
    val baseAccessible = when (recordState) {
        is AcTimerRecordState.ActiveUnknownTimestamp -> summary.statusLine
        else -> summary.accessibleState
    }
    val accessibleDescription = if (snapshot.simulated) {
        context.getString(R.string.widget_timer_simulated_description, baseAccessible)
    } else {
        baseAccessible
    }
    val icon = when {
        snapshot.simulated -> Icons.Rounded.Science
        recordState is AcTimerRecordState.Uncertain -> Icons.AutoMirrored.Rounded.HelpOutline
        recordState is AcTimerRecordState.PastEstimatedTime -> Icons.Rounded.History
        else -> Icons.Rounded.Timer
    }
    return WidgetTimerPresentation(
        recordState = recordState,
        displayText = displayText,
        accessibleDescription = accessibleDescription,
        icon = icon,
        simulated = snapshot.simulated
    )
}

internal fun widgetTimerFreshnessKey(
    snapshot: WidgetSnapshot?,
    timeZone: TimeZone = TimeZone.getDefault(),
    use24HourClock: Boolean
): List<String> {
    if (snapshot == null) return emptyList()
    val nowEpochMs = widgetEvaluationNowMillis(snapshot)
    return listOf(timeZone.id, use24HourClock.toString()) + snapshot.profiles
        .filter { it.isWidgetDynamicAc }
        .map { profile ->
            val state = widgetAcSettings(profile, snapshot).evaluateTimerRecord(nowEpochMs)
            when (state) {
                AcTimerRecordState.None -> "${profile.id}:none"
                is AcTimerRecordState.Uncertain -> "${profile.id}:uncertain:${state.lastKnownDirection}"
                is AcTimerRecordState.ActiveUnknownTimestamp ->
                    "${profile.id}:unknown:${state.direction}:${state.durationMinutes}"
                is AcTimerRecordState.ActiveWithEta -> {
                    val day = timerCalendarDay(nowEpochMs, state.estimatedTriggerEpochMs, timeZone)
                    "${profile.id}:active:${state.direction}:${state.durationMinutes}:${state.estimatedTriggerEpochMs}:$day"
                }
                is AcTimerRecordState.PastEstimatedTime -> {
                    val day = timerCalendarDay(nowEpochMs, state.estimatedTriggerEpochMs, timeZone)
                    "${profile.id}:past:${state.direction}:${state.durationMinutes}:${state.estimatedTriggerEpochMs}:$day"
                }
            }
        }
}
