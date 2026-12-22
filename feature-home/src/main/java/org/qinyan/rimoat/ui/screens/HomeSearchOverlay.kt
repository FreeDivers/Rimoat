@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ProvideScopedLifecycle
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.homeDefaultRemoteComparator

private const val SEARCH_EXIT_OFFSET_FRACTION = 0.05f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeSearchSession.SearchOverlay(
    viewModel: RemoteListViewModel,
    screenActive: Boolean,
    allRemotes: List<RemoteProfile>,
    collapsedSearchCapsuleColor: Color,
    dialogs: HomeDialogs,
    navigation: HomeNavigation,
    onSearchNavigationStarting: () -> Unit
) {
    val motion = AppMotion.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val catalogBrands by viewModel.catalogBrands.collectAsStateWithLifecycle()
    val layoutDirection = LocalLayoutDirection.current
    val hostFocusManager = LocalFocusManager.current
    val textFieldState = rememberTextFieldState(initialText = viewModel.searchQuery.value)
    SearchLifecycle(viewModel, textFieldState, screenActive)
    val trulyEmpty = allRemotes.isEmpty()
    val isSearchDialogVisible = searchBarState.currentValue == SearchBarValue.Expanded
    val clearSearchLabel = stringResource(R.string.control_clear_search)
    val searchPlaceholder = stringResource(R.string.screen_search_short)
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
                clearSearchSession(viewModel, textFieldState)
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
    val activeSearchRoomOutside by viewModel.activeSearchRoom.collectAsStateWithLifecycle()
    BackHandler(
        enabled = screenActive &&
            !isExitingSearchForNavigation &&
            isSearchDialogVisible &&
            activeSearchRoomOutside != null
    ) {
        viewModel.closeSearchRoom()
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
        collapsedBoundsProvider = { collapsedSearchBounds },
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
                collapsedMetricsProvider = { collapsedSearchMetrics },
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
                val catalogModelSearchResults by viewModel.catalogModelSearchResults.collectAsStateWithLifecycle()
                val selectedSearchFilters by viewModel.selectedSearchFilters.collectAsStateWithLifecycle()
                val activeSearchRoom by viewModel.activeSearchRoom.collectAsStateWithLifecycle()
                val activeRoomRemotes by viewModel.activeRoomRemotes.collectAsStateWithLifecycle()
                val hardwareState by viewModel.homeHardwareState.collectAsStateWithLifecycle()
                val searchOverlayActive = screenActive &&
                    !isExitingSearchForNavigation && !isCollapsingSearchWithIme && !isHoldingDialogForIme &&
                    searchBarState.targetValue == SearchBarValue.Expanded
                val searchSnackbar = remember { SnackbarHostState() }
                LaunchedEffect(searchOverlayActive) {
                    if (!searchOverlayActive) {
                        searchSnackbar.currentSnackbarData?.dismiss()
                    }
                }
                val disabledLearningFeedback = rememberHomeLearningUnavailableFeedback(
                    receiveCapability = hardwareState.receive,
                    snackbarHostState = searchSnackbar,
                    active = searchOverlayActive
                )
                val defaultSearchRemotes = remember(allRemotes) {
                    allRemotes.sortedWith(homeDefaultRemoteComparator)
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
                            modelResults = catalogModelSearchResults,
                            activeRoomRemotes = activeRoomRemotes,
                            catalogBrands = catalogBrands,
                            onToggleFilter = viewModel::toggleSearchFilter,
                            onResetSearch = {
                                textFieldState.clearText()
                                viewModel.setSearchQuery("")
                                viewModel.clearSearchFilters()
                            },
                            onRemoteClick = { id ->
                                navigateFromSearch(dialogKeyboard, dialogView) { navigation.onRemoteClick(id) }
                            },
                            onToggleFavorite = viewModel::toggleFavorite,
                            onDeleteRemote = { id -> viewModel.deleteRemote(id) },
                            onEditRemoteName = dialogs::editName,
                            onEditRemoteRoom = dialogs::editRoom,
                            onEditRemoteBrand = { id ->
                                navigateFromSearch(dialogKeyboard, dialogView) { navigation.onEditBrandClick(id) }
                            },
                            onEditRemoteApplianceType = dialogs::editApplianceType,
                            onExportRemote = { remote ->
                                dialogs.pendingExportRemoteId = remote.id
                            },
                            onRoomClick = { room ->
                                hideDialogKeyboard(dialogKeyboard, dialogView)
                                dialogFocusManager.clearFocus(force = true)
                                viewModel.openSearchRoom(room)
                            },
                            onCloseRoom = viewModel::closeSearchRoom,
                            onManageRoomsClick = {
                                navigateFromSearch(dialogKeyboard, dialogView, navigation.onManageRoomsClick)
                            },
                            onBrandClick = { brand ->
                                navigateFromSearch(dialogKeyboard, dialogView) { navigation.onBrandClick(brand) }
                            },
                            onLearnBrandClick = { brand ->
                                if (hardwareState.receive.isLearningHardwareReady) {
                                    navigateFromSearch(dialogKeyboard, dialogView) { navigation.onLearnBrandClick(brand) }
                                }
                            },
                            onCatalogModelClick = { model ->
                                navigateFromSearch(dialogKeyboard, dialogView) { navigation.onCatalogModelClick(model) }
                            },
                            onMatchRemote = {
                                navigateFromSearch(dialogKeyboard, dialogView, navigation.onAddRemoteClick)
                            },
                            onLearnRemote = {
                                if (hardwareState.receive.isLearningHardwareReady) {
                                    navigateFromSearch(dialogKeyboard, dialogView, navigation.onLearnRemoteClick)
                                }
                            },
                            topInsetPadding = topInsetPadding,
                            showFilterChips = !isInlineAccessoryDocked,
                            onScrollDismissKeyboard = {
                                if (searchInputFocused.value || isImeOpen()) {
                                    hideDialogKeyboard(dialogKeyboard, dialogView)
                                    dialogFocusManager.clearFocus(force = true)
                                }
                            },
                            learningHardwareReady = hardwareState.receive.isLearningHardwareReady,
                            disabledLearningFeedback = disabledLearningFeedback,
                            snackbarHostState = searchSnackbar
                        )
                    }
                }
            }
        }
    }
}
