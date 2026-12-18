@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.FadeVisibility
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.matchesHomeFilters
import androidx.compose.foundation.lazy.grid.LazyGridState

private val HomeWideGridMinCellSize = 172.dp

private sealed interface HomeEmptyOverlayMode {
    data object Loading : HomeEmptyOverlayMode
    data class LoadError(val error: AppError) : HomeEmptyOverlayMode
    data object FilterEmpty : HomeEmptyOverlayMode
    data object FirstUse : HomeEmptyOverlayMode
}

@Composable
internal fun HomeRemoteGrid(
    viewModel: RemoteListViewModel,
    gridState: LazyGridState,
    allRemotes: List<RemoteProfile>,
    remotes: List<RemoteProfile>,
    selectedCategory: DeviceCategory?,
    selectedRoom: String?,
    padding: PaddingValues,
    floatingChromeHeight: Dp,
    navBarBottomPadding: Dp,
    transferBusy: Boolean,
    snapEmptyTransition: Boolean,
    wide: Boolean,
    dialogs: HomeDialogs,
    navigation: HomeNavigation,
    selectedApplianceType: ApplianceType? = null,
    onRestoreBackup: () -> Unit = {},
    disabledLearningFeedback: HomeDisabledLearningFeedback? = null
) {
    val motion = AppMotion.current
    val trulyEmpty = allRemotes.isEmpty()
    val catalogBrands by viewModel.catalogBrands.collectAsStateWithLifecycle()
    val homeCardSubtitleMode by viewModel.homeCardSubtitleMode.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val gridBottomPadding = if (trulyEmpty) {
        16.dp + navBarBottomPadding
    } else {
        floatingChromeHeight + HomeBottomBarMargin + 16.dp + navBarBottomPadding
    }

    val isRepositoryLoaded by viewModel.isRepositoryLoaded.collectAsStateWithLifecycle()
    val repositoryLoadError by viewModel.repositoryLoadError.collectAsStateWithLifecycle()
    val hardwareState by viewModel.homeHardwareState.collectAsStateWithLifecycle()
    val isFilterEmpty = !trulyEmpty && allRemotes.none { remote ->
        matchesHomeFilters(
            remote = remote,
            selectedCategory = selectedCategory,
            selectedApplianceType = selectedApplianceType,
            selectedRoom = selectedRoom
        )
    }
    val currentOverlayMode: HomeEmptyOverlayMode? = when {
        !trulyEmpty && isFilterEmpty -> HomeEmptyOverlayMode.FilterEmpty
        !trulyEmpty -> null
        !isRepositoryLoaded -> HomeEmptyOverlayMode.Loading
        repositoryLoadError != null -> HomeEmptyOverlayMode.LoadError(checkNotNull(repositoryLoadError))
        else -> HomeEmptyOverlayMode.FirstUse
    }
    val showEmptyState = currentOverlayMode != null
    var lastObservedShowEmptyState by remember { mutableStateOf(showEmptyState) }
    var emptyOverlaySnapKey by remember { mutableIntStateOf(0) }
    if (lastObservedShowEmptyState != showEmptyState) {
        lastObservedShowEmptyState = showEmptyState
        if (snapEmptyTransition) {
            emptyOverlaySnapKey++
        }
    }
    var displayedOverlayMode by remember {
        mutableStateOf(currentOverlayMode ?: HomeEmptyOverlayMode.FirstUse)
    }
    if (currentOverlayMode != null) {
        displayedOverlayMode = currentOverlayMode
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
                gridItems(remotes, key = { item -> item.id }) { remote ->
                    RemoteGridCard(
                        remote = remote,
                        onClick = { navigation.onRemoteClick(remote.id) },
                        onToggleFavorite = { viewModel.toggleFavorite(remote.id) },
                        onDelete = { viewModel.deleteRemote(remote.id) },
                        onEditName = { dialogs.editName(remote.id) },
                        onEditRoom = { dialogs.editRoom(remote.id) },
                        onEditBrand = { navigation.onEditBrandClick(remote.id) },
                        onEditApplianceType = { dialogs.editApplianceType(remote.id) },
                        onExport = { dialogs.pendingExportRemoteId = remote.id },
                        catalogBrand = catalogBrands[remote.brandIdx],
                        showRoom = homeCardSubtitleMode.showRoom,
                        showBrand = homeCardSubtitleMode.showBrand,
                        modifier = Modifier
                            .animateItem(
                                fadeInSpec = motion.defaultEffectsSpec(),
                                placementSpec = motion.defaultSpatialSpec(),
                                fadeOutSpec = motion.fastEffectsSpec()
                            )
                            .testTag("home_remote_card_${remote.id}")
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
                        StateFade(
                            target = displayedOverlayMode,
                            contentKey = { it::class },
                            modifier = Modifier.fillMaxSize(),
                            enterSpec = motion.defaultEffectsSpec(),
                            exitSpec = motion.fastEffectsSpec()
                        ) { mode ->
                            when (mode) {
                                HomeEmptyOverlayMode.Loading -> {
                                    Box(
                                        modifier = Modifier.fillMaxSize().testTag("home_loading_state"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        ContainedLoadingIndicator()
                                    }
                                }
                                is HomeEmptyOverlayMode.LoadError -> {
                                    HomeLoadErrorState(
                                        error = mode.error,
                                        actionsEnabled = showEmptyState,
                                        transferBusy = transferBusy,
                                        onRetry = { if (showEmptyState) viewModel.retryLoadRemotes() },
                                        onRestoreBackup = { if (showEmptyState) onRestoreBackup() }
                                    )
                                }
                                HomeEmptyOverlayMode.FilterEmpty -> {
                                    val actionsActive = currentOverlayMode == mode && !snapEmptyTransition && !transferBusy
                                    EmptyStateView(
                                        isSearch = true,
                                        hasSearchQuery = false,
                                        showAddAction = true,
                                        actionsEnabled = actionsActive,
                                        learningHardwareReady = hardwareState.receive.isLearningHardwareReady,
                                        onDisabledLearnTap = disabledLearningFeedback?.let { feedback ->
                                            { if (actionsActive) feedback.onDisabledTap() }
                                        },
                                        onShowDisabledLearnReason = disabledLearningFeedback?.let { feedback ->
                                            { actionsActive && feedback.onShowReasonNow() }
                                        },
                                        onResetSearch = {
                                            if (actionsActive) {
                                                viewModel.resetFilters()
                                            }
                                        },
                                        onMatchRemote = { if (actionsActive) navigation.onAddRemoteClick() },
                                        onLearnRemote = {
                                            if (actionsActive && hardwareState.receive.isLearningHardwareReady) {
                                                navigation.onLearnRemoteClick()
                                            }
                                        }
                                    )
                                }
                                HomeEmptyOverlayMode.FirstUse -> {
                                    val actionsActive = currentOverlayMode == mode && !snapEmptyTransition
                                    HomeFirstUseEmptyState(
                                        hardwareState = hardwareState,
                                        wide = wide,
                                        actionsEnabled = actionsActive,
                                        transferBusy = transferBusy,
                                        onMatchRemote = { if (actionsActive) navigation.onAddRemoteClick() },
                                        onLearnRemote = {
                                            if (actionsActive && hardwareState.receive.isLearningHardwareReady) {
                                                navigation.onLearnRemoteClick()
                                            }
                                        },
                                        onRestoreBackup = { if (actionsActive) onRestoreBackup() },
                                        onDisabledLearnTap = disabledLearningFeedback?.let { feedback ->
                                            { if (actionsActive) feedback.onDisabledTap() }
                                        },
                                        onShowDisabledLearnReason = disabledLearningFeedback?.let { feedback ->
                                            { actionsActive && feedback.onShowReasonNow() }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
