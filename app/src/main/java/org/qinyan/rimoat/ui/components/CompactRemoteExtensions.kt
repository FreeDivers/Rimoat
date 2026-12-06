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
private val CjkRunPattern = Regex(
    "[\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF]+|[^\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF]+"
)

private fun isCjkCodePoint(cp: Int): Boolean =
    cp in 0x3040..0x30FF || cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF || cp in 0xAC00..0xD7AF

private fun measurableSegments(label: String, singleLine: Boolean): List<String> {
    if (singleLine) return listOf(label)
    return label.split(WordBoundary).filter { it.isNotEmpty() }.flatMap { word ->
        CjkRunPattern.findAll(word).flatMap { match ->
            val segment = match.value
            if (isCjkCodePoint(segment.codePointAt(0)) && segment.length > 2) {
                segment.chunked(((segment.length + 1) / 2).coerceAtLeast(2))
            } else {
                listOf(segment)
            }
        }.toList()
    }
}

/** Keep complete words readable without shrinking the circular touch targets. */
@Composable
internal fun extensionColumns(
    labels: List<String>,
    width: Dp,
    columnGap: Dp = RemoteControlSizes.ColumnGap,
    labelHorizontalPadding: Dp = 8.dp,
    singleLine: Boolean = false
): Int {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val minimum = remember(labels, style, density.density, density.fontScale, measurer, singleLine) {
        labels.flatMap { measurableSegments(it, singleLine) }.maxOfOrNull {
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
    val preset: Boolean = false,
    val hasSelectionEntry: Boolean = false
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
internal fun compactCardHeight(
    items: List<ExtensionLayoutItem>,
    width: Dp
): Dp {
    if (items.isEmpty()) return 0.dp
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val compact = LocalCompactRemoteButtons.current
    val contentWidth = (width - RemoteControlSizes.CardHorizontalPadding * 2).coerceAtLeast(1.dp)
    val presets = items.all { it.preset }
    val columns = extensionColumns(
        items.map { it.label },
        contentWidth,
        labelHorizontalPadding = if (presets) 44.dp else 8.dp,
        singleLine = presets
    ).coerceAtMost(items.size)
    return remember(items, columns, contentWidth, density, style, compact, measurer) {
        val cellWidth = (contentWidth - RemoteControlSizes.ColumnGap * (columns - 1)) / columns
        val rows = items.chunked(columns)
        val bodyHeight = rows.fold(0.dp) { total, row ->
            total + row.maxOf { item ->
                measureExtensionItemHeight(item, cellWidth, density, measurer, style, compact)
            }
        } + RemoteControlSizes.RowGap * (rows.size - 1).coerceAtLeast(0)
        bodyHeight + RemoteControlSizes.CardVerticalPadding * 2
    }
}

private fun measureExtensionItemHeight(
    item: ExtensionLayoutItem,
    cellWidth: Dp,
    density: androidx.compose.ui.unit.Density,
    measurer: androidx.compose.ui.text.TextMeasurer,
    style: androidx.compose.ui.text.TextStyle,
    compact: Boolean
): Dp {
    if (!item.preset && (!item.externalLabel || item.label.isEmpty())) return item.diameter
    val textWidth = (cellWidth - if (item.preset) 44.dp else 0.dp).coerceAtLeast(1.dp)
    val labelHeight = with(density) {
        measurer.measure(
            item.label,
            style,
            maxLines = if (item.preset) 1 else Int.MAX_VALUE,
            constraints = Constraints(maxWidth = textWidth.roundToPx().coerceAtLeast(1))
        ).size.height.toDp()
    }
    val labelSlotHeight = if (item.hasSelectionEntry) {
        labelHeight.coerceAtLeast(48.dp)
    } else {
        labelHeight.coerceAtLeast(RemoteControlSizes.LabelMinHeight)
    }
    return if (item.preset) (labelHeight + 16.dp).coerceAtLeast(48.dp)
    else item.diameter + RemoteControlSizes.labelTopPadding(compact) + labelSlotHeight
}

@Composable
internal fun compactExtensionsFit(
    rowGroups: List<List<ExtensionLayoutItem>>,
    width: Dp,
    height: Dp,
    extensionCount: Int = rowGroups.sumOf { it.size },
    leadingItems: List<ExtensionLayoutItem> = emptyList()
): Boolean {
    if (extensionCount !in 1..6 || width.value < 280f) return false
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
            labelHorizontalPadding = if (presets) 44.dp else 8.dp, singleLine = presets).coerceAtMost(combined.size)
        val leadingColumns = if (leading.isEmpty()) columns else
            extensionColumns(leading.map { it.label }, contentWidth).coerceAtMost(leading.size)
        extraHeight += remember(items, leading, columns, leadingColumns, contentWidth, density, style, compact, measurer) {
            fun rowsHeight(values: List<ExtensionLayoutItem>, columnCount: Int): Dp {
                val cellWidth = (contentWidth - RemoteControlSizes.ColumnGap * (columnCount - 1)) / columnCount
                val rows = values.chunked(columnCount)
                return rows.fold(0.dp) { total, row ->
                    total + row.maxOf { measureExtensionItemHeight(it, cellWidth, density, measurer, style, compact) }
                } + RemoteControlSizes.RowGap * (rows.size - 1).coerceAtLeast(0)
            }
            if (leading.isNotEmpty()) rowsHeight(combined, columns) - rowsHeight(leading, leadingColumns)
            else rowsHeight(items, columns) + RemoteControlSizes.CardVerticalPadding * 2 + RemoteControlSizes.GroupGap
        }
    }
    return canInlineExtensions(extensionCount, width.value, height.value, extraHeight.value)
}
