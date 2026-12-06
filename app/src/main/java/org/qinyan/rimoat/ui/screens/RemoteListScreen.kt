@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.AppBarWithSearch
import androidx.compose.material3.ExpandedFullScreenContainedSearchBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBarDefaults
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.SwipeRemoteCard
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.FadeVisibility
import org.qinyan.rimoat.ui.motion.LocalMotionActive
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
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val filtersScroll = rememberScrollState()
    var previousWide by rememberSaveable { mutableStateOf(wide) }
    val scrollAnchor = rememberSaveable(saver = HomeScrollAnchorSaver) { HomeScrollAnchor() }
    val screenActive = LocalMotionActive.current
    val remotes by viewModel.filteredRemotes.collectAsStateWithLifecycle()
    val currentRemotes by rememberUpdatedState(remotes)

    LaunchedEffect(wide) {
        if (previousWide != wide) {
            homeAnchorIndex(currentRemotes, scrollAnchor.remoteId)?.let { index ->
                if (wide) gridState.scrollToItem(index, scrollAnchor.offset) else listState.scrollToItem(index, scrollAnchor.offset)
            }
            if (currentRemotes.isEmpty()) {
                scrollAnchor.remoteId = null
                scrollAnchor.offset = 0
            }
            previousWide = wide
        }
        snapshotFlow {
            if (wide) gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to gridState.firstVisibleItemScrollOffset }
            else listState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to listState.firstVisibleItemScrollOffset }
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
    val categories = remoteCategoryFilters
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
    val collapsedTextFieldState = rememberTextFieldState()
    LaunchedEffect(collapsedTextFieldState) {
        snapshotFlow { collapsedTextFieldState.text.toString() }.collect { typed ->
            if (typed.isNotEmpty()) {
                textFieldState.setTextAndPlaceCursorAtEnd(textFieldState.text.toString() + typed)
                collapsedTextFieldState.clearText()
            }
        }
    }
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
        if (collapsedTextFieldState.text.isNotEmpty()) {
            collapsedTextFieldState.clearText()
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
    val searchExitProgress = remember { Animatable(0f) }

    fun navigateFromSearch(action: () -> Unit) {
        if (isExitingSearchForNavigation) return
        isExitingSearchForNavigation = true
        keyboard?.hide()
        hostFocusManager.clearFocus(force = true)
        onSearchNavigationStarting()
        action()
        scope.launch {
            try {
                // Let the destination compose and lay out its first frame behind the search overlay
                // before fading the search overlay out, avoiding both cold-frame flashes and
                // Material 3's collapse-to-pill window competition.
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

    LaunchedEffect(isSearchDialogVisible) {
        if (wasSearchVisible && !isSearchDialogVisible) {
            clearSearchSession()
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
    LaunchedEffect(screenActive, trulyEmpty, searchBarState.targetValue) {
        if (!screenActive || trulyEmpty || searchBarState.targetValue == SearchBarValue.Expanded) {
            fabMenuExpanded = false
        }
        if (searchBarState.targetValue == SearchBarValue.Collapsed) {
            // Clear the main-window collapsed field's focus immediately on collapse so closing
            // the expanded dialog never flashes a caret during Material 3's 100ms delay.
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

    val errorAppMessage by viewModel.errorAppMessage.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingError by remember(editingId) { mutableStateOf<UiText?>(null) }
    var editingBusy by remember(editingId) { mutableStateOf(false) }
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
    LaunchedEffect(screenActive, activeError, editingId) {
        if (screenActive && editingId == null) activeError?.let { appError ->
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
    val effectiveFabDp = with(density) {
        (if (fabHeightPx > 0) fabHeightPx else 56.dp.roundToPx()).toDp()
    }
    val fabBottomPadding = if (trulyEmpty) 8.dp else effectiveFabDp + 32.dp

    val currentWide by rememberUpdatedState(wide)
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
        snapshotFlow {
            if (currentWide) gridState.layoutInfo.viewportEndOffset else listState.layoutInfo.viewportEndOffset
        }.first { it > 0 }
        val effectiveFabPx = if (fabHeightPx > 0) fabHeightPx else with(density) { 56.dp.roundToPx() }
        val fabClearancePx = effectiveFabPx + with(density) { 24.dp.roundToPx() }
        if (currentWide) {
            val info = gridState.layoutInfo
            val visible = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            val safeTop = info.viewportStartOffset
            val safeBottom = (info.viewportEndOffset - fabClearancePx).coerceAtLeast(safeTop)
            val fullyVisible = visible != null &&
                visible.offset.y >= safeTop &&
                visible.offset.y + visible.size.height <= safeBottom
            if (!fullyVisible) {
                val safeHeight = (safeBottom - safeTop).coerceAtLeast(0)
                val estimatedHeight = visible?.size?.height ?: info.visibleItemsInfo.firstOrNull()?.size?.height ?: 0
                val centerOffset = ((safeHeight - estimatedHeight) / 2).coerceAtLeast(0)
                gridState.scrollToItem(targetIndex, scrollOffset = -centerOffset)
            }
        } else {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            val safeTop = info.viewportStartOffset
            val safeBottom = (info.viewportEndOffset - fabClearancePx).coerceAtLeast(safeTop)
            val fullyVisible = visible != null &&
                visible.offset >= safeTop &&
                visible.offset + visible.size <= safeBottom
            if (!fullyVisible) {
                if (targetIndex == 0) {
                    listState.scrollToItem(0)
                } else {
                    val safeHeight = (safeBottom - safeTop).coerceAtLeast(0)
                    val estimatedHeight = visible?.size ?: info.visibleItemsInfo.firstOrNull()?.size ?: 0
                    val centerOffset = ((safeHeight - estimatedHeight) / 2).coerceAtLeast(0)
                    listState.scrollToItem(targetIndex, scrollOffset = -centerOffset)
                }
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

    ProvideExpressiveCanvas {
        val searchCapsuleColor = if (ExpressiveSurface.isDark) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            ExpressiveSurface.card
        }
        val searchInputFieldColors = SearchBarDefaults.inputFieldColors(
            focusedContainerColor = searchCapsuleColor,
            unfocusedContainerColor = searchCapsuleColor,
            disabledContainerColor = searchCapsuleColor
        )
        val hiddenCursorInputFieldColors = SearchBarDefaults.inputFieldColors(
            focusedContainerColor = searchCapsuleColor,
            unfocusedContainerColor = searchCapsuleColor,
            disabledContainerColor = searchCapsuleColor,
            cursorColor = Color.Transparent
        )
        val inputPadding = TextFieldDefaults.contentPaddingWithoutLabel()
        val startTextPadding = inputPadding.calculateStartPadding(layoutDirection)
        val endTextPadding = inputPadding.calculateEndPadding(layoutDirection)
        val minTouchSize = LocalMinimumInteractiveComponentSize.current.let {
            if (it.isUnspecified) 0.dp else it
        }
        val leadingSlotWidth = maxOf(48.dp, minTouchSize)
        val horizontalIconPadding = ((minTouchSize - 24.dp) / 2).coerceAtLeast(0.dp)
        val expandedStartInset = leadingSlotWidth + (startTextPadding - horizontalIconPadding).coerceAtLeast(0.dp)
        val expandedEndInset = if (textFieldState.text.isNotEmpty()) {
            leadingSlotWidth + (endTextPadding - horizontalIconPadding).coerceAtLeast(0.dp)
        } else {
            endTextPadding
        }
        val searchInputField: @Composable (Boolean) -> Unit = { expandedHost ->
            val backLabel = stringResource(R.string.screen_back)
            if (expandedHost) {
                LaunchedEffect(searchBarState.targetValue) {
                    if (searchBarState.targetValue == SearchBarValue.Collapsed) {
                        // Hide IME while keeping the dialog field's text input session intact;
                        // clearing focus early tears down InputConnection (TYPE_NULL) mid-hide
                        // and causes the IME to flicker to a password/bare layout before closing.
                        keyboard?.hide()
                    }
                }
            }
            val showCursor by remember(expandedHost, searchBarState) {
                derivedStateOf {
                    expandedHost &&
                        !isExitingSearchForNavigation &&
                        searchBarState.targetValue == SearchBarValue.Expanded &&
                        searchBarState.progress >= 0.85f
                }
            }
            val isCollapsingWithQuery = expandedHost &&
                searchBarState.targetValue == SearchBarValue.Collapsed &&
                textFieldState.text.isNotEmpty()
            val effectiveColors = when {
                isCollapsingWithQuery -> {
                    val queryAlpha = collapsingQueryTextAlpha(
                        searchBarExpandedFraction(searchBarState.progress)
                    )
                    SearchBarDefaults.inputFieldColors(
                        focusedContainerColor = searchCapsuleColor,
                        unfocusedContainerColor = searchCapsuleColor,
                        disabledContainerColor = searchCapsuleColor,
                        focusedTextColor = searchInputFieldColors.focusedTextColor.copy(alpha = queryAlpha),
                        unfocusedTextColor = searchInputFieldColors.unfocusedTextColor.copy(alpha = queryAlpha),
                        cursorColor = Color.Transparent
                    )
                }
                showCursor -> searchInputFieldColors
                else -> hiddenCursorInputFieldColors
            }
            val fieldContent: @Composable () -> Unit = {
                SearchBarDefaults.InputField(
                    textFieldState = if (expandedHost) textFieldState else collapsedTextFieldState,
                    searchBarState = searchBarState,
                    onSearch = { keyboard?.hide() },
                    modifier = Modifier.testTag(
                        if (expandedHost) "home_search_expanded_input" else "home_search_collapsed_input"
                    ),
                    colors = effectiveColors,
                    textStyle = LocalTextStyle.current.copy(
                        textAlign = if (expandedHost) TextAlign.Start else TextAlign.Center
                    ),
                    placeholder = {
                        if (expandedHost) {
                            ExpandedSearchPlaceholder(
                                text = searchPlaceholder,
                                progress = { searchBarState.progress },
                                startInset = expandedStartInset,
                                endInset = expandedEndInset,
                                collapsedStartPadding = startTextPadding,
                                collapsedEndPadding = endTextPadding
                            )
                        } else {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = searchPlaceholder,
                                    modifier = Modifier.testTag("home_search_collapsed_placeholder"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    leadingIcon = if (expandedHost) {
                        {
                            ActionIconButton(
                                label = backLabel,
                                modifier = Modifier.graphicsLayer {
                                    alpha = searchBarExpandedFraction(searchBarState.progress)
                                },
                                onClick = {
                                    keyboard?.hide()
                                    scope.launch { searchBarState.animateToCollapsed() }
                                }
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                            }
                        }
                    } else {
                        null
                    },
                    trailingIcon = if (expandedHost && textFieldState.text.isNotEmpty()) {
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
            }
            if (expandedHost) {
                Box(propagateMinConstraints = true) {
                    fieldContent()
                    if (isCollapsingWithQuery) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .padding(start = startTextPadding, end = endTextPadding)
                                .clearAndSetSemantics {}
                                .graphicsLayer {
                                    alpha = collapsingPlaceholderAlpha(
                                        searchBarExpandedFraction(searchBarState.progress)
                                    )
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = searchPlaceholder,
                                style = MaterialTheme.typography.bodyLarge,
                                color = searchInputFieldColors.unfocusedPlaceholderColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            } else {
                fieldContent()
            }
        }

        val snackbarBottomPadding = key(emptyStateSnapKey) {
            val paddingDp by animateDpAsState(
                targetValue = if (trulyEmpty) 0.dp else effectiveFabDp + 24.dp,
                animationSpec = AppMotion.layoutSpatialSpec(),
                label = "HomeSnackbarBottomPadding"
            )
            paddingDp
        }

        Box(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = ExpressiveSurface.canvas,
                snackbarHost = {
                    AppSnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier.padding(bottom = snackbarBottomPadding)
                    )
                },
                topBar = {
                    AppBarWithSearch(
                        state = searchBarState,
                        modifier = Modifier.testTag("home_search_bar"),
                        inputField = { searchInputField(false) },
                        navigationIcon = {
                            HardwareStatusButton(
                                transmitterType = transmitterType,
                                isReady = isHardwareReady,
                                forceMock = isForceMock,
                                onClick = { showTransmitterSheet = true }
                            )
                        },
                        actions = {
                            ActionIconButton(stringResource(R.string.screen_settings), onClick = onSettingsClick) {
                                Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.screen_settings))
                            }
                        },
                        colors = SearchBarDefaults.appBarWithSearchColors(
                            searchBarColors = SearchBarDefaults.colors(
                                containerColor = searchCapsuleColor,
                                inputFieldColors = searchInputFieldColors
                            ),
                            scrolledSearchBarContainerColor = searchCapsuleColor,
                            appBarContainerColor = ExpressiveSurface.canvas,
                            scrolledAppBarContainerColor = ExpressiveSurface.scrolledTopBar
                        )
                    )
                }
            ) { padding ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .pointerInput(screenActive, trulyEmpty, selectedCategory, layoutDirection, fabMenuExpanded) {
                            if (!screenActive || trulyEmpty || fabMenuExpanded) return@pointerInput
                            val threshold = 64.dp.toPx()
                            var dragDistance = 0f
                            // Child card gestures and scrolling consume their own drags first.
                            detectHorizontalDragGestures(
                                onDragStart = { dragDistance = 0f },
                                onDragCancel = { dragDistance = 0f },
                                onDragEnd = {
                                    val distance = if (layoutDirection == LayoutDirection.Rtl) -dragDistance else dragDistance
                                    val step = when {
                                        distance <= -threshold -> 1
                                        distance >= threshold -> -1
                                        else -> 0
                                    }
                                    val currentIndex = categories.indexOf(selectedCategory)
                                    val nextIndex = (currentIndex + step).coerceIn(categories.indices)
                                    if (nextIndex != currentIndex) viewModel.selectCategory(categories[nextIndex])
                                }
                            ) { _, amount -> dragDistance += amount }
                        }
                ) {
                    val roomAndSortBar: @Composable () -> Unit = {
                        RoomAndSortBar(
                            rooms = rooms,
                            selectedRoom = selectedRoom,
                            recentFirst = recentFirst,
                            onSetRecentFirst = viewModel::setRecentFirst,
                            onSelectRoom = viewModel::selectRoom,
                            horizontalPadding = if (wide) 0.dp else 16.dp
                        )
                    }
                    val remoteRow: @Composable (RemoteProfile, Int, Int, Modifier) -> Unit = { remote, index, count, itemModifier ->
                        val isFlightHidden = flightRemoteId == remote.id && hideFlightTarget
                        val isHighlighted = highlightedRemoteId == remote.id
                        SwipeRemoteCard(
                            remote.isFavorite,
                            onFavorite = { viewModel.toggleFavorite(remote.id) },
                            onRemove = { viewModel.deleteRemote(remote.id).await() },
                            modifier = itemModifier.graphicsLayer { alpha = if (isFlightHidden) 0f else 1f }
                        ) {
                            RemoteCard(
                                remote = remote,
                                onClick = { onRemoteClick(remote.id) },
                                onToggleFavorite = { viewModel.toggleFavorite(remote.id) },
                                onDelete = { viewModel.deleteRemote(remote.id) },
                                onEdit = { editingId = remote.id },
                                onExport = {
                                    pendingExportRemoteId = remote.id
                                },
                                index = index,
                                count = count,
                                catalogBrand = catalogBrands[remote.brandIdx],
                                highlightLanding = isHighlighted,
                                onLandingHighlightFinished = { onHighlightFinished(remote.id) },
                                modifier = if (isFlightHidden) {
                                    Modifier.onGloballyPositioned { coords ->
                                        if (coords.isAttached) {
                                            latestTargetMeasurement = FlightTargetMeasurement(
                                                remoteId = remote.id,
                                                boundsInRoot = coords.boundsInRoot(),
                                                index = index,
                                                count = count
                                            )
                                        }
                                    }
                                } else {
                                    Modifier
                                }
                            )
                        }
                    }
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
                    val emptyState: @Composable () -> Unit = {
                        key(emptyOverlaySnapKey) {
                            FadeVisibility(
                                visible = showEmptyState,
                                enterSpec = motion.slowEffectsSpec(),
                                exitSpec = motion.fastEffectsSpec()
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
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
                                            }
                                        },
                                        onMatchRemote = { if (showEmptyState) onAddRemoteClick() },
                                        onLearnRemote = { if (showEmptyState) onLearnRemoteClick() }
                                    )
                                }
                            }
                        }
                    }

                    if (wide) {
                        TwoPaneLayout(
                            primaryFraction = .4f,
                            primaryMaxWidth = 320.dp,
                            primaryMinWidth = 200.dp,
                            showPrimary = !trulyEmpty,
                            collapsePaddingWhenPrimaryHidden = true,
                            snapPrimaryTransitionKey = emptyStateSnapKey,
                            primary = {
                                Column(
                                    Modifier
                                        .fillMaxSize()
                                        .testTag("home_filters")
                                        .verticalScroll(filtersScroll),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CategoryFilterChips(
                                        selectedCategory = selectedCategory,
                                        onSelectCategory = { viewModel.selectCategory(it) }
                                    )
                                    roomAndSortBar()
                                }
                            },
                            secondary = {
                                Column(Modifier.fillMaxSize()) {
                                    ExpandSection(visible = transferBusy) {
                                        LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        LazyVerticalGrid(
                                            columns = GridCells.Adaptive(240.dp),
                                            state = gridState,
                                            modifier = Modifier.fillMaxSize().testTag("home_results"),
                                            contentPadding = PaddingValues(bottom = fabBottomPadding),
                                            horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                            verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                        ) {
                                            gridItems(remotes, key = { it.id }) { remote ->
                                                val isFlightTarget = flightRemoteId == remote.id
                                                remoteRow(
                                                    remote,
                                                    0,
                                                    1,
                                                    Modifier.animateItem(
                                                        fadeInSpec = if (isFlightTarget) null else motion.defaultEffectsSpec(),
                                                        placementSpec = motion.defaultSpatialSpec(),
                                                        fadeOutSpec = motion.fastEffectsSpec()
                                                    )
                                                )
                                            }
                                        }
                                        emptyState()
                                    }
                                }
                            }
                        )
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            key(emptyStateSnapKey) {
                                ExpandSection(
                                    visible = !trulyEmpty,
                                    modifier = Modifier.testTag("home_filters"),
                                    expandFrom = Alignment.Bottom
                                ) {
                                    val filtersActive = screenActive && !trulyEmpty
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusProperties { canFocus = filtersActive }
                                            .then(
                                                if (filtersActive) Modifier else Modifier.pointerInput(Unit) {
                                                    awaitPointerEventScope {
                                                        while (true) {
                                                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                                        }
                                                    }
                                                }
                                            )
                                    ) {
                                        CompositionLocalProvider(LocalMotionActive provides filtersActive) {
                                            Column(
                                                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                CategoryFilterBar(
                                                    selectedCategory = selectedCategory,
                                                    onSelectCategory = { viewModel.selectCategory(it) }
                                                )
                                                roomAndSortBar()
                                            }
                                        }
                                    }
                                }
                            }
                            ExpandSection(visible = transferBusy) {
                                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize().testTag("home_results"),
                                    state = listState,
                                    contentPadding = PaddingValues(
                                        start = 16.dp,
                                        end = 16.dp,
                                        top = 8.dp,
                                        bottom = fabBottomPadding
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                ) {
                                    itemsIndexed(remotes, key = { _, item -> item.id }) { index, remote ->
                                        val isFlightTarget = flightRemoteId == remote.id
                                        remoteRow(
                                            remote,
                                            index,
                                            remotes.size,
                                            Modifier.animateItem(
                                                fadeInSpec = if (isFlightTarget) null else motion.defaultEffectsSpec(),
                                                placementSpec = motion.defaultSpatialSpec(),
                                                fadeOutSpec = motion.fastEffectsSpec()
                                            )
                                        )
                                    }
                                }
                                emptyState()
                            }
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
                    .padding(bottom = 16.dp)
            ) {
                key(emptyStateSnapKey) {
                    FadeVisibility(visible = !trulyEmpty) {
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
                                    .onSizeChanged { fabHeightPx = it.height }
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
        ExpandedFullScreenContainedSearchBar(
            state = searchBarState,
            modifier = if (isExitingSearchForNavigation) {
                Modifier
                    .graphicsLayer {
                        val p = searchExitProgress.value.coerceIn(0f, 1f)
                        alpha = 1f - p
                        translationX = -searchExitDirection * p * SEARCH_EXIT_OFFSET_FRACTION * size.width
                    }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    }
            } else {
                Modifier
            },
            properties = DialogProperties(
                dismissOnBackPress = !isExitingSearchForNavigation,
                dismissOnClickOutside = !isExitingSearchForNavigation
            ),
            inputField = {
                SilenceWindowClickSounds()
                SoundEffectOnInteraction(enabled = false) {
                    searchInputField(true)
                }
            },
            colors = SearchBarDefaults.colors(
                containerColor = ExpressiveSurface.canvas,
                inputFieldColors = searchInputFieldColors
            )
        ) {
            SilenceWindowClickSounds()
            val dialogFocusManager = LocalFocusManager.current
            LaunchedEffect(isExitingSearchForNavigation) {
                if (isExitingSearchForNavigation) {
                    dialogFocusManager.clearFocus(force = true)
                    keyboard?.hide()
                }
            }
            ProvideExpressiveCanvas {
                SoundEffectOnInteraction(enabled = false) {
                    CompositionLocalProvider(LocalMotionActive provides (screenActive && !isExitingSearchForNavigation)) {
                        val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
                        val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
                        val roomSearchResults by viewModel.roomSearchResults.collectAsStateWithLifecycle()
                        val brandSearchResults by viewModel.brandSearchResults.collectAsStateWithLifecycle()
                        val selectedSearchFilters by viewModel.selectedSearchFilters.collectAsStateWithLifecycle()
                        val activeSearchRoom by viewModel.activeSearchRoom.collectAsStateWithLifecycle()
                        val activeRoomRemotes by viewModel.activeRoomRemotes.collectAsStateWithLifecycle()
                        BackHandler(
                            enabled = screenActive &&
                                !isExitingSearchForNavigation &&
                                searchBarState.currentValue == SearchBarValue.Expanded &&
                                activeSearchRoom != null
                        ) {
                            viewModel.closeSearchRoom()
                        }
                        Box(Modifier.fillMaxSize()) {
                            HomeSearchBody(
                                searchQuery = searchQuery,
                                trulyEmpty = trulyEmpty,
                                selectedFilters = selectedSearchFilters,
                                activeSearchRoom = activeSearchRoom,
                                remoteResults = searchResults,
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
                                    navigateFromSearch { onRemoteClick(id) }
                                },
                                onToggleFavorite = viewModel::toggleFavorite,
                                onDeleteRemote = { id -> viewModel.deleteRemote(id) },
                                onEditRemote = { id -> editingId = id },
                                onExportRemote = { remote ->
                                    pendingExportRemoteId = remote.id
                                },
                                onRoomClick = { room ->
                                    keyboard?.hide()
                                    dialogFocusManager.clearFocus(force = true)
                                    viewModel.openSearchRoom(room)
                                },
                                onCloseRoom = viewModel::closeSearchRoom,
                                onManageRoomsClick = {
                                    navigateFromSearch(onManageRoomsClick)
                                },
                                onBrandClick = { brand ->
                                    navigateFromSearch { onBrandClick(brand) }
                                },
                                onLearnBrandClick = { brand ->
                                    navigateFromSearch { onLearnBrandClick(brand) }
                                },
                                onMatchRemote = {
                                    navigateFromSearch(onAddRemoteClick)
                                },
                                onLearnRemote = {
                                    navigateFromSearch(onLearnRemoteClick)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (screenActive) {
        allRemotes.firstOrNull { it.id == editingId }?.let { profile ->
            RemoteEditDialog(
                profile = profile,
                displayedError = editingError?.asString(),
                rooms = rooms,
                busy = editingBusy,
                onInputChanged = { editingError = null },
                onDismiss = { editingId = null },
                onSave = { name, room ->
                    editingError = null
                    editingBusy = true
                    viewModel.updateDetails(profile.id, name, room, onError = {
                        if (editingId == profile.id) {
                            editingError = it
                            editingBusy = false
                        }
                    }) { editingId = null }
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

private const val SEARCH_BAR_EXPANDED_THRESHOLD = 0.02f
private const val SEARCH_EXIT_OFFSET_FRACTION = 0.05f

private fun searchBarExpandedFraction(progress: Float): Float =
    ((progress - SEARCH_BAR_EXPANDED_THRESHOLD) / (1f - SEARCH_BAR_EXPANDED_THRESHOLD)).coerceIn(0f, 1f)

private fun collapsingQueryTextAlpha(expandedFraction: Float): Float =
    ((expandedFraction - 0.45f) / 0.55f).coerceIn(0f, 1f)

private fun collapsingPlaceholderAlpha(expandedFraction: Float): Float =
    ((0.55f - expandedFraction) / 0.55f).coerceIn(0f, 1f)

@Composable
private fun ExpandedSearchPlaceholder(
    text: String,
    progress: () -> Float,
    startInset: Dp,
    endInset: Dp,
    collapsedStartPadding: Dp,
    collapsedEndPadding: Dp
) {
    Layout(
        content = {
            Text(
                text = text,
                modifier = Modifier.testTag("home_search_expanded_placeholder"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    ) { measurables, constraints ->
        val slotWidth = constraints.maxWidth
        val startInsetPx = startInset.roundToPx()
        val endInsetPx = endInset.roundToPx()
        val capsuleWidth = slotWidth + startInsetPx + endInsetPx
        val collapsedSlotWidth = (
            capsuleWidth - collapsedStartPadding.roundToPx() - collapsedEndPadding.roundToPx()
            ).coerceAtLeast(slotWidth)
        val fraction = searchBarExpandedFraction(progress())
        val maxTextWidth = lerp(collapsedSlotWidth, slotWidth, fraction).coerceAtLeast(0)
        val placeable = measurables.first().measure(
            constraints.copy(minWidth = 0, maxWidth = maxTextWidth)
        )
        val centeredX = (capsuleWidth - placeable.width) / 2f - startInsetPx
        val x = (centeredX * (1f - fraction)).roundToInt()
        layout(slotWidth, placeable.height) {
            placeable.placeRelative(x, 0)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
