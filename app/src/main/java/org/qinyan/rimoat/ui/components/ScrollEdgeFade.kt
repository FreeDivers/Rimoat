package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Fade only edges that still have scrollable content beyond them.
 * When [fadeColor] is specified (a solid surface background), paints cached gradient scrims
 * directly without allocating an offscreen GPU compositing layer.
 */
@Composable
fun Modifier.scrollEdgeFade(
    state: ScrollState,
    vertical: Boolean = false,
    fadeColor: Color = Color.Unspecified
): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    if (fadeColor != Color.Unspecified) {
        return drawWithCache {
            val transparent = fadeColor.copy(alpha = 0f)
            if (vertical) {
                val edge = 24.dp.toPx().coerceAtMost(size.height / 2)
                val topBrush = Brush.verticalGradient(listOf(fadeColor, transparent), 0f, edge)
                val bottomBrush = Brush.verticalGradient(listOf(transparent, fadeColor), size.height - edge, size.height)
                onDrawWithContent {
                    drawContent()
                    if (state.canScrollBackward) drawRect(topBrush, size = Size(size.width, edge))
                    if (state.canScrollForward) drawRect(
                        bottomBrush,
                        topLeft = Offset(0f, size.height - edge),
                        size = Size(size.width, edge)
                    )
                }
            } else {
                val edge = 16.dp.toPx().coerceAtMost(size.width / 2)
                val leftBrush = Brush.horizontalGradient(listOf(fadeColor, transparent), 0f, edge)
                val rightBrush = Brush.horizontalGradient(listOf(transparent, fadeColor), size.width - edge, size.width)
                onDrawWithContent {
                    drawContent()
                    val fadeLeft = if (rtl) state.canScrollForward else state.canScrollBackward
                    val fadeRight = if (rtl) state.canScrollBackward else state.canScrollForward
                    if (fadeLeft) drawRect(leftBrush, size = Size(edge, size.height))
                    if (fadeRight) drawRect(
                        rightBrush,
                        topLeft = Offset(size.width - edge, 0f),
                        size = Size(edge, size.height)
                    )
                }
            }
        }
    }

    val needsFade by remember(state) {
        derivedStateOf { state.canScrollBackward || state.canScrollForward }
    }
    if (!needsFade) return this
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        if (vertical) {
            val edge = 24.dp.toPx().coerceAtMost(size.height / 2)
            val topBrush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), 0f, edge)
            val bottomBrush = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - edge, size.height)
            onDrawWithContent {
                drawContent()
                if (state.canScrollBackward) drawRect(
                    topBrush,
                    size = Size(size.width, edge),
                    blendMode = BlendMode.DstIn
                )
                if (state.canScrollForward) drawRect(
                    bottomBrush,
                    topLeft = Offset(0f, size.height - edge),
                    size = Size(size.width, edge),
                    blendMode = BlendMode.DstIn
                )
            }
        } else {
            val edge = 16.dp.toPx().coerceAtMost(size.width / 2)
            val leftBrush = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, edge)
            val rightBrush = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - edge, size.width)
            onDrawWithContent {
                drawContent()
                val fadeLeft = if (rtl) state.canScrollForward else state.canScrollBackward
                val fadeRight = if (rtl) state.canScrollBackward else state.canScrollForward
                if (fadeLeft) drawRect(leftBrush, size = Size(edge, size.height), blendMode = BlendMode.DstIn)
                if (fadeRight) drawRect(
                    rightBrush,
                    topLeft = Offset(size.width - edge, 0f),
                    size = Size(edge, size.height),
                    blendMode = BlendMode.DstIn
                )
            }
        }
    }
}
