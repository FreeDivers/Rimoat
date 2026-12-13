@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.FadeVisibility
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.screens.settings.BackupSavedDialog
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormat
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormatDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel

private data class FlightTargetMeasurement(
    val remoteId: String,
    val boundsInRoot: Rect,
    val index: Int,
    val count: Int
)

private class HomeScrollAnchor(
    var remoteId: String? = null,
    var offset: Int = 0
)

private val HomeScrollAnchorSaver = listSaver<HomeScrollAnchor, Any?>(
    save = { listOf(it.remoteId, it.offset) },
    restore = { HomeScrollAnchor(it.getOrNull(0) as? String, (it.getOrNull(1) as? Int) ?: 0) }
)

private val HomeOuterHorizontalPadding = 16.dp
private val HomeBottomBarMargin = 16.dp
private val HomeFabToToolbarGap = 12.dp
private val HomeDefaultFabSize = 56.dp
private val HomeWideGridMinCellSize = 172.dp
// ToggleFloatingActionButton (56dp) sits inside FloatingActionButtonMenu which adds 16dp bottom padding;
// adding 4dp aligns its vertical center (20 + 28 = 48dp) with the 64dp floating toolbar (16 + 32 = 48dp).
private val HomeFabMenuExtraBottomPadding = 4.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteListScreen(
    viewModel: RemoteListViewModel,
    onRemoteClick: (String) -> Unit,
    onAddRemoteClick: () -> Unit,
    onLearnRemoteClick: () -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onBrandClick: (IrBrand) -> Unit = {},
    onLearnBrandClick: (IrBrand) -> Unit = {},
    onEditBrandClick: (String) -> Unit = {},
    onManageRoomsClick: () -> Unit = {},
    onSearchNavigationStarting: () -> Unit = {},
    backupViewModel: BackupViewModel,
    flightRemoteId: String? = null,
    hideFlightTarget: Boolean = false,
    highlightedRemoteId: String? = null,
    onFlightTargetReady: (remoteId: String, boundsInRoot: Rect, index: Int, count: Int) -> Unit = { _, _, _, _ -> },
    onFlightScrollCompleted: (remoteId: String) -> Unit = {},
    onHighlightFinished: (remoteId: String) -> Unit = {}
) {
    val motion = AppMotion.current
    val wide = rememberWideLayout()
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val gridState = rememberLazyGridState()
    var previousWide by rememberSaveable { mutableStateOf(wide) }
    val scrollAnchor = rememberSaveable(saver = HomeScrollAnchorSaver) { HomeScrollAnchor() }
    val screenActive = isLifecycleResumed()
    val remotes by viewModel.filteredRemotes.collectAsStateWithLifecycle()
    val currentRemotes by rememberUpdatedState(remotes)

    LaunchedEffect(wide) {
        if (previousWide != wide) {
            homeAnchorIndex(currentRemotes, scrollAnchor.remoteId)?.let { index ->
                gridState.scrollToItem(index, scrollAnchor.offset)
            }
            if (currentRemotes.isEmpty()) {
                scrollAnchor.remoteId = null
                scrollAnchor.offset = 0
            }
            previousWide = wide
        }
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to gridState.firstVisibleItemScrollOffset }
        }.collect { position ->
            if (position?.first is String) {
                scrollAnchor.remoteId = position.first as String
                scrollAnchor.offset = position.second
            } else if (currentRemotes.isEmpty()) {
                scrollAnchor.remoteId = null
                scrollAnchor.offset = 0
            }
        }
    }

    val allRemotes by viewModel.visibleAllRemotes.collectAsStateWithLifecycle()
    val trulyEmpty = allRemotes.isEmpty()
    val snapEmptyTransition = !screenActive || flightRemoteId != null
    var lastObservedTrulyEmpty by remember { mutableStateOf(trulyEmpty) }
    var emptyStateSnapKey by remember { mutableIntStateOf(0) }
    if (lastObservedTrulyEmpty != trulyEmpty) {
        lastObservedTrulyEmpty = trulyEmpty
        if (snapEmptyTransition) {
            emptyStateSnapKey++
        }
    }
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val categoryLabels = remember(configuration, context) {
        DeviceCategory.entries.associateWith { context.getString(it.homeLabelRes) }
    }
    LaunchedEffect(categoryLabels) { viewModel.setCategoryLabels(categoryLabels) }
    val catalogBrands by viewModel.catalogBrands.collectAsStateWithLifecycle()
    val layoutDirection = LocalLayoutDirection.current
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val isHardwareReady by viewModel.isHardwareReady.collectAsStateWithLifecycle()
    val isForceMock by viewModel.isForceMock.collectAsStateWithLifecycle()
    var showTransmitterSheet by rememberSaveable { mutableStateOf(false) }

    val searchBarState = rememberContainedSearchBarState(
        animationSpecForExpand = AppMotion.layoutSpatialSpec(),
        animationSpecForCollapse = AppMotion.pageSpatialSpec(),
        animationSpecForContentFadeIn = motion.defaultEffectsSpec(),
        animationSpecForContentFadeOut = motion.fastEffectsSpec()
    )
    val hostFocusManager = LocalFocusManager.current
    val textFieldState = rememberTextFieldState(initialText = viewModel.searchQuery.value)
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }.collect { typed ->
            if (typed != viewModel.searchQuery.value) {
                viewModel.setSearchQuery(typed)
            }
        }
    }
    LaunchedEffect(viewModel, textFieldState) {
        viewModel.searchQuery.collect { query ->
            if (textFieldState.text.toString() != query) {
                textFieldState.setTextAndPlaceCursorAtEnd(query)
            }
        }
    }

    fun clearSearchSession() {
        if (textFieldState.text.isNotEmpty()) {
            textFieldState.clearText()
        }
        if (viewModel.searchQuery.value.isNotEmpty()) {
            viewModel.setSearchQuery("")
        }
        if (viewModel.selectedSearchFilters.value.isNotEmpty()) {
            viewModel.clearSearchFilters()
        }
        if (viewModel.activeSearchRoom.value != null) {
            viewModel.closeSearchRoom()
        }
    }

    val isSearchDialogVisible by remember(searchBarState) {
        derivedStateOf { searchBarState.currentValue == SearchBarValue.Expanded }
    }
    var wasSearchVisible by remember { mutableStateOf(isSearchDialogVisible) }
    var isExitingSearchForNavigation by remember { mutableStateOf(false) }
    var isCollapsingSearchWithIme by remember { mutableStateOf(false) }
    var isHoldingDialogForIme by remember { mutableStateOf(false) }
    var isSearchDialogDrawn by remember { mutableStateOf(false) }
    val collapsedSearchBounds = remember { object { var value: IntRect? = null } }
    val collapsedSearchMetrics = remember { object { var value: CollapsedSearchMetrics? = null } }
    val searchExitProgress = remember { Animatable(0f) }
    val manualSearchContentAlpha = remember { Animatable(1f) }

    fun navigateFromSearch(
        dialogKeyboard: SoftwareKeyboardController? = null,
        dialogView: View? = null,
        action: () -> Unit
    ) {
        if (isExitingSearchForNavigation) return
        isExitingSearchForNavigation = true
        hideDialogKeyboard(dialogKeyboard ?: keyboard, dialogView)
        hostFocusManager.clearFocus(force = true)
        onSearchNavigationStarting()
        action()
        scope.launch {
            try {
                // Let the destination compose and lay out its first frame behind the search overlay
                // before fading the search overlay out, avoiding cold-frame flashes and collapse competition.
                withFrameNanos { }
                searchExitProgress.snapTo(0f)
                searchExitProgress.animateTo(1f, motion.fastEffectsSpec())
                searchBarState.snapTo(0f)
            } finally {
                clearSearchSession()
                isExitingSearchForNavigation = false
                withContext(NonCancellable) {
                    searchExitProgress.snapTo(0f)
                }
            }
            if (searchBarState.currentValue == SearchBarValue.Collapsed &&
                searchBarState.targetValue == SearchBarValue.Collapsed
            ) {
                searchBarState.animateToCollapsed()
            }
        }
    }

    fun collapseSearchFromBack(
        dialogKeyboard: SoftwareKeyboardController?,
        dialogView: View,
        isImeOpen: () -> Boolean
    ) {
        if (isExitingSearchForNavigation || isCollapsingSearchWithIme) return
        hideDialogKeyboard(dialogKeyboard, dialogView)
        if (!isImeOpen()) {
            if (searchBarState.targetValue == SearchBarValue.Collapsed) return
            scope.launch { searchBarState.animateToCollapsed() }
            return
        }
        isCollapsingSearchWithIme = true
        scope.launch {
            try {
                val startProgress = searchBarState.progress
                if (startProgress >= 1f) {
                    searchBarState.snapTo(0.999f)
                }
                manualSearchContentAlpha.snapTo(1f)
                val fadeJob = launch {
                    manualSearchContentAlpha.animateTo(0f, motion.fastEffectsSpec())
                }
                val durationScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
                if (durationScale <= 0f) {
                    manualSearchContentAlpha.snapTo(0f)
                } else {
                    val collapseAnim = TargetBasedAnimation(
                        animationSpec = AppMotion.pageSpatialSpec<Float>(),
                        typeConverter = Float.VectorConverter,
                        initialValue = startProgress,
                        targetValue = 0f,
                        initialVelocity = 0f
                    )
                    val startTimeNanos = withFrameNanos { it }
                    while (true) {
                        val nowNanos = withFrameNanos { it }
                        val playTimeNanos = ((nowNanos - startTimeNanos) / durationScale).toLong().coerceAtLeast(0L)
                        val value = collapseAnim.getValueFromNanos(playTimeNanos)
                        if (value <= SEARCH_BAR_EXPANDED_THRESHOLD || collapseAnim.isFinishedFromNanos(playTimeNanos)) {
                            if (isImeOpen()) {
                                isHoldingDialogForIme = true
                                searchBarState.snapTo(SEARCH_BAR_HOLD_PROGRESS)
                            } else {
                                searchBarState.snapTo(value.coerceAtLeast(0f))
                            }
                            break
                        }
                        searchBarState.snapTo(value)
                    }
                }
                fadeJob.join()
                if (isImeOpen()) {
                    isHoldingDialogForIme = true
                    searchBarState.snapTo(SEARCH_BAR_HOLD_PROGRESS)
                    withTimeoutOrNull(SEARCH_IME_HIDE_TIMEOUT_MS) {
                        snapshotFlow { isImeOpen() }.first { !it }
                    }
                }
                searchBarState.snapTo(0f)
            } finally {
                isHoldingDialogForIme = false
                isCollapsingSearchWithIme = false
                withContext(NonCancellable) {
                    manualSearchContentAlpha.snapTo(1f)
                }
            }
            if (searchBarState.currentValue == SearchBarValue.Collapsed &&
                searchBarState.targetValue == SearchBarValue.Collapsed
            ) {
                searchBarState.animateToCollapsed()
            }
        }
    }

    LaunchedEffect(isSearchDialogVisible) {
        if (wasSearchVisible && !isSearchDialogVisible) {
            clearSearchSession()
            if (!isExitingSearchForNavigation &&
                !isCollapsingSearchWithIme &&
                searchBarState.targetValue == SearchBarValue.Collapsed &&
                searchBarState.progress > 0f
            ) {
                // Gesture back cancels ExpandedFullScreenSearchBarImpl's internal coroutine once
                // progress <= 0.02f; settle cleanly back to 0f so progress never stays non-zero.
                searchBarState.snapTo(0f)
                if (searchBarState.currentValue == SearchBarValue.Collapsed &&
                    searchBarState.targetValue == SearchBarValue.Collapsed
                ) {
                    searchBarState.animateToCollapsed()
                }
            }
        }
        wasSearchVisible = isSearchDialogVisible
    }
    DisposableEffect(context) {
        onDispose {
            val isConfigChange = context.findActivity()?.isChangingConfigurations == true
            if (!isConfigChange && (wasSearchVisible || isSearchDialogVisible || searchBarState.targetValue == SearchBarValue.Expanded)) {
                clearSearchSession()
            }
        }
    }

    var fabMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var anyToolbarMenuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(screenActive, trulyEmpty, searchBarState.targetValue) {
        if (!screenActive || trulyEmpty || searchBarState.targetValue == SearchBarValue.Expanded) {
            fabMenuExpanded = false
        }
        if (searchBarState.targetValue == SearchBarValue.Collapsed) {
            hostFocusManager.clearFocus(force = true)
        }
    }
    LaunchedEffect(screenActive) {
        if (!screenActive && !isExitingSearchForNavigation &&
            (wasSearchVisible || isSearchDialogVisible || searchBarState.targetValue == SearchBarValue.Expanded)
        ) {
            try {
                searchBarState.snapTo(0f)
            } finally {
                clearSearchSession()
            }
            if (searchBarState.currentValue == SearchBarValue.Collapsed &&
                searchBarState.targetValue == SearchBarValue.Collapsed
            ) {
                searchBarState.animateToCollapsed()
            }
        }
    }
    BackHandler(enabled = screenActive && !trulyEmpty && fabMenuExpanded) {
        fabMenuExpanded = false
    }
    val activeSearchRoomOutside by viewModel.activeSearchRoom.collectAsStateWithLifecycle()
    BackHandler(
        enabled = screenActive &&
            !isExitingSearchForNavigation &&
            isSearchDialogVisible &&
            activeSearchRoomOutside != null
    ) {
        viewModel.closeSearchRoom()
    }

    val errorAppMessage by viewModel.errorAppMessage.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editingNameId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingRoomId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingKey = editingNameId?.let { "name:$it" } ?: editingRoomId?.let { "room:$it" }
    var editingError by remember(editingKey) { mutableStateOf<UiText?>(null) }
    var editingBusy by remember(editingKey) { mutableStateOf(false) }
    var pendingExportRemoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportFileName by rememberSaveable { mutableStateOf(remoteExportFileName("")) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportFormat by rememberSaveable { mutableStateOf(RemoteExportFormat.RIMOAT_JSON) }
    var exportedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var exportedMimeType by rememberSaveable { mutableStateOf("application/json") }
    val exportJsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) backupViewModel.export(uri, exportId) {
            exportedMimeType = "application/json"
            exportedUri = uri.toString()
        }
    }
    val exportFlipperIrLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val targetId = exportId
        if (uri != null && targetId != null) backupViewModel.exportFlipperIr(uri, targetId) {
            exportedMimeType = "text/plain"
            exportedUri = uri.toString()
        }
    }
    val backupError by backupViewModel.errorAppMessage.collectAsStateWithLifecycle()
    val storageError by viewModel.storageError.collectAsStateWithLifecycle()
    val activeError = errorAppMessage ?: backupError ?: storageError
    LaunchedEffect(screenActive, activeError, editingKey) {
        if (screenActive && editingKey == null) activeError?.let { appError ->
            val result = snackbar.showAppError(context, appError)
            if (result == SnackbarResult.ActionPerformed) {
                when (appError.action) {
                    is ErrorAction.Retry -> if (!backupViewModel.retryLastExport()) {
                        when (exportFormat) {
                            RemoteExportFormat.RIMOAT_JSON -> exportJsonLauncher.launch(exportFileName)
                            RemoteExportFormat.FLIPPER_IR -> exportFlipperIrLauncher.launch(exportFileName)
                        }
                    }
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    else -> Unit
                }
            }
            when (appError) {
                errorAppMessage -> viewModel.clearError()
                backupError -> backupViewModel.clearError()
                storageError -> viewModel.clearStorageError()
                else -> Unit
            }
        }
    }

    val rooms by viewModel.rooms.collectAsStateWithLifecycle()
    val selectedRoom by viewModel.selectedRoom.collectAsStateWithLifecycle()
    val recentFirst by viewModel.recentFirst.collectAsStateWithLifecycle()
    val homeCardSubtitleMode by viewModel.homeCardSubtitleMode.collectAsStateWithLifecycle()
    val deletedIds by viewModel.deletedIds.collectAsStateWithLifecycle()
    val trashedMessage = if (deletedIds.isNotEmpty()) {
        pluralStringResource(R.plurals.screen_trashed_remotes, deletedIds.size, deletedIds.size)
    } else {
        null
    }
    val undoLabel = stringResource(R.string.screen_undo)
    val addRemoteLabel = stringResource(R.string.screen_add_remote)
    val expandedLabel = stringResource(R.string.screen_expanded)
    val collapsedLabel = stringResource(R.string.screen_collapsed)
    val closeLabel = stringResource(R.string.screen_close)
    val clearSearchLabel = stringResource(R.string.control_clear_search)
    val searchPlaceholder = stringResource(R.string.screen_search_short)
    val transferBusy by backupViewModel.transferBusy.collectAsStateWithLifecycle()
    val transferMessage by backupViewModel.transferMessage.collectAsStateWithLifecycle()
    val displayedTransfer = transferMessage?.asString()

    LaunchedEffect(screenActive, deletedIds) {
        if (screenActive && deletedIds.isNotEmpty()) {
            val ids = deletedIds
            val message = trashedMessage ?: return@LaunchedEffect
            try {
                val result = snackbar.showSnackbar(
                    message, actionLabel = undoLabel, duration = SnackbarDuration.Long
                )
                if (result == SnackbarResult.ActionPerformed) viewModel.restoreDeleted(ids)
            } finally {
                // Do not replay a cancelled notice on return or consume a newer deletion.
                viewModel.consumeDeleted(ids)
            }
        }
    }
    LaunchedEffect(screenActive, transferMessage, displayedTransfer) {
        if (screenActive) transferMessage?.let {
            snackbar.showSnackbar(checkNotNull(displayedTransfer), duration = SnackbarDuration.Short)
            backupViewModel.clearTransferMessage()
        }
    }

    val density = LocalDensity.current
    var fabHeightPx by remember { mutableIntStateOf(0) }
    var fabWidthPx by remember { mutableIntStateOf(0) }
    val effectiveFabHeightDp = with(density) {
        (if (fabHeightPx > 0) fabHeightPx else HomeDefaultFabSize.roundToPx()).toDp()
    }
    val effectiveFabWidthDp = with(density) {
        (if (fabWidthPx > 0) fabWidthPx else HomeDefaultFabSize.roundToPx()).toDp()
    }
    val navBarBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val floatingChromeHeight = maxOf(effectiveFabHeightDp, HomeFloatingToolbarHeight)
    val gridBottomPadding = if (trulyEmpty) {
        16.dp + navBarBottomPadding
    } else {
        floatingChromeHeight + HomeBottomBarMargin + 16.dp + navBarBottomPadding
    }

    val topAppBarScrollBehavior = rememberContentTopAppBarScrollBehavior(
        contentState = gridState,
        enabled = !wide && !trulyEmpty
    )
    val touchExplorationEnabled = rememberTouchExplorationEnabled()
    var toolbarExpanded by rememberSaveable { mutableStateOf(true) }
    val canGridScroll by remember(gridState) {
        derivedStateOf { gridState.canScrollForward || gridState.canScrollBackward }
    }
    val isAtGridTop by remember(gridState) {
        derivedStateOf { !gridState.canScrollBackward }
    }
    val lockToolbarExpanded = trulyEmpty || !canGridScroll ||
        anyToolbarMenuOpen || isSearchDialogVisible || touchExplorationEnabled
    val toolbarScrollEnabled = !lockToolbarExpanded && !fabMenuExpanded
    val effectiveToolbarExpanded = !fabMenuExpanded && (lockToolbarExpanded || isAtGridTop || toolbarExpanded)
    LaunchedEffect(lockToolbarExpanded, isAtGridTop) {
        if (lockToolbarExpanded || isAtGridTop) {
            toolbarExpanded = true
        }
    }

    val latestFlightTargetReady by rememberUpdatedState(onFlightTargetReady)
    val latestFlightScrollCompleted by rememberUpdatedState(onFlightScrollCompleted)
    var scrollSettledFlightId by remember { mutableStateOf<String?>(null) }
    var latestTargetMeasurement by remember(flightRemoteId) { mutableStateOf<FlightTargetMeasurement?>(null) }
    LaunchedEffect(flightRemoteId) {
        val targetId = flightRemoteId
        if (targetId == null) {
            scrollSettledFlightId = null
            return@LaunchedEffect
        }
        scrollSettledFlightId = null
        val targetIndex = snapshotFlow { currentRemotes.indexOfFirst { it.id == targetId } }
            .first { it >= 0 }
        snapshotFlow { gridState.layoutInfo.viewportEndOffset }.first { it > 0 }
        val bottomClearancePx = with(density) { (floatingChromeHeight + HomeBottomBarMargin + 12.dp + navBarBottomPadding).roundToPx() }
        val info = gridState.layoutInfo
        val visible = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
        val safeTop = info.viewportStartOffset
        val safeBottom = (info.viewportEndOffset - bottomClearancePx).coerceAtLeast(safeTop)
        val fullyVisible = visible != null &&
            visible.offset.y >= safeTop &&
            visible.offset.y + visible.size.height <= safeBottom
        if (!fullyVisible) {
            if (targetIndex == 0) {
                gridState.scrollToItem(0)
            } else {
                val safeHeight = (safeBottom - safeTop).coerceAtLeast(0)
                val estimatedHeight = visible?.size?.height ?: info.visibleItemsInfo.firstOrNull()?.size?.height ?: 0
                val centerOffset = ((safeHeight - estimatedHeight) / 2).coerceAtLeast(0)
                gridState.scrollToItem(targetIndex, scrollOffset = -centerOffset)
            }
        }
        withFrameNanos { }
        scrollSettledFlightId = targetId
        latestFlightScrollCompleted(targetId)
    }
    LaunchedEffect(scrollSettledFlightId, latestTargetMeasurement) {
        val settledId = scrollSettledFlightId ?: return@LaunchedEffect
        val measurement = latestTargetMeasurement ?: return@LaunchedEffect
        if (measurement.remoteId == settledId) {
            latestFlightTargetReady(
                measurement.remoteId,
                measurement.boundsInRoot,
                measurement.index,
                measurement.count
            )
        }
    }

    val topBarSubtitle = homeTopBarSubtitle(
        trulyEmpty = trulyEmpty,
        allCount = allRemotes.size,
        filteredCount = remotes.size,
        selectedRoom = selectedRoom,
        selectedCategory = selectedCategory,
        recentFirst = recentFirst
    )

    ProvideExpressiveCanvas {
        val collapsedSearchCapsuleColor = if (ExpressiveSurface.isDark) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
        val expandedSearchCapsuleColor = if (ExpressiveSurface.isDark) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            ExpressiveSurface.card
        }
        val inputPadding = TextFieldDefaults.contentPaddingWithoutLabel()
        val startTextPadding = inputPadding.calculateStartPadding(layoutDirection)
        val endTextPadding = inputPadding.calculateEndPadding(layoutDirection)
        val minTouchSize = LocalMinimumInteractiveComponentSize.current.let {
            if (it.isUnspecified) 0.dp else it
        }
        val leadingSlotWidth = maxOf(48.dp, minTouchSize)
        val horizontalIconPadding = ((minTouchSize - 24.dp) / 2).coerceAtLeast(0.dp)
        val expandedStartInset = leadingSlotWidth + (startTextPadding - horizontalIconPadding).coerceAtLeast(0.dp)

        val snackbarBottomPadding = key(emptyStateSnapKey) {
            val targetBottom = if (trulyEmpty) {
                navBarBottomPadding
            } else {
                floatingChromeHeight + HomeBottomBarMargin + 8.dp + navBarBottomPadding
            }
            val paddingDp by animateDpAsState(
                targetValue = targetBottom,
                animationSpec = AppMotion.layoutSpatialSpec(),
                label = "HomeSnackbarBottomPadding"
            )
            paddingDp
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val rootMaxWidth = maxWidth
            val fabReservedEnd = HomeOuterHorizontalPadding + effectiveFabWidthDp + HomeFabToToolbarGap
            val toolbarMaxWidth = (rootMaxWidth - HomeOuterHorizontalPadding - fabReservedEnd)
                .coerceAtLeast(156.dp)

            Scaffold(
                modifier = Modifier
                    .floatingToolbarVerticalNestedScroll(
                        expanded = effectiveToolbarExpanded,
                        onExpand = { if (toolbarScrollEnabled) toolbarExpanded = true },
                        onCollapse = { if (toolbarScrollEnabled) toolbarExpanded = false }
                    )
                    .let { if (topAppBarScrollBehavior != null) it.nestedScroll(topAppBarScrollBehavior.nestedScrollConnection) else it },
                containerColor = ExpressiveSurface.canvas,
                contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.navigationBars),
                snackbarHost = {
                    AppSnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier.padding(bottom = snackbarBottomPadding)
                    )
                },
                topBar = {
                    ExpressivePageTopBar(
                        title = stringResource(R.string.app_name),
                        wide = wide,
                        subtitle = topBarSubtitle,
                        scrollBehavior = topAppBarScrollBehavior,
                        modifier = Modifier.testTag("home_top_bar"),
                        actions = {
                            HardwareStatusButton(
                                transmitterType = transmitterType,
                                isReady = isHardwareReady,
                                forceMock = isForceMock,
                                onClick = { showTransmitterSheet = true }
                            )
                            Spacer(Modifier.width(4.dp))
                            ActionIconButton(stringResource(R.string.screen_settings), onClick = onSettingsClick) {
                                Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.screen_settings))
                            }
                        }
                    )
                }
            ) { padding ->
                val isFilterEmpty = !trulyEmpty && allRemotes.none { remote ->
                    (selectedCategory == null || remote.category == selectedCategory) &&
                        (selectedRoom == null || remote.room == selectedRoom)
                }
                val showEmptyState = trulyEmpty || isFilterEmpty
                var lastObservedShowEmptyState by remember { mutableStateOf(showEmptyState) }
                var emptyOverlaySnapKey by remember { mutableIntStateOf(0) }
                if (lastObservedShowEmptyState != showEmptyState) {
                    lastObservedShowEmptyState = showEmptyState
                    if (snapEmptyTransition) {
                        emptyOverlaySnapKey++
                    }
                }
                var displayedEmptyIsSearch by remember { mutableStateOf(isFilterEmpty) }
                if (showEmptyState) {
                    displayedEmptyIsSearch = isFilterEmpty
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    ExpandSection(visible = transferBusy) {
                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        val gridColumns = when {
                            wide -> GridCells.Adaptive(minSize = HomeWideGridMinCellSize)
                            maxWidth < 360.dp && density.fontScale >= 1.75f -> GridCells.Fixed(1)
                            else -> GridCells.Fixed(2)
                        }
                        LazyVerticalGrid(
                            columns = gridColumns,
                            state = gridState,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("home_results"),
                            contentPadding = PaddingValues(
                                start = HomeOuterHorizontalPadding,
                                end = HomeOuterHorizontalPadding,
                                top = Spacing.small,
                                bottom = gridBottomPadding
                            ),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
                            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                        ) {
                            gridItemsIndexed(remotes, key = { _, item -> item.id }) { index, remote ->
                                val isFlightTarget = flightRemoteId == remote.id
                                val isFlightHidden = isFlightTarget && hideFlightTarget
                                val isHighlighted = highlightedRemoteId == remote.id
                                RemoteGridCard(
                                    remote = remote,
                                    onClick = { onRemoteClick(remote.id) },
                                    onToggleFavorite = { viewModel.toggleFavorite(remote.id) },
                                    onDelete = { viewModel.deleteRemote(remote.id) },
                                    onEditName = {
                                        editingRoomId = null
                                        editingNameId = remote.id
                                    },
                                    onEditRoom = {
                                        editingNameId = null
                                        editingRoomId = remote.id
                                    },
                                    onEditBrand = { onEditBrandClick(remote.id) },
                                    onExport = { pendingExportRemoteId = remote.id },
                                    catalogBrand = catalogBrands[remote.brandIdx],
                                    showRoom = homeCardSubtitleMode.showRoom,
                                    showBrand = homeCardSubtitleMode.showBrand,
                                    highlightLanding = isHighlighted,
                                    onLandingHighlightFinished = { onHighlightFinished(remote.id) },
                                    modifier = Modifier
                                        .animateItem(
                                            fadeInSpec = if (isFlightTarget) null else motion.defaultEffectsSpec(),
                                            placementSpec = motion.defaultSpatialSpec(),
                                            fadeOutSpec = motion.fastEffectsSpec()
                                        )
                                        .graphicsLayer { alpha = if (isFlightHidden) 0f else 1f }
                                        .testTag("home_remote_card_${remote.id}")
                                        .let { base ->
                                            if (isFlightHidden) {
                                                base.onGloballyPositioned { coords ->
                                                    if (coords.isAttached) {
                                                        latestTargetMeasurement = FlightTargetMeasurement(
                                                            remoteId = remote.id,
                                                            boundsInRoot = coords.boundsInRoot(),
                                                            index = index,
                                                            count = remotes.size
                                                        )
                                                    }
                                                }
                                            } else {
                                                base
                                            }
                                        }
                                )
                            }
                        }

                        key(emptyOverlaySnapKey) {
                            FadeVisibility(
                                visible = showEmptyState,
                                enterSpec = motion.slowEffectsSpec(),
                                exitSpec = motion.fastEffectsSpec()
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .padding(bottom = if (isFilterEmpty) floatingChromeHeight + HomeBottomBarMargin else navBarBottomPadding)
                                        .focusProperties { canFocus = showEmptyState }
                                        .then(if (showEmptyState) Modifier else Modifier.clearAndSetSemantics {})
                                ) {
                                    EmptyStateView(
                                        isSearch = displayedEmptyIsSearch,
                                        hasSearchQuery = false,
                                        showAddAction = true,
                                        actionsEnabled = true,
                                        onResetSearch = {
                                            if (showEmptyState) {
                                                viewModel.selectCategory(null)
                                                viewModel.selectRoom(null)
                                                viewModel.setRecentFirst(false)
                                            }
                                        },
                                        onMatchRemote = { if (showEmptyState) onAddRemoteClick() },
                                        onLearnRemote = { if (showEmptyState) onLearnRemoteClick() }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Bottom floating toolbar: portrait spans start-to-FAB; landscape clusters beside the FAB at bottom-end.
            // On downward scroll or when the FAB menu expands, the toolbar collapses horizontally rightward into the compact 56dp FAB.
            key(emptyStateSnapKey) {
                AnimatedVisibility(
                    visible = !trulyEmpty,
                    modifier = Modifier.align(Alignment.BottomEnd),
                    enter = slideInVertically(AppMotion.layoutSpatialSpec()) { it / 2 } +
                        fadeIn(motion.defaultEffectsSpec()),
                    exit = slideOutVertically(AppMotion.layoutSpatialSpec()) { it / 2 } +
                        fadeOut(motion.fastEffectsSpec())
                ) {
                    val toolbarActive = screenActive && !trulyEmpty && !fabMenuExpanded
                    val dismissMenus = fabMenuExpanded ||
                        searchBarState.targetValue == SearchBarValue.Expanded ||
                        !effectiveToolbarExpanded
                    val fabEndReserve = HomeFabToToolbarGap + effectiveFabWidthDp
                    val collapseTuckDistance = HomeFabToToolbarGap + effectiveFabWidthDp * 0.65f
                    Box(
                        modifier = Modifier
                            .padding(
                                end = HomeOuterHorizontalPadding,
                                bottom = HomeBottomBarMargin + navBarBottomPadding
                            )
                            .focusProperties { canFocus = toolbarActive && effectiveToolbarExpanded }
                    ) {
                        ProvideScopedLifecycle(active = toolbarActive, visible = true) {
                            HomeBottomFloatingToolbar(
                                searchBarState = searchBarState,
                                searchPlaceholder = searchPlaceholder,
                                searchCapsuleColor = collapsedSearchCapsuleColor,
                                onSearchClick = {
                                    if (!isExitingSearchForNavigation && !isCollapsingSearchWithIme) {
                                        scope.launch { searchBarState.animateToExpanded() }
                                    }
                                },
                                rooms = rooms,
                                selectedRoom = selectedRoom,
                                selectedCategory = selectedCategory,
                                recentFirst = recentFirst,
                                onSelectRoom = viewModel::selectRoom,
                                onSelectCategory = viewModel::selectCategory,
                                onSetRecentFirst = viewModel::setRecentFirst,
                                onResetFilters = {
                                    viewModel.selectRoom(null)
                                    viewModel.selectCategory(null)
                                    viewModel.setRecentFirst(false)
                                },
                                maxAvailableWidth = toolbarMaxWidth,
                                wide = wide,
                                dismissMenusSignal = dismissMenus,
                                onMenuOpenChange = { anyToolbarMenuOpen = it },
                                expanded = effectiveToolbarExpanded,
                                fabEndReserve = fabEndReserve,
                                collapseTuckDistance = collapseTuckDistance,
                                isSearchDialogVisibleOnScreen = { isSearchDialogDrawn },
                                isSearchDialogHoldingForIme = { isHoldingDialogForIme },
                                onSearchBoundsChanged = { collapsedSearchBounds.value = it },
                                onSearchMetricsChanged = { collapsedSearchMetrics.value = it }
                            )
                        }
                    }
                }
            }

            FadeVisibility(visible = !trulyEmpty && fabMenuExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                        .testTag("home_fab_menu_scrim")
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = closeLabel
                        ) {
                            fabMenuExpanded = false
                        }
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = HomeFabMenuExtraBottomPadding)
            ) {
                key(emptyStateSnapKey) {
                    AnimatedVisibility(
                        visible = !trulyEmpty,
                        enter = scaleIn(motion.defaultSpatialSpec(), initialScale = 0.85f) +
                            fadeIn(motion.defaultEffectsSpec()),
                        exit = scaleOut(AppMotion.compactLayoutSpatialSpec(), targetScale = 0.85f) +
                            fadeOut(motion.fastEffectsSpec())
                    ) {
                        FloatingActionButtonMenu(
                            expanded = fabMenuExpanded,
                            modifier = Modifier.testTag("home_fab_menu"),
                            button = {
                                ToggleFloatingActionButton(
                                    checked = fabMenuExpanded,
                                    onCheckedChange = { fabMenuExpanded = it },
                                    containerColor = ToggleFloatingActionButtonDefaults.containerColor(
                                        initialColor = MaterialTheme.colorScheme.primary,
                                        finalColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier
                                        .onSizeChanged {
                                            fabHeightPx = it.height
                                            fabWidthPx = it.width
                                        }
                                        .testTag("home_fab_toggle")
                                        .semantics {
                                            contentDescription = addRemoteLabel
                                            stateDescription = if (fabMenuExpanded) expandedLabel else collapsedLabel
                                        }
                                ) {
                                    val iconVector by remember {
                                        derivedStateOf {
                                            if (checkedProgress > 0.5f) Icons.Rounded.Close else Icons.Rounded.Add
                                        }
                                    }
                                    Icon(
                                        painter = rememberVectorPainter(iconVector),
                                        contentDescription = null,
                                        modifier = Modifier.animateIcon(
                                            checkedProgress = { checkedProgress },
                                            color = ToggleFloatingActionButtonDefaults.iconColor(
                                                initialColor = MaterialTheme.colorScheme.onPrimary,
                                                finalColor = MaterialTheme.colorScheme.onPrimary
                                            )
                                        )
                                    )
                                }
                            }
                        ) {
                            FloatingActionButtonMenuItem(
                                onClick = {
                                    fabMenuExpanded = false
                                    onAddRemoteClick()
                                },
                                text = { Text(stringResource(R.string.home_action_match_remote)) },
                                icon = { Icon(Icons.Rounded.SettingsRemote, contentDescription = null) },
                                modifier = Modifier.testTag("home_fab_match_remote")
                            )
                            FloatingActionButtonMenuItem(
                                onClick = {
                                    fabMenuExpanded = false
                                    onLearnRemoteClick()
                                },
                                text = { Text(stringResource(R.string.home_action_learn_remote)) },
                                icon = { Icon(Icons.Rounded.Sensors, contentDescription = null) },
                                modifier = Modifier.testTag("home_fab_learn_remote")
                            )
                        }
                    }
                }
            }
        }

        val searchExitDirection = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
        val searchInputFocused = remember { object { var value = false } }
        val inlineFilterChipsSlot: (@Composable () -> Unit)? = if (activeSearchRoomOutside == null) {
            {
                ProvideExpressiveCanvas {
                    val selectedSearchFilters by viewModel.selectedSearchFilters.collectAsStateWithLifecycle()
                    HomeSearchFilterChipsRow(
                        selectedFilters = selectedSearchFilters,
                        onToggleFilter = viewModel::toggleSearchFilter,
                        inline = true
                    )
                }
            }
        } else {
            null
        }
        BottomExpandedFullScreenSearchBar(
            state = searchBarState,
            collapsedBoundsProvider = { collapsedSearchBounds.value },
            onBackDismiss = { dialogKeyboard, dialogView, isImeOpen ->
                if (viewModel.activeSearchRoom.value != null) {
                    viewModel.closeSearchRoom()
                } else {
                    collapseSearchFromBack(dialogKeyboard, dialogView, isImeOpen)
                }
            },
            modifier = Modifier
                .graphicsLayer {
                    if (isHoldingDialogForIme) {
                        alpha = 0f
                        translationX = 0f
                    } else if (isExitingSearchForNavigation) {
                        val p = searchExitProgress.value.coerceIn(0f, 1f)
                        alpha = 1f - p
                        translationX = -searchExitDirection * p * SEARCH_EXIT_OFFSET_FRACTION * size.width
                    } else {
                        alpha = 1f
                        translationX = 0f
                    }
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (isExitingSearchForNavigation || isHoldingDialogForIme) {
                                event.changes.forEach { it.consume() }
                            }
                        }
                    }
                },
            containerColor = ExpressiveSurface.canvas,
            contentAlphaProvider = { manualSearchContentAlpha.value },
            isExiting = isExitingSearchForNavigation,
            properties = DialogProperties(
                dismissOnBackPress = !isExitingSearchForNavigation,
                dismissOnClickOutside = !isExitingSearchForNavigation
            ),
            onInputFocusChanged = { searchInputFocused.value = it },
            inlineAccessory = inlineFilterChipsSlot,
            inputField = { isImeOpen, expandedInputHeightPx, currentInputHeightPx ->
                ExpandedHomeSearchInputField(
                    searchBarState = searchBarState,
                    textFieldState = textFieldState,
                    searchPlaceholder = searchPlaceholder,
                    clearSearchLabel = clearSearchLabel,
                    collapsedCapsuleColor = collapsedSearchCapsuleColor,
                    expandedCapsuleColor = expandedSearchCapsuleColor,
                    expandedStartInset = expandedStartInset,
                    endTextPadding = endTextPadding,
                    expandedInputHeightPx = expandedInputHeightPx,
                    currentInputHeightPx = currentInputHeightPx,
                    collapsedMetricsProvider = { collapsedSearchMetrics.value },
                    isExitingSearchForNavigation = isExitingSearchForNavigation,
                    isImeOpen = isImeOpen,
                    onBackClick = ::collapseSearchFromBack
                )
            }
        ) { topInsetPadding, isInlineAccessoryDocked, isImeOpen ->
            DisposableEffect(Unit) {
                onDispose {
                    isSearchDialogDrawn = false
                    searchInputFocused.value = false
                }
            }
            var showSearchBody by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                isSearchDialogDrawn = true
                showSearchBody = true
            }
            val dialogFocusManager = LocalFocusManager.current
            val dialogKeyboard = LocalSoftwareKeyboardController.current
            val dialogView = LocalView.current
            LaunchedEffect(isExitingSearchForNavigation) {
                if (isExitingSearchForNavigation) {
                    dialogFocusManager.clearFocus(force = true)
                    hideDialogKeyboard(dialogKeyboard, dialogView)
                }
            }
            ProvideExpressiveCanvas {
                ProvideScopedLifecycle(
                    active = screenActive &&
                        !isExitingSearchForNavigation &&
                        searchBarState.targetValue == SearchBarValue.Expanded,
                    visible = true
                ) {
                    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
                    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
                    val roomSearchResults by viewModel.roomSearchResults.collectAsStateWithLifecycle()
                    val brandSearchResults by viewModel.brandSearchResults.collectAsStateWithLifecycle()
                    val selectedSearchFilters by viewModel.selectedSearchFilters.collectAsStateWithLifecycle()
                    val activeSearchRoom by viewModel.activeSearchRoom.collectAsStateWithLifecycle()
                    val activeRoomRemotes by viewModel.activeRoomRemotes.collectAsStateWithLifecycle()
                    val defaultSearchRemotes = remember(allRemotes) {
                        allRemotes.sortedWith(
                            compareByDescending<RemoteProfile> { it.isFavorite }
                                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                        )
                    }
                    val displayedSearchResults = if (
                        searchResults.isEmpty() &&
                        searchQuery.isBlank() &&
                        selectedSearchFilters.isEmpty() &&
                        allRemotes.isNotEmpty()
                    ) {
                        defaultSearchRemotes
                    } else {
                        searchResults
                    }
                    Box(Modifier.fillMaxSize()) {
                        if (showSearchBody) {
                            HomeSearchBody(
                                searchQuery = searchQuery,
                                trulyEmpty = trulyEmpty,
                                selectedFilters = selectedSearchFilters,
                                activeSearchRoom = activeSearchRoom,
                                remoteResults = displayedSearchResults,
                                roomResults = roomSearchResults,
                                brandResults = brandSearchResults,
                                activeRoomRemotes = activeRoomRemotes,
                                catalogBrands = catalogBrands,
                                onToggleFilter = viewModel::toggleSearchFilter,
                                onResetSearch = {
                                    textFieldState.clearText()
                                    viewModel.clearSearchFilters()
                                },
                                onRemoteClick = { id ->
                                    navigateFromSearch(dialogKeyboard, dialogView) { onRemoteClick(id) }
                                },
                                onToggleFavorite = viewModel::toggleFavorite,
                                onDeleteRemote = { id -> viewModel.deleteRemote(id) },
                                onEditRemoteName = { id ->
                                    editingRoomId = null
                                    editingNameId = id
                                },
                                onEditRemoteRoom = { id ->
                                    editingNameId = null
                                    editingRoomId = id
                                },
                                onEditRemoteBrand = { id ->
                                    navigateFromSearch(dialogKeyboard, dialogView) { onEditBrandClick(id) }
                                },
                                onExportRemote = { remote ->
                                    pendingExportRemoteId = remote.id
                                },
                                onRoomClick = { room ->
                                    hideDialogKeyboard(dialogKeyboard, dialogView)
                                    dialogFocusManager.clearFocus(force = true)
                                    viewModel.openSearchRoom(room)
                                },
                                onCloseRoom = viewModel::closeSearchRoom,
                                onManageRoomsClick = {
                                    navigateFromSearch(dialogKeyboard, dialogView, onManageRoomsClick)
                                },
                                onBrandClick = { brand ->
                                    navigateFromSearch(dialogKeyboard, dialogView) { onBrandClick(brand) }
                                },
                                onLearnBrandClick = { brand ->
                                    navigateFromSearch(dialogKeyboard, dialogView) { onLearnBrandClick(brand) }
                                },
                                onMatchRemote = {
                                    navigateFromSearch(dialogKeyboard, dialogView, onAddRemoteClick)
                                },
                                onLearnRemote = {
                                    navigateFromSearch(dialogKeyboard, dialogView, onLearnRemoteClick)
                                },
                                topInsetPadding = topInsetPadding,
                                showFilterChips = !isInlineAccessoryDocked,
                                onScrollDismissKeyboard = {
                                    if (searchInputFocused.value || isImeOpen()) {
                                        hideDialogKeyboard(dialogKeyboard, dialogView)
                                        dialogFocusManager.clearFocus(force = true)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (screenActive) {
        allRemotes.firstOrNull { it.id == editingNameId }?.let { profile ->
            RemoteEditNameDialog(
                profile = profile,
                displayedError = editingError?.asString(),
                busy = editingBusy,
                onInputChanged = { editingError = null },
                onDismiss = { editingNameId = null },
                onSave = { name ->
                    editingError = null
                    editingBusy = true
                    viewModel.updateName(profile.id, name, onError = {
                        if (editingNameId == profile.id) {
                            editingError = it
                            editingBusy = false
                        }
                    }) { editingNameId = null }
                }
            )
        }
        allRemotes.firstOrNull { it.id == editingRoomId }?.let { profile ->
            RemoteEditRoomDialog(
                profile = profile,
                displayedError = editingError?.asString(),
                rooms = rooms,
                busy = editingBusy,
                onInputChanged = { editingError = null },
                onDismiss = { editingRoomId = null },
                onSave = { room ->
                    editingError = null
                    editingBusy = true
                    viewModel.updateRoom(profile.id, room, onError = {
                        if (editingRoomId == profile.id) {
                            editingError = it
                            editingBusy = false
                        }
                    }) { editingRoomId = null }
                }
            )
        }
        allRemotes.firstOrNull { it.id == pendingExportRemoteId }?.let { profile ->
            RemoteExportFormatDialog(
                onDismiss = { pendingExportRemoteId = null },
                onConfirm = { chosenFormat ->
                    pendingExportRemoteId = null
                    exportId = profile.id
                    exportFormat = chosenFormat
                    exportFileName = remoteExportFileName(profile.name, chosenFormat)
                    when (chosenFormat) {
                        RemoteExportFormat.RIMOAT_JSON -> exportJsonLauncher.launch(exportFileName)
                        RemoteExportFormat.FLIPPER_IR -> exportFlipperIrLauncher.launch(exportFileName)
                    }
                }
            )
        }
        exportedUri?.let { saved ->
            BackupSavedDialog(
                savedUri = saved,
                onDismiss = { exportedUri = null },
                onError = backupViewModel::reportTransferError,
                mimeType = exportedMimeType
            )
        }
        if (showTransmitterSheet) {
            TransmitterSelectionBottomSheet(
                transmitterManager = viewModel.transmitterManager,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                onDismissRequest = { showTransmitterSheet = false }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpandedHomeSearchInputField(
    searchBarState: SearchBarState,
    textFieldState: TextFieldState,
    searchPlaceholder: String,
    clearSearchLabel: String,
    collapsedCapsuleColor: Color,
    expandedCapsuleColor: Color,
    expandedStartInset: Dp,
    endTextPadding: Dp,
    expandedInputHeightPx: () -> Int,
    currentInputHeightPx: () -> Float,
    collapsedMetricsProvider: () -> CollapsedSearchMetrics?,
    isExitingSearchForNavigation: Boolean,
    isImeOpen: () -> Boolean,
    onBackClick: (SoftwareKeyboardController?, View, () -> Boolean) -> Unit
) {
    val backLabel = stringResource(R.string.screen_back)
    val dialogKeyboard = LocalSoftwareKeyboardController.current
    val dialogView = LocalView.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val dirSign = if (isRtl) -1f else 1f
    val fieldMetrics = remember(density, expandedStartInset) {
        object {
            var rootCoords: LayoutCoordinates? = null
            var iconCenterOffsetPx: Float = with(density) { 28.dp.toPx() }
            var placeholderStartOffsetPx: Float = with(density) { expandedStartInset.toPx() }
        }
    }

    LaunchedEffect(searchBarState.targetValue) {
        if (searchBarState.targetValue == SearchBarValue.Collapsed) {
            // Hide IME on the Dialog's own window while keeping the text input session intact;
            // clearing focus early tears down InputConnection mid-hide and flickers the IME.
            hideDialogKeyboard(dialogKeyboard, dialogView)
        }
    }

    val transparentInputFieldColors = SearchBarDefaults.inputFieldColors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent
    )
    val hiddenCursorInputFieldColors = SearchBarDefaults.inputFieldColors(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        cursorColor = Color.Transparent
    )
    val showCursor by remember(searchBarState, isExitingSearchForNavigation) {
        derivedStateOf {
            !isExitingSearchForNavigation &&
                searchBarState.targetValue == SearchBarValue.Expanded &&
                searchBarState.progress >= 0.85f
        }
    }
    val isCollapsingWithQuery by remember(searchBarState, textFieldState) {
        derivedStateOf {
            searchBarState.targetValue == SearchBarValue.Collapsed &&
                textFieldState.text.isNotEmpty()
        }
    }
    val effectiveColors = when {
        isCollapsingWithQuery -> {
            val queryAlpha = collapsingQueryTextAlpha(
                searchBarExpandedFraction(searchBarState.progress)
            )
            SearchBarDefaults.inputFieldColors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedTextColor = transparentInputFieldColors.focusedTextColor.copy(alpha = queryAlpha),
                unfocusedTextColor = transparentInputFieldColors.unfocusedTextColor.copy(alpha = queryAlpha),
                cursorColor = Color.Transparent
            )
        }
        showCursor -> transparentInputFieldColors
        else -> hiddenCursorInputFieldColors
    }

    Box(
        modifier = Modifier.drawBehind {
            val fraction = searchBarExpandedFraction(searchBarState.progress)
            val radius = size.height / 2f
            drawRoundRect(
                color = lerpColor(collapsedCapsuleColor, expandedCapsuleColor, fraction),
                cornerRadius = CornerRadius(radius, radius)
            )
        },
        propagateMinConstraints = true
    ) {
        Layout(
            modifier = Modifier.onGloballyPositioned { fieldMetrics.rootCoords = it },
            content = {
                SearchBarDefaults.InputField(
                    textFieldState = textFieldState,
                    searchBarState = searchBarState,
                    onSearch = { hideDialogKeyboard(dialogKeyboard, dialogView) },
                    modifier = Modifier.testTag("home_search_expanded_input"),
                    colors = effectiveColors,
                    placeholder = {
                        Box(
                            modifier = Modifier
                                .wrapContentHeight(unbounded = true)
                                .onGloballyPositioned { coords ->
                                    val root = fieldMetrics.rootCoords?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                    if (coords.isAttached) {
                                        val pos = root.localPositionOf(coords, Offset.Zero)
                                        fieldMetrics.placeholderStartOffsetPx = if (isRtl) {
                                            root.size.width - (pos.x + coords.size.width)
                                        } else {
                                            pos.x
                                        }
                                    }
                                },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = searchPlaceholder,
                                modifier = Modifier
                                    .graphicsLayer {
                                        val f = searchBarExpandedFraction(searchBarState.progress)
                                        val collapsedMetrics = collapsedMetricsProvider()
                                        val targetStart = collapsedMetrics?.placeholderStartOffsetPx
                                        if (targetStart != null) {
                                            translationX = lerp(
                                                (targetStart - fieldMetrics.placeholderStartOffsetPx) * dirSign,
                                                0f,
                                                f
                                            )
                                        } else if (collapsedMetrics != null) {
                                            alpha = f
                                        }
                                    }
                                    .testTag("home_search_expanded_placeholder"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    leadingIcon = {
                        ActionIconButton(
                            label = backLabel,
                            onClick = {
                                onBackClick(dialogKeyboard, dialogView, isImeOpen)
                            }
                        ) {
                            Box(
                                modifier = Modifier.onGloballyPositioned { coords ->
                                    val root = fieldMetrics.rootCoords?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                    if (coords.isAttached) {
                                        val pos = root.localPositionOf(coords, Offset.Zero)
                                        val cx = pos.x + coords.size.width / 2f
                                        fieldMetrics.iconCenterOffsetPx = if (isRtl) root.size.width - cx else cx
                                    }
                                },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        val f = searchBarExpandedFraction(searchBarState.progress)
                                        val collapsedIconCenter = collapsedMetricsProvider()?.iconCenterOffsetPx
                                        if (collapsedIconCenter != null) {
                                            translationX = lerp(
                                                (collapsedIconCenter - fieldMetrics.iconCenterOffsetPx) * dirSign,
                                                0f,
                                                f
                                            )
                                        }
                                        val iconScale = lerp(20f / 24f, 1f, f)
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.graphicsLayer {
                                            val f = searchBarExpandedFraction(searchBarState.progress)
                                            alpha = (1f - f * 2f).coerceIn(0f, 1f)
                                            rotationZ = lerp(0f, 24f, f)
                                        }
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = null,
                                        modifier = Modifier.graphicsLayer {
                                            val f = searchBarExpandedFraction(searchBarState.progress)
                                            alpha = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f)
                                            rotationZ = lerp(-24f, 0f, f)
                                        }
                                    )
                                }
                            }
                        }
                    },
                    trailingIcon = if (textFieldState.text.isNotEmpty()) {
                        {
                            ActionIconButton(
                                label = clearSearchLabel,
                                modifier = Modifier.graphicsLayer {
                                    val fraction = searchBarExpandedFraction(searchBarState.progress)
                                    alpha = if (isCollapsingWithQuery) {
                                        collapsingQueryTextAlpha(fraction)
                                    } else {
                                        fraction
                                    }
                                },
                                onClick = { textFieldState.clearText() }
                            ) {
                                Icon(Icons.Rounded.Clear, contentDescription = null)
                            }
                        }
                    } else {
                        null
                    }
                )
                if (isCollapsingWithQuery) {
                    val startPaddingDp = with(density) { fieldMetrics.placeholderStartOffsetPx.toDp() }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = startPaddingDp, end = endTextPadding)
                            .clearAndSetSemantics {}
                            .graphicsLayer {
                                val f = searchBarExpandedFraction(searchBarState.progress)
                                val collapsedMetrics = collapsedMetricsProvider()
                                val targetStart = collapsedMetrics?.placeholderStartOffsetPx
                                if (targetStart != null) {
                                    translationX = lerp(
                                        (targetStart - fieldMetrics.placeholderStartOffsetPx) * dirSign,
                                        0f,
                                        f
                                    )
                                }
                                alpha = if (collapsedMetrics != null && targetStart == null) {
                                    collapsingPlaceholderAlpha(f) * f
                                } else {
                                    collapsingPlaceholderAlpha(f)
                                }
                            },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = searchPlaceholder,
                            style = MaterialTheme.typography.bodyLarge,
                            color = transparentInputFieldColors.unfocusedPlaceholderColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        ) { measurables, constraints ->
            val targetHeight = maxOf(constraints.maxHeight, expandedInputHeightPx()).coerceAtLeast(1)
            val childConstraints = Constraints.fixed(constraints.maxWidth, targetHeight)
            val placeables = measurables.map { it.measure(childConstraints) }
            val capsuleHeight = currentInputHeightPx().takeIf { it > 0f } ?: constraints.maxHeight.toFloat()
            layout(constraints.maxWidth, constraints.maxHeight) {
                placeables.forEach { placeable ->
                    val exactY = (capsuleHeight - placeable.height) / 2f
                    val placedY = exactY.roundToInt()
                    placeable.placeRelativeWithLayer(0, placedY) {
                        translationY = exactY - placedY
                    }
                }
            }
        }
    }
}

private fun hideDialogKeyboard(dialogKeyboard: SoftwareKeyboardController?, dialogView: View?) {
    dialogKeyboard?.hide()
    val view = dialogView ?: return
    val window = view.findDialogWindow() ?: return
    WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
}

private fun View.findDialogWindow(): Window? {
    var current: Any? = this
    while (current != null) {
        if (current is DialogWindowProvider) return current.window
        current = (current as? View)?.parent
    }
    return null
}

private const val SEARCH_BAR_EXPANDED_THRESHOLD = 0.02f
private const val SEARCH_BAR_HOLD_PROGRESS = 0.0205f
private const val SEARCH_IME_HIDE_TIMEOUT_MS = 350L
private const val SEARCH_EXIT_OFFSET_FRACTION = 0.05f

private fun searchBarExpandedFraction(progress: Float): Float =
    ((progress - SEARCH_BAR_EXPANDED_THRESHOLD) / (1f - SEARCH_BAR_EXPANDED_THRESHOLD)).coerceIn(0f, 1f)

private fun collapsingQueryTextAlpha(expandedFraction: Float): Float =
    ((expandedFraction - 0.45f) / 0.55f).coerceIn(0f, 1f)

private fun collapsingPlaceholderAlpha(expandedFraction: Float): Float =
    ((0.55f - expandedFraction) / 0.55f).coerceIn(0f, 1f)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun rememberTouchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val accessibilityManager = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }
    var enabled by remember(accessibilityManager) {
        mutableStateOf(accessibilityManager?.isTouchExplorationEnabled == true)
    }
    DisposableEffect(accessibilityManager) {
        if (accessibilityManager == null) {
            return@DisposableEffect onDispose {}
        }
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { isEnabled ->
            enabled = isEnabled
        }
        accessibilityManager.addTouchExplorationStateChangeListener(listener)
        enabled = accessibilityManager.isTouchExplorationEnabled
        onDispose {
            accessibilityManager.removeTouchExplorationStateChangeListener(listener)
        }
    }
    return enabled
}
