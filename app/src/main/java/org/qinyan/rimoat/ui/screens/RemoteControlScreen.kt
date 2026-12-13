@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.runtime.setValue

import androidx.compose.runtime.getValue

import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import org.qinyan.rimoat.ui.components.ActionTooltip
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ScreenRotationMenuItem
import androidx.compose.material3.ButtonDefaults
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Surface
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.components.withPanelPresentation
import org.qinyan.rimoat.ui.components.acRawExtensionButtons
import org.qinyan.rimoat.ui.components.hasAcControlPanel
import org.qinyan.rimoat.i18n.localizedAcRawButtonLabel
import org.qinyan.rimoat.ui.components.RemoteControlPages
import org.qinyan.rimoat.ui.components.remoteExtraButtons
import org.qinyan.rimoat.ui.components.CenteredContent
import org.qinyan.rimoat.ui.components.LocalCompactRemoteButtons
import org.qinyan.rimoat.ui.components.rememberWideLayout
import androidx.compose.runtime.CompositionLocalProvider
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.ProvideExpandScrollHost
import org.qinyan.rimoat.ui.motion.expandScrollViewport
import org.qinyan.rimoat.ui.motion.rememberExpandScrollHost
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.StateFade
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.ui.components.compactExtensionsFit
import org.qinyan.rimoat.ui.components.AcPresetCard
import org.qinyan.rimoat.ui.components.ExtensionLayoutItem
import org.qinyan.rimoat.ui.components.extensionLayoutItem
import org.qinyan.rimoat.ui.components.labelRes
import org.qinyan.rimoat.data.visibleAcPresets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import org.qinyan.rimoat.ui.learning.SingleButtonLearningDialog
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.AcTempStepResult
import org.qinyan.rimoat.ui.components.HardwareVolumeKeyController
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.LocalHardwareVolumeKeyDispatcher
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.acButtonForAction
import org.qinyan.rimoat.ui.components.canInterceptHardwareVolumeKeys
import androidx.compose.material3.rememberModalBottomSheetState
import org.qinyan.rimoat.ui.components.TransmitFeedbackBanner
import org.qinyan.rimoat.ui.components.ExpressiveCompactTopBar
import org.qinyan.rimoat.ui.components.touchpadKeys
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel

