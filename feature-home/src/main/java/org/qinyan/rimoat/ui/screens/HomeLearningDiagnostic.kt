package org.qinyan.rimoat.ui.screens

import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.qinyan.rimoat.i18n.R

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
    val reason = receiveCapability.unavailableReasonRes()?.takeIf { active }
    val message = reason?.let { LocalContext.current.getString(it) }
    // A receiver or host change cancels only this hint and invalidates its old actions.
    return key(message, snackbarHostState) {
        val scope = rememberCoroutineScope()
        remember(scope) {
            var hint: Job? = null
            fun showReason(): Boolean {
                if (message == null || !scope.isActive) return false
                if (hint?.isActive == true) return true
                hint = scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message = message,
                        withDismissAction = true,
                        duration = SnackbarDuration.Short
                    )
                }
                return true
            }
            HomeDisabledLearningFeedback(onDisabledTap = ::showReason, onShowReasonNow = ::showReason)
        }
    }
}
