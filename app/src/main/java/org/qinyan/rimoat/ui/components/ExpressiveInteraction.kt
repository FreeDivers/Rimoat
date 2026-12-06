@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import org.qinyan.rimoat.ui.theme.StandardMotionScheme

object ExpressiveShapeTokens {
    val FunctionCard = RoundedCornerShape(24.dp)
    val Rocker = RoundedCornerShape(36.dp)
    val NumberPad = RoundedCornerShape(28.dp)
    val Card24 = RoundedCornerShape(24.dp)
    val Tile20 = RoundedCornerShape(20.dp)
    val KeyPressed22 = RoundedCornerShape(22.dp)
    val KeyPressed40 = RoundedCornerShape(40)
    val ContentCardRadius: Dp = 24.dp
    val LargeContainerRadius: Dp = 28.dp
    val SegmentedOuterRadius: Dp = 20.dp
    val SegmentedInnerRadius: Dp = 4.dp
    val SegmentedPressedRadius: Dp = 14.dp
    val SegmentedGap: Dp = ListItemDefaults.SegmentedGap
    val SegmentedSingle = RoundedCornerShape(SegmentedOuterRadius)
    val SegmentedTop = RoundedCornerShape(
        topStart = SegmentedOuterRadius,
        topEnd = SegmentedOuterRadius,
        bottomStart = SegmentedInnerRadius,
        bottomEnd = SegmentedInnerRadius
    )
    val SegmentedMiddle = RoundedCornerShape(SegmentedInnerRadius)
    val SegmentedBottom = RoundedCornerShape(
        topStart = SegmentedInnerRadius,
        topEnd = SegmentedInnerRadius,
        bottomStart = SegmentedOuterRadius,
        bottomEnd = SegmentedOuterRadius
    )
    val SegmentedPressed = RoundedCornerShape(SegmentedPressedRadius)
}

/** Computes MD3 Expressive segmented corner radii for an item at [index] within [count] items. */
fun segmentedItemShape(
    index: Int,
    count: Int,
    outerRadius: Dp = ExpressiveShapeTokens.SegmentedOuterRadius,
    innerRadius: Dp = ExpressiveShapeTokens.SegmentedInnerRadius
): RoundedCornerShape {
    if (outerRadius == ExpressiveShapeTokens.SegmentedOuterRadius &&
        innerRadius == ExpressiveShapeTokens.SegmentedInnerRadius
    ) {
        return when {
            count <= 1 -> ExpressiveShapeTokens.SegmentedSingle
            index == 0 -> ExpressiveShapeTokens.SegmentedTop
            index >= count - 1 -> ExpressiveShapeTokens.SegmentedBottom
            else -> ExpressiveShapeTokens.SegmentedMiddle
        }
    }
    if (count <= 1) return RoundedCornerShape(outerRadius)
    val top = if (index == 0) outerRadius else innerRadius
    val bottom = if (index >= count - 1) outerRadius else innerRadius
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

/** Morph only the outline so a pressed card keeps its layout and touch target with zero recomposition per frame. */
@Composable
fun rememberExpressiveShape(
    interactionSource: MutableInteractionSource,
    restingShape: CornerBasedShape = MaterialTheme.shapes.medium,
    pressedShape: CornerBasedShape = MaterialTheme.shapes.extraLarge,
    animationSpec: AnimationSpec<Float> = MaterialTheme.motionScheme.fastSpatialSpec()
): RoundedCornerShape {
    val pressed by interactionSource.collectIsPressedAsState()
    val progress = animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = animationSpec,
        label = "CardPressShape"
    )
    return rememberInterpolatedShape(restingShape, pressedShape, progress)
}

@Composable
internal fun remoteKeyPressProgress(pressed: Boolean): State<Float> = animateFloatAsState(
    targetValue = if (pressed) 1f else 0f,
    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    label = "RemoteKeyPress"
)

internal fun Modifier.remoteKeyPressScale(progress: State<Float>): Modifier = graphicsLayer {
    val scale = lerp(1f, 0.96f, progress.value)
    scaleX = scale
    scaleY = scale
}

@Composable
internal fun rememberInterpolatedShape(
    restingShape: CornerBasedShape,
    pressedShape: CornerBasedShape,
    progress: State<Float>
): RoundedCornerShape = remember(restingShape, pressedShape, progress) {
    RoundedCornerShape(
        topStart = StateInterpolatedCorner(restingShape.topStart, pressedShape.topStart, progress),
        topEnd = StateInterpolatedCorner(restingShape.topEnd, pressedShape.topEnd, progress),
        bottomEnd = StateInterpolatedCorner(restingShape.bottomEnd, pressedShape.bottomEnd, progress),
        bottomStart = StateInterpolatedCorner(restingShape.bottomStart, pressedShape.bottomStart, progress)
    )
}

internal fun interpolatedShape(
    restingShape: CornerBasedShape,
    pressedShape: CornerBasedShape,
    progress: Float
): RoundedCornerShape = RoundedCornerShape(
    topStart = InterpolatedCorner(restingShape.topStart, pressedShape.topStart, progress),
    topEnd = InterpolatedCorner(restingShape.topEnd, pressedShape.topEnd, progress),
    bottomEnd = InterpolatedCorner(restingShape.bottomEnd, pressedShape.bottomEnd, progress),
    bottomStart = InterpolatedCorner(restingShape.bottomStart, pressedShape.bottomStart, progress)
)

/** Segmented list variant that morphs smoothly toward a uniform pressed radius without losing group continuity. */
@Composable
fun rememberSegmentedExpressiveShape(
    interactionSource: MutableInteractionSource,
    index: Int,
    count: Int,
    outerRadius: Dp = ExpressiveShapeTokens.SegmentedOuterRadius,
    innerRadius: Dp = ExpressiveShapeTokens.SegmentedInnerRadius,
    pressedRadius: Dp = ExpressiveShapeTokens.SegmentedPressedRadius
): RoundedCornerShape {
    val resting = segmentedItemShape(index, count, outerRadius, innerRadius)
    val pressed = if (pressedRadius == ExpressiveShapeTokens.SegmentedPressedRadius) {
        ExpressiveShapeTokens.SegmentedPressed
    } else {
        remember(pressedRadius) { RoundedCornerShape(pressedRadius) }
    }
    return rememberExpressiveShape(
        interactionSource,
        restingShape = resting,
        pressedShape = pressed,
        animationSpec = StandardMotionScheme.defaultSpatialSpec()
    )
}

private class StateInterpolatedCorner(
    private val resting: CornerSize,
    private val pressed: CornerSize,
    private val fractionState: State<Float>
) : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float = lerp(
        resting.toPx(shapeSize, density),
        pressed.toPx(shapeSize, density),
        fractionState.value
    ).coerceAtLeast(0f)

    override fun equals(other: Any?): Boolean =
        this === other || (other is StateInterpolatedCorner &&
            resting == other.resting &&
            pressed == other.pressed &&
            fractionState === other.fractionState)

    override fun hashCode(): Int {
        var result = resting.hashCode()
        result = 31 * result + pressed.hashCode()
        result = 31 * result + System.identityHashCode(fractionState)
        return result
    }
}

private data class InterpolatedCorner(
    val resting: CornerSize,
    val pressed: CornerSize,
    val fraction: Float
) : CornerSize {
    override fun toPx(shapeSize: Size, density: Density): Float = lerp(
        resting.toPx(shapeSize, density),
        pressed.toPx(shapeSize, density),
        fraction
    ).coerceAtLeast(0f)
}