@Composable
fun RemoteControlScreen(
    viewModel: RemoteControlViewModel,
    onBack: () -> Unit,
    volumeKeyMappingEnabled: Boolean? = null,
    externalOverlayActive: Boolean = false
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val fallbackVolumeKeyMappingFlow = remember(context) {
        (context.applicationContext as? IrRemoteApplication)?.themePreferences?.volumeKeyMapping
            ?: MutableStateFlow(false)
    }
    val collectedVolumeKeyMapping by fallbackVolumeKeyMappingFlow.collectAsStateWithLifecycle()
    val resolvedVolumeKeyMapping = volumeKeyMappingEnabled ?: collectedVolumeKeyMapping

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
                    RemotePanelEditor(
                        profile = profile,
                        available = available,
                        onSave = viewModel::savePanelLayout,
                        onBack = { showEditor = false },
                        saveError = panelSaveError,
                        saveAppError = viewModel.panelSaveAppError.collectAsStateWithLifecycle().value,
                        onRetrySave = viewModel::retrySavePanelLayout,
                        onDismissSaveError = viewModel::clearPanelSaveError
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
    val wide = rememberWideLayout()
    var selectedControlPage by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(0) }
    var showNumberPad by androidx.compose.runtime.saveable.rememberSaveable(viewModel.remoteId) { mutableStateOf(false) }
    val primaryScroll = rememberScrollState()
    val secondaryScroll = rememberScrollState()
    val regularListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val moreListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val remote by viewModel.remoteProfile.collectAsStateWithLifecycle()
    val isRepositoryLoaded by viewModel.isRepositoryLoaded.collectAsStateWithLifecycle()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val isHardwareReady by viewModel.isHardwareReady.collectAsStateWithLifecycle()
    val isForceMock by viewModel.isForceMock.collectAsStateWithLifecycle()
    val acState by viewModel.acState.collectAsStateWithLifecycle()
    val availableAcActions by viewModel.availableAcActions.collectAsStateWithLifecycle()
    val unavailableReasons by viewModel.acUnavailableReasons.collectAsStateWithLifecycle()
    val isDemonstrating by viewModel.isDemonstrating.collectAsStateWithLifecycle()
    val isTransmitting by viewModel.isTransmitting.collectAsStateWithLifecycle()
    val screenActive = isLifecycleResumed()
    val hostActivity = androidx.compose.ui.platform.LocalContext.current.findActivity()
    androidx.compose.runtime.LaunchedEffect(screenActive, viewModel) {
        if (screenActive && !visitRecorded) {
            onVisitRecorded()
            viewModel.onVisible()
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
    }
    androidx.compose.runtime.DisposableEffect(viewModel) {
        onDispose {
            if (hostActivity?.isChangingConfigurations != true) {
                viewModel.setLearningMode(false)
                if (viewModel.learningDialogButton.value != null) viewModel.dismissLearningDialog()
            }
        }
    }
    val isLearningMode by viewModel.isLearningMode.collectAsStateWithLifecycle()
    val learningDialogButton by viewModel.learningDialogButton.collectAsStateWithLifecycle()
    val capturedLearningSignal by viewModel.capturedLearningSignal.collectAsStateWithLifecycle()
    val operationError by viewModel.operationError.collectAsStateWithLifecycle()
    val operationAppError by viewModel.operationAppError.collectAsStateWithLifecycle()
    val panelSaveError by viewModel.panelSaveError.collectAsStateWithLifecycle()
    val panelSaveAppError by viewModel.panelSaveAppError.collectAsStateWithLifecycle()
    val learningError by viewModel.learningError.collectAsStateWithLifecycle()
    val isSavingButton by viewModel.isSavingButton.collectAsStateWithLifecycle()
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    val feedbackScope = rememberCoroutineScope()
    var showTransmitterSheet by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var unavailableDetail by remember { mutableStateOf<UnavailableControl?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var childOverlayCount by remember { mutableIntStateOf(0) }
    val onChildOverlayOpenChanged: (Boolean) -> Unit = remember {
        { open -> childOverlayCount = (childOverlayCount + if (open) 1 else -1).coerceAtLeast(0) }
    }
    val explainUnavailable: (RemoteButton, AcUnavailableReason) -> Unit = { button, reason ->
        feedbackScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val temperatureLimit = reason == AcUnavailableReason.TEMPERATURE_MINIMUM ||
                reason == AcUnavailableReason.TEMPERATURE_MAXIMUM
            val result = snackbarHostState.showSnackbar(
                message = if (temperatureLimit) context.getString(reason.messageResource())
                    else context.getString(R.string.control_unavailable_tapped, localizedButtonLabel(button)),
                actionLabel = if (temperatureLimit) null else context.getString(R.string.control_show_reason),
                withDismissAction = true,
                // Keep the explicit Reason/Close actions available while TalkBack traverses the panel.
                duration = if (temperatureLimit) androidx.compose.material3.SnackbarDuration.Short else androidx.compose.material3.SnackbarDuration.Indefinite)
            if (!temperatureLimit && result == androidx.compose.material3.SnackbarResult.ActionPerformed)
                unavailableDetail = UnavailableControl(button, reason)
        }
    }
    val hasActiveOverlay = externalOverlayActive ||
        learningDialogButton != null ||
        showTransmitterSheet ||
        unavailableDetail != null ||
        menuExpanded ||
        childOverlayCount > 0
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
            profileProvider = { viewModel.remoteProfile.value },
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
            ExpressiveCompactTopBar(
                title = remote?.name ?: stringResource(R.string.screen_remote),
                navigationIcon = {
                    ActionIconButton(stringResource(R.string.screen_back), onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.screen_back))
                    }
                },
                actions = {
                    if (resolvedTouchpadKeys != null) {
                        val touchpadLabel = stringResource(
                            if (isTouchpadActive) R.string.control_leave_touchpad else R.string.control_enter_touchpad
                        )
                        val touchpadState = stringResource(
                            if (isTouchpadActive) R.string.control_toggle_on else R.string.control_toggle_off
                        )
                        ActionTooltip(touchpadLabel) {
                            FilledTonalIconToggleButton(
                                checked = isTouchpadActive,
                                onCheckedChange = { enabled ->
                                    if (enabled) viewModel.setLearningMode(false)
                                    remote?.id?.let { touchpadPrefs.setEnabled(it, enabled) }
                                },
                                modifier = Modifier.semantics { stateDescription = touchpadState },
                                shapes = IconButtonDefaults.toggleableShapes(),
                                colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                                    containerColor = Color.Transparent,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            ) {
                                Icon(Icons.Rounded.TouchApp, contentDescription = touchpadLabel)
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    val learningLabel = stringResource(
                        if (isLearningMode) R.string.screen_leave_learning else R.string.control_enter_learning
                    )
                    val learningState = stringResource(if (isLearningMode) R.string.control_toggle_on else R.string.control_toggle_off)
                    ActionTooltip(learningLabel) {
                        FilledTonalIconToggleButton(
                            checked = isLearningMode,
                            onCheckedChange = { enabled ->
                                if (enabled) remote?.id?.let { touchpadPrefs.setEnabled(it, false) }
                                viewModel.setLearningMode(enabled)
                            },
                            modifier = Modifier.semantics { stateDescription = learningState },
                            shapes = IconButtonDefaults.toggleableShapes(),
                            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                                containerColor = Color.Transparent,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        ) {
                            Icon(if (isLearningMode) Icons.Rounded.Done else Icons.Rounded.School,
                                contentDescription = learningLabel)
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    val transmitFeedback by viewModel.lastTransmitLog.collectAsStateWithLifecycle()
                    HardwareStatusButton(
                        transmitterType = transmitterType,
                        isReady = isHardwareReady,
                        forceMock = isForceMock,
                        onClick = { showTransmitterSheet = true },
                        transmitFeedback = transmitFeedback?.takeIf { it.isSuccess && screenActive },
                        onFeedbackFinished = viewModel::dismissFeedback
                    )
                    Spacer(Modifier.width(4.dp))
                    Box {
                        ActionIconButton(stringResource(R.string.control_more_options), onClick = { menuExpanded = true }) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = null)
                        }
                        ExpressiveDropdownMenu(expanded = menuExpanded && screenActive,
                            onDismissRequest = { menuExpanded = false }) {
                            ExpressiveMenuItem(onClick = { menuExpanded = false; onEdit() },
                                text = { Text(stringResource(R.string.control_edit_panel)) },
                                leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                index = 0, count = 2)
                            ScreenRotationMenuItem(
                                onDismiss = { menuExpanded = false },
                                index = 1,
                                count = 2
                            )
                        }
                    }
                }
            )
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
                ProvideStandardMotionScheme {
                androidx.compose.runtime.key(profile.id) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                val acPanel = profile.hasAcControlPanel()
                val dynamicAc = acPanel && !profile.useStaticAcButtons && profile.acProtocolId != null
                val mainAc = MainAcActions
                val controls = rememberAcPanelControls(profile, availableAcActions, isLearningMode)
                val extras = remember(profile, acPanel) { if (acPanel) profile.buttons.filter { it.acAction !in mainAc } else remoteExtraButtons(profile) }
                val configuration = androidx.compose.ui.platform.LocalConfiguration.current
                val acMainActions = remember(controls, acPanel) { if (acPanel) controls.actions.filter { it in mainAc } else emptyList() }
                val acExtraItems = remember(profile, controls, acPanel, dynamicAc, configuration) {
                    if (acPanel) controls.actions.filter { it !in mainAc }.map { action ->
                        ExtensionLayoutItem(
                            label = context.getString(action.labelRes),
                            hasSelectionEntry = dynamicAc && org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty()
                        )
                    } + acRawExtensionButtons(profile).map {
                        ExtensionLayoutItem(localizedAcRawButtonLabel(it, context))
                    } else emptyList()
                }
                val acPresetItems = remember(profile, dynamicAc, isLearningMode, configuration) {
                    if (dynamicAc && !isLearningMode) profile.visibleAcPresets().map {
                        ExtensionLayoutItem(context.getString(it.labelRes), preset = true)
                    } else emptyList()
                }
                val inlineGroups = remember(extras, acExtraItems, acPresetItems, acPanel, configuration) {
                    if (acPanel) listOf(acExtraItems, acPresetItems)
                    else listOf(extras.map { it.extensionLayoutItem(localizedButtonLabel(it, context)) })
                }
                val leadingItems = remember(acMainActions, dynamicAc, configuration) {
                    acMainActions.map { action ->
                        ExtensionLayoutItem(
                            label = context.getString(action.labelRes),
                            hasSelectionEntry = dynamicAc && org.qinyan.rimoat.data.AcStateChoice.forAction(action).isNotEmpty()
                        )
                    }
                }
                val inline = !isLearningMode && compactExtensionsFit(
                    rowGroups = inlineGroups,
                    width = if (wide) maxWidth / 2 else maxWidth - 40.dp,
                    height = maxHeight,
                    leadingItems = leadingItems
                )
                val hasMore = if (acPanel) (acExtraItems.isNotEmpty() || acPresetItems.isNotEmpty()) || dynamicAc && isLearningMode else extras.isNotEmpty()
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
                        onOverlayOpenChanged = onChildOverlayOpenChanged
                    )
                } else {
                RemoteControlPages(hasMore = hasMore && !inline, selectedPage = selectedControlPage,
                    onPageSelected = { selectedControlPage = it }) { morePage ->
                CompositionLocalProvider(LocalCompactRemoteButtons provides false) {
                val panelItems: LazyListScope.() -> Unit = {
                    when (profile.category) {
                        DeviceCategory.TV -> {
                            tvRemoteItems(
                                profile = profile,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                onRepeatButton = { viewModel.repeatButton(it) }, morePage = morePage,
                                inlineExtensions = inline,
                                showNumberPad = showNumberPad, onNumberPadChange = { showNumberPad = it },
                                onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) }
                            )
                        }
                        DeviceCategory.AC -> {
                            if (!acPanel) {
                                genericRemoteItems(profile, viewModel::sendButton, viewModel::startLearningButton, isLearningMode, viewModel::repeatButton, morePage, inline, { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) }, onStartLearning = { viewModel.setLearningMode(true) }, onEdit = onEdit)
                            } else remoteItem("ac_controls") {
                            AcRemoteLayout(
                                profile = profile,
                                controls = controls,
                                acState = acState,
                                isDemonstrating = isDemonstrating,
                                onTogglePower = { viewModel.toggleAcPower() },
                                onTempUp = { viewModel.increaseTemp() },
                                onTempDown = { viewModel.decreaseTemp() },
                                onCycleMode = { viewModel.cycleAcMode() },
                                onCycleWind = { viewModel.cycleAcFanSpeed() },
                                availableActions = availableAcActions,
                                unavailableReasons = unavailableReasons,
                                onUnavailable = explainUnavailable,
                                inlineExtensions = inline,
                                onAction = { action, minutes -> viewModel.performAcAction(action, minutes) },
                                onLoadChoices = viewModel::availableAcChoices,
                                onSelectChoice = viewModel::selectAcState,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                isTransmitting = isTransmitting,
                                onRepeatButton = viewModel::repeatButton, morePage = morePage,
                                onOverlayOpenChanged = onChildOverlayOpenChanged
                            )
                            if (dynamicAc && (morePage || inline) && !isLearningMode) {
                                Spacer(Modifier.height(Spacing.large))
                                AcPresetCard(profile,
                                    onResend = viewModel::resendAcSettings, onPreset = viewModel::applyAcPreset)
                            }
                            }
                        }
                        DeviceCategory.FAN -> {
                            fanRemoteItems(
                                profile = profile,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                onRepeatButton = viewModel::repeatButton, morePage = morePage,
                                inlineExtensions = inline,
                                onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) }
                            )
                        }
                        else -> {
                            genericRemoteItems(
                                profile = profile,
                                onSendButton = { viewModel.sendButton(it) },
                                onLearnButton = { viewModel.startLearningButton(it) },
                                isLearningMode = isLearningMode,
                                onRepeatButton = viewModel::repeatButton, morePage = morePage,
                                inlineExtensions = inline,
                                onUnavailable = { explainUnavailable(it, AcUnavailableReason.MISSING_SIGNAL) },
                                onStartLearning = { viewModel.setLearningMode(true) }, onEdit = onEdit
                            )
                        }
                    }

                    remoteItem("footer") {
                        Spacer(modifier = Modifier.height(Spacing.section))
                    }
                }
                CenteredContent(Modifier.fillMaxSize()) {
                    val activeListState = if (morePage) moreListState else regularListState
                    val expandScrollHost = rememberExpandScrollHost(
                        activeListState,
                        topMargin = 8.dp,
                        bottomMargin = 16.dp
                    )
                    ProvideExpandScrollHost(expandScrollHost) {
                        LazyColumn(
                            state = activeListState,
                            modifier = Modifier.fillMaxSize().expandScrollViewport(expandScrollHost),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) { panelItems() }
                    }
                }
                }
                }
                }
                }
                }
                }
                }
                }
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
}

private val MainAcActions = setOf(
    AcAction.POWER_ON, AcAction.POWER_OFF, AcAction.TEMP_UP, AcAction.TEMP_DOWN,
    AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION
)

private fun resolveAcActionButton(profile: RemoteProfile, action: AcAction): RemoteButton {
    val bound = acButtonForAction(profile, action)
    return bound?.let { if (it.acAction == null) it.copy(acAction = action) else it }
        ?: RemoteButton(
            id = "ac_function_${action.name}",
            label = action.name,
            sourceKeyType = action.keyType,
            acAction = action
        )
}

private fun Activity.currentDisplayRotation(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display?.rotation ?: Surface.ROTATION_0
    } else {
        @Suppress("DEPRECATION")
        windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }

private fun Context.findActivity(): Activity? {
    var context = this
    while (true) {
        if (context is Activity) return context
        if (context !is ContextWrapper) return null
        context = context.baseContext
    }
}
