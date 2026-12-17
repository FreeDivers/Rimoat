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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
import org.qinyan.rimoat.data.hasMatchInspectionContext
import org.qinyan.rimoat.data.supportsComboRemoteLinking
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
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
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing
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
    val allRemotes by viewModel.allRemotes.collectAsStateWithLifecycle()
    val resolvedComboTargets by viewModel.resolvedComboTargets.collectAsStateWithLifecycle()
    val effectiveControlProfile by viewModel.effectiveControlProfile.collectAsStateWithLifecycle()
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
        active = screenActive
    )
    val feedbackScope = rememberCoroutineScope()
    var showTransmitterSheet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showMatchSummarySheet by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
    var showComboLinkingSheet by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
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
        showMatchSummarySheet ||
        showComboLinkingSheet ||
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

    val displayBase = if (isLearningMode) remote else (effectiveControlProfile ?: remote)
    val presentationKey = remember(displayBase) {
        displayBase?.copy(updatedAt = 0L, lastUsedAt = 0L, lastSentAt = 0L)
    }
    val profile = remember(presentationKey, isLearningMode) {
        displayBase?.let { if (isLearningMode) it else it.withPanelPresentation() }
    }
    val touchpadPrefs = remember(context) { RemoteTouchpadPreferences.get(context) }
    val enabledTouchpadIds by touchpadPrefs.enabledRemoteIds.collectAsStateWithLifecycle()
    val resolvedTouchpadKeys = remember(presentationKey, profile) {
        val raw = displayBase ?: return@remember null
        touchpadKeys(raw, profile ?: raw)
    }
    val availableDigits = remember(remote, resolvedComboTargets) {
        val raw = remote ?: return@remember emptySet()
        resolveComboDigitButtons(raw, resolvedComboTargets).keys
    }
    val comboPanelState = remember(resolvedComboTargets, viewModel) {
        ComboPanelState(
            targets = resolvedComboTargets,
            onSendAuxiliaryButton = viewModel::sendAuxiliaryComboButton,
            onOpenLinkingSheet = {
                viewModel.setLearningMode(false)
                showComboLinkingSheet = true
            }
        )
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
                    TransmitFeedbackBanner(log = lastTransmitLog?.takeUnless { it.isSuccess }, onDismissed = viewModel::dismissFeedback)
                    org.qinyan.rimoat.ui.components.AppSnackbarHost(snackbarHostState)
                }
            },
            topBar = {
                val hasMatchInspection = remote?.hasMatchInspectionContext() == true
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
                    onInspectMatchResults = if (hasMatchInspection) {
                        {
                            viewModel.setLearningMode(false)
                            showMatchSummarySheet = true
                        }
                    } else null,
                    onOpenComboLinking = if (remote?.supportsComboRemoteLinking() == true) {
                        {
                            viewModel.setLearningMode(false)
                            showComboLinkingSheet = true
                        }
                    } else null,
                    activeComboCount = resolvedComboTargets.activeCount,
                    learningHardwareReady = learningHardwareReady,
                    disabledLearningFeedback = disabledLearningFeedback
                ) {
                    val transmitFeedback by viewModel.lastTransmitLog.collectAsStateWithLifecycle()
                    HardwareStatusButton(
                        transmitterType = transmitterType,
                        isReady = isHardwareReady,
                        forceMock = isForceMock,
                        onClick = { showTransmitterSheet = true },
                        transmitFeedback = transmitFeedback?.takeIf { it.isSuccess && screenActive },
                        onFeedbackFinished = viewModel::dismissFeedback
                    )
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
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
                        comboState = comboPanelState,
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

    if (screenActive && showMatchSummarySheet && remote != null) {
        MatchConclusionsBottomSheet(
            profile = remote!!,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismiss = { showMatchSummarySheet = false },
            onSelectButton = { button ->
                showMatchSummarySheet = false
                viewModel.clearReverifyState()
                inspectedMatchButtonId = button.id
            }
        )
    }

    if (screenActive && showComboLinkingSheet && remote != null) {
        ComboRemoteLinkingBottomSheet(
            primary = remote!!,
            allRemotes = allRemotes,
            resolvedTargets = resolvedComboTargets,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onUpdateBindings = viewModel::saveComboBindings,
            onDismiss = { showComboLinkingSheet = false }
        )
    }

    val editingChannelMacro = remember(remote, editingChannelMacroId) {
        val targetId = editingChannelMacroId ?: return@remember null
        remote?.favoriteChannels?.firstOrNull { it.id == targetId }
    }
    if (screenActive && (showAddChannelDialog || editingChannelMacro != null) && remote != null) {
        FavoriteChannelEditorDialog(
            initial = editingChannelMacro,
            availableDigits = availableDigits,
            onSave = { macro ->
                viewModel.saveFavoriteChannel(macro)
                org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(haptic, context)
                showAddChannelDialog = false
                editingChannelMacroId = null
            },
            onDelete = editingChannelMacro?.let { target ->
                {
                    viewModel.deleteFavoriteChannel(target.id)
                    showAddChannelDialog = false
                    editingChannelMacroId = null
                }
            },
            onDismiss = {
                showAddChannelDialog = false
                editingChannelMacroId = null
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
