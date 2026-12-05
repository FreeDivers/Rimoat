package org.qinyan.rimoat.ui.components

import android.view.KeyEvent
import android.view.Surface
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType

object HardwareVolumeKeyTimings {
    const val VOLUME_INITIAL_DELAY_MS = 450L
    const val VOLUME_REPEAT_INTERVAL_MS = 180L
    const val AC_TEMP_INITIAL_DELAY_MS = 450L
    const val AC_TEMP_REPEAT_INTERVAL_MS = 360L
}

sealed interface AcTempStepResult {
    data object Dispatched : AcTempStepResult
    data class Rejected(val reason: AcUnavailableReason) : AcTempStepResult
}

interface HardwareVolumeKeyHandler {
    fun onVolumeKeyDown(keyCode: Int): Boolean
    fun onVolumeKeyUp(keyCode: Int)
    fun onCancel()
}

fun interface HardwareVolumeKeyRegistration {
    fun unregister()
}

/**
 * Central guard deciding whether the active control screen may intercept physical volume keys.
 */
fun canInterceptHardwareVolumeKeys(
    enabled: Boolean,
    screenActive: Boolean,
    isResumed: Boolean,
    isEditing: Boolean,
    isLearningMode: Boolean,
    hasActiveOverlay: Boolean,
    transmitterType: TransmitterType
): Boolean =
    enabled &&
        screenActive &&
        isResumed &&
        !isEditing &&
        !isLearningMode &&
        !hasActiveOverlay &&
        transmitterType != TransmitterType.AUDIO

/**
 * Activity-scoped dispatcher that pairs ACTION_DOWN and ACTION_UP consumption for hardware volume
 * keys and swallows system key repeats while a key is claimed by the active handler.
 */
class HardwareVolumeKeyDispatcher {
    private var activeHandler: HardwareVolumeKeyHandler? = null
    private val claimedKeyCodes = mutableSetOf<Int>()

    fun register(handler: HardwareVolumeKeyHandler): HardwareVolumeKeyRegistration {
        if (activeHandler !== handler) {
            clearSession()
            activeHandler = handler
        }
        return HardwareVolumeKeyRegistration {
            unregister(handler)
        }
    }

    fun unregister(handler: HardwareVolumeKeyHandler) {
        if (activeHandler === handler) {
            clearSession()
            activeHandler = null
        }
    }

    fun onFocusLost() {
        clearSession()
    }

    fun clearSession() {
        claimedKeyCodes.clear()
        activeHandler?.onCancel()
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean =
        dispatchKeyEvent(
            action = event.action,
            keyCode = event.keyCode,
            repeatCount = event.repeatCount
        )

    fun dispatchKeyEvent(action: Int, keyCode: Int, repeatCount: Int = 0): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }
        return when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (repeatCount > 0) {
                    keyCode in claimedKeyCodes
                } else {
                    val handler = activeHandler ?: run {
                        claimedKeyCodes.remove(keyCode)
                        return false
                    }
                    val consumed = handler.onVolumeKeyDown(keyCode)
                    if (consumed) {
                        claimedKeyCodes.add(keyCode)
                    } else {
                        claimedKeyCodes.remove(keyCode)
                    }
                    consumed
                }
            }
            KeyEvent.ACTION_UP -> {
                if (claimedKeyCodes.remove(keyCode)) {
                    activeHandler?.onVolumeKeyUp(keyCode)
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }
}

val LocalHardwareVolumeKeyDispatcher = staticCompositionLocalOf<HardwareVolumeKeyDispatcher?> { null }

/**
 * Manages single-press execution, long-press repeat timing, busy skipping, and AC boundary stop
 * behavior for hardware volume key mapping.
 */
class HardwareVolumeKeyController(
    private val scope: CoroutineScope,
    private val isAllowed: () -> Boolean,
    private val profileProvider: () -> RemoteProfile?,
    private val rotationProvider: () -> Int = { Surface.ROTATION_0 },
    private val isTransmitting: () -> Boolean = { false },
    private val onSendButton: (RemoteButton) -> Unit,
    private val onRepeatButton: (RemoteButton) -> Unit = onSendButton,
    private val onExecuteAcTemp: (AcAction) -> AcTempStepResult,
    private val onPressHaptic: () -> Unit = {},
    private val onRepeatHaptic: () -> Unit = {},
    private val onBoundaryReject: (AcAction, AcUnavailableReason) -> Unit = { _, _ -> }
) : HardwareVolumeKeyHandler {

    private var repeatJob: Job? = null
    private var activeKeyCode: Int? = null

    override fun onVolumeKeyDown(keyCode: Int): Boolean {
        if (!isAllowed()) return false
        val profile = profileProvider() ?: return false
        val action = VolumeKeyActionResolver.resolve(profile, keyCode, rotationProvider()) ?: return false

        cancelRepeat()
        activeKeyCode = keyCode

        when (action) {
            is VolumeKeyAction.Button -> {
                if (!isTransmitting()) {
                    onPressHaptic()
                    onSendButton(action.button)
                }
                startButtonRepeat(action)
            }
            is VolumeKeyAction.AcTemp -> {
                if (!isTransmitting()) {
                    when (val result = onExecuteAcTemp(action.action)) {
                        AcTempStepResult.Dispatched -> {
                            onPressHaptic()
                            startAcTempRepeat(action.action)
                        }
                        is AcTempStepResult.Rejected -> {
                            onBoundaryReject(action.action, result.reason)
                        }
                    }
                } else {
                    startAcTempRepeat(action.action)
                }
            }
        }
        return true
    }

    override fun onVolumeKeyUp(keyCode: Int) {
        if (activeKeyCode == keyCode) {
            cancelRepeat()
        }
    }

    override fun onCancel() {
        cancelRepeat()
    }

    fun cancelRepeat() {
        repeatJob?.cancel()
        repeatJob = null
        activeKeyCode = null
    }

    private fun startButtonRepeat(action: VolumeKeyAction.Button) {
        val initialDelay = if (action.isTemperature) {
            HardwareVolumeKeyTimings.AC_TEMP_INITIAL_DELAY_MS
        } else {
            HardwareVolumeKeyTimings.VOLUME_INITIAL_DELAY_MS
        }
        val interval = if (action.isTemperature) {
            HardwareVolumeKeyTimings.AC_TEMP_REPEAT_INTERVAL_MS
        } else {
            HardwareVolumeKeyTimings.VOLUME_REPEAT_INTERVAL_MS
        }
        repeatJob = scope.launch {
            delay(initialDelay)
            while (isActive && isAllowed()) {
                if (!isTransmitting()) {
                    onRepeatHaptic()
                    onRepeatButton(action.button)
                }
                delay(interval)
            }
        }
    }

    private fun startAcTempRepeat(action: AcAction) {
        repeatJob = scope.launch {
            delay(HardwareVolumeKeyTimings.AC_TEMP_INITIAL_DELAY_MS)
            while (isActive && isAllowed()) {
                if (!isTransmitting()) {
                    when (val result = onExecuteAcTemp(action)) {
                        AcTempStepResult.Dispatched -> onRepeatHaptic()
                        is AcTempStepResult.Rejected -> {
                            onBoundaryReject(action, result.reason)
                            return@launch
                        }
                    }
                }
                delay(HardwareVolumeKeyTimings.AC_TEMP_REPEAT_INTERVAL_MS)
            }
        }
    }
}
