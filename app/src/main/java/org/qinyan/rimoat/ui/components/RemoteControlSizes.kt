package org.qinyan.rimoat.ui.components

import androidx.compose.ui.unit.dp

/** Shared geometry for circular keys, their labels, and the function grid budget. */
internal object RemoteControlSizes {
    val RegularDiameter = 64.dp
    val PowerDiameter = 72.dp
    val LabelMinHeight = 48.dp
    val ColumnGap = 8.dp
    val RowGap = 12.dp
    val GroupGap = 16.dp
    val CardHorizontalPadding = 12.dp
    val CardVerticalPadding = 12.dp
    fun labelTopPadding(compact: Boolean) = if (compact) 4.dp else 8.dp
}
