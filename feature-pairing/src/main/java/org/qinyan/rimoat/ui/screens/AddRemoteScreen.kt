@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import androidx.activity.compose.BackHandler
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.rememberAddRemoteRotationState
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.backPreview
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.TransmitFeedbackBanner
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.CaptureMatchState
import org.qinyan.rimoat.ui.viewmodel.isPhysicalReceiverReady
import org.qinyan.rimoat.ui.viewmodel.supportsBrandKindFilter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import org.qinyan.rimoat.ui.components.ExpressiveCompactTopBar
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddRemoteScreen(
    viewModel: AddRemoteViewModel,
    onBack: () -> Unit,
    onRemoteCreated: (RemoteProfile) -> Unit,
    onRemoteCreatedWithBounds: ((RemoteProfile, Rect?, String?) -> Unit)? = null,
    hideConfirmPreviewCard: Boolean = false,
    learnerManager: IrLearnerManager? = viewModel.learnerManager
) {
    val liveUiState by viewModel.uiState.collectAsStateWithLifecycle()
    val transmitterType by viewModel.transmitterManager.transmitterType.collectAsStateWithLifecycle()
    val isHardwareReady by viewModel.transmitterManager.isReady.collectAsStateWithLifecycle()
    val isForceMock by viewModel.transmitterManager.forceMockMode.collectAsStateWithLifecycle()
    val lastTransmitLog by viewModel.lastTransmitLog.collectAsStateWithLifecycle()
    val activeLearnerManager = learnerManager ?: viewModel.learnerManager
    val learnerType = activeLearnerManager?.learnerType?.collectAsStateWithLifecycle()?.value ?: LearnerType.NONE
    val isLearnerAvailable = activeLearnerManager?.isAvailable?.collectAsStateWithLifecycle()?.value ?: false
    val isLearnerForceMock = activeLearnerManager?.forceMockMode?.collectAsStateWithLifecycle()?.value ?: false
    val hasPhysicalReceiver = activeLearnerManager != null &&
        isPhysicalReceiverReady(learnerType, isLearnerAvailable, isLearnerForceMock)

    val screenActive = isLifecycleResumed()
    val rotationState = rememberAddRemoteRotationState(viewModel.uiState)
    val settledUiState = remember { object { var value = liveUiState } }
    val previousState = settledUiState.value
    val uiState = if (screenActive ||
        (previousState.sessionRevision == liveUiState.sessionRevision && previousState.isLoading)) {
        liveUiState
    } else {
        previousState
    }
    androidx.compose.runtime.SideEffect { settledUiState.value = uiState }

    org.qinyan.rimoat.ui.components.StandaloneScreenRotationScope(
        isTargetRotationScreen = rotationState.step == AddRemoteStep.WIZARD,
        targetScreenKey = if (rotationState.step == AddRemoteStep.WIZARD) "add_matching:${rotationState.brandIdx ?: 0}" else "",
        transmitterManager = viewModel.transmitterManager
    ) {

    val errorSnackbar = remember { androidx.compose.material3.SnackbarHostState() }
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val showErrorInSnackbar = uiState.step != AddRemoteStep.CONFIRM
    org.qinyan.rimoat.ui.CancelOperationsOnStop(viewModel::onScreenStopped)
    androidx.compose.runtime.LaunchedEffect(screenActive, showErrorInSnackbar, uiState.error, uiState.errorAction) {
        if (screenActive && showErrorInSnackbar) uiState.error?.let { error ->
            val result = errorSnackbar.showAppError(context, AppError.Resource(error, uiState.errorAction))
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                when (uiState.errorAction) {
                    is ErrorAction.Retry, is ErrorAction.Reload -> viewModel.retryLastAction()
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    else -> Unit
                }
            }
            viewModel.dismissError(error)
        }
    }
    var showTransmitterSheet by rememberSaveable { mutableStateOf(false) }

    var showRestart by rememberSaveable { mutableStateOf(false) }
    if (showRestart && screenActive) MotionAlertDialog(
        onDismissRequest = { showRestart = false },
        title = { Text(stringResource(R.string.pairing_restart)) },
        text = { Text(stringResource(R.string.pairing_restart_message)) },
        confirmButton = {
            Button(
                onClick = {
                    HapticHelper.performRemoteClick(haptic, context)
                    showRestart = false
                    viewModel.restartMatching()
                },
                colors = expressiveDestructiveButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.pairing_restart)) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(

                onClick = { showRestart = false },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.screen_cancel)) }
        }
    )
    val wide = rememberWideLayout()
    var saveCompleted by remember(uiState.sessionRevision) { mutableStateOf(false) }
    var previewCardBounds by remember { mutableStateOf<Rect?>(null) }
    val blocked = uiState.isSaving ||
        uiState.isSendingTest ||
        saveCompleted ||
        uiState.captureMatchState is CaptureMatchState.Searching
    BackHandler(enabled = screenActive && blocked) { }
    MotionContent(
        targetState = uiState,
        contentKey = { it.step.name },
        isBack = { from, to -> to.step.ordinal < from.step.ordinal },
        backTarget = if (blocked) null else uiState.backPreview(),
        onBack = { viewModel.handleBack() },
        discardSavedStateOnExit = { it.step == AddRemoteStep.CONFIRM },
        retainedSavedStateKeys = { state ->
            AddRemoteStep.entries.filter { it.ordinal <= state.step.ordinal }.map { it.name }.toSet()
        }
    ) { stepState ->
        val title = when (stepState.step) {
            AddRemoteStep.CATEGORY -> chooseCategoryTitle(stepState.lockedBrand)
            AddRemoteStep.BRAND -> stringResource(
                R.string.screen_choose_brand_category,
                stepState.selectedCategory?.displayName(context).orEmpty()
            )
            AddRemoteStep.WIZARD -> stringResource(
                R.string.screen_match_brand,
                stepState.selectedBrand?.displayName(context).orEmpty()
            )
            AddRemoteStep.CONFIRM -> stringResource(R.string.screen_save_remote)
        }

        val categoryGridState = rememberLazyGridState()
        val brandListState = rememberSaveable(
            stepState.sessionRevision,
            stepState.selectedCategory?.id,
            stepState.brandSearchQuery,
            stepState.brandKindFilter,
            saver = LazyListState.Saver
        ) { LazyListState() }
        val scrollContent = when (stepState.step) {
            AddRemoteStep.CATEGORY -> categoryGridState.takeUnless {
                stepState.isLoading && stepState.categories.isEmpty()
            }
            AddRemoteStep.BRAND -> brandListState.takeIf { stepState.brands.isNotEmpty() }
            else -> null
        }
        val scrollBehavior = rememberContentTopAppBarScrollBehavior(scrollContent, enabled = !wide)
        ProvideExpressiveCanvas {
        Scaffold(
            modifier = Modifier.let { if (scrollBehavior != null) it.nestedScroll(scrollBehavior.nestedScrollConnection) else it },
            containerColor = ExpressiveSurface.canvas,
            snackbarHost = {
                Column {
                    if (stepState.step == AddRemoteStep.WIZARD) TransmitFeedbackBanner(
                        log = lastTransmitLog?.takeUnless { it.isSuccess && it.transmitterType != TransmitterType.MOCK },
                        onDismissed = viewModel::dismissFeedback
                    )
                    org.qinyan.rimoat.ui.components.AppSnackbarHost(errorSnackbar)
                }
            },
            bottomBar = {
                if (stepState.step == AddRemoteStep.WIZARD && !wide) {
                    CodeMatchingActions(stepState, onMatched = {
                        HapticHelper.performRemoteClick(haptic, context)
                        viewModel.proceedToConfirm()
                    }, onConfirmTest = viewModel::confirmTest)
                }
            },
            topBar = {
                val navIcon: @Composable () -> Unit = {
                    ActionIconButton(stringResource(R.string.screen_back), {
                        if (!viewModel.handleBack()) {
                            onBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                }
                if (stepState.step == AddRemoteStep.WIZARD) {
                    ExpressiveCompactTopBar(
                        title = title,
                        navigationIcon = navIcon,
                        actions = {
                            if (hasPhysicalReceiver) {
                                ActionIconButton(
                                    stringResource(R.string.pairing_capture_match_title),
                                    onClick = {
                                        HapticHelper.performSelection(haptic, context)
                                        viewModel.startCaptureMatch(activeLearnerManager)
                                    },
                                    enabled = !blocked && !stepState.isLoading
                                ) {
                                    Icon(Icons.Rounded.Sensors, contentDescription = null)
                                }
                                Spacer(Modifier.width(4.dp))
                            }
                            org.qinyan.rimoat.ui.components.ScreenRotationIconButton()
                            Spacer(Modifier.width(4.dp))
                            ActionIconButton(
                                stringResource(R.string.pairing_restart),
                                onClick = {
                                    HapticHelper.performSelection(haptic, context)
                                    showRestart = true
                                },
                                enabled = !blocked && !stepState.isLoading
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = null)
                            }
                            Spacer(Modifier.width(4.dp))
                            HardwareStatusButton(
                                transmitterType = transmitterType,
                                isReady = isHardwareReady,
                                forceMock = isForceMock,
                                onClick = { showTransmitterSheet = true },
                                transmitFeedback = lastTransmitLog?.takeIf { it.isSuccess && screenActive },
                                onFeedbackFinished = { log ->
                                    if (log.transmitterType != TransmitterType.MOCK) {
                                        viewModel.dismissFeedback(log)
                                    }
                                }
                            )
                        }
                    )
                } else {
                    ExpressivePageTopBar(
                        title = title,
                        wide = wide,
                        scrollBehavior = scrollBehavior,
                        navigationIcon = navIcon
                    )
                }
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                when (stepState.step) {
                    AddRemoteStep.CATEGORY -> {
                        CategorySelectionView(
                            categories = stepState.categories,
                            isLoading = stepState.isLoading,
                            categoryGridState = categoryGridState,
                            headerContent = if (hasPhysicalReceiver) {
                                {
                                    CaptureMatchEntryCard(
                                        subtitle = stringResource(R.string.pairing_capture_match_subtitle_all),
                                        enabled = !blocked && !stepState.isLoading,
                                        onClick = {
                                            HapticHelper.performRemoteClick(haptic, context)
                                            viewModel.startCaptureMatch(activeLearnerManager)
                                        }
                                    )
                                }
                            } else {
                                null
                            },
                            onCategoryClick = { cat ->
                                HapticHelper.performRemoteClick(haptic, context)
                                viewModel.selectCategory(cat)
                            }
                        )
                    }
                    AddRemoteStep.BRAND -> {
                        val showBrandKindFilter = stepState.selectedCategory.supportsBrandKindFilter()
                        val showAccessory = showBrandKindFilter || hasPhysicalReceiver
                        BrandSelectionView(
                            brands = stepState.brands,
                            listState = brandListState,
                            searchQuery = stepState.brandSearchQuery,
                            category = stepState.selectedCategory,
                            isLoading = stepState.isLoading,
                            onSearchChange = { viewModel.searchBrand(it) },
                            onBrandClick = { brand ->
                                HapticHelper.performRemoteClick(haptic, context)
                                viewModel.selectBrand(brand)
                            },
                            precomputedGroupsCn = stepState.brandGroupsCn,
                            precomputedGroupsEn = stepState.brandGroupsEn,
                            searchAccessory = if (showAccessory) {
                                {
                                    Column {
                                        if (showBrandKindFilter) {
                                            BrandKindFilterBar(
                                                selectedFilter = stepState.brandKindFilter,
                                                onFilterSelected = viewModel::setBrandKindFilter,
                                                enabled = !blocked && !stepState.isLoading,
                                                wide = wide
                                            )
                                        }
                                        if (hasPhysicalReceiver) {
                                            CaptureMatchEntryCard(
                                                subtitle = stepState.selectedCategory?.displayName(context)
                                                    ?.takeIf(String::isNotBlank)
                                                    ?.let { categoryLabel ->
                                                        stringResource(R.string.pairing_capture_match_subtitle_category, categoryLabel)
                                                    } ?: stringResource(R.string.pairing_capture_match_subtitle_all),
                                                enabled = !blocked && !stepState.isLoading,
                                                onClick = {
                                                    HapticHelper.performRemoteClick(haptic, context)
                                                    viewModel.startCaptureMatch(activeLearnerManager)
                                                },
                                                modifier = Modifier.padding(
                                                    horizontal = if (wide) Spacing.small else Spacing.large,
                                                    vertical = Spacing.compact
                                                )
                                            )
                                        }
                                    }
                                }
                            } else {
                                null
                            }
                        )
                    }
                    AddRemoteStep.WIZARD -> {
                        CodeMatchingWizardView(
                            state = stepState,
                            onTestKey = { btn ->
                                viewModel.testSignal(btn)
                            },
                            onNextModel = {
                                HapticHelper.performRemoteClick(haptic, context)
                                viewModel.nextModel()
                            },
                            onPrevModel = {
                                HapticHelper.performRemoteClick(haptic, context)
                                viewModel.prevModel()
                            },
                            onConfirmTest = viewModel::confirmTest,
                            onSelectModel = { index ->
                                HapticHelper.performRemoteClick(haptic, context)
                                viewModel.selectModel(index)
                            },
                            onRetryNoResponse = {
                                viewModel.retryNoResponse()
                            },
                            onSkipNoResponse = {
                                HapticHelper.performSelection(haptic, context)
                                viewModel.skipNoResponse()
                            },
                            onUndoFeedback = {
                                HapticHelper.performSelection(haptic, context)
                                viewModel.undoLastFeedback()
                            },
                            onRestoreCandidates = {
                                HapticHelper.performSelection(haptic, context)
                                viewModel.restoreAllCandidates()
                            },
                            showActions = wide,
                            onMatched = {
                                HapticHelper.performRemoteClick(haptic, context)
                                viewModel.proceedToConfirm()
                            }
                        )
                    }
                    AddRemoteStep.CONFIRM -> {
                        val rooms by viewModel.rooms.collectAsStateWithLifecycle()
                        val brandLabel = (stepState.currentRemote?.brandDisplayName(context)
                            ?: stepState.selectedBrand?.displayName(context))
                            ?.takeIf(String::isNotBlank)
                        ConfirmRemoteView(
                            rooms = rooms,
                            onRoomChange = viewModel::updateRoom,
                            modifier = Modifier.consumeWindowInsets(padding),
                            state = stepState,
                            onNameChange = { viewModel.updateCustomName(it) },
                            onDismissError = { stepState.error?.let(viewModel::dismissError) },
                            onPreviewBoundsCaptured = { previewCardBounds = it },
                            hidePreviewCard = hideConfirmPreviewCard,
                            isSavingOverride = saveCompleted,
                            onSave = {
                                HapticHelper.performRemoteClick(haptic, context)
                                val capturedBounds = previewCardBounds
                                viewModel.saveRemote(stepState.displayRemoteName(context)) { profile ->
                                    saveCompleted = true
                                    if (onRemoteCreatedWithBounds != null) {
                                        onRemoteCreatedWithBounds(profile, capturedBounds, brandLabel)
                                    } else {
                                        onRemoteCreated(profile)
                                    }
                                }
                            }
                        )
                    }
                }

            }
        }
        }
    }
    if (showTransmitterSheet && isLifecycleResumed()) {
        org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet(
            transmitterManager = viewModel.transmitterManager,
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
            onDismissRequest = { showTransmitterSheet = false }
        )
    }
    if (uiState.captureMatchState != CaptureMatchState.Idle && screenActive) {
        CaptureMatchDialog(
            state = uiState.captureMatchState,
            onRetry = {
                HapticHelper.performSelection(haptic, context)
                viewModel.startCaptureMatch(activeLearnerManager)
            },
            onDismiss = {
                HapticHelper.performSelection(haptic, context)
                viewModel.dismissCaptureMatch()
            }
        )
    }
    }
}
