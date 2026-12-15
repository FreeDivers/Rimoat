@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.rememberContainedSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel

@OptIn(ExperimentalMaterial3Api::class)
internal class HomeSearchSession(val searchBarState: SearchBarState) {
    var isExitingSearchForNavigation by mutableStateOf(false)
    var isCollapsingSearchWithIme by mutableStateOf(false)
    var isHoldingDialogForIme by mutableStateOf(false)
    var isSearchDialogDrawn by mutableStateOf(false)
    var collapsedSearchBounds: IntRect? = null
    var collapsedSearchMetrics: CollapsedSearchMetrics? = null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberHomeSearchSession(): HomeSearchSession {
    val motion = AppMotion.current
    val searchBarState = rememberContainedSearchBarState(
        animationSpecForExpand = AppMotion.layoutSpatialSpec(),
        animationSpecForCollapse = AppMotion.pageSpatialSpec(),
        animationSpecForContentFadeIn = motion.defaultEffectsSpec(),
        animationSpecForContentFadeOut = motion.fastEffectsSpec()
    )
    return remember(searchBarState) { HomeSearchSession(searchBarState) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeSearchSession.SearchLifecycle(
    viewModel: RemoteListViewModel,
    textFieldState: TextFieldState,
    screenActive: Boolean
) {
    val context = LocalContext.current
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

    val isSearchDialogVisible by remember(searchBarState) {
        derivedStateOf { searchBarState.currentValue == SearchBarValue.Expanded }
    }
    var wasSearchVisible by remember { mutableStateOf(isSearchDialogVisible) }

    LaunchedEffect(isSearchDialogVisible) {
        if (wasSearchVisible && !isSearchDialogVisible) {
            clearSearchSession(viewModel, textFieldState)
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
    val latestContext by rememberUpdatedState(context)
    DisposableEffect(Unit) {
        onDispose {
            val isConfigChange = latestContext.findActivity()?.isChangingConfigurations == true
            if (!isConfigChange && (wasSearchVisible || isSearchDialogVisible || searchBarState.targetValue == SearchBarValue.Expanded)) {
                clearSearchSession(viewModel, textFieldState)
            }
        }
    }

    LaunchedEffect(screenActive) {
        if (!screenActive && !isExitingSearchForNavigation &&
            (wasSearchVisible || isSearchDialogVisible || searchBarState.targetValue == SearchBarValue.Expanded)
        ) {
            try {
                searchBarState.snapTo(0f)
            } finally {
                clearSearchSession(viewModel, textFieldState)
            }
            if (searchBarState.currentValue == SearchBarValue.Collapsed &&
                searchBarState.targetValue == SearchBarValue.Collapsed
            ) {
                searchBarState.animateToCollapsed()
            }
        }
    }
}

internal fun hideDialogKeyboard(dialogKeyboard: SoftwareKeyboardController?, dialogView: View?) {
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

internal const val SEARCH_BAR_EXPANDED_THRESHOLD = 0.02f
internal const val SEARCH_BAR_HOLD_PROGRESS = 0.0205f
internal const val SEARCH_IME_HIDE_TIMEOUT_MS = 350L
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun clearSearchSession(viewModel: RemoteListViewModel, textFieldState: TextFieldState) {
    if (textFieldState.text.isNotEmpty()) {
        textFieldState.clearText()
    }
    if (viewModel.searchQuery.value.isNotEmpty()) {
        viewModel.setSearchQuery("")
    }
    if (viewModel.selectedSearchFilters.value.isNotEmpty() ||
        viewModel.selectedSearchApplianceTypes.value.isNotEmpty()
    ) {
        viewModel.clearSearchFilters()
    }
    if (viewModel.activeSearchRoom.value != null) {
        viewModel.closeSearchRoom()
    }
}
