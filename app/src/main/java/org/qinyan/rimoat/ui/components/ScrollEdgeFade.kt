package org.qinyan.rimoat.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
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

/** Fade only edges that still have scrollable content beyond them. */
@Composable
fun Modifier.scrollEdgeFade(state: ScrollState, vertical: Boolean = false): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        if (vertical) {
            val edge = 24.dp.toPx().coerceAtMost(size.height / 2)
            if (state.canScrollBackward) drawRect(
                Brush.verticalGradient(listOf(Color.Transparent, Color.Black), 0f, edge),
                size = Size(size.width, edge), blendMode = BlendMode.DstIn)
            if (state.canScrollForward) drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - edge, size.height),
                topLeft = Offset(0f, size.height - edge), size = Size(size.width, edge), blendMode = BlendMode.DstIn)
            return@drawWithContent
        }
        val edge = 16.dp.toPx().coerceAtMost(size.width / 2)
        val fadeLeft = if (rtl) state.canScrollForward else state.canScrollBackward
        val fadeRight = if (rtl) state.canScrollBackward else state.canScrollForward
        if (fadeLeft) drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, edge),
            size = Size(edge, size.height), blendMode = BlendMode.DstIn)
        if (fadeRight) drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - edge, size.width),
            topLeft = Offset(size.width - edge, 0f), size = Size(edge, size.height), blendMode = BlendMode.DstIn)
    }
}
