package org.qinyan.rimoat

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.sin
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens

internal fun Modifier.cardFlightLayer(
    start: Rect,
    target: Rect,
    targetTopRadius: Dp,
    targetBottomRadius: Dp,
    progress: () -> Float,
    shadow: () -> Float,
    opacity: () -> Float,
    baseWidth: Float = target.width,
    baseHeight: Float = target.height
): Modifier = graphicsLayer {
    val fraction = progress()
    translationX = lerp(start.left, target.left, fraction)
    translationY = lerp(start.top, target.top, fraction)
    scaleX = lerp(start.width, target.width, fraction).coerceAtLeast(1f) / baseWidth.coerceAtLeast(1f)
    scaleY = lerp(start.height, target.height, fraction).coerceAtLeast(1f) / baseHeight.coerceAtLeast(1f)
    transformOrigin = TransformOrigin(0f, 0f)
    val outerRadius = ExpressiveShapeTokens.SegmentedOuterRadius
    val topRadius = lerpDp(outerRadius, targetTopRadius, fraction).coerceAtLeast(0.dp)
    val bottomRadius = lerpDp(outerRadius, targetBottomRadius, fraction).coerceAtLeast(0.dp)
    shape = RoundedCornerShape(topRadius, topRadius, bottomRadius, bottomRadius)
    shadowElevation = (2f * sin(shadow() * PI.toFloat())).coerceAtLeast(0f).dp.toPx()
    alpha = opacity().coerceIn(0f, 1f)
    clip = true
}
