package org.qinyan.rimoat.i18n

import androidx.annotation.VisibleForTesting

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

/** A per-display formatter: application locale, system clock preference, and explicit local zone. */
fun localizedDateTimeFormatter(
    context: Context,
    includeDate: Boolean,
    use24HourClock: Boolean = DateFormat.is24HourFormat(context),
    timeZone: TimeZone = TimeZone.getDefault()
): java.text.DateFormat {
    val locales = context.resources.configuration.locales
    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
    val skeleton = (if (includeDate) "yMMMd" else "") + if (use24HourClock) "Hm" else "hm"
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).apply {
        this.timeZone = timeZone
    }
}

/** Returning from system settings must also refresh the clock preference and time zone. */
@Composable
fun rememberLocalizedDateTimeFormatter(includeDate: Boolean): java.text.DateFormat {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumeGeneration by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeGeneration++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return remember(context, configuration, includeDate, resumeGeneration) {
        localizedDateTimeFormatter(context, includeDate)
    }
}

/** Relative calendar day bucket comparing a timer instant against the current wall clock. */
enum class TimerCalendarDay { TODAY, TOMORROW, YESTERDAY, OTHER_DATE }

fun timerCalendarDay(nowEpochMs: Long, targetEpochMs: Long, timeZone: TimeZone): TimerCalendarDay {
    fun sameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.ERA) == b.get(Calendar.ERA) &&
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    val today = GregorianCalendar(timeZone).apply { timeInMillis = nowEpochMs }
    val target = GregorianCalendar(timeZone).apply { timeInMillis = targetEpochMs }
    if (sameDay(today, target)) return TimerCalendarDay.TODAY

    val tomorrow = (today.clone() as GregorianCalendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
    if (sameDay(tomorrow, target)) return TimerCalendarDay.TOMORROW

    val yesterday = (today.clone() as GregorianCalendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    if (sameDay(yesterday, target)) return TimerCalendarDay.YESTERDAY

    return TimerCalendarDay.OTHER_DATE
}

@VisibleForTesting
fun timerTargetDayResource(now: Long, minutes: Int, timeZone: TimeZone): Int {
    val today = GregorianCalendar(timeZone).apply { timeInMillis = now }
    val end = GregorianCalendar(timeZone).apply { timeInMillis = now + minutes.toLong() * 60_000L }
    val sameDay = today.get(Calendar.ERA) == end.get(Calendar.ERA) &&
        today.get(Calendar.YEAR) == end.get(Calendar.YEAR) &&
        today.get(Calendar.DAY_OF_YEAR) == end.get(Calendar.DAY_OF_YEAR)
    return if (sameDay) R.string.control_today_time else R.string.control_tomorrow_time
}

/**
 * Formats an absolute [targetEpochMs] relative to [nowEpochMs] using the current application locale,
 * clock format, and display [TimeZone]. Reusable across Compose panels, sheets, and Glance widgets.
 */
fun localizedTimerEpochLabel(
    context: Context,
    nowEpochMs: Long,
    targetEpochMs: Long,
    timeFormatter: java.text.DateFormat = localizedDateTimeFormatter(context, includeDate = false),
    dateTimeFormatter: java.text.DateFormat = localizedDateTimeFormatter(
        context = context,
        includeDate = true,
        use24HourClock = DateFormat.is24HourFormat(context),
        timeZone = timeFormatter.timeZone
    )
): String = when (timerCalendarDay(nowEpochMs, targetEpochMs, timeFormatter.timeZone)) {
    TimerCalendarDay.TODAY -> context.getString(
        R.string.control_today_time,
        timeFormatter.format(Date(targetEpochMs))
    )
    TimerCalendarDay.TOMORROW -> context.getString(
        R.string.control_tomorrow_time,
        timeFormatter.format(Date(targetEpochMs))
    )
    TimerCalendarDay.YESTERDAY -> context.getString(
        R.string.ac_timer_yesterday_time,
        timeFormatter.format(Date(targetEpochMs))
    )
    TimerCalendarDay.OTHER_DATE -> dateTimeFormatter.format(Date(targetEpochMs))
}

fun localizedTimerEpochLabel(
    context: Context,
    nowEpochMs: Long,
    targetEpochMs: Long,
    use24HourClock: Boolean,
    timeZone: TimeZone
): String = localizedTimerEpochLabel(
    context = context,
    nowEpochMs = nowEpochMs,
    targetEpochMs = targetEpochMs,
    timeFormatter = localizedDateTimeFormatter(
        context = context,
        includeDate = false,
        use24HourClock = use24HourClock,
        timeZone = timeZone
    ),
    dateTimeFormatter = localizedDateTimeFormatter(
        context = context,
        includeDate = true,
        use24HourClock = use24HourClock,
        timeZone = timeZone
    )
)

fun localizedTimerTargetLabel(
    context: Context,
    now: Long,
    minutes: Int,
    formatter: java.text.DateFormat = localizedDateTimeFormatter(context, includeDate = false),
    dateTimeFormatter: java.text.DateFormat = localizedDateTimeFormatter(
        context = context,
        includeDate = true,
        use24HourClock = DateFormat.is24HourFormat(context),
        timeZone = formatter.timeZone
    )
): String = localizedTimerEpochLabel(
    context = context,
    nowEpochMs = now,
    targetEpochMs = now + minutes.toLong() * 60_000L,
    timeFormatter = formatter,
    dateTimeFormatter = dateTimeFormatter
)
