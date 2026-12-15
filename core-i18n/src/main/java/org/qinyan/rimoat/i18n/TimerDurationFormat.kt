package org.qinyan.rimoat.i18n

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import androidx.annotation.StringRes
import java.util.Locale
import org.qinyan.rimoat.data.AcTimerDirection
import org.qinyan.rimoat.data.AcTimerRecordState

fun localizedTimerDurationLabel(minutes: Int, context: Context? = null): String {
    val resolved = context ?: AppStrings.resourceContextOrNull()
    if (minutes == 0) return resolved?.getString(R.string.control_disable_timer)
        ?: AppStrings.get(R.string.control_disable_timer)
    val locale = resolved?.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0)
        ?: Locale.getDefault()
    val hours = minutes / 60
    val remainder = minutes % 60
    val measures = buildList {
        if (hours > 0) add(Measure(hours, MeasureUnit.HOUR))
        if (remainder > 0) add(Measure(remainder, MeasureUnit.MINUTE))
    }
    return runCatching {
        MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT)
            .formatMeasures(*measures.toTypedArray())
    }.getOrElse {
        fun quantity(id: Int, value: Int) = resolved?.resources?.getQuantityString(id, value, value)
            ?: AppStrings.quantity(id, value, value)
        when {
            hours == 0 -> quantity(R.plurals.control_minutes, remainder)
            remainder == 0 -> quantity(R.plurals.control_hours, hours)
            else -> "${quantity(R.plurals.control_hours, hours)} ${quantity(R.plurals.control_minutes, remainder)}"
        }
    }
}

/** Shared localized presentation of an evaluated [AcTimerRecordState] for Compose UI and widgets. */
data class LocalizedAcTimerSummary(
    val compactLabel: String,
    val statusLine: String,
    val detailLine: String? = null,
    val cautionLine: String? = null,
    val accessibleState: String = statusLine
)

fun localizedAcTimerSummary(
    state: AcTimerRecordState,
    nowEpochMs: Long,
    context: Context? = null,
    timeFormatter: java.text.DateFormat? = null,
    dateTimeFormatter: java.text.DateFormat? = null
): LocalizedAcTimerSummary? {
    val resolved = context ?: AppStrings.resourceContextOrNull()
    fun text(@StringRes id: Int, vararg args: Any): String =
        resolved?.getString(id, *args) ?: AppStrings.get(id, *args)

    fun formatEpoch(targetEpochMs: Long): String? {
        val ctx = resolved ?: return null
        val tf = timeFormatter ?: localizedDateTimeFormatter(ctx, includeDate = false)
        val dtf = dateTimeFormatter ?: localizedDateTimeFormatter(
            context = ctx,
            includeDate = true,
            use24HourClock = DateFormat.is24HourFormat(ctx),
            timeZone = tf.timeZone
        )
        return localizedTimerEpochLabel(ctx, nowEpochMs, targetEpochMs, tf, dtf)
    }

    return when (state) {
        AcTimerRecordState.None -> null
        is AcTimerRecordState.ActiveWithEta -> {
            val duration = localizedTimerDurationLabel(state.durationMinutes, resolved)
            val eta = formatEpoch(state.estimatedTriggerEpochMs)
            val sentAt = formatEpoch(state.sentAtEpochMs)
            val statusLine = if (eta != null) {
                text(
                    if (state.direction == AcTimerDirection.TURN_OFF) R.string.ac_timer_record_expected_off
                    else R.string.ac_timer_record_expected_on,
                    eta
                )
            } else {
                text(
                    if (state.direction == AcTimerDirection.TURN_OFF) R.string.ac_timer_record_unknown_time_off
                    else R.string.ac_timer_record_unknown_time_on,
                    duration
                )
            }
            val detailLine = sentAt?.let { text(R.string.ac_timer_record_sent_meta, it, duration) }
            val accessibleState = if (eta != null) {
                text(
                    if (state.direction == AcTimerDirection.TURN_OFF) R.string.ac_timer_button_state_active_off
                    else R.string.ac_timer_button_state_active_on,
                    duration,
                    eta
                )
            } else {
                duration
            }
            LocalizedAcTimerSummary(
                compactLabel = duration,
                statusLine = statusLine,
                detailLine = detailLine,
                accessibleState = accessibleState
            )
        }
        is AcTimerRecordState.PastEstimatedTime -> {
            val duration = localizedTimerDurationLabel(state.durationMinutes, resolved)
            val eta = formatEpoch(state.estimatedTriggerEpochMs)
            val sentAt = formatEpoch(state.sentAtEpochMs)
            val statusLine = if (eta != null) {
                text(
                    if (state.direction == AcTimerDirection.TURN_OFF) R.string.ac_timer_record_past_off
                    else R.string.ac_timer_record_past_on,
                    eta
                )
            } else {
                text(R.string.ac_timer_section_past)
            }
            val detailLine = sentAt?.let { text(R.string.ac_timer_record_sent_meta, it, duration) }
            val cautionLine = text(
                if (state.direction == AcTimerDirection.TURN_OFF) R.string.ac_timer_record_past_off_note
                else R.string.ac_timer_record_past_on_note
            )
            LocalizedAcTimerSummary(
                compactLabel = text(R.string.ac_timer_status_past_short),
                statusLine = statusLine,
                detailLine = detailLine,
                cautionLine = cautionLine,
                accessibleState = statusLine
            )
        }
        is AcTimerRecordState.ActiveUnknownTimestamp -> {
            val duration = localizedTimerDurationLabel(state.durationMinutes, resolved)
            val statusLine = text(
                if (state.direction == AcTimerDirection.TURN_OFF) R.string.ac_timer_record_unknown_time_off
                else R.string.ac_timer_record_unknown_time_on,
                duration
            )
            LocalizedAcTimerSummary(
                compactLabel = duration,
                statusLine = statusLine,
                detailLine = text(R.string.ac_timer_record_unknown_time_note),
                accessibleState = duration
            )
        }
        is AcTimerRecordState.Uncertain -> {
            val statusLine = text(
                when (state.lastKnownDirection) {
                    AcTimerDirection.TURN_OFF -> R.string.ac_timer_record_uncertain_off
                    AcTimerDirection.TURN_ON -> R.string.ac_timer_record_uncertain_on
                    null -> R.string.ac_timer_record_uncertain_generic
                }
            )
            LocalizedAcTimerSummary(
                compactLabel = text(R.string.ac_timer_status_uncertain_short),
                statusLine = statusLine,
                detailLine = text(R.string.ac_timer_record_uncertain_hint),
                accessibleState = statusLine
            )
        }
    }
}
