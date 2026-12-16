@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.ui.components.TouchpadKeys
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

@Composable
internal fun RemoteControlPanels(
    viewModel: RemoteControlViewModel,
    profile: RemoteProfile,
    screenActive: Boolean,
    isLearningMode: Boolean,
    isTouchpadActive: Boolean,
    resolvedTouchpadKeys: TouchpadKeys?,
    transmitterType: TransmitterType,
    explainUnavailable: (RemoteButton, AcUnavailableReason) -> Unit,
    onChildOverlayOpenChanged: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onInspectInvalidButton: ((RemoteButton) -> Unit)? = null,
    onOpenAcSyncSheet: (() -> Unit)? = null,
    onButtonActionMenu: ((RemoteButton) -> Unit)? = null
) {
    val wide = rememberWideLayout()
    var selectedControlPage by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(0) }
    var showNumberPad by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
    val primaryScroll = rememberScrollState()
    val secondaryScroll = rememberScrollState()
    val regularListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val moreListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val resolvedAcState by viewModel.resolvedAcState.collectAsStateWithLifecycle()
    val acState by viewModel.acState.collectAsStateWithLifecycle()
    val availableAcActions by viewModel.availableAcActions.collectAsStateWithLifecycle()
    val unavailableReasons by viewModel.acUnavailableReasons.collectAsStateWithLifecycle()
    val isDemonstrating by viewModel.isDemonstrating.collectAsStateWithLifecycle()
    val isTransmitting by viewModel.isTransmitting.collectAsStateWithLifecycle()
    val isPendingConfirmation by viewModel.isAcStatePendingConfirmation.collectAsStateWithLifecycle()

    ProvideStandardMotionScheme {
        androidx.compose.runtime.key(profile.id) {
            val controls = rememberAcPanelControls(profile, availableAcActions, isLearningMode)
            StateFade(
                target = isTouchpadActive,
                modifier = Modifier.fillMaxSize()
            ) { touchpadMode ->
                val modeActive = screenActive && touchpadMode == isTouchpadActive
                ProvideScopedLifecycle(active = modeActive, visible = true) {
                    if (touchpadMode && resolvedTouchpadKeys != null) {
                        TouchpadRemotePanel(
                            keys = resolvedTouchpadKeys,
                            wide = wide,
                            onSend = viewModel::sendButton,
                            onRepeat = viewModel::repeatButton,
                            onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else if (wide) {
                        LandscapeRemotePanel(
                            profile = profile, acState = acState, isDemonstrating = isDemonstrating,
                            availableAcActions = availableAcActions, unavailableReasons = unavailableReasons,
                            isLearningMode = isLearningMode, isTransmitting = isTransmitting,
                            selectedPage = selectedControlPage, onPageSelected = { selectedControlPage = it },
                            showNumberPad = showNumberPad, onNumberPadChange = { showNumberPad = it },
                            onSendButton = viewModel::sendButton, onLearnButton = viewModel::startLearningButton,
                            onRepeatButton = viewModel::repeatButton, onUnavailable = explainUnavailable,
                            onTogglePower = viewModel::toggleAcPower, onTempUp = viewModel::increaseTemp,
                            onTempDown = viewModel::decreaseTemp, onCycleMode = viewModel::cycleAcMode,
                            onCycleWind = viewModel::cycleAcFanSpeed, onAction = viewModel::performAcAction,
                            onLoadChoices = viewModel::availableAcChoices, onSelectChoice = viewModel::selectAcState,
                            onResend = viewModel::resendAcSettings, onPreset = viewModel::applyAcPreset,
                            transmitterType = transmitterType,
                            singleConfiguredKey = profile.buttons.size == 1,
                            primaryScroll = primaryScroll, secondaryScroll = secondaryScroll, controls = controls,
                            onStartLearning = { viewModel.setLearningMode(true) }, onEdit = onEdit,
                            onOverlayOpenChanged = onChildOverlayOpenChanged,
                            isPendingConfirmation = isPendingConfirmation,
                            onInspectInvalidButton = onInspectInvalidButton,
                            resolvedAcState = resolvedAcState,
                            onOpenAcSyncSheet = onOpenAcSyncSheet,
                            onRetryPendingAcSave = viewModel::retrySaveAcSettings,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    } else {
                        PortraitRemotePanel(
                            viewModel = viewModel,
                            profile = profile,
                            controls = controls,
                            acState = acState,
                            availableAcActions = availableAcActions,
                            unavailableReasons = unavailableReasons,
                            isDemonstrating = isDemonstrating,
                            isTransmitting = isTransmitting,
                            isLearningMode = isLearningMode,
                            selectedPage = selectedControlPage,
                            onPageSelected = { selectedControlPage = it },
                            showNumberPad = showNumberPad,
                            onNumberPadChange = { showNumberPad = it },
                            regularListState = regularListState,
                            moreListState = moreListState,
                            explainUnavailable = explainUnavailable,
                            onChildOverlayOpenChanged = onChildOverlayOpenChanged,
                            onEdit = onEdit,
                            isPendingConfirmation = isPendingConfirmation,
                            onInspectInvalidButton = onInspectInvalidButton,
                            resolvedAcState = resolvedAcState,
                            onOpenAcSyncSheet = onOpenAcSyncSheet,
                            onRetryPendingAcSave = viewModel::retrySaveAcSettings,
                            onButtonActionMenu = onButtonActionMenu
                        )
                    }
                }
            }
        }
    }
}
