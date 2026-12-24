@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.HardwareStatusButton
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.learning.labelRes
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel

internal val HomeOuterHorizontalPadding = 16.dp
internal val HomeBottomBarMargin = 16.dp
private val HomeFabToToolbarGap = 12.dp
private val HomeDefaultFabSize = 56.dp
private val HomeBackupImportMimeTypes = arrayOf("application/json", "text/plain", "application/octet-stream")

internal class SnapTransitionTracker(initialValue: Boolean) {
    private var lastValue: Boolean = initialValue
    private var snapKey: Int = 0

    fun nextKey(currentValue: Boolean, snapOnChange: Boolean): Int =
        if (lastValue != currentValue && snapOnChange) snapKey + 1 else snapKey

    fun commit(currentValue: Boolean, key: Int) {
        lastValue = currentValue
        snapKey = key
    }
}

internal class LatchedValue<T>(var value: T)

internal class HomeNavigation(
    val onRemoteClick: (String) -> Unit,
    val onAddRemoteClick: () -> Unit,
    val onLearnRemoteClick: () -> Unit,
    val onBrandClick: (IrBrand) -> Unit,
    val onLearnBrandClick: (IrBrand) -> Unit,
    val onEditBrandClick: (String) -> Unit,
    val onManageRoomsClick: () -> Unit,
    val onCatalogModelClick: (IrRemoteModel) -> Unit = {}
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
    onEditBrandClick: (String) -> Unit = {},
    onManageRoomsClick: () -> Unit = {},
    onCatalogModelClick: (IrRemoteModel) -> Unit = {},
    onSearchNavigationStarting: () -> Unit = {},
    backupViewModel: BackupViewModel
) {
    val motion = AppMotion.current
    val wide = rememberWideLayout()
    val scope = rememberCoroutineScope()
    val screenActive = isLifecycleResumed()
    val remotes by viewModel.filteredRemotes.collectAsStateWithLifecycle()
    val gridState = rememberHomeGridState(wide, remotes)
    val navigation = HomeNavigation(
        onRemoteClick, onAddRemoteClick, onLearnRemoteClick, onBrandClick,
        onLearnBrandClick, onEditBrandClick, onManageRoomsClick, onCatalogModelClick
    )
    val dialogs = rememberSaveable(saver = HomeDialogs.Saver) { HomeDialogs() }
    val search = rememberHomeSearchSession()
    val searchBarState = search.searchBarState
    val allRemotes by viewModel.visibleAllRemotes.collectAsStateWithLifecycle()
    val trulyEmpty = allRemotes.isEmpty()
    val snapEmptyTransition = !screenActive
    val emptyTransitionTracker = remember { SnapTransitionTracker(trulyEmpty) }
    val emptyStateSnapKey = emptyTransitionTracker.nextKey(trulyEmpty, snapEmptyTransition)
    SideEffect {
        emptyTransitionTracker.commit(trulyEmpty, emptyStateSnapKey)
    }
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val selectedApplianceType by viewModel.selectedApplianceType.collectAsStateWithLifecycle()
    val availableApplianceTypes by viewModel.availableApplianceTypes.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val localeKey = configuration.locales.toLanguageTags()
    val categoryLabels = remember(localeKey, context) {
        DeviceCategory.entries.associateWith { context.getString(it.homeLabelRes) }
    }
    val applianceTypeLabels = remember(localeKey, context) {
        ApplianceType.entries.associateWith { context.getString(it.labelRes) }
    }
    val favoriteLabel = remember(localeKey, context) {
        context.getString(R.string.screen_favorited)
    }
    LaunchedEffect(categoryLabels, applianceTypeLabels, favoriteLabel) {
        viewModel.setSearchLabels(
            categories = categoryLabels,
            applianceTypes = applianceTypeLabels,
            favorite = favoriteLabel
        )
    }
    val transmitterType by viewModel.transmitterType.collectAsStateWithLifecycle()
    val isHardwareReady by viewModel.isHardwareReady.collectAsStateWithLifecycle()
    val isForceMock by viewModel.isForceMock.collectAsStateWithLifecycle()
    val hardwareState by viewModel.homeHardwareState.collectAsStateWithLifecycle()
    val learningHardwareReady = hardwareState.receive.isLearningHardwareReady
    val hostFocusManager = LocalFocusManager.current
    val isSearchDialogVisible by remember(searchBarState) {
        derivedStateOf { searchBarState.currentValue == SearchBarValue.Expanded }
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
    BackHandler(enabled = screenActive && !trulyEmpty && fabMenuExpanded) {
        fabMenuExpanded = false
    }
    val snackbar = remember { SnackbarHostState() }
    val transferBusy by backupViewModel.transferBusy.collectAsStateWithLifecycle()
    val learningActionsActive = screenActive && !transferBusy && !isSearchDialogVisible &&
        searchBarState.targetValue == SearchBarValue.Collapsed && !search.isSearchDialogDrawn &&
        !dialogs.showTransmitterSheet && !dialogs.showReceiverDialog
    val disabledLearningFeedback = rememberHomeLearningUnavailableFeedback(
        receiveCapability = hardwareState.receive,
        snackbarHostState = snackbar,
        active = learningActionsActive
    )
    val rooms by viewModel.rooms.collectAsStateWithLifecycle()
    val selectedRoom by viewModel.selectedRoom.collectAsStateWithLifecycle()
    val recentFirst by viewModel.recentFirst.collectAsStateWithLifecycle()
    val searchPlaceholder = stringResource(R.string.screen_search_short)
    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backupViewModel.readImport(uri)
    }
    var resumedAfterPause by remember { mutableStateOf(false) }
    LifecycleResumeEffect(viewModel) {
        if (resumedAfterPause) {
            viewModel.refreshHardware(fromForegroundResume = true)
        }
        onPauseOrDispose {
            resumedAfterPause = true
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

    val topBarSubtitle = homeTopBarSubtitle(
        trulyEmpty = trulyEmpty,
        allCount = allRemotes.size,
        filteredCount = remotes.size,
        selectedRoom = selectedRoom,
        selectedCategory = selectedCategory,
        recentFirst = recentFirst,
        selectedApplianceType = selectedApplianceType
    )

    ProvideExpressiveCanvas {
        val collapsedSearchCapsuleColor = if (ExpressiveSurface.isDark) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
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
                                onClick = { dialogs.showTransmitterSheet = true }
                            )
                            Spacer(Modifier.width(4.dp))
                            ActionIconButton(stringResource(R.string.screen_settings), onClick = onSettingsClick) {
                                Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.screen_settings))
                            }
                        }
                    )
                }
            ) { padding ->
                HomeRemoteGrid(
                    viewModel, gridState, allRemotes, remotes, selectedCategory, selectedRoom,
                    padding, floatingChromeHeight, navBarBottomPadding, transferBusy,
                    snapEmptyTransition, wide, dialogs, navigation,
                    selectedApplianceType = selectedApplianceType,
                    onRestoreBackup = {
                        if (!transferBusy) {
                            importBackupLauncher.launch(HomeBackupImportMimeTypes)
                        }
                    },
                    disabledLearningFeedback = disabledLearningFeedback.takeIf {
                        learningActionsActive && !fabMenuExpanded && !anyToolbarMenuOpen
                    }
                )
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
                                    if (!search.isExitingSearchForNavigation && !search.isCollapsingSearchWithIme) {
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
                                onResetFilters = viewModel::resetFilters,
                                maxAvailableWidth = toolbarMaxWidth,
                                wide = wide,
                                dismissMenusSignal = dismissMenus,
                                onMenuOpenChange = { anyToolbarMenuOpen = it },
                                expanded = effectiveToolbarExpanded,
                                fabEndReserve = fabEndReserve,
                                collapseTuckDistance = collapseTuckDistance,
                                isSearchDialogVisibleOnScreen = { search.isSearchDialogDrawn },
                                isSearchDialogHoldingForIme = { search.isHoldingDialogForIme },
                                onSearchBoundsChanged = { search.collapsedSearchBounds = it },
                                onSearchMetricsChanged = { search.collapsedSearchMetrics = it },
                                selectedApplianceType = selectedApplianceType,
                                availableApplianceTypes = availableApplianceTypes,
                                onSelectApplianceType = viewModel::selectApplianceType
                            )
                        }
                    }
                }
            }

            HomeFabMenu(
                trulyEmpty, emptyStateSnapKey, fabMenuExpanded,
                onExpandedChange = { fabMenuExpanded = it },
                onSizeChange = { fabHeightPx = it.height; fabWidthPx = it.width },
                onAddRemoteClick = onAddRemoteClick,
                onLearnRemoteClick = onLearnRemoteClick,
                learningHardwareReady = learningHardwareReady,
                disabledLearningFeedback = disabledLearningFeedback.takeIf {
                    learningActionsActive && fabMenuExpanded && !trulyEmpty
                }
            )
        }
        search.SearchOverlay(
            viewModel, screenActive, allRemotes, collapsedSearchCapsuleColor,
            dialogs, navigation, onSearchNavigationStarting
        )
    }
    dialogs.Render(viewModel, backupViewModel, screenActive, allRemotes, snackbar)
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
