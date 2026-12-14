package org.qinyan.rimoat.ui.motion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize

/**
 * Unfold below the controlling row, then fold back towards that same row.
 * When [revealOnExpand] is true inside a [ProvideExpandScrollHost] container, the host scrolls
 * synchronously with the spring to reveal the expanded block and restores the pre-expand scroll
 * position on collapse unless the user manually scrolled.
 */
@Composable
fun ExpandSection(
    visible: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    expandFrom: Alignment.Vertical = Alignment.Top,
    revealOnExpand: Boolean = false,
    anchor: ExpandScrollAnchor? = null,
    revealKey: Any? = null,
    content: @Composable () -> Unit
) {
    val motion = AppMotion.current
    val sizeSpec = if (compact) AppMotion.compactLayoutSpatialSpec<IntSize>() else AppMotion.layoutSpatialSpec<IntSize>()
    val enter = expandVertically(sizeSpec, expandFrom = expandFrom) +
        fadeIn(motion.fastEffectsSpec())
    val exit = shrinkVertically(sizeSpec, shrinkTowards = expandFrom) +
        fadeOut(motion.fastEffectsSpec())

    val scrollHost = if (revealOnExpand) LocalExpandScrollHost.current else null
    if (scrollHost == null) {
        AnimatedVisibility(
            visible = visible,
            modifier = modifier,
            enter = enter,
            exit = exit
        ) { content() }
        return
    }

    val visibleState = remember { MutableTransitionState(visible) }
    visibleState.targetState = visible
    val controller = rememberExpandScrollController(scrollHost, anchor)
    SideEffect {
        controller.onStateObserved(visible, revealKey)
    }
    LaunchedEffect(controller, controller.sessionToken) {
        controller.runActiveSession { visibleState.isIdle }
    }
    Box(
        modifier = modifier.onGloballyPositioned { coordinates ->
            controller.contentCoordinates = coordinates
        }
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = enter,
            exit = exit
        ) { content() }
    }
}
