@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.LocalThemePreferences
import org.qinyan.rimoat.ui.components.LocalTimerNowMillis
import org.qinyan.rimoat.ui.components.TransmitFeedbackBanner
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.hasAcControlPanel
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.components.touchpadKeys
import org.qinyan.rimoat.ui.components.withPanelPresentation
import org.qinyan.rimoat.ui.learning.SingleButtonLearningDialog
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.FavoriteChannelSaveResult
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

@Composable
fun RemoteControlScreen(
    viewModel: RemoteControlViewModel,
    onBack: () -> Unit,
    volumeKeyMappingEnabled: Boolean? = null,
    externalOverlayActive: Boolean = false
) {
    val fallbackVolumeKeyMappingFlow = LocalThemePreferences.current?.volumeKeyMapping
        ?: remember { MutableStateFlow(false) }
    val collectedVolumeKeyMapping by fallbackVolumeKeyMappingFlow.collectAsStateWithLifecycle()
    val resolvedVolumeKeyMapping = volumeKeyMappingEnabled ?: collectedVolumeKeyMapping

    CompositionLocalProvider(LocalTimerNowMillis provides viewModel.timerNowMillis) {
    org.qinyan.rimoat.ui.components.StandaloneScreenRotationScope(
        isTargetRotationScreen = true,
        targetScreenKey = "control:${viewModel.remoteId}",
        transmitterManager = viewModel.transmitterManager,
        learnerManager = viewModel.learnerManager
    ) {
        val remote by viewModel.remoteProfile.collectAsStateWithLifecycle()
        val available by viewModel.availableAcActions.collectAsStateWithLifecycle()
        val panelSaveError by viewModel.panelSaveError.collectAsStateWithLifecycle()
        val receiveCapability by viewModel.receiveCapability.collectAsStateWithLifecycle()
        var showEditor by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
        var visitRecorded by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
        val editing = showEditor && remote != null
        MotionContent(
            targetState = editing,
            contentKey = { if (it) "editor" else "controls" },
            isBack = { _, to -> !to },
            backTarget = if (editing) false else null,
            onBack = { showEditor = false },
            discardSavedStateOnExit = { it }
        ) { editor ->
            if (editor) {
                remote?.let { profile ->
                    val isDynamicAc = profile.hasAcControlPanel() &&
                        !profile.useStaticAcButtons &&
                        profile.acProtocolId != null
                    RemotePanelEditor(
                        profile = profile,
                        available = available,
                        onSave = viewModel::savePanelLayout,
                        onBack = { showEditor = false },
                        saveError = panelSaveError,
                        saveAppError = viewModel.panelSaveAppError.collectAsStateWithLifecycle().value,
                        onRetrySave = viewModel::retrySavePanelLayout,
                        onDismissSaveError = viewModel::clearPanelSaveError,
                        onAddButton = if (!isDynamicAc) {
                            { label, semanticKey, onAdded ->
                                viewModel.addCustomButton(
                                    label = label,
                                    semanticKey = semanticKey,
                                    onAdded = onAdded
                                )
                            }
                        } else null,
                        onRenameButton = if (!isDynamicAc) {
                            { buttonId, newLabel -> viewModel.renameButton(buttonId, newLabel) }
                        } else null,
                        onDeleteButton = if (!isDynamicAc) {
                            { buttonId -> viewModel.deleteButton(buttonId) }
                        } else null,
                        onLearnButton = if (!isDynamicAc && viewModel.learnerManager != null && viewModel.transmitterManager != null) {
                            { button ->
                                showEditor = false
                                viewModel.startLearningButton(button)
                            }
                        } else null,
                        receiveCapability = receiveCapability
                    )
                }
            } else {
                RemoteControlContent(
                    viewModel = viewModel,
                    onBack = onBack,
                    onEdit = {
                        viewModel.setLearningMode(false)
                        showEditor = true
                    },
                    visitRecorded = visitRecorded,
                    onVisitRecorded = { visitRecorded = true },
                    isEditing = editing,
                    volumeKeyMappingEnabled = resolvedVolumeKeyMapping,
                    externalOverlayActive = externalOverlayActive
                )
            }
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RemoteControlContent(
    viewModel: RemoteControlViewModel,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    visitRecorded: Boolean,
    onVisitRecorded: () -> Unit,
    isEditing: Boolean = false,
    volumeKeyMappingEnabled: Boolean = false,
    externalOverlayActive: Boolean = false
) {
    val remote by viewModel.remoteProfile.collectAsStateWithLifecycle()
    val activeChannelMacro by viewModel.activeChannelMacro.collectAsStateWithLifecycle()
    val isRepositoryLoaded by viewModel.isRepositoryLoaded.collectAsStateWithLifecycle()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val isHardwareReady by viewModel.isHardwareReady.collectAsStateWithLifecycle()
    val isForceMock by viewModel.isForceMock.collectAsStateWithLifecycle()
    val screenActive = isLifecycleResumed()
    val hostActivity = androidx.compose.ui.platform.LocalContext.current.findActivity()
    androidx.compose.runtime.LaunchedEffect(screenActive, viewModel) {
        if (screenActive && !visitRecorded) {
            onVisitRecorded()
            viewModel.onVisible()
        }
    }
    androidx.compose.runtime.DisposableEffect(viewModel) {
        onDispose {
            if (hostActivity?.isChangingConfigurations != true) {
                viewModel.setLearningMode(false)
                viewModel.clearReverifyState()
                if (viewModel.learningDialogButton.value != null) viewModel.dismissLearningDialog()
            }
        }
    }
    val isLearningMode by viewModel.isLearningMode.collectAsStateWithLifecycle()
    val learningDialogButton by viewModel.learningDialogButton.collectAsStateWithLifecycle()
    val capturedLearningSignal by viewModel.capturedLearningSignal.collectAsStateWithLifecycle()
    val reverifyState by viewModel.reverifyState.collectAsStateWithLifecycle()
    val isDemonstrating by viewModel.isDemonstrating.collectAsStateWithLifecycle()
    val operationError by viewModel.operationError.collectAsStateWithLifecycle()
    val operationAppError by viewModel.operationAppError.collectAsStateWithLifecycle()
    val panelSaveError by viewModel.panelSaveError.collectAsStateWithLifecycle()
    val panelSaveAppError by viewModel.panelSaveAppError.collectAsStateWithLifecycle()
    val learningError by viewModel.learningError.collectAsStateWithLifecycle()
    val isSavingButton by viewModel.isSavingButton.collectAsStateWithLifecycle()
    val receiveCapability by viewModel.receiveCapability.collectAsStateWithLifecycle()
    val learningHardwareReady = receiveCapability.isLearningHardwareReady
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    val disabledLearningFeedback = rememberControlLearningUnavailableFeedback(
        receiveCapability = receiveCapability,
        snackbarHostState = snackbarHostState,
        active = screenActive && !isSavingButton && !isEditing && !externalOverlayActive
    )
    val feedbackScope = rememberCoroutineScope()
    var showTransmitterSheet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showAddChannelDialog by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
    var editingChannelMacroId by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf<String?>(null) }
    var inspectedMatchButtonId by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf<String?>(null) }
    var unavailableDetail by remember { mutableStateOf<UnavailableControl?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var childOverlayCount by remember { mutableIntStateOf(0) }
    val currentAcState by viewModel.acState.collectAsStateWithLifecycle()
    val isStatefulAc = remote != null &&
        remote!!.hasAcControlPanel() &&
        !remote!!.useStaticAcButtons &&
        remote!!.acProtocolId != null
    val onChildOverlayOpenChanged: (Boolean) -> Unit = remember {
        { open -> childOverlayCount = (childOverlayCount + if (open) 1 else -1).coerceAtLeast(0) }
    }
    val explainUnavailable: (RemoteButton, AcUnavailableReason) -> Unit = { button, reason ->
        feedbackScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val temperatureLimit = reason == AcUnavailableReason.TEMPERATURE_MINIMUM ||
                reason == AcUnavailableReason.TEMPERATURE_MAXIMUM
            val stateRestricted = reason == AcUnavailableReason.STATE_RESTRICTED
            val customRestrictedMessage = if (stateRestricted) {
                when {
                    isStatefulAc && !currentAcState.powerOn &&
                        button.acAction in setOf(AcAction.TEMP_UP, AcAction.TEMP_DOWN) ->
                        context.getString(R.string.control_ac_power_off_banner)
                    isStatefulAc && !currentAcState.powerOn ->
                        context.getString(R.string.control_ac_power_off_running_only)
                    isStatefulAc && button.acAction in setOf(AcAction.TEMP_UP, AcAction.TEMP_DOWN) ->
                        context.getString(
                            R.string.control_ac_mode_temp_restricted,
                            context.getString(currentAcState.mode.labelRes)
                        )
                    else -> context.getString(reason.messageResource())
                }
            } else null
            val directInformative = temperatureLimit || stateRestricted
            val result = snackbarHostState.showSnackbar(
                message = when {
                    temperatureLimit -> context.getString(reason.messageResource())
                    customRestrictedMessage != null -> customRestrictedMessage
                    else -> context.getString(R.string.control_unavailable_tapped, localizedButtonLabel(button))
                },
                actionLabel = if (directInformative) null else context.getString(R.string.control_show_reason),
                withDismissAction = true,
                // Keep the explicit Reason/Close actions available while TalkBack traverses the panel.
                duration = if (directInformative) androidx.compose.material3.SnackbarDuration.Short else androidx.compose.material3.SnackbarDuration.Indefinite)
            if (!directInformative && result == androidx.compose.material3.SnackbarResult.ActionPerformed)
                unavailableDetail = UnavailableControl(button, reason, customRestrictedMessage)
        }
    }
    val hasActiveOverlay = externalOverlayActive ||
        learningDialogButton != null ||
        showTransmitterSheet ||
        showAddChannelDialog ||
        editingChannelMacroId != null ||
        inspectedMatchButtonId != null ||
        unavailableDetail != null ||
        menuExpanded ||
        childOverlayCount > 0
    RemoteVolumeKeyBinding(
        viewModel, volumeKeyMappingEnabled, screenActive, isEditing, isLearningMode,
        hasActiveOverlay, hostActivity, explainUnavailable
    )

    val presentationKey = remember(remote) {
        remote?.copy(updatedAt = 0L, lastUsedAt = 0L, lastSentAt = 0L)
    }
    val profile = remember(presentationKey, isLearningMode) {
        remote?.let { if (isLearningMode) it else it.withPanelPresentation() }
    }
    val touchpadPrefs = remember(context) { RemoteTouchpadPreferences.get(context) }
    val enabledTouchpadIds by touchpadPrefs.enabledRemoteIds.collectAsStateWithLifecycle()
    val resolvedTouchpadKeys = remember(presentationKey, profile) {
        val raw = remote ?: return@remember null
        touchpadKeys(raw, profile ?: raw)
    }
    val availableDigits = remember(remote?.buttons) {
        remote?.favoriteChannelButtons()?.keys.orEmpty()
    }
    val favoriteChannelPanelState = remember(remote?.favoriteChannels, activeChannelMacro, availableDigits, viewModel) {
        FavoriteChannelPanelState(
            channels = remote?.favoriteChannels.orEmpty(),
            activeMacro = activeChannelMacro,
            availableDigits = availableDigits,
            onTriggerMacro = viewModel::triggerFavoriteChannelMacro,
            onCancelMacro = viewModel::cancelChannelMacro,
            onAddChannel = {
                editingChannelMacroId = null
                showAddChannelDialog = true
            },
            onEditChannel = { macro ->
                showAddChannelDialog = false
                editingChannelMacroId = macro.id
            }
        )
    }
    val isTouchpadPreferred = remote?.id?.let { it in enabledTouchpadIds } == true
    val isTouchpadActive = resolvedTouchpadKeys != null && isTouchpadPreferred && !isLearningMode && !isEditing

    if (screenActive) unavailableDetail?.let { detail ->
        RemoteUnavailableDialog(
            detail = detail,
            onDismiss = { unavailableDetail = null },
            onLearn = { button ->
                remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                viewModel.setLearningMode(true)
                viewModel.startLearningButton(button)
            },
            learningHardwareReady = learningHardwareReady,
            disabledLearningFeedback = disabledLearningFeedback
        )
    }
    val inspectedMatchButton = remember(remote, inspectedMatchButtonId) {
        val targetId = inspectedMatchButtonId ?: return@remember null
        remote?.buttons?.firstOrNull { it.id == targetId }
    }
    if (screenActive && inspectedMatchButton != null && remote != null) {
        val currentRemote = remote!!
        MatchKeyActionDialog(
            profile = currentRemote,
            button = inspectedMatchButton,
            reverifyState = reverifyState,
            onTestSend = { viewModel.testReverifyButton(inspectedMatchButton) },
            onConfirm = { responded ->
                viewModel.confirmReverifyButton(inspectedMatchButton.id, responded) {
                    org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(haptic, context)
                    inspectedMatchButtonId = null
                }
            },
            onLearn = {
                viewModel.clearReverifyState()
                inspectedMatchButtonId = null
                remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                viewModel.startLearningButton(inspectedMatchButton)
            },
            onDismiss = {
                viewModel.clearReverifyState()
                inspectedMatchButtonId = null
            },
            learningHardwareReady = learningHardwareReady,
            disabledLearningFeedback = disabledLearningFeedback
        )
    }
    val activeOperationError = operationAppError ?: operationError?.let { AppError.Resource(it) }
    androidx.compose.runtime.LaunchedEffect(screenActive, activeOperationError, learningDialogButton) {
        if (screenActive && learningDialogButton == null) activeOperationError?.let { appError ->
            val result = snackbarHostState.showAppError(context, appError)
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                when (val action = appError.action) {
                    is ErrorAction.Learn -> viewModel.learnButtonById(action.buttonId)
                    is ErrorAction.Reload -> viewModel.reloadAcCapabilities()
                    is ErrorAction.Retry -> Unit
                    is ErrorAction.OpenTransmitter -> showTransmitterSheet = true
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    null -> Unit
                }
            }
            viewModel.clearOperationAppError(operationAppError)
            viewModel.clearOperationError(operationError)
        }
    }
    val activePanelSaveError = panelSaveAppError ?: panelSaveError?.let { AppError.Resource(it) }
    androidx.compose.runtime.LaunchedEffect(screenActive, activePanelSaveError, learningDialogButton) {
        if (screenActive && learningDialogButton == null) activePanelSaveError?.let { appError ->
            val result = snackbarHostState.showAppError(context, appError)
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                when (appError.action) {
                    is ErrorAction.Retry -> viewModel.retrySavePanelLayout()
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    else -> Unit
                }
            }
            viewModel.clearPanelSaveError()
        }
    }

    ProvideExpressiveCanvas {
        Scaffold(
            containerColor = ExpressiveSurface.canvas,
            snackbarHost = {
                val lastTransmitLog by viewModel.lastTransmitLog.collectAsStateWithLifecycle()
                Column {
                    TransmitFeedbackBanner(
                        log = lastTransmitLog?.takeUnless { it.isSuccess && it.transmitterType != TransmitterType.MOCK },
                        onDismissed = viewModel::dismissFeedback
                    )
                    org.qinyan.rimoat.ui.components.AppSnackbarHost(snackbarHostState)
                }
            },
            topBar = {
                RemoteControlTopBar(
                    remote = remote,
                    onBack = onBack,
                    onEdit = onEdit,
                    hasTouchpad = resolvedTouchpadKeys != null,
                    isTouchpadActive = isTouchpadActive,
                    isLearningMode = isLearningMode,
                    onTouchpadChange = { enabled ->
                        if (enabled) viewModel.setLearningMode(false)
                        remote?.id?.let { touchpadPrefs.setEnabled(it, enabled) }
                    },
                    onLearningChange = { enabled ->
                        if (enabled) remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                        viewModel.setLearningMode(enabled)
                    },
                    menuExpanded = menuExpanded && screenActive,
                    onMenuChange = { menuExpanded = it },
                    learningHardwareReady = learningHardwareReady,
                    disabledLearningFeedback = disabledLearningFeedback.takeUnless { hasActiveOverlay }
                ) {
                    val transmitFeedback by viewModel.lastTransmitLog.collectAsStateWithLifecycle()
                    HardwareStatusButton(
                        transmitterType = transmitterType,
                        isReady = isHardwareReady,
                        forceMock = isForceMock,
                        onClick = { showTransmitterSheet = true },
                        transmitFeedback = transmitFeedback?.takeIf { it.isSuccess && screenActive },
                        onFeedbackFinished = { log ->
                            if (log.transmitterType != TransmitterType.MOCK) {
                                viewModel.dismissFeedback(log)
                            }
                        }
                    )
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // Keep non-AC panels explicit when commands are simulated instead of physically sent.
                ExpandSection(visible = isDemonstrating && !isLearningMode && profile != null && !profile.hasAcControlPanel()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            shape = CircleShape
                        ) {
                            Row(
                                modifier = Modifier
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .semantics(mergeDescendants = true) {
                                        liveRegion = LiveRegionMode.Polite
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Science,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(Spacing.compact))
                                Text(
                                    text = stringResource(R.string.control_simulation_mode),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }

                // Learning Mode Persistent Indicator Banner
                ExpandSection(visible = isLearningMode) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.School,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(Spacing.small))
                            Text(
                                text = stringResource(R.string.screen_learning_mode_banner),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { viewModel.toggleLearningMode() },
                                shapes = ButtonDefaults.shapes(),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
                            ) {
                                Text(stringResource(R.string.screen_exit))
                            }
                        }
                    }
                }

                // In-place Single Button Learning Dialog
                if (screenActive) learningDialogButton?.let { buttonToLearn ->
                    val learnerMgr = viewModel.learnerManager
                    val transmitterMgr = viewModel.transmitterManager
                    if (learnerMgr != null && transmitterMgr != null) {
                        SingleButtonLearningDialog(
                            button = buttonToLearn,
                            learnerManager = learnerMgr,
                            transmitterManager = transmitterMgr,
                            isSaving = isSavingButton,
                            saveError = learningError,
                            initialCapturedSignal = capturedLearningSignal?.takeIf { it.first == buttonToLearn.id }?.second,
                            onCaptureChanged = { signal -> viewModel.updateLearningCapture(buttonToLearn.id, signal) },
                            onDismissRequest = { viewModel.dismissLearningDialog() },
                            onSaveLearnedButton = { btn, signal ->
                                viewModel.saveLearnedButton(btn, signal) {
                                    org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(haptic, context)
                                }
                            }
                        )
                    }
                }

                if (profile == null) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isRepositoryLoaded) {
                            Text(stringResource(R.string.screen_remote_missing), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                } else {
                    RemoteControlPanels(
                        viewModel = viewModel,
                        profile = profile,
                        screenActive = screenActive,
                        isLearningMode = isLearningMode,
                        isTouchpadActive = isTouchpadActive,
                        resolvedTouchpadKeys = resolvedTouchpadKeys,
                        transmitterType = transmitterType,
                        explainUnavailable = explainUnavailable,
                        onChildOverlayOpenChanged = onChildOverlayOpenChanged,
                        onEdit = onEdit,
                        onInspectInvalidButton = { button ->
                            viewModel.clearReverifyState()
                            inspectedMatchButtonId = button.id
                        },
                        channelMacroState = favoriteChannelPanelState
                    )
                }
            }
        }
    }

    if (screenActive && showTransmitterSheet && viewModel.transmitterManager != null) {
        TransmitterSelectionBottomSheet(
            transmitterManager = viewModel.transmitterManager,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismissRequest = { showTransmitterSheet = false }
        )
    }

    var channelSaveError by remember(viewModel.remoteId) { mutableStateOf<UiText?>(null) }
    val editingChannelMacro = remember(remote, editingChannelMacroId) {
        val targetId = editingChannelMacroId ?: return@remember null
        remote?.favoriteChannels?.firstOrNull { it.id == targetId }
    }
    if (screenActive && (showAddChannelDialog || editingChannelMacro != null) && remote != null) {
        FavoriteChannelEditorDialog(
            initial = editingChannelMacro,
            availableDigits = availableDigits,
            onSave = { macro ->
                when (val result = viewModel.saveFavoriteChannel(macro)) {
                    FavoriteChannelSaveResult.Saved -> {
                        channelSaveError = null
                        org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(haptic, context)
                        showAddChannelDialog = false
                        editingChannelMacroId = null
                    }
                    is FavoriteChannelSaveResult.Failure -> {
                        org.qinyan.rimoat.ui.HapticHelper.performBoundaryReject(haptic, context)
                        channelSaveError = result.message
                    }
                }
            },
            onDelete = editingChannelMacro?.let { target ->
                {
                    viewModel.deleteFavoriteChannel(target.id)
                    channelSaveError = null
                    showAddChannelDialog = false
                    editingChannelMacroId = null
                }
            },
            onDismiss = {
                channelSaveError = null
                showAddChannelDialog = false
                editingChannelMacroId = null
            }
        )
    }
    val activeChannelSaveError = channelSaveError
    if (screenActive && activeChannelSaveError != null) {
        MotionAlertDialog(
            onDismissRequest = { channelSaveError = null },
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.9f)
                .testTag("fav_channel_save_error_dialog"),
            properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text(stringResource(R.string.control_fav_channel_save_failed)) },
            text = {
                SilenceWindowClickSounds()
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = activeChannelSaveError.resolve(context),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            },
            confirmButton = {
                FilledTonalButton(
                    onClick = { channelSaveError = null },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("fav_channel_save_error_close")
                ) {
                    Text(stringResource(R.string.screen_close))
                }
            }
        )
    }
}

private fun Context.findActivity(): Activity? {
    var context = this
    while (true) {
        if (context is Activity) return context
        if (context !is ContextWrapper) return null
        context = context.baseContext
    }
}
