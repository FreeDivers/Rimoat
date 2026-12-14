package org.qinyan.rimoat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

/**
 * Reserves resting horizontal padding for `ButtonGroup` intrinsic measurement while allowing
 * inner slack to absorb neighbor compression and spring overshoot without squeezing [content].
 */
@Composable
fun CompressibleHorizontalSlot(
    horizontalSlack: Dp,
    content: @Composable () -> Unit
) {
    val measurePolicy = remember(horizontalSlack) {
        object : MeasurePolicy {
            override fun MeasureScope.measure(
                measurables: List<Measurable>,
                constraints: Constraints
            ): MeasureResult {
                val slackPx = horizontalSlack.roundToPx()
                val placeable = measurables.single().measure(constraints.copy(minWidth = 0))
                val width = constraints.constrainWidth(placeable.width + slackPx * 2)
                val height = constraints.constrainHeight(placeable.height)
                return layout(width, height) {
                    placeable.placeRelative(
                        x = (width - placeable.width) / 2,
                        y = (height - placeable.height) / 2
                    )
                }
            }

            override fun IntrinsicMeasureScope.minIntrinsicWidth(
                measurables: List<IntrinsicMeasurable>,
                height: Int
            ): Int = measurables.single().minIntrinsicWidth(height)

            override fun IntrinsicMeasureScope.maxIntrinsicWidth(
                measurables: List<IntrinsicMeasurable>,
                height: Int
            ): Int = measurables.single().maxIntrinsicWidth(height) + horizontalSlack.roundToPx() * 2

            override fun IntrinsicMeasureScope.minIntrinsicHeight(
                measurables: List<IntrinsicMeasurable>,
                width: Int
            ): Int {
                val innerWidth = if (width == Constraints.Infinity) {
                    width
                } else {
                    (width - horizontalSlack.roundToPx() * 2).coerceAtLeast(0)
                }
                return measurables.single().minIntrinsicHeight(innerWidth)
            }

            override fun IntrinsicMeasureScope.maxIntrinsicHeight(
                measurables: List<IntrinsicMeasurable>,
                width: Int
            ): Int {
                val innerWidth = if (width == Constraints.Infinity) {
                    width
                } else {
                    (width - horizontalSlack.roundToPx() * 2).coerceAtLeast(0)
                }
                return measurables.single().maxIntrinsicHeight(innerWidth)
            }
        }
    }
    Layout(content = content, measurePolicy = measurePolicy)
}
