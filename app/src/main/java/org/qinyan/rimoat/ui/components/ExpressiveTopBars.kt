@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import kotlin.math.roundToInt

@Composable
internal fun rememberContentTopAppBarScrollBehavior(
    contentState: ScrollableState?,
    enabled: Boolean,
    appBarState: TopAppBarState = rememberTopAppBarState()
): TopAppBarScrollBehavior? {
    val canCollapse = remember(contentState, enabled, appBarState) {
        derivedStateOf {
            enabled && contentState != null &&
                (contentState.canScrollForward || contentState.canScrollBackward ||
                    contentState.hasPendingRestoredScroll() ||
                    contentState.overflowsExpandedViewport(appBarState.heightOffset.roundToInt()))
        }
    }
    LaunchedEffect(canCollapse.value) {
        if (!canCollapse.value) {
            appBarState.heightOffset = 0f
            appBarState.contentOffset = 0f
        }
    }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        state = appBarState,
        canScroll = remember(canCollapse) { { canCollapse.value } }
    )
    return behavior.takeIf { canCollapse.value }
}

private fun ScrollableState.hasPendingRestoredScroll(): Boolean = when (this) {
    is LazyListState -> layoutInfo.totalItemsCount == 0 &&
        (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)
    is LazyGridState -> layoutInfo.totalItemsCount == 0 &&
        (firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0)
    is ScrollState -> maxValue == Int.MAX_VALUE && value > 0
    else -> false
}

private fun ScrollableState.overflowsExpandedViewport(heightOffset: Int): Boolean {
    if (heightOffset >= 0) return false
    // With no scroll range, every item fits in the current viewport. Check if it also
    // fits with the bar expanded so a collapsed bar can reopen without getting stuck.
    return when (this) {
        is LazyListState -> with(layoutInfo) {
            visibleItemsInfo.any { it.offset + it.size + afterContentPadding > viewportEndOffset + heightOffset }
        }
        is LazyGridState -> with(layoutInfo) {
            visibleItemsInfo.any { it.offset.y + it.size.height + afterContentPadding > viewportEndOffset + heightOffset }
        }
        else -> false
    }
}

/**
 * Role-aware MD3 Expressive top bar:
 * - Browsing & management screens in portrait use a collapsible [MediumFlexibleTopAppBar].
 * - Landscape two-pane layouts automatically stay compact to preserve vertical workspace height.
 */
@Composable
fun ExpressivePageTopBar(
    title: String,
    wide: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {}
) {
    val colors = TopAppBarDefaults.topAppBarColors(
        containerColor = ExpressiveSurface.canvas,
        scrolledContainerColor = ExpressiveSurface.scrolledTopBar
    )
    if (wide) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = title,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics {
                            heading()
                            contentDescription = title
                        }
                    )
                    InlineNotice(value = subtitle) { activeSubtitle ->
                        StateFade(
                            target = activeSubtitle,
                            enterSpec = AppMotion.current.fastEffectsSpec(),
                            exitSpec = AppMotion.current.fastEffectsSpec()
                        ) { sub ->
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            colors = colors,
            scrollBehavior = scrollBehavior
        )
    } else {
        MediumFlexibleTopAppBar(
            title = {
                Text(
                    text = title,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics {
                        heading()
                        contentDescription = title
                    }
                )
            },
            subtitle = subtitle?.let { sub ->
                {
                    StateFade(
                        target = sub,
                        enterSpec = AppMotion.current.fastEffectsSpec(),
                        exitSpec = AppMotion.current.fastEffectsSpec()
                    ) { currentSub ->
                        Text(
                            text = currentSub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            colors = colors,
            scrollBehavior = scrollBehavior
        )
    }
}

/** Compact top bar for active remote control and direct manipulation workspaces. */
@Composable
fun ExpressiveCompactTopBar(
    title: String,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics {
                    heading()
                    contentDescription = title
                }
            )
        },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = ExpressiveSurface.canvas,
            scrolledContainerColor = ExpressiveSurface.scrolledTopBar
        )
    )
}
