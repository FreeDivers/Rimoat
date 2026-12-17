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
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.UsbAccessState
import org.qinyan.rimoat.hardware.learning.LearnerHardwareState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.learning.receiverTypes
import org.qinyan.rimoat.ui.viewmodel.hasPhysicalIrReceiver

internal const val CONTROL_DISABLED_LEARN_TAP_WINDOW_MS = 5_000L
internal const val CONTROL_DISABLED_LEARN_TAP_THRESHOLD = 3

/** IR learning receiver readiness snapshot for control screen, layout editor, and match actions. */
sealed interface ControlReceiveCapability {
    /** Standalone UI callers without injected hardware managers keep learning entries interactive. */
    data object Unmanaged : ControlReceiveCapability
    data object Checking : ControlReceiveCapability
    data class Ready(val type: LearnerType) : ControlReceiveCapability
    data object WaitingUsbPermission : ControlReceiveCapability
    data object UsbPermissionRequired : ControlReceiveCapability
    data object UsbPermissionDenied : ControlReceiveCapability
    data object DemoSelected : ControlReceiveCapability
    data object DemoNoHardware : ControlReceiveCapability
}

val ControlReceiveCapability.isLearningHardwareReady: Boolean
    get() = this is ControlReceiveCapability.Ready || this is ControlReceiveCapability.Unmanaged

@StringRes
fun ControlReceiveCapability.unavailableReasonRes(): Int? = when (this) {
    ControlReceiveCapability.Unmanaged,
    is ControlReceiveCapability.Ready -> null
    ControlReceiveCapability.Checking -> R.string.home_learn_unavailable_checking
    ControlReceiveCapability.WaitingUsbPermission -> R.string.home_learn_unavailable_usb_waiting
    ControlReceiveCapability.UsbPermissionRequired -> R.string.home_learn_unavailable_usb_permission_required
    ControlReceiveCapability.UsbPermissionDenied -> R.string.home_learn_unavailable_usb_permission_denied
    ControlReceiveCapability.DemoSelected -> R.string.home_learn_unavailable_demo_mode
    ControlReceiveCapability.DemoNoHardware -> R.string.home_learn_unavailable_no_receiver
}

fun resolveControlReceiveCapability(
    hasLearnerManager: Boolean,
    hasTransmitterManager: Boolean,
    learnerCheckComplete: Boolean,
    learnerType: LearnerType,
    isLearnerAvailable: Boolean,
    learnerForceMock: Boolean,
    learnerHardwareState: LearnerHardwareState,
    availableTransmitterTypes: Set<TransmitterType>,
    usbDevices: List<UsbAccessState>,
    serialSettings: SerialIrSettings,
    serialSettingsLoaded: Boolean
): ControlReceiveCapability {
    if (!hasLearnerManager && !hasTransmitterManager) return ControlReceiveCapability.Unmanaged
    if (!learnerCheckComplete) return ControlReceiveCapability.Checking
    if (learnerForceMock) return ControlReceiveCapability.DemoSelected

    val serialLearnConfigured = serialSettingsLoaded && serialSettings.isLearnCapableConfigured

    if (hasLearnerManager) {
        if (hasPhysicalIrReceiver(learnerType, isLearnerAvailable)) {
            return ControlReceiveCapability.Ready(learnerType)
        }
    } else {
        if (TransmitterType.USB_TIQIAA in availableTransmitterTypes) {
            return ControlReceiveCapability.Ready(LearnerType.USB_TIQIAA)
        }
        if (TransmitterType.USB_ELKSMART in availableTransmitterTypes) {
            return ControlReceiveCapability.Ready(LearnerType.USB_ELKSMART)
        }
        if (serialLearnConfigured && TransmitterType.USB_SERIAL in availableTransmitterTypes) {
            return ControlReceiveCapability.Ready(LearnerType.USB_SERIAL)
        }
    }

    val receiverUsb = usbDevices.filter {
        it.transmitterType in receiverTypes ||
            (serialLearnConfigured && it.transmitterType == TransmitterType.USB_SERIAL)
    }
    return when {
        receiverUsb.any { !it.granted && it.pending } -> ControlReceiveCapability.WaitingUsbPermission
        receiverUsb.any { !it.granted && it.denied } -> ControlReceiveCapability.UsbPermissionDenied
        receiverUsb.any { !it.granted } -> ControlReceiveCapability.UsbPermissionRequired
        learnerHardwareState is LearnerHardwareState.AwaitingUsbPermission ->
            ControlReceiveCapability.UsbPermissionRequired
        else -> ControlReceiveCapability.DemoNoHardware
    }
}

/**
 * Tracks repeated taps on a disabled learning entry within [windowMs] so accidental single taps
 * stay quiet while persistent taps trigger an on-demand diagnostic Snackbar.
 */
class ControlDisabledLearningTapDetector(
    private val windowMs: Long = CONTROL_DISABLED_LEARN_TAP_WINDOW_MS,
    private val threshold: Int = CONTROL_DISABLED_LEARN_TAP_THRESHOLD,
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

class ControlDisabledLearningFeedback(
    val onDisabledTap: () -> Boolean,
    val onShowReasonNow: () -> Boolean
)

@Composable
fun rememberControlLearningUnavailableFeedback(
    receiveCapability: ControlReceiveCapability,
    snackbarHostState: SnackbarHostState,
    active: Boolean = true
): ControlDisabledLearningFeedback {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val detector = remember { ControlDisabledLearningTapDetector() }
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

        ControlDisabledLearningFeedback(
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
