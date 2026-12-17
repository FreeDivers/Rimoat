@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.app.Activity
import android.os.Build
import android.view.Surface
import org.qinyan.rimoat.data.AcUnavailableReason
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.AcTempStepResult
import org.qinyan.rimoat.ui.components.HardwareVolumeKeyController
import org.qinyan.rimoat.ui.components.LocalHardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.canInterceptHardwareVolumeKeys
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

@Composable
internal fun RemoteVolumeKeyBinding(
    viewModel: RemoteControlViewModel,
    volumeKeyMappingEnabled: Boolean,
    screenActive: Boolean,
    isEditing: Boolean,
    isLearningMode: Boolean,
    hasActiveOverlay: Boolean,
    hostActivity: Activity?,
    explainUnavailable: (RemoteButton, AcUnavailableReason) -> Unit
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
    }
    val canInterceptVolumeKeys = canInterceptHardwareVolumeKeys(
        enabled = volumeKeyMappingEnabled,
        screenActive = screenActive,
        isResumed = isResumed && lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
        isEditing = isEditing,
        isLearningMode = isLearningMode,
        hasActiveOverlay = hasActiveOverlay,
        transmitterType = transmitterType
    )
    val latestCanIntercept by rememberUpdatedState(canInterceptVolumeKeys)
    val latestExplainUnavailable by rememberUpdatedState(explainUnavailable)
    val latestHostActivity by rememberUpdatedState(hostActivity)
    val volumeKeyDispatcher = LocalHardwareVolumeKeyDispatcher.current
    val volumeKeyScope = rememberCoroutineScope()
    val volumeKeyController = remember(viewModel, volumeKeyScope, lifecycleOwner, haptic, context) {
        HardwareVolumeKeyController(
            scope = volumeKeyScope,
            isAllowed = {
                latestCanIntercept &&
                    lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            },
            profileProvider = { viewModel.effectiveControlProfile.value ?: viewModel.remoteProfile.value },
            rotationProvider = { latestHostActivity?.currentDisplayRotation() ?: Surface.ROTATION_0 },
            isTransmitting = { viewModel.isTransmitting.value },
            onSendButton = viewModel::sendButton,
            onRepeatButton = viewModel::repeatButton,
            onExecuteAcTemp = { action ->
                val currentProfile = viewModel.remoteProfile.value
                    ?: return@HardwareVolumeKeyController AcTempStepResult.Rejected(AcUnavailableReason.CAPABILITY_UNAVAILABLE)
                val actionButton = resolveAcActionButton(currentProfile, action)
                if (actionButton.isLearned) {
                    if (actionButton.hasSignal) {
                        viewModel.sendButton(actionButton)
                        AcTempStepResult.Dispatched
                    } else {
                        AcTempStepResult.Rejected(AcUnavailableReason.MISSING_SIGNAL)
                    }
                } else {
                    val reason = viewModel.protocolAcTempUnavailableReason(action)
                    if (reason != null) {
                        AcTempStepResult.Rejected(reason)
                    } else {
                        if (action == AcAction.TEMP_UP) viewModel.increaseTemp() else viewModel.decreaseTemp()
                        AcTempStepResult.Dispatched
                    }
                }
            },
            onPressHaptic = { HapticHelper.performRemoteClick(haptic, context) },
            onRepeatHaptic = { HapticHelper.performSelection(haptic, context) },
            onBoundaryReject = { action, reason ->
                HapticHelper.performBoundaryReject(haptic, context)
                val currentProfile = viewModel.remoteProfile.value
                val button = if (currentProfile != null) {
                    resolveAcActionButton(currentProfile, action)
                } else {
                    RemoteButton(
                        id = "ac_function_${action.name}",
                        label = action.name,
                        sourceKeyType = action.keyType,
                        acAction = action
                    )
                }
                latestExplainUnavailable(button, reason)
            }
        )
    }
    androidx.compose.runtime.LaunchedEffect(canInterceptVolumeKeys) {
        if (!canInterceptVolumeKeys) {
            volumeKeyController.cancelRepeat()
        }
    }
    androidx.compose.runtime.DisposableEffect(volumeKeyDispatcher, volumeKeyController, screenActive) {
        if (volumeKeyDispatcher != null && screenActive) {
            val registration = volumeKeyDispatcher.register(volumeKeyController)
            onDispose {
                volumeKeyController.cancelRepeat()
                registration.unregister()
            }
        } else {
            volumeKeyController.cancelRepeat()
            onDispose { volumeKeyController.cancelRepeat() }
        }
    }
    androidx.compose.runtime.DisposableEffect(viewModel, lifecycleOwner, screenActive, volumeKeyController) {
        fun updateActivity() {
            val resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            isResumed = resumed
            if (screenActive && resumed) {
                viewModel.onScreenStarted()
            } else {
                volumeKeyController.cancelRepeat()
                viewModel.onScreenStopped()
            }
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ -> updateActivity() }
        lifecycleOwner.lifecycle.addObserver(observer)
        updateActivity()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            volumeKeyController.cancelRepeat()
            viewModel.onScreenStopped()
        }
    }
}

private fun Activity.currentDisplayRotation(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display?.rotation ?: Surface.ROTATION_0
    } else {
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }
