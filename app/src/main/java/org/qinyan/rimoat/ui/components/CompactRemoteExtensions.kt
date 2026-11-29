package org.qinyan.rimoat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteButton

private val WordBoundary = Regex("\\s+")

/** Keep complete words readable without shrinking the circular touch targets. */
@Composable
internal fun extensionColumns(
    labels: List<String>,
    width: Dp,
    columnGap: Dp = RemoteControlSizes.ColumnGap,
    labelHorizontalPadding: Dp = 8.dp
): Int {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val minimum = remember(labels, style, density.density, density.fontScale, measurer) {
        labels.flatMap { it.split(WordBoundary) }.maxOfOrNull {
            with(density) { measurer.measure(it, style, maxLines = 1).size.width.toDp() }
        }?.coerceAtLeast(RemoteControlSizes.RegularDiameter) ?: RemoteControlSizes.RegularDiameter
    }
    return (3 downTo 2).firstOrNull {
        (width - columnGap * (it - 1)) / it >= minimum + labelHorizontalPadding
    } ?: 1
}

internal data class ExtensionLayoutItem(
    val label: String,
    val diameter: Dp = RemoteControlSizes.RegularDiameter,
    val externalLabel: Boolean = true,
    val preset: Boolean = false
)

internal fun RemoteButton.extensionLayoutItem(label: String) = ExtensionLayoutItem(
    label,
    diameter = if (isPowerKey()) RemoteControlSizes.PowerDiameter else RemoteControlSizes.RegularDiameter,
    externalLabel = resolveButtonIcon(key, iconName) != null
)

/** The scrolling main panel has its own space; only added extension content consumes this budget. */
internal fun canInlineExtensions(count: Int, width: Float, height: Float, extraHeight: Float): Boolean =
    count in 1..6 && width >= 280f && extraHeight <= minOf(240f, height * .3f)

@Composable
internal fun compactExtensionsFit(
    rowGroups: List<List<ExtensionLayoutItem>>,
    width: Dp,
    height: Dp,
    extensionCount: Int = rowGroups.sumOf { it.size },
    leadingItems: List<ExtensionLayoutItem> = emptyList()
): Boolean {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val compact = LocalCompactRemoteButtons.current
    val contentWidth = (width - RemoteControlSizes.CardHorizontalPadding * 2).coerceAtLeast(1.dp)
    var extraHeight = 0.dp
    rowGroups.forEachIndexed { index, items ->
        if (items.isEmpty()) return@forEachIndexed
        val leading = if (index == 0) leadingItems else emptyList()
        val combined = leading + items
        val presets = combined.all { it.preset }
        val columns = extensionColumns(combined.map { it.label }, contentWidth,
            labelHorizontalPadding = if (presets) 32.dp else 8.dp).coerceAtMost(combined.size)
        val leadingColumns = if (leading.isEmpty()) columns else
            extensionColumns(leading.map { it.label }, contentWidth).coerceAtMost(leading.size)
        extraHeight += remember(items, leading, columns, leadingColumns, contentWidth, density, style, compact, measurer) {
            fun itemHeight(item: ExtensionLayoutItem, cellWidth: Dp): Dp {
                if (!item.externalLabel && !item.preset) return item.diameter
                val textWidth = (cellWidth - if (item.preset) 32.dp else 0.dp).coerceAtLeast(1.dp)
                val labelHeight = with(density) {
                    measurer.measure(item.label, style,
                        constraints = Constraints(maxWidth = textWidth.roundToPx().coerceAtLeast(1)))
                        .size.height.toDp()
                }
                return if (item.preset) (labelHeight + 16.dp).coerceAtLeast(48.dp)
                else item.diameter + RemoteControlSizes.labelTopPadding(compact) +
                    labelHeight.coerceAtLeast(RemoteControlSizes.LabelMinHeight)
            }
            fun rowsHeight(values: List<ExtensionLayoutItem>, columnCount: Int): Dp {
                val cellWidth = (contentWidth - RemoteControlSizes.ColumnGap * (columnCount - 1)) / columnCount
                val rows = values.chunked(columnCount)
                return rows.fold(0.dp) { total, row -> total + row.maxOf { itemHeight(it, cellWidth) } } +
                    RemoteControlSizes.RowGap * (rows.size - 1).coerceAtLeast(0)
            }
            if (leading.isNotEmpty()) rowsHeight(combined, columns) - rowsHeight(leading, leadingColumns)
            else rowsHeight(items, columns) + RemoteControlSizes.CardVerticalPadding * 2 + RemoteControlSizes.GroupGap
        }
    }
    return canInlineExtensions(extensionCount, width.value, height.value, extraHeight.value)
}
