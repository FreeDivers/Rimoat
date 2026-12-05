package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.ui.components.contentWidth

import org.qinyan.rimoat.R

import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.defaultLearningLabelRes
import org.qinyan.rimoat.i18n.labelRes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.components.getCategoryIcon
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.screens.RemoteCardContent
import org.qinyan.rimoat.ui.screens.chooseCategoryTitle

@Composable
internal fun ApplianceType.label(): String = stringResource(when (this) {
    ApplianceType.TV -> R.string.screen_category_tv
    ApplianceType.AC -> R.string.screen_category_ac
    ApplianceType.FAN -> R.string.screen_category_fan
    ApplianceType.AUDIO -> R.string.screen_category_audio
    ApplianceType.PROJECTOR -> R.string.screen_category_projector
    ApplianceType.SET_TOP_BOX -> R.string.screen_category_set_top_box
    ApplianceType.DVD -> R.string.screen_category_dvd
    ApplianceType.CAMERA -> R.string.screen_category_camera
    ApplianceType.LIGHT -> R.string.screen_category_light
    ApplianceType.STREAMING_BOX -> R.string.screen_category_streaming_box
    ApplianceType.IPTV -> R.string.screen_category_iptv
    ApplianceType.CUSTOM -> R.string.screen_category_custom
})

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CustomRemoteWizardScreen(
    viewModel: CustomRemoteWizardViewModel,
    onBack: () -> Unit,
    onRemoteCreated: (RemoteProfile) -> Unit,
    onRemoteCreatedWithBounds: ((RemoteProfile, Rect?, String?) -> Unit)? = null,
    hideReviewPreviewCard: Boolean = false
) {
    StandaloneScreenRotationScope(
        isTargetRotationScreen = true,
        targetScreenKey = "wizard",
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
    var pickBrand by rememberSaveable { mutableStateOf(false) }
    val wide = rememberWideLayout()
    val active = LocalMotionActive.current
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
    BackHandler(enabled = active && (state.isSaving || state.isRestoring)) { }
    MotionContent(
        targetState = pickBrand,
        contentKey = { if (it) "brand" else "wizard" },
        isBack = { from, to -> from && !to },
        backTarget = if (pickBrand) false else null,
        onBack = { pickBrand = false },
        retainedSavedStateKeys = { if (it) setOf("wizard", "brand") else setOf("wizard") }
    ) { brandPage ->
    if (brandPage) {
        WizardBrandPicker(viewModel, state, wide, onBack = { pickBrand = false })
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
                            val showSkipRemaining = page.currentIndex < page.keyQueue.lastIndex &&
                                page.keyQueue.any { it.status != KeyLearnStatus.LEARNED }
                            val menuCount = if (showSkipRemaining) 2 else 1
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
                                    if (showSkipRemaining) {
                                        ExpressiveMenuItem(
                                            onClick = {
                                                menuExpanded = false
                                                HapticHelper.performRemoteClick(haptic, context)
                                                viewModel.finishEarly()
                                            },
                                            text = { Text(stringResource(R.string.learning_skip_remaining)) },
                                            leadingIcon = { Icon(Icons.Rounded.SkipNext, contentDescription = null) },
                                            enabled = page.canFinishEarly,
                                            index = 0,
                                            count = menuCount
                                        )
                                    }
                                    ScreenRotationMenuItem(
                                        onDismiss = { menuExpanded = false },
                                        index = if (showSkipRemaining) 1 else 0,
                                        count = menuCount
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
            }, bottomBar = {
                if (page.step == WizardStep.LEARNING && !wide) LearningKeyActions(page, available,
                    onRecord = startRecording,
                    onCancel = viewModel::cancelCurrentKeyLearning,
                    onSkip = viewModel::skipCurrentKey,
                    onConfirm = viewModel::confirmCurrentKey,
                    onTest = { HapticHelper.performTestEmit(haptic, context); viewModel.testTransmitCurrentKey() })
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
                        page = page, learner = { learner.value }, learnerType = learnerType,
                        available = available, receiveConfirmed = confirmed, mock = mock,
                        onMock = { viewModel.setForceMockMode(it) },
                        onSelect = viewModel::selectKey,
                        onAdd = { keyName = ""; addKey = true },
                        onRecord = startRecording,
                        modifier = Modifier.fillMaxSize().padding(padding),
                        receiverNeedsPermission = receiverDevices.any { !it.granted },
                        onSelectReceiver = { pickReceiver = true },
                        actions = {
                            LearningKeyActions(page, available,
                                onRecord = startRecording,
                                onCancel = viewModel::cancelCurrentKeyLearning, onSkip = viewModel::skipCurrentKey,
                                onConfirm = viewModel::confirmCurrentKey,
                                onTest = { HapticHelper.performTestEmit(haptic, context); viewModel.testTransmitCurrentKey() },
                                inPane = true)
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
                                viewModel.saveRemote(fallbackName = reviewFallbackName) { profile ->
                                    dispatchRemoteCreated(profile, capturedBounds)
                                }
                            },
                            modifier = reviewModifier,
                            rooms = rooms,
                            onRoomChange = viewModel::setRoom,
                            portraitScroll = portraitScroll,
                            onNameChange = viewModel::setRemoteName,
                            onBrandChange = viewModel::setBrand,
                            onPickBrand = { pickBrand = true },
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
        WizardAddKeyDialog(keyName, onNameChange = { keyName = it },
            onAdd = { viewModel.addCustomKey(it) }, onDismiss = { addKey = false })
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

/** Step 1: Appliance type picker grid; tapping a category immediately starts learning. */
@Composable
internal fun LearningSetupContent(
    page: CustomRemoteWizardUiState,
    onCategory: (ApplianceType) -> Unit,
    modifier: Modifier = Modifier,
    portraitScroll: LazyListState = rememberLazyListState()
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val wide = rememberWideLayout()
    val textMeasurer = rememberTextMeasurer()
    val categoryLabelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val categoryLabels = ApplianceType.entries.map { it to it.label() }
    val density = LocalDensity.current
    val labelWidth = remember(categoryLabels, categoryLabelStyle, density, textMeasurer) {
        categoryLabels.maxOfOrNull { (_, label) ->
            textMeasurer.measure(label, categoryLabelStyle, softWrap = false).size.width
        } ?: 0
    }
    val minimumCardWidth = with(density) { labelWidth.toDp() } + Spacing.extraLarge
    val containerModifier = if (wide) {
        modifier.fillMaxSize()
    } else {
        modifier.fillMaxSize().contentWidth(720.dp)
    }
    BoxWithConstraints(containerModifier) {
        val availableWidth = (maxWidth - Spacing.large * 2).coerceAtLeast(0.dp)
        val columns = ((availableWidth + Spacing.medium) / (minimumCardWidth + Spacing.medium)).toInt().coerceIn(1, 3)
        val rows = remember(categoryLabels, columns) { categoryLabels.chunked(columns) }
        LazyColumn(
            modifier = Modifier.fillMaxSize().selectableGroup(),
            state = portraitScroll,
            contentPadding = PaddingValues(horizontal = Spacing.large, vertical = Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            itemsIndexed(rows, key = { idx, row -> row.firstOrNull()?.first?.name ?: idx }) { _, row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    row.forEach { (category, label) ->
                        val selected = page.hasLearningProgress && page.selectedApplianceType == category
                        val interactionSource = remember { MutableInteractionSource() }
                        val shape = rememberExpressiveShape(
                            interactionSource,
                            ExpressiveShapeTokens.Tile20,
                            ExpressiveShapeTokens.TilePressed26
                        )
                        Surface(
                            shape = shape,
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 96.dp)
                                .clip(shape)
                                .selectable(
                                    selected = selected,
                                    interactionSource = interactionSource,
                                    indication = ripple(),
                                    role = Role.RadioButton
                                ) {
                                    HapticHelper.performSelection(haptic, context)
                                    onCategory(category)
                                }
                        ) {
                            Box(Modifier.fillMaxWidth().heightIn(min = 96.dp).padding(Spacing.medium)) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.align(Alignment.TopEnd).size(18.dp)
                                    )
                                }
                                Column(
                                    Modifier.fillMaxWidth().align(Alignment.Center),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Surface(
                                        shape = ExpressiveShapeTokens.Badge14,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(getCategoryIcon(category.catalogCode), null, Modifier.size(24.dp))
                                        }
                                    }
                                    Spacer(Modifier.height(Spacing.small))
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun learningDefaultRemoteName(page: CustomRemoteWizardUiState): String {
    val visibleBrand = page.catalogBrand?.displayText?.asString()
        ?: page.brand.trim().takeIf { it.isNotBlank() }
    val applianceLabel = page.selectedApplianceType.label()
    return if (visibleBrand != null) {
        stringResource(R.string.screen_default_remote_name, visibleBrand, applianceLabel)
    } else {
        applianceLabel
    }
}

/** Review aligns with ConfirmRemoteView: live preview card, segmented edit rows, learned keys, and adaptive bottom actions. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LearningReviewContent(
    page: CustomRemoteWizardUiState,
    onContinue: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    rooms: List<String> = emptyList(),
    onRoomChange: (String) -> Unit = {},
    portraitScroll: LazyListState = rememberLazyListState(),
    onNameChange: (String) -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onBrandChange: (String) -> Unit = {},
    onPickBrand: () -> Unit = {},
    onPreviewBoundsCaptured: (Rect) -> Unit = {},
    hidePreviewCard: Boolean = false,
    isSavingOverride: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val wide = rememberWideLayout()
    val screenActive = LocalMotionActive.current
    val nameFocusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val visibleBrand = page.catalogBrand?.displayText?.asString()
        ?: page.brand.trim().takeIf { it.isNotBlank() }
    val defaultName = learningDefaultRemoteName(page)
    val committedName = page.remoteName.trim().ifBlank { defaultName }.take(100)
    val categoryIcon = getCategoryIcon(page.selectedApplianceType.catalogCode)

    var isEditingName by rememberSaveable { mutableStateOf(false) }
    var nameDraft by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(committedName, TextRange(committedName.length)))
    }
    var showRoomDialog by rememberSaveable { mutableStateOf(false) }
    var roomDraft by rememberSaveable { mutableStateOf(page.room) }
    var latestCardBounds by remember { mutableStateOf<Rect?>(null) }
    val effectiveSaving = page.isSaving || isSavingOverride

    LaunchedEffect(isEditingName, screenActive) {
        if (isEditingName && screenActive) {
            nameFocusRequester.requestFocus()
            keyboard?.show()
        }
    }

    BackHandler(enabled = screenActive && isEditingName && !effectiveSaving) {
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        isEditingName = false
    }

    val activeName = if (isEditingName) nameDraft.text else committedName
    val isNameValid = activeName.isNotBlank()
    val canSave = page.learnedCount > 0 && isNameValid && !effectiveSaving

    fun commitNameEdit() {
        val trimmed = nameDraft.text.trim().take(100)
        if (trimmed.isBlank()) return
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        if (trimmed != committedName || page.remoteName.isNotBlank()) {
            onNameChange(trimmed)
        }
        isEditingName = false
    }

    fun finishInlineEditBeforeAction() {
        if (!isEditingName) return
        val trimmed = nameDraft.text.trim().take(100)
        if (trimmed.isNotBlank() && (trimmed != committedName || page.remoteName.isNotBlank())) {
            onNameChange(trimmed)
        }
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        isEditingName = false
    }

    fun triggerSave() {
        if (!canSave) return
        HapticHelper.performSelection(haptic, context)
        if (isEditingName) {
            val trimmed = nameDraft.text.trim().take(100)
            if (trimmed.isBlank()) return
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            if (trimmed != committedName || page.remoteName.isNotBlank()) {
                onNameChange(trimmed)
            }
            isEditingName = false
        } else {
            keyboard?.hide()
        }
        latestCardBounds?.let(onPreviewBoundsCaptured)
        onSave()
    }

    val previewAndEditRows: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            Surface(
                shape = RoundedCornerShape(ExpressiveShapeTokens.SegmentedOuterRadius),
                color = ExpressiveSurface.card,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (hidePreviewCard) 0f else 1f }
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            val bounds = coords.boundsInRoot()
                            latestCardBounds = bounds
                            onPreviewBoundsCaptured(bounds)
                        }
                    }
            ) {
                RemoteCardContent(
                    name = committedName,
                    icon = categoryIcon,
                    room = page.room,
                    visibleBrand = visibleBrand,
                    isFavorite = false,
                    reserveFavoriteSpace = !isEditingName,
                    titleContent = {
                        StateSwap(isEditingName) { editing ->
                            if (editing) {
                                ExpressiveTextField(
                                    value = nameDraft,
                                    onValueChange = { updated ->
                                        val clamped = updated.text.take(100)
                                        nameDraft = if (clamped.length == updated.text.length) {
                                            updated
                                        } else {
                                            updated.copy(
                                                text = clamped,
                                                selection = TextRange(
                                                    updated.selection.start.coerceAtMost(clamped.length),
                                                    updated.selection.end.coerceAtMost(clamped.length)
                                                )
                                            )
                                        }
                                    },
                                    enabled = !effectiveSaving,
                                    label = { Text(stringResource(R.string.screen_remote_name)) },
                                    singleLine = false,
                                    maxLines = 3,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = {
                                        if (isNameValid && !effectiveSaving) commitNameEdit()
                                    }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = Spacing.compact)
                                        .focusRequester(nameFocusRequester)
                                        .onPreviewKeyEvent { event ->
                                            if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                                                if (event.type == KeyEventType.KeyUp && isNameValid && !effectiveSaving) {
                                                    commitNameEdit()
                                                }
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                )
                            } else {
                                Text(
                                    text = committedName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    softWrap = true
                                )
                            }
                        }
                    }
                ) {
                    val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                    StateFade(isEditingName, enterSpec = fadeSpec, exitSpec = fadeSpec) { editing ->
                        if (editing) {
                            FilledIconButton(
                                onClick = ::commitNameEdit,
                                shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                enabled = isNameValid && !effectiveSaving,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = stringResource(R.string.screen_confirm_name)
                                )
                            }
                        }
                    }
                }
            }

            val actionEnabled = !effectiveSaving
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                val editNameInteraction = remember { MutableInteractionSource() }
                val editNameEnabled = actionEnabled && !isEditingName
                ExpressiveSegmentedSurface(
                    index = 0,
                    count = 3,
                    interactionSource = editNameInteraction,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ListItem(
                        modifier = Modifier
                            .clickable(
                                interactionSource = editNameInteraction,
                                indication = ripple(),
                                enabled = editNameEnabled,
                                role = Role.Button,
                                onClick = {
                                    nameDraft = TextFieldValue(
                                        text = committedName,
                                        selection = TextRange(committedName.length)
                                    )
                                    isEditingName = true
                                }
                            )
                            .heightIn(min = 56.dp),
                        headlineContent = { Text(stringResource(R.string.screen_edit_name)) },
                        leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                        colors = ListItemDefaults.colors(
                            containerColor = Color.Transparent,
                            headlineColor = MaterialTheme.colorScheme.onSurface.let {
                                if (editNameEnabled) it else it.copy(alpha = 0.38f)
                            },
                            leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.let {
                                if (editNameEnabled) it else it.copy(alpha = 0.38f)
                            },
                            trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.let {
                                if (editNameEnabled) it else it.copy(alpha = 0.38f)
                            }
                        )
                    )
                }

                val editBrandInteraction = remember { MutableInteractionSource() }
                ExpressiveSegmentedSurface(
                    index = 1,
                    count = 3,
                    interactionSource = editBrandInteraction,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ListItem(
                        modifier = Modifier
                            .clickable(
                                interactionSource = editBrandInteraction,
                                indication = ripple(),
                                enabled = actionEnabled,
                                role = Role.Button,
                                onClick = {
                                    finishInlineEditBeforeAction()
                                    keyboard?.hide()
                                    onPickBrand()
                                }
                            )
                            .heightIn(min = 56.dp),
                        headlineContent = { Text(stringResource(R.string.screen_edit_brand_optional)) },
                        leadingContent = { Icon(Icons.Rounded.Label, contentDescription = null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                        colors = ListItemDefaults.colors(
                            containerColor = Color.Transparent,
                            headlineColor = MaterialTheme.colorScheme.onSurface.let {
                                if (actionEnabled) it else it.copy(alpha = 0.38f)
                            },
                            leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.let {
                                if (actionEnabled) it else it.copy(alpha = 0.38f)
                            },
                            trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.let {
                                if (actionEnabled) it else it.copy(alpha = 0.38f)
                            }
                        )
                    )
                }

                val editRoomInteraction = remember { MutableInteractionSource() }
                ExpressiveSegmentedSurface(
                    index = 2,
                    count = 3,
                    interactionSource = editRoomInteraction,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ListItem(
                        modifier = Modifier
                            .clickable(
                                interactionSource = editRoomInteraction,
                                indication = ripple(),
                                enabled = actionEnabled,
                                role = Role.Button,
                                onClick = {
                                    finishInlineEditBeforeAction()
                                    roomDraft = page.room
                                    showRoomDialog = true
                                }
                            )
                            .heightIn(min = 56.dp),
                        headlineContent = { Text(stringResource(R.string.screen_edit_room_optional)) },
                        leadingContent = { Icon(Icons.Rounded.MeetingRoom, contentDescription = null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
                        colors = ListItemDefaults.colors(
                            containerColor = Color.Transparent,
                            headlineColor = MaterialTheme.colorScheme.onSurface.let {
                                if (actionEnabled) it else it.copy(alpha = 0.38f)
                            },
                            leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.let {
                                if (actionEnabled) it else it.copy(alpha = 0.38f)
                            },
                            trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant.let {
                                if (actionEnabled) it else it.copy(alpha = 0.38f)
                            }
                        )
                    )
                }
            }
        }
    }

    val continueLabel = stringResource(R.string.screen_continue_learning)
    val saveLabel = stringResource(R.string.screen_save)
    val savingLabel = stringResource(R.string.screen_saving)
    val measurer = rememberTextMeasurer()
    val buttonLabelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val (continueMinWidth, saveMinWidth) = remember(
        continueLabel,
        saveLabel,
        savingLabel,
        buttonLabelStyle,
        density,
        measurer
    ) {
        val continuePx = measurer.measure(continueLabel, buttonLabelStyle, softWrap = false).size.width
        val savePx = maxOf(
            measurer.measure(saveLabel, buttonLabelStyle, softWrap = false).size.width,
            measurer.measure(savingLabel, buttonLabelStyle, softWrap = false).size.width
        )
        with(density) {
            (continuePx.toDp() + 48.dp) to (savePx.toDp() + 26.dp + 48.dp)
        }
    }

    val actions: @Composable () -> Unit = {
        InlineNotice(page.errorMessage) { error ->
            Text(
                error.asString(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        val continueButton: @Composable (Modifier) -> Unit = { btnModifier ->
            FilledTonalButton(
                onClick = {
                    finishInlineEditBeforeAction()
                    keyboard?.hide()
                    HapticHelper.performSelection(haptic, context)
                    onContinue()
                },
                shapes = ButtonDefaults.shapes(),
                enabled = !effectiveSaving,
                modifier = btnModifier.heightIn(min = 52.dp)
            ) {
                Text(continueLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
        val saveButton: @Composable (Modifier) -> Unit = { btnModifier ->
            Button(
                onClick = ::triggerSave,
                shapes = ButtonDefaults.shapes(),
                enabled = canSave,
                modifier = btnModifier.heightIn(min = 52.dp)
            ) {
                val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                StateFade(effectiveSaving, enterSpec = fadeSpec, exitSpec = fadeSpec) { saving ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (saving) {
                            LoadingIndicator(
                                modifier = Modifier.size(18.dp),
                                color = LocalContentColor.current
                            )
                            Spacer(modifier = Modifier.width(Spacing.small))
                            Text(savingLabel, style = MaterialTheme.typography.labelLarge)
                        } else {
                            Icon(Icons.Rounded.Check, contentDescription = null)
                            Spacer(modifier = Modifier.width(Spacing.small))
                            Text(saveLabel, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val availableWidth = maxWidth
            val sideBySideMin = continueMinWidth + saveMinWidth + Spacing.small
            val equalSplitMin = maxOf(continueMinWidth, saveMinWidth) * 2 + Spacing.small
            if (availableWidth >= sideBySideMin) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (availableWidth >= equalSplitMin) {
                        continueButton(Modifier.weight(1f))
                        saveButton(Modifier.weight(1f))
                    } else {
                        continueButton(Modifier)
                        saveButton(Modifier.weight(1f))
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    continueButton(Modifier.fillMaxWidth())
                    saveButton(Modifier.fillMaxWidth())
                }
            }
        }
    }

    val learnedItems = remember(page.keyQueue) { page.keyQueue.filter { it.status == KeyLearnStatus.LEARNED } }
    val learnedHeader: LazyListScope.() -> Unit = {
        item(key = "learned_count_header") {
            SectionHeader(
                text = stringResource(R.string.screen_learned_count, page.learnedCount),
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .padding(bottom = Spacing.small)
            )
        }
    }
    val learned: LazyListScope.() -> Unit = {
        itemsIndexed(learnedItems, key = { _, key -> key.id }) { index, key ->
            val icon = resolveButtonIcon(key.key, key.iconName) ?: Icons.Rounded.Tune
            ExpressiveSegmentedSurface(index = index, count = learnedItems.size) {
                ListItem(
                    headlineContent = { Text(key.displayLabel()) },
                    leadingContent = {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
                            }
                        }
                    },
                    trailingContent = { Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                )
            }
        }
    }

    if (wide) {
        TwoPaneLayout(
            modifier.fillMaxSize().imePadding(),
            primaryFraction = .44f,
            primary = {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.small),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    previewAndEditRows()
                    actions()
                }
            },
            secondary = {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    learnedHeader()
                    learned()
                }
            }
        )
    } else {
        Column(modifier.fillMaxSize().imePadding()) {
            LazyColumn(
                modifier = Modifier.weight(1f).contentWidth(),
                state = portraitScroll,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                item(key = "review_metadata_card") {
                    Box(Modifier.padding(bottom = Spacing.large)) { previewAndEditRows() }
                }
                learnedHeader()
                learned()
            }
            Surface(
                color = ExpressiveSurface.card,
                shape = RoundedCornerShape(
                    topStart = ExpressiveShapeTokens.LargeContainerRadius,
                    topEnd = ExpressiveShapeTokens.LargeContainerRadius
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier
                        .contentWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = Spacing.page, vertical = Spacing.medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    actions()
                }
            }
        }
    }

    if (showRoomDialog && screenActive) {
        MotionAlertDialog(
            onDismissRequest = { showRoomDialog = false },
            modifier = Modifier.safeDrawingPadding(),
            properties = DialogProperties(decorFitsSystemWindows = false),
            title = { Text(stringResource(R.string.screen_edit_room)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RoomPickerField(
                        room = roomDraft,
                        rooms = rooms,
                        onRoomChange = { roomDraft = it },
                        enabled = !effectiveSaving,
                        showLabel = false
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRoomChange(roomDraft)
                        showRoomDialog = false
                    },
                    enabled = !effectiveSaving,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRoomDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        )
    }
}

/** Default queue labels are translated for display; custom key names remain untouched. */
@Composable
internal fun WizardKeyItem.displayLabel(): String {
    return if (builtinLabel != null && key != null) stringResource(defaultLearningLabelRes(key, acAction)) else label
}

private fun CustomRemoteWizardUiState.suggestedAcAction(context: android.content.Context): AcAction? {
    val item = currentKey ?: return null
    if (category != DeviceCategory.AC || item.builtinLabel != null || item.acAction != null) return null
    return CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.AC).firstOrNull { candidate ->
        val action = candidate.acAction ?: return@firstOrNull false
        val key = candidate.key ?: return@firstOrNull false
        val matches = item.label.equals(context.getString(defaultLearningLabelRes(key, action)), ignoreCase = true) ||
            item.label.equals(context.getString(action.labelRes), ignoreCase = true) ||
            (key == ButtonKey.TEMPERATURE_UP && item.label == "+") ||
            (key == ButtonKey.TEMPERATURE_DOWN && item.label in setOf("-", "−"))
        matches && keyQueue.none {
            it.id != item.id && it.acAction == action && (it.capturedSignal != null || it.builtinLabel == null)
        }
    }?.acAction
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChangeLearningTypeDialog(
    type: ApplianceType,
    errorMessage: UiText?,
    onKeep: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    MotionBasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(Spacing.extraLarge).testTag("wizard_change_type_dialog"),
                verticalArrangement = Arrangement.spacedBy(Spacing.large)
            ) {
                Text(stringResource(R.string.wizard_change_type_title, type.label()),
                    style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Text(stringResource(R.string.wizard_change_type_message), style = MaterialTheme.typography.bodyMedium)
                errorMessage?.let {
                    Text(it.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                Button(onClick = { HapticHelper.performSelection(haptic, context); onKeep() },
                    shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.wizard_change_type_keep), textAlign = TextAlign.Center)
                }
                FilledTonalButton(onClick = { HapticHelper.performSelection(haptic, context); onReset() },
                    shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.wizard_change_type_reset), textAlign = TextAlign.Center)
                }
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AssignLearningActionDialog(
    action: AcAction,
    onAssign: () -> Unit,
    onKeepCustom: () -> Unit,
    onDismiss: () -> Unit
) {
    MotionAlertDialog(
        modifier = Modifier.testTag("wizard_assign_ac_key_dialog"),
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.wizard_assign_ac_key_title, stringResource(action.labelRes)),
            modifier = Modifier.semantics { heading() }) },
        text = { Text(stringResource(R.string.wizard_assign_ac_key_message),
            modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = onAssign, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.wizard_assign_ac_key_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onKeepCustom, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.wizard_assign_ac_key_keep_custom))
            }
        }
    )
}

@Composable
internal fun LeaveLearningDraftDialog(
    onConfirmDiscard: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.screen_leave_learning_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(R.string.screen_leave_learning_message),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = {
                    HapticHelper.performRemoteClick(haptic, context)
                    onConfirmDiscard()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.screen_discard_and_switch))
            }
        },
        dismissButton = {
            TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = {
                    HapticHelper.performSelection(haptic, context)
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.screen_continue_learning))
            }
        }
    )
}
