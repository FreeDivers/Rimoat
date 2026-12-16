package org.qinyan.rimoat.ui.learning

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.flow.first
import org.qinyan.rimoat.LocalNavigationLeaveCoordinator
import org.qinyan.rimoat.RegisterExternalLeaveInterceptor
import org.qinyan.rimoat.RegisterPopCleanup
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.ExpressiveCompactTopBar
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.ScreenRotationMenuItem
import org.qinyan.rimoat.ui.components.StandaloneScreenRotationScope
import org.qinyan.rimoat.ui.components.TransmitFeedbackBanner
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.backPreview
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.motionKey
import org.qinyan.rimoat.ui.screens.chooseCategoryTitle
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas

private enum class BrandPickerPurpose {
    REVIEW_BRAND,
    CATALOG_FALLBACK
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CustomRemoteWizardScreen(
    viewModel: CustomRemoteWizardViewModel,
    onBack: () -> Unit,
    onRemoteCreated: (RemoteProfile) -> Unit,
    onRemoteCreatedWithBounds: ((RemoteProfile, Rect?, String?) -> Unit)? = null,
    hideReviewPreviewCard: Boolean = false,
    routeKey: NavKey? = null,
    rotationScreenKey: String = "wizard",
    onSwitchToCatalogMatch: (() -> Unit)? = null
) {
    var pendingExternalProceed by remember { mutableStateOf<(() -> Unit)?>(null) }
    val leaveCoordinator = LocalNavigationLeaveCoordinator.current
    DisposableEffect(leaveCoordinator, pendingExternalProceed != null) {
        if (leaveCoordinator != null) {
            leaveCoordinator.isBlockingPromptVisible = pendingExternalProceed != null
        }
        onDispose {
            if (leaveCoordinator != null && pendingExternalProceed != null) {
                leaveCoordinator.isBlockingPromptVisible = false
            }
        }
    }
    if (routeKey != null) {
        RegisterPopCleanup(routeKey) { viewModel.discardDraft() }
        RegisterExternalLeaveInterceptor(routeKey) { destination, onProceed ->
            if (destination == routeKey) return@RegisterExternalLeaveInterceptor false
            if (viewModel.uiState.value.isRestoring || viewModel.uiState.value.isSaving) {
                viewModel.uiState.first { !it.isRestoring && !it.isSaving }
            }
            if (viewModel.uiState.value.hasDraftProgress) {
                viewModel.onScreenStopped()
                pendingExternalProceed = onProceed
                true
            } else {
                viewModel.discardDraft()
                false
            }
        }
    }
    StandaloneScreenRotationScope(
        isTargetRotationScreen = true,
        targetScreenKey = rotationScreenKey,
        transmitterManager = viewModel.transmitterManager,
        learnerManager = viewModel.learnerManager
    ) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val rooms by viewModel.rooms.collectAsStateWithLifecycle()
    val learner = viewModel.learnerState.collectAsStateWithLifecycle()
    val learnerType by viewModel.learnerType.collectAsStateWithLifecycle()
    val available by viewModel.isHardwareAvailable.collectAsStateWithLifecycle()
    val mock by viewModel.forceMockMode.collectAsStateWithLifecycle()
    val confirmed by viewModel.receiveConfirmed.collectAsStateWithLifecycle()
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val isTransmitterReady by viewModel.isTransmitterReady.collectAsStateWithLifecycle()
    val isTransmitterForceMock by viewModel.isTransmitterForceMock.collectAsStateWithLifecycle()
    val lastTransmitLog by viewModel.lastTransmitLog.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var addKey by rememberSaveable { mutableStateOf(false) }
    var keyName by rememberSaveable { mutableStateOf("") }
    var assignmentKeyId by rememberSaveable { mutableStateOf<String?>(null) }
    var assignmentAction by rememberSaveable { mutableStateOf<AcAction?>(null) }
    var pickReceiver by rememberSaveable { mutableStateOf(false) }
    var showTransmitterSheet by rememberSaveable { mutableStateOf(false) }
    val receiverDevices = viewModel.transmitterManager?.usbDevices?.collectAsStateWithLifecycle()?.value.orEmpty()
        .filter { it.transmitterType in receiverTypes }
    var brandPickerPurpose by rememberSaveable { mutableStateOf<BrandPickerPurpose?>(null) }
    val wide = rememberWideLayout()
    val active = isLifecycleResumed()
    val canOfferAcQuickMatch = viewModel.hasCatalogLibrary &&
        available &&
        learnerType != LearnerType.NONE &&
        learnerType != LearnerType.MOCK
    val startRecording = {
        val suggestion = state.suggestedAcAction(context)
        if (suggestion != null) {
            assignmentKeyId = state.currentKey?.id
            assignmentAction = suggestion
        } else {
            HapticHelper.performStartListening(haptic, context)
            viewModel.startLearningCurrentKey()
        }
    }
    val handleSwitchToCatalogMatch: () -> Unit = {
        viewModel.cancelCurrentKeyLearning()
        when {
            onSwitchToCatalogMatch != null -> onSwitchToCatalogMatch()
            viewModel.hasCatalogLibrary -> {
                val presetBrand = state.catalogBrand
                if (presetBrand != null) {
                    viewModel.openCatalogFallbackForBrand(presetBrand)
                } else {
                    brandPickerPurpose = BrandPickerPurpose.CATALOG_FALLBACK
                }
            }
            else -> {
                viewModel.discardDraft()
                onBack()
            }
        }
    }
    val savedRemote by viewModel.savedRemote.collectAsStateWithLifecycle()
    val onCreated by rememberUpdatedState(onRemoteCreated)
    val onCreatedWithBounds by rememberUpdatedState(onRemoteCreatedWithBounds)
    val latestActive by rememberUpdatedState(active)
    var previewCardBounds by remember { mutableStateOf<Rect?>(null) }
    var saveCompleted by remember { mutableStateOf(false) }
    val latestBrandLabel by rememberUpdatedState(
        state.catalogBrand?.displayText?.asString() ?: state.brand.trim().takeIf { it.isNotBlank() }
    )
    fun dispatchRemoteCreated(profile: RemoteProfile, capturedBounds: Rect?) {
        if (!latestActive || saveCompleted) return
        saveCompleted = true
        HapticHelper.performSaveSuccess(haptic, context)
        val withBounds = onCreatedWithBounds
        if (withBounds != null) {
            withBounds(profile, capturedBounds ?: previewCardBounds, latestBrandLabel)
        } else {
            onCreated(profile)
        }
    }
    LaunchedEffect(active, savedRemote) {
        if (active) savedRemote?.let { profile ->
            dispatchRemoteCreated(profile, previewCardBounds)
        }
    }
    DisposableEffect(viewModel) { onDispose { viewModel.onScreenStopped() } }
    org.qinyan.rimoat.ui.CancelOperationsOnStop(viewModel::onScreenStopped)
    CapturedSignalFeedback(state.currentKey, active) { HapticHelper.performCaptured(haptic, context) }
    if (active && pickReceiver) LearningReceiverDialog(
        devices = receiverDevices,
        onPermission = { viewModel.transmitterManager?.requestUsbPermission(it) },
        onUse = { viewModel.setForceMockMode(false); pickReceiver = false },
        onDismiss = { pickReceiver = false }
    )
    pendingExternalProceed?.let { proceed ->
        LeaveLearningDraftDialog(
            onConfirmDiscard = {
                pendingExternalProceed = null
                viewModel.discardDraft()
                proceed()
            },
            onDismiss = {
                pendingExternalProceed = null
            }
        )
    }
    BackHandler(enabled = active && (state.isSaving || state.isRestoring)) { }
    MotionContent(
        targetState = brandPickerPurpose != null,
        contentKey = { if (it) "brand" else "wizard" },
        isBack = { from, to -> from && !to },
        backTarget = if (brandPickerPurpose != null) false else null,
        onBack = { brandPickerPurpose = null },
        retainedSavedStateKeys = { if (it) setOf("wizard", "brand") else setOf("wizard") }
    ) { brandPage ->
    if (brandPage) {
        val currentPurpose = brandPickerPurpose
        WizardBrandPicker(
            viewModel = viewModel,
            state = state,
            wide = wide,
            onBack = { brandPickerPurpose = null },
            onCatalogBrandChosen = if (currentPurpose == BrandPickerPurpose.CATALOG_FALLBACK) {
                { chosenBrand ->
                    brandPickerPurpose = null
                    viewModel.openCatalogFallbackForBrand(chosenBrand)
                }
            } else null
        )
    } else {
    MotionContent(
        targetState = state,
        contentKey = { it.motionKey },
        isBack = { from, to -> to.step.ordinal < from.step.ordinal },
        backTarget = state.backPreview(),
        onBack = { viewModel.handleBack() },
        retainedSavedStateKeys = { current ->
            WizardStep.entries.filter { it.ordinal <= current.step.ordinal }.map { it.name }.toSet()
        }
    ) { page ->
        val portraitScroll = rememberLazyListState()
        val scrollBehavior = rememberContentTopAppBarScrollBehavior(
            portraitScroll, enabled = !wide && !page.isRestoring && page.step != WizardStep.LEARNING
        )
        ProvideExpressiveCanvas {
        Scaffold(
            modifier = Modifier.let { if (scrollBehavior != null) it.nestedScroll(scrollBehavior.nestedScrollConnection) else it },
            containerColor = ExpressiveSurface.canvas,
            snackbarHost = {
                if (page.step == WizardStep.LEARNING) {
                    TransmitFeedbackBanner(
                        log = lastTransmitLog?.takeUnless { it.isSuccess && it.transmitterType != TransmitterType.MOCK },
                        onDismissed = viewModel::dismissFeedback
                    )
                }
            },
            topBar = {
                val title = when (page.step) {
                    WizardStep.SETUP -> chooseCategoryTitle(page.catalogBrand)
                    WizardStep.LEARNING -> stringResource(R.string.screen_learn_buttons)
                    WizardStep.REVIEW -> stringResource(R.string.screen_save_remote)
                }
                val navIcon: @Composable () -> Unit = {
                    ActionIconButton(stringResource(R.string.screen_back), { if (!viewModel.handleBack()) onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                }
                if (page.step == WizardStep.LEARNING) {
                    ExpressiveCompactTopBar(
                        title = title,
                        navigationIcon = navIcon,
                        actions = {
                            HardwareStatusButton(
                                transmitterType = transmitterType,
                                isReady = isTransmitterReady,
                                forceMock = isTransmitterForceMock,
                                onClick = { showTransmitterSheet = true },
                                transmitFeedback = lastTransmitLog?.takeIf { it.isSuccess && active },
                                onFeedbackFinished = { log ->
                                    if (log.transmitterType != TransmitterType.MOCK) {
                                        viewModel.dismissFeedback(log)
                                    }
                                }
                            )
                            Spacer(Modifier.width(4.dp))
                            var menuExpanded by remember { mutableStateOf(false) }
                            Box {
                                ActionIconButton(
                                    stringResource(R.string.control_more_options),
                                    onClick = { menuExpanded = true }
                                ) {
                                    Icon(Icons.Rounded.MoreVert, contentDescription = null)
                                }
                                ExpressiveDropdownMenu(
                                    expanded = menuExpanded && active,
                                    onDismissRequest = { menuExpanded = false }
                                ) {
                                    ScreenRotationMenuItem(
                                        onDismiss = { menuExpanded = false },
                                        index = 0,
                                        count = 1
                                    )
                                }
                            }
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
            },
            bottomBar = {
                if (page.step == WizardStep.LEARNING && !wide) {
                    LearningKeyActions(
                        page = page,
                        available = available,
                        onRecord = startRecording,
                        onCancel = viewModel::cancelCurrentKeyLearning,
                        onSkip = viewModel::skipCurrentKey,
                        onConfirm = { viewModel.confirmCurrentKey() },
                        onTest = { HapticHelper.performTestEmit(haptic, context); viewModel.testTransmitCurrentKey() }
                    )
                }
            }
        ) { padding ->
            val fadeSpec = AppMotion.current.slowEffectsSpec<Float>()
            StateFade(page.isRestoring, Modifier.fillMaxSize(), enterSpec = fadeSpec, exitSpec = fadeSpec) { restoring ->
                if (restoring) {
                    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
                } else when (page.step) {
                    WizardStep.SETUP -> LearningSetupContent(
                        page = page,
                        onCategory = viewModel::selectApplianceTypeAndStart,
                        modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                        portraitScroll = portraitScroll
                    )
                    WizardStep.LEARNING -> LearningKeyWorkspace(
                        page = page,
                        learner = { learner.value },
                        learnerType = learnerType,
                        available = available,
                        receiveConfirmed = confirmed,
                        mock = mock,
                        onMock = { viewModel.setForceMockMode(it) },
                        onSelect = viewModel::selectKey,
                        onAdd = { keyName = ""; addKey = true },
                        onRecord = startRecording,
                        modifier = Modifier.fillMaxSize().padding(padding),
                        receiverNeedsPermission = receiverDevices.any { !it.granted },
                        onSelectReceiver = if (receiverDevices.isNotEmpty()) ({ pickReceiver = true }) else null,
                        onContinuousCaptureChange = viewModel::setContinuousCapture,
                        onFinishEarly = viewModel::finishEarly,
                        onSaveRealLearnedKeys = viewModel::finishWithRealLearnedKeys,
                        onSwitchToCatalogMatch = handleSwitchToCatalogMatch,
                        canOfferAcQuickMatch = canOfferAcQuickMatch,
                        onOpenAcQuickMatch = { viewModel.openAcQuickMatch(fromSetup = false) },
                        actions = {
                            LearningKeyActions(
                                page = page,
                                available = available,
                                onRecord = startRecording,
                                onCancel = viewModel::cancelCurrentKeyLearning,
                                onSkip = viewModel::skipCurrentKey,
                                onConfirm = { viewModel.confirmCurrentKey() },
                                onTest = { HapticHelper.performTestEmit(haptic, context); viewModel.testTransmitCurrentKey() },
                                inPane = true
                            )
                        }
                    )
                    WizardStep.REVIEW -> {
                        val layoutDirection = LocalLayoutDirection.current
                        val reviewFallbackName = learningDefaultRemoteName(page)
                        val reviewModifier = if (wide) {
                            Modifier.fillMaxSize().padding(padding)
                        } else {
                            Modifier
                                .fillMaxSize()
                                .padding(
                                    start = padding.calculateStartPadding(layoutDirection),
                                    top = padding.calculateTopPadding(),
                                    end = padding.calculateEndPadding(layoutDirection)
                                )
                                .consumeWindowInsets(padding)
                        }
                        LearningReviewContent(
                            page = page,
                            onContinue = viewModel::returnToLearning,
                            onSave = {
                                val capturedBounds = previewCardBounds
                                viewModel.saveRemote(
                                    fallbackName = reviewFallbackName,
                                    resolvePresetLabel = { preset -> context.getString(preset.labelRes) }
                                ) { profile ->
                                    dispatchRemoteCreated(profile, capturedBounds)
                                }
                            },
                            modifier = reviewModifier,
                            rooms = rooms,
                            onRoomChange = viewModel::setRoom,
                            portraitScroll = portraitScroll,
                            onNameChange = viewModel::setRemoteName,
                            onBrandChange = viewModel::setBrand,
                            onPickBrand = { brandPickerPurpose = BrandPickerPurpose.REVIEW_BRAND },
                            onPreviewBoundsCaptured = { previewCardBounds = it },
                            hidePreviewCard = hideReviewPreviewCard,
                            isSavingOverride = saveCompleted
                        )
                    }
                }
            }
        }
        }
    }
    if (active) state.acQuickMatch?.let { quickMatch ->
        WizardAcQuickMatchDialog(
            state = quickMatch,
            learnerState = { learner.value },
            onStartCapture = viewModel::startAcQuickMatchCapture,
            onCancelCapture = viewModel::cancelAcQuickMatchCapture,
            onSelectCandidate = viewModel::selectAcQuickMatchCandidate,
            onTestCandidate = viewModel::testAcQuickMatchCandidate,
            onAdoptCandidate = {
                viewModel.adoptAcQuickMatchCandidate { profile ->
                    dispatchRemoteCreated(profile, previewCardBounds)
                }
            },
            onProceedStaticLearning = viewModel::proceedToAcStaticLearning,
            onDismiss = viewModel::dismissAcQuickMatch
        )
    }
    if (active) state.catalogFallback?.let { fallback ->
        WizardCatalogFallbackDialog(
            state = fallback,
            applianceType = state.selectedApplianceType,
            onSelectModel = viewModel::selectCatalogFallbackModel,
            onTestModel = viewModel::testCatalogFallbackModel,
            onAdoptModel = {
                viewModel.adoptCatalogFallbackModel { profile ->
                    dispatchRemoteCreated(profile, previewCardBounds)
                }
            },
            onChangeBrand = {
                viewModel.dismissCatalogFallback()
                brandPickerPurpose = BrandPickerPurpose.CATALOG_FALLBACK
            },
            onDismiss = viewModel::dismissCatalogFallback
        )
    }
    if (active) state.pendingApplianceType?.let { type ->
        ChangeLearningTypeDialog(
            type = type,
            errorMessage = state.errorMessage,
            onKeep = { viewModel.confirmApplianceTypeChange(keepLearnedKeys = true) },
            onReset = { viewModel.confirmApplianceTypeChange(keepLearnedKeys = false) },
            onDismiss = viewModel::cancelApplianceTypeChange
        )
    }
    if (active && assignmentKeyId == state.currentKey?.id) assignmentAction?.let { action ->
        AssignLearningActionDialog(
            action = action,
            onAssign = {
                val id = assignmentKeyId
                assignmentKeyId = null
                assignmentAction = null
                if (id != null && viewModel.bindCustomKeyToAcAction(id, action)) {
                    HapticHelper.performStartListening(haptic, context)
                    viewModel.startLearningCurrentKey()
                }
            },
            onKeepCustom = {
                assignmentKeyId = null
                assignmentAction = null
                HapticHelper.performStartListening(haptic, context)
                viewModel.startLearningCurrentKey()
            },
            onDismiss = { assignmentKeyId = null; assignmentAction = null }
        )
    }
    if (active && addKey) {
        val isAc = state.selectedApplianceType == ApplianceType.AC
        WizardAddKeyDialog(
            keyName = keyName,
            onNameChange = { keyName = it },
            onAdd = { viewModel.addCustomKey(it, selectAdded = isAc) },
            onDismiss = { addKey = false },
            isAcSceneMode = isAc
        )
    }
    if (active && showTransmitterSheet) {
        viewModel.transmitterManager?.let { tm ->
            TransmitterSelectionBottomSheet(
                transmitterManager = tm,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                onDismissRequest = { showTransmitterSheet = false }
            )
        }
    }
    }
    }
    }
}
