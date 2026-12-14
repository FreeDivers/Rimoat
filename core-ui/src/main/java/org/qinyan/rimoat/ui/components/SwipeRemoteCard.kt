package org.qinyan.rimoat.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Velocity
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.AppMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The moving card uncovers an action at a fixed position beneath it. */
@Composable
fun SwipeRemoteCard(
    favorite: Boolean,
    onFavorite: () -> Unit,
    onRemove: suspend () -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val motion = AppMotion.current
    val density = LocalDensity.current
    val context = LocalContext.current
    val threshold = with(density) { 104.dp.toPx() }
    val limit = with(density) { 144.dp.toPx() }
    val revealStart = with(density) { 8.dp.toPx() }
    val revealEnd = with(density) { 80.dp.toPx() }
    val travel = with(density) { 12.dp.toPx() }
    var offset by remember { mutableFloatStateOf(0f) }
    var actionOpacity by remember { mutableFloatStateOf(1f) }
    var width by remember { mutableIntStateOf(1) }
    var settling by remember { mutableStateOf(false) }
    var displayFavorite by remember { mutableStateOf(favorite) }
    if (!settling) displayFavorite = favorite
    val favoriteAction by rememberUpdatedState(onFavorite)
    val removeAction by rememberUpdatedState(onRemove)
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        snapshotFlow { abs(offset) >= threshold }.collect { ready ->
            if (ready && !settling) HapticHelper.performSelection(context = context)
        }
    }
    fun settle(released: Boolean, releaseVelocity: Float = 0f) {
        if (settling) return
        settling = true
        scope.launch {
            var keepHidden = false
            try {
                val completed = released && abs(offset) >= threshold
                val removing = completed && offset < 0
                if (completed && !removing) {
                    favoriteAction()
                }
                coroutineScope {
                    if (removing) launch {
                        animate(1f, 0f, animationSpec = motion.fastEffectsSpec()) { value, _ ->
                            actionOpacity = value
                        }
                    }
                    animate(
                        offset, if (removing) -width.toFloat() else 0f,
                        initialVelocity = if (completed) 0f else releaseVelocity,
                        animationSpec = if (removing) AppMotion.layoutSpatialSpec() else AppMotion.cardReturnSpatialSpec()
                    ) { value, _ -> offset = value }
                }
                if (removing) {
                    if (removeAction()) {
                        keepHidden = true
                    } else {
                        animate(offset, 0f, animationSpec = AppMotion.cardReturnSpatialSpec()) { value, _ ->
                            offset = value
                        }
                    }
                }
            } finally {
                if (!keepHidden) {
                    actionOpacity = 1f
                    settling = false
                }
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.fillMaxWidth().clipToBounds().onSizeChanged { width = it.width }
            .pointerInput(threshold, limit) {
                var accepted = false
                val velocityTracker = VelocityTracker()
                val maxVelocity = viewConfiguration.maximumFlingVelocity
                detectDragGestures(
                    orientationLock = Orientation.Horizontal,
                    onDragStart = { down, _, _ ->
                        accepted = !settling
                        if (accepted) {
                            velocityTracker.resetTracking()
                            velocityTracker.addPointerInputChange(down)
                        }
                    },
                    onDragEnd = { up ->
                        if (accepted) {
                            velocityTracker.addPointerInputChange(up)
                            val releaseVelocity = velocityTracker.calculateVelocity(Velocity(maxVelocity, maxVelocity))
                            settle(released = true, releaseVelocity = releaseVelocity.x)
                        }
                    },
                    onDragCancel = { if (accepted) settle(released = false) }
                ) { change, dragAmount ->
                    if (accepted && !settling) {
                        velocityTracker.addPointerInputChange(change)
                        offset = (offset + dragAmount.x).coerceIn(-limit, limit)
                    }
                }
            }
    ) {
        for (removing in listOf(false, true)) {
            val background = if (removing) colors.errorContainer else colors.primaryContainer
            val ink = if (removing) colors.onErrorContainer else colors.onPrimaryContainer
            Box(
                Modifier.align(if (removing) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
                    .padding(horizontal = 28.dp)
                    .size(48.dp)
                    .clearAndSetSemantics { }
                    .graphicsLayer {
                        // Read gesture state in the layer; no layout or path work on each frame.
                        val fraction = ((abs(offset) - revealStart) / (revealEnd - revealStart))
                            .coerceIn(0f, 1f)
                        val reveal = fraction * fraction * (3f - 2f * fraction)
                        alpha = if ((offset < 0) == removing) reveal * actionOpacity else 0f
                        translationX = (if (removing) -travel else travel) * (1f - reveal)
                        scaleX = .85f + .15f * reveal
                        scaleY = scaleX
                    }
                    .background(background, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (removing) Icons.Rounded.DeleteOutline
                    else if (displayFavorite) Icons.Rounded.StarBorder else Icons.Rounded.Star,
                    contentDescription = null,
                    tint = ink,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Box(Modifier.graphicsLayer { translationX = offset }) { content() }
    }
}
