package org.qinyan.rimoat.ui.screens

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import org.qinyan.rimoat.i18n.R

internal const val HOME_DISABLED_LEARN_TAP_WINDOW_MS = 5_000L
internal const val HOME_DISABLED_LEARN_TAP_THRESHOLD = 3

@StringRes
internal fun HomeReceiveCapability.unavailableReasonRes(): Int? = when (this) {
    is HomeReceiveCapability.Ready -> null
    HomeReceiveCapability.Checking -> R.string.home_learn_unavailable_checking
    HomeReceiveCapability.WaitingUsbPermission -> R.string.home_learn_unavailable_usb_waiting
    HomeReceiveCapability.UsbPermissionRequired -> R.string.home_learn_unavailable_usb_permission_required
    HomeReceiveCapability.UsbPermissionDenied -> R.string.home_learn_unavailable_usb_permission_denied
    HomeReceiveCapability.DemoSelected -> R.string.home_learn_unavailable_demo_mode
    HomeReceiveCapability.DemoNoHardware -> R.string.home_learn_unavailable_no_receiver
}

/**
 * Tracks repeated taps on a disabled learning entry within [windowMs] so accidental single taps
 * stay quiet while persistent taps trigger an on-demand diagnostic hint.
 */
internal class HomeDisabledLearningTapDetector(
    private val windowMs: Long = HOME_DISABLED_LEARN_TAP_WINDOW_MS,
    private val threshold: Int = HOME_DISABLED_LEARN_TAP_THRESHOLD,
    private val clockMs: () -> Long = SystemClock::uptimeMillis
) {
    private val taps = ArrayDeque<Long>()

    fun recordTap(): Boolean {
        val now = clockMs()
        while (taps.isNotEmpty() && now - taps.first() > windowMs) {
            taps.removeFirst()
        }
        taps.addLast(now)
        if (taps.size >= threshold) {
            taps.clear()
            return true
        }
        return false
    }

    fun reset() {
        taps.clear()
    }
}

internal class HomeDisabledLearningFeedback(
    val onDisabledTap: () -> Boolean,
    val onShowReasonNow: () -> Boolean
)

@Composable
internal fun rememberHomeLearningUnavailableFeedback(
    receiveCapability: HomeReceiveCapability,
    snackbarHostState: SnackbarHostState,
    active: Boolean = true
): HomeDisabledLearningFeedback {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val detector = remember { HomeDisabledLearningTapDetector() }
    val latestContext by rememberUpdatedState(context)
    val latestReceive by rememberUpdatedState(receiveCapability)
    val latestActive by rememberUpdatedState(active)
    val latestSnackbar by rememberUpdatedState(snackbarHostState)

    LaunchedEffect(receiveCapability.isLearningHardwareReady, active) {
        if (receiveCapability.isLearningHardwareReady || !active) {
            detector.reset()
        }
    }

    return remember(detector, scope) {
        fun showReason(): Boolean {
            val reasonRes = latestReceive.unavailableReasonRes()
            if (!latestActive || reasonRes == null) return false
            detector.reset()
            val message = latestContext.getString(reasonRes)
            val host = latestSnackbar
            scope.launch {
                host.currentSnackbarData?.dismiss()
                host.showSnackbar(
                    message = message,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short
                )
            }
            return true
        }

        HomeDisabledLearningFeedback(
            onDisabledTap = {
                if (!latestActive || latestReceive.isLearningHardwareReady) {
                    false
                } else if (detector.recordTap()) {
                    showReason()
                } else {
                    false
                }
            },
            onShowReasonNow = ::showReason
        )
    }
}
