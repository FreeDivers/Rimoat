package org.qinyan.rimoat.ui.motion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize

/** Unfold below the controlling row, then fold back towards that same row. */
@Composable
fun ExpandSection(
    visible: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    content: @Composable () -> Unit
) {
    val motion = AppMotion.current
    val sizeSpec = if (compact) AppMotion.compactLayoutSpatialSpec<IntSize>() else AppMotion.layoutSpatialSpec<IntSize>()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(sizeSpec, expandFrom = Alignment.Top) +
            fadeIn(motion.fastEffectsSpec()),
        exit = shrinkVertically(sizeSpec, shrinkTowards = Alignment.Top) +
            fadeOut(motion.fastEffectsSpec())
    ) { content() }
}
