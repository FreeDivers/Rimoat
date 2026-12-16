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
import org.qinyan.rimoat.data.supportsStaticButtonRepair
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.LocalThemePreferences
import org.qinyan.rimoat.ui.components.LocalTimerNowMillis
import org.qinyan.rimoat.ui.components.TransmitFeedbackBanner
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.defaultTimerNowMillis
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
import org.qinyan.rimoat.ui.viewmodel.hasPhysicalIrReceiver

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
                        onRepairButton = if (!isDynamicAc) {
                            { button ->
                                showEditor = false
                                viewModel.openButtonRepair(button.id)
                            }
                        } else null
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
                viewModel.cancelButtonRepair()
                viewModel.clearAcSyncNotice()
                if (viewModel.learningDialogButton.value != null) viewModel.dismissLearningDialog()
            }
        }
    }
    val isLearningMode by viewModel.isLearningMode.collectAsStateWithLifecycle()
    val learningDialogButton by viewModel.learningDialogButton.collectAsStateWithLifecycle()
    val capturedLearningSignal by viewModel.capturedLearningSignal.collectAsStateWithLifecycle()
    val reverifyState by viewModel.reverifyState.collectAsStateWithLifecycle()
    val repairState by viewModel.repairState.collectAsStateWithLifecycle()
    val learnerType by viewModel.learnerType.collectAsStateWithLifecycle()
    val isLearnerAvailable by viewModel.isLearnerAvailable.collectAsStateWithLifecycle()
    val isLearnerForceMock by viewModel.isLearnerForceMock.collectAsStateWithLifecycle()
    val isDemonstrating by viewModel.isDemonstrating.collectAsStateWithLifecycle()
    val operationError by viewModel.operationError.collectAsStateWithLifecycle()
    val operationAppError by viewModel.operationAppError.collectAsStateWithLifecycle()
    val panelSaveError by viewModel.panelSaveError.collectAsStateWithLifecycle()
    val panelSaveAppError by viewModel.panelSaveAppError.collectAsStateWithLifecycle()
    val learningError by viewModel.learningError.collectAsStateWithLifecycle()
    val isSavingButton by viewModel.isSavingButton.collectAsStateWithLifecycle()
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    val feedbackScope = rememberCoroutineScope()
    var showTransmitterSheet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showMatchSummarySheet by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
    var showAcSyncSheet by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
    var inspectedMatchButtonId by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf<String?>(null) }
    var actionMenuButtonId by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf<String?>(null) }
    var renamingButtonId by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf<String?>(null) }
    var unavailableDetail by remember { mutableStateOf<UnavailableControl?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var childOverlayCount by remember { mutableIntStateOf(0) }
    val currentAcState by viewModel.acState.collectAsStateWithLifecycle()
    val isStatefulAc = remote != null &&
        remote!!.hasAcControlPanel() &&
        !remote!!.useStaticAcButtons &&
        remote!!.acProtocolId != null
    androidx.compose.runtime.LaunchedEffect(isLearningMode, isStatefulAc) {
        if (isLearningMode || !isStatefulAc) {
            showAcSyncSheet = false
        }
        if (isLearningMode) {
            actionMenuButtonId = null
        }
    }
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
        repairState.isOpen ||
        showTransmitterSheet ||
        showMatchSummarySheet ||
        showAcSyncSheet ||
        inspectedMatchButtonId != null ||
        actionMenuButtonId != null ||
        renamingButtonId != null ||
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
            }
        )
    }
    val inspectedMatchButton = remember(remote, inspectedMatchButtonId) {
        val targetId = inspectedMatchButtonId ?: return@remember null
        remote?.buttons?.firstOrNull { it.id == targetId }
    }
    if (screenActive && inspectedMatchButton != null && remote != null) {
        val currentRemote = remote!!
        val canRepairStaticButton = currentRemote.supportsStaticButtonRepair(inspectedMatchButton)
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
            onRepair = if (canRepairStaticButton) {
                {
                    viewModel.clearReverifyState()
                    inspectedMatchButtonId = null
                    remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                    viewModel.openButtonRepair(inspectedMatchButton.id)
                }
            } else null,
            onDismiss = {
                viewModel.clearReverifyState()
                inspectedMatchButtonId = null
            }
        )
    }
    if (screenActive && repairState.isOpen) {
        if (repairState.isLearningCaptureOpen) {
            val buttonToRelearn = repairState.originalButtonSnapshot
            val learnerMgr = viewModel.learnerManager
            val transmitterMgr = viewModel.transmitterManager
            if (buttonToRelearn != null && learnerMgr != null && transmitterMgr != null) {
                SingleButtonLearningDialog(
                    button = buttonToRelearn,
                    learnerManager = learnerMgr,
                    transmitterManager = transmitterMgr,
                    confirmButtonLabelRes = R.string.button_repair_use_captured_signal,
                    onDismissRequest = { viewModel.closeRepairLearningCapture() },
                    onSaveLearnedButton = { _, signal ->
                        viewModel.acceptRepairLearnedSignal(signal)
                    }
                )
            }
        } else {
            val physicalReceiverReady = hasPhysicalIrReceiver(learnerType, isLearnerAvailable) &&
                viewModel.learnerManager != null &&
                viewModel.transmitterManager != null
            ButtonRepairDialog(
                profile = remote,
                state = repairState,
                hasPhysicalReceiver = physicalReceiverReady,
                isLearnerForceMock = isLearnerForceMock,
                canRefreshReceiver = viewModel.learnerManager != null,
                isDemonstratingTransmitter = isDemonstrating,
                onSelectOption = viewModel::selectRepairOption,
                onSendTrial = viewModel::sendRepairTrial,
                onTrialDidNotWork = viewModel::markRepairTrialDidNotWork,
                onConfirmSave = {
                    viewModel.confirmAndSaveRepair {
                        org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(haptic, context)
                    }
                },
                onReloadCandidates = viewModel::retryLoadRepairCandidates,
                onReloadConflict = viewModel::reloadButtonRepair,
                onStartPhysicalRelearn = viewModel::openRepairLearningCapture,
                onRefreshReceiver = viewModel::refreshIrReceiver,
                onExitDemoReceiver = viewModel::exitLearnerDemoMode,
                onOpenTransmitterSheet = if (viewModel.transmitterManager != null) {
                    { showTransmitterSheet = true }
                } else null,
                onReturnToLibrary = {
                    viewModel.cancelButtonRepair()
                    onBack()
                },
                onDismiss = viewModel::cancelButtonRepair,
                onOpenBrandPicker = viewModel::openRepairBrandPicker,
                onCloseBrandPicker = viewModel::closeRepairBrandPicker,
                onSelectLookupCategory = viewModel::selectRepairLookupCategory,
                onUpdateBrandQuery = viewModel::updateRepairBrandQuery,
                onSelectTemporaryFunctionKey = viewModel::selectRepairTemporaryFunctionKey,
                onApplyTemporaryBrand = viewModel::applyTemporaryRepairBrand,
                onClearTemporaryBrand = viewModel::clearTemporaryRepairBrand
            )
        }
    }
    val activeOperationError = operationAppError ?: operationError?.let { AppError.Resource(it) }
    androidx.compose.runtime.LaunchedEffect(screenActive, activeOperationError, learningDialogButton) {
        if (screenActive && learningDialogButton == null) activeOperationError?.let { appError ->
            val result = snackbarHostState.showAppError(context, appError)
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                when (val action = appError.action) {
                    is ErrorAction.Learn -> viewModel.learnButtonById(action.buttonId)
                    is ErrorAction.Reload -> viewModel.reloadAcCapabilities()
                    is ErrorAction.Retry -> viewModel.retrySaveAcSettings()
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
                    onCalibrateAc = if (isStatefulAc && !isLearningMode) {
                        {
                            viewModel.clearAcSyncNotice()
                            showAcSyncSheet = true
                        }
                    } else null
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
                        onButtonActionMenu = if (!isLearningMode) {
                            { button ->
                                if (remote?.supportsStaticButtonRepair(button) == true) {
                                    actionMenuButtonId = button.id
                                }
                            }
                        } else null,
                        onOpenAcSyncSheet = if (isStatefulAc && !isLearningMode) {
                            {
                                viewModel.clearAcSyncNotice()
                                showAcSyncSheet = true
                            }
                        } else null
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

    val actionMenuButton = remember(remote, actionMenuButtonId) {
        val targetId = actionMenuButtonId ?: return@remember null
        remote?.buttons?.firstOrNull { it.id == targetId }
    }
    if (screenActive && actionMenuButton != null && remote != null) {
        val currentRemote = remote!!
        val canRepair = currentRemote.supportsStaticButtonRepair(actionMenuButton)
        val canLearn = viewModel.learnerManager != null && viewModel.transmitterManager != null
        StaticButtonActionSheet(
            button = actionMenuButton,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismiss = { actionMenuButtonId = null },
            onCatalogRepair = if (canRepair) {
                {
                    actionMenuButtonId = null
                    remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                    viewModel.openButtonRepair(actionMenuButton.id)
                }
            } else null,
            onIrLearn = if (canLearn) {
                {
                    actionMenuButtonId = null
                    remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                    viewModel.startLearningButton(actionMenuButton)
                }
            } else null,
            onRename = {
                val targetId = actionMenuButton.id
                actionMenuButtonId = null
                renamingButtonId = targetId
            }
        )
    }

    val renamingButton = remember(remote, renamingButtonId) {
        val targetId = renamingButtonId ?: return@remember null
        remote?.buttons?.firstOrNull { it.id == targetId }
    }
    if (screenActive && renamingButton != null) {
        RenameButtonDialog(
            initialLabel = localizedButtonLabel(renamingButton, context),
            onConfirm = { newLabel ->
                val targetId = renamingButton.id
                renamingButtonId = null
                viewModel.renameButton(targetId, newLabel) {
                    HapticHelper.performSaveSuccess(haptic, context)
                }
            },
            onDismiss = { renamingButtonId = null }
        )
    }

    if (screenActive && showAcSyncSheet && isStatefulAc) {
        val resolvedAcState by viewModel.resolvedAcState.collectAsStateWithLifecycle()
        val protocolDeclaredActions by viewModel.protocolDeclaredAcActions.collectAsStateWithLifecycle()
        val availableAcActions by viewModel.availableAcActions.collectAsStateWithLifecycle()
        val acUnavailableReasons by viewModel.acUnavailableReasons.collectAsStateWithLifecycle()
        val supportedAcModes by viewModel.supportedAcModes.collectAsStateWithLifecycle()
        val isTransmitting by viewModel.isTransmitting.collectAsStateWithLifecycle()
        val isCalibratingAc by viewModel.isCalibratingAc.collectAsStateWithLifecycle()
        val acSyncNotice by viewModel.acSyncNotice.collectAsStateWithLifecycle()
        AcStateSyncBottomSheet(
            resolvedState = resolvedAcState,
            protocolDeclaredActions = protocolDeclaredActions,
            availableActions = availableAcActions,
            unavailableReasons = acUnavailableReasons,
            supportedModes = supportedAcModes,
            isDemonstrating = isDemonstrating,
            isTransmitting = isTransmitting,
            isCalibrating = isCalibratingAc,
            notice = acSyncNotice,
            nowMillis = viewModel.timerNowMillis ?: ::defaultTimerNowMillis,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onCalibrateLocally = { target ->
                viewModel.calibrateAcSettingsLocally(target) {
                    org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(haptic, context)
                    showAcSyncSheet = false
                }
            },
            onSendTarget = { target ->
                viewModel.sendAcTargetSettings(target) {
                    showAcSyncSheet = false
                }
            },
            onSendExplicitPower = { powerOn ->
                viewModel.sendExplicitAcPower(powerOn) {
                    showAcSyncSheet = false
                }
            },
            onRetryPendingSave = viewModel::retrySaveAcSettings,
            onDismiss = {
                viewModel.clearAcSyncNotice()
                showAcSyncSheet = false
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
