@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.ui.semantics.Role
import androidx.compose.material3.LinearWavyProgressIndicator
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import org.qinyan.rimoat.ui.screens.settings.BackupSavedDialog
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.FadeVisibility
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.ui.input.nestedscroll.nestedScroll
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import androidx.compose.foundation.layout.BoxWithConstraints
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTopAppBarState
import kotlin.math.abs
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.material3.SnackbarDuration
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.i18n.UiText
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.TransmitterSelectionBottomSheet
import org.qinyan.rimoat.ui.components.clearSearchFocusOnTapOutside
import org.qinyan.rimoat.ui.components.rememberSearchFocusController
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable

private data class FlightTargetMeasurement(
    val remoteId: String,
    val boundsInRoot: Rect,
    val index: Int,
    val count: Int
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemoteListScreen(
    viewModel: RemoteListViewModel,
    onRemoteClick: (String) -> Unit,
    onAddRemoteClick: () -> Unit,
    onSettingsClick: () -> Unit = {},
    backupViewModel: org.qinyan.rimoat.ui.viewmodel.BackupViewModel,
    flightRemoteId: String? = null,
    hideFlightTarget: Boolean = false,
    highlightedRemoteId: String? = null,
    onFlightTargetReady: (remoteId: String, boundsInRoot: Rect, index: Int, count: Int) -> Unit = { _, _, _, _ -> },
    onFlightScrollCompleted: (remoteId: String) -> Unit = {},
    onHighlightFinished: (remoteId: String) -> Unit = {}
) {
    val motion = org.qinyan.rimoat.ui.motion.AppMotion.current
    val wide = rememberWideLayout()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val filtersScroll = rememberScrollState()
    var previousWide by rememberSaveable { mutableStateOf(wide) }
    var anchorRemoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var anchorOffset by rememberSaveable { mutableStateOf(0) }
    val screenActive = LocalMotionActive.current
    val remotes by viewModel.filteredRemotes.collectAsStateWithLifecycle()
    val currentRemotes by rememberUpdatedState(remotes)
    LaunchedEffect(wide) {
        if (previousWide != wide) {
            homeAnchorIndex(currentRemotes, anchorRemoteId)?.let { index ->
                if (wide) gridState.scrollToItem(index, anchorOffset) else listState.scrollToItem(index, anchorOffset)
            }
            if (currentRemotes.isEmpty()) { anchorRemoteId = null; anchorOffset = 0 }
            previousWide = wide
        }
        snapshotFlow {
            if (wide) gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to gridState.firstVisibleItemScrollOffset }
            else listState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to listState.firstVisibleItemScrollOffset }
        }.collect { position ->
            if (position?.first is String) {
                anchorRemoteId = position.first as String
                anchorOffset = position.second
            } else if (currentRemotes.isEmpty()) {
                anchorRemoteId = null
                anchorOffset = 0
            }
        }
    }
    val allRemotes by viewModel.allRemotes.collectAsStateWithLifecycle()
    val trulyEmpty = allRemotes.isEmpty()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val categories = remoteCategoryFilters
    val categoryLabels = DeviceCategory.entries.associateWith { stringResource(it.homeLabelRes) }
    LaunchedEffect(categoryLabels) { viewModel.setCategoryLabels(categoryLabels) }
    val catalogBrands by viewModel.catalogBrands.collectAsStateWithLifecycle()
    val layoutDirection = LocalLayoutDirection.current
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val isHardwareReady by viewModel.isHardwareReady.collectAsStateWithLifecycle()
    val isForceMock by viewModel.isForceMock.collectAsStateWithLifecycle()
    var showTransmitterSheet by rememberSaveable { mutableStateOf(false) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val errorAppMessage by viewModel.errorAppMessage.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingError by remember(editingId) { mutableStateOf<UiText?>(null) }
    var editingBusy by remember(editingId) { mutableStateOf(false) }
    var exportFileName by rememberSaveable { mutableStateOf(remoteExportFileName("")) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportedUri by rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) backupViewModel.export(uri, exportId) { exportedUri = uri.toString() }
    }
    val backupError by backupViewModel.errorAppMessage.collectAsStateWithLifecycle()
    val storageError by viewModel.storageError.collectAsStateWithLifecycle()
    val activeError = errorAppMessage ?: backupError ?: storageError
    LaunchedEffect(screenActive, activeError, editingId) {
        if (screenActive && editingId == null) activeError?.let { appError ->
            val result = snackbar.showAppError(context, appError)
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                when (appError.action) {
                    is ErrorAction.Retry -> if (!backupViewModel.retryLastExport()) {
                        exportLauncher.launch(exportFileName)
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
                if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) viewModel.restoreDeleted(ids)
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
    val windowWidth = LocalConfiguration.current.screenWidthDp.dp
    var fabHeightPx by remember { mutableIntStateOf(0) }
    val canListScroll by remember {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    var fabExpandedByScroll by rememberSaveable { mutableStateOf(true) }
    val fabScrollThresholdPx = with(density) { 8.dp.roundToPx() }
    LaunchedEffect(listState, canListScroll, fabScrollThresholdPx) {
        if (!canListScroll) {
            fabExpandedByScroll = true
            return@LaunchedEffect
        }
        var previousIndex = listState.firstVisibleItemIndex
        var previousOffset = listState.firstVisibleItemScrollOffset
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                when {
                    index == 0 && offset == 0 -> {
                        fabExpandedByScroll = true
                        previousIndex = index
                        previousOffset = offset
                    }
                    index != previousIndex -> {
                        fabExpandedByScroll = index < previousIndex
                        previousIndex = index
                        previousOffset = offset
                    }
                    else -> {
                        val delta = offset - previousOffset
                        if (abs(delta) >= fabScrollThresholdPx) {
                            fabExpandedByScroll = delta < 0
                            previousOffset = offset
                        }
                    }
                }
            }
    }
    val addLabelWidth = androidx.compose.ui.text.rememberTextMeasurer().measure(
        androidx.compose.ui.text.AnnotatedString(addRemoteLabel), MaterialTheme.typography.labelLarge).size.width
    val expandedFab = fabExpandedByScroll && with(density) { addLabelWidth.toDp() } + 96.dp <= windowWidth - 32.dp
    val searchFocus = rememberSearchFocusController()
    val topAppBarState = rememberTopAppBarState()
    val scrollBehavior = if (wide) null else TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = topAppBarState,
        canScroll = { canListScroll || topAppBarState.heightOffset < 0f }
    )
    LaunchedEffect(remotes.size, selectedCategory, selectedRoom, searchQuery, trulyEmpty) {
        if (!canListScroll && topAppBarState.heightOffset != 0f) {
            topAppBarState.heightOffset = 0f
        }
    }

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
        if (currentWide) {
            val info = gridState.layoutInfo
            val visible = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            val fullyVisible = visible != null &&
                visible.offset.y >= info.viewportStartOffset &&
                visible.offset.y + visible.size.height <= info.viewportEndOffset
            if (!fullyVisible) {
                gridState.scrollToItem(targetIndex)
            }
        } else {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo.firstOrNull { it.index == targetIndex }
            val effectiveFabPx = if (fabHeightPx > 0) fabHeightPx else with(density) { 56.dp.roundToPx() }
            val fabClearancePx = effectiveFabPx + with(density) { 24.dp.roundToPx() }
            val safeTop = info.viewportStartOffset
            val safeBottom = (info.viewportEndOffset - fabClearancePx).coerceAtLeast(safeTop)
            val fullyVisible = visible != null &&
                visible.offset >= safeTop &&
                visible.offset + visible.size <= safeBottom
            if (!fullyVisible) {
                if (targetIndex == 0) {
                    topAppBarState.heightOffset = 0f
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
    Scaffold(
        modifier = Modifier
            .let { if (scrollBehavior != null) it.nestedScroll(scrollBehavior.nestedScrollConnection) else it }
            .clearSearchFocusOnTapOutside(searchFocus),
        containerColor = ExpressiveSurface.canvas,
        snackbarHost = { AppSnackbarHost(snackbar) },
        topBar = {
            ExpressivePageTopBar(
                title = stringResource(R.string.app_name),
                wide = wide,
                subtitle = if (!trulyEmpty) stringResource(R.string.screen_remote_count, allRemotes.size) else null,
                scrollBehavior = scrollBehavior,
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
        },
        floatingActionButton = {
            FadeVisibility(visible = !trulyEmpty && !wide) {
                ExtendedFloatingActionButton(
                    onClick = { if (!trulyEmpty) onAddRemoteClick() },
                    expanded = expandedFab,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                        .onSizeChanged { fabHeightPx = it.height }
                        .semantics { contentDescription = addRemoteLabel },
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.screen_add_remote)) })
            }
        }
    ) { padding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(padding)
                .pointerInput(screenActive, trulyEmpty, selectedCategory, layoutDirection) {
                    if (!screenActive || trulyEmpty) return@pointerInput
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
            val searchBar: @Composable (Modifier) -> Unit = { barModifier ->
                org.qinyan.rimoat.ui.components.RemoteSearchBar(
                    query = searchQuery,
                    onQueryChange = viewModel::setSearchQuery,
                    placeholder = stringResource(if (wide && maxWidth < 600.dp) R.string.screen_search_short else R.string.screen_search_remote),
                    modifier = barModifier,
                    focusController = searchFocus
                )
            }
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
                org.qinyan.rimoat.ui.components.SwipeRemoteCard(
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
                        onExport = { exportId = remote.id; exportFileName = remoteExportFileName(remote.name); exportLauncher.launch(exportFileName) },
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
            val emptyState: @Composable () -> Unit = {
                FadeVisibility(visible = remotes.isEmpty()) {
                    EmptyStateView(
                        isSearch = !trulyEmpty,
                        hasSearchQuery = searchQuery.isNotBlank(),
                        showAddAction = !wide,
                        actionsEnabled = remotes.isEmpty(),
                        onResetSearch = {
                            if (searchQuery.isNotBlank()) viewModel.setSearchQuery("")
                            else {
                                viewModel.selectCategory(null)
                                viewModel.selectRoom(null)
                            }
                        },
                        onAddRemote = onAddRemoteClick
                    )
                }
            }
            if (wide) {
                TwoPaneLayout(primaryFraction = .4f, primaryMaxWidth = 320.dp, primaryMinWidth = 200.dp, primary = {
                    Column(Modifier.fillMaxSize().testTag("home_filters"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(filtersScroll),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExpandSection(visible = !trulyEmpty) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                searchBar(Modifier)
                                CategoryFilterChips(
                                    selectedCategory = selectedCategory,
                                    onSelectCategory = { viewModel.selectCategory(it) }
                                )
                                roomAndSortBar()
                            }
                        }
                        }
                        androidx.compose.material3.Button(onClick = onAddRemoteClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.screen_add_remote))
                        }
                    }
                }, secondary = {
                    Column(Modifier.fillMaxSize()) {
                        ExpandSection(visible = transferBusy) {
                            androidx.compose.material3.LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Box(Modifier.fillMaxSize()) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(240.dp),
                                state = gridState,
                                modifier = Modifier.fillMaxSize().testTag("home_results"),
                                contentPadding = PaddingValues(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                verticalArrangement = Arrangement.spacedBy(Spacing.small)
                            ) {
                                gridItems(remotes, key = { it.id }) { remote ->
                                    remoteRow(remote, 0, 1, Modifier.animateItem(
                                        fadeInSpec = motion.defaultEffectsSpec(),
                                        placementSpec = motion.defaultSpatialSpec(),
                                        fadeOutSpec = motion.fastEffectsSpec()))
                                }
                            }
                            emptyState()
                        }
                    }
                })
            } else {
                Column(Modifier.fillMaxSize()) {
                    ExpandSection(visible = !trulyEmpty) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            searchBar(Modifier.padding(horizontal = 16.dp))
                            CategoryFilterBar(
                                selectedCategory = selectedCategory,
                                onSelectCategory = { viewModel.selectCategory(it) }
                            )
                            roomAndSortBar()
                        }
                    }
                    ExpandSection(visible = transferBusy) {
                        androidx.compose.material3.LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    // Remotes List
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize().testTag("home_results"),
                            state = listState,
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp,
                                bottom = if (trulyEmpty) 8.dp else with(density) { fabHeightPx.toDp() } + 32.dp),
                            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                        ) {
                            itemsIndexed(remotes, key = { _, item -> item.id }) { index, remote ->
                                remoteRow(remote, index, remotes.size, Modifier.animateItem(
                                    fadeInSpec = motion.defaultEffectsSpec(),
                                    placementSpec = motion.defaultSpatialSpec(),
                                    fadeOutSpec = motion.fastEffectsSpec()))
                            }

                        }
                        emptyState()
                    }
                }
            }
        }
    }
    }

    if (screenActive) {
        remotes.firstOrNull { it.id == editingId }?.let { profile ->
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
                        if (editingId == profile.id) { editingError = it; editingBusy = false }
                    }) { editingId = null }
                }
            )
        }
        exportedUri?.let { saved ->
            BackupSavedDialog(saved, onDismiss = { exportedUri = null }, onError = backupViewModel::reportTransferError)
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
