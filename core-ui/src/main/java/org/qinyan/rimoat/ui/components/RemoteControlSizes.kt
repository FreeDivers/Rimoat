package org.qinyan.rimoat.ui.components

import androidx.compose.ui.unit.dp

/** Shared geometry for circular keys, their labels, and the function grid budget. */
object RemoteControlSizes {
    val RegularDiameter = 64.dp
    val PowerDiameter = RegularDiameter
    val LabelMinHeight = 0.dp
    val ColumnGap = 8.dp
    val RowGap = 12.dp
    val GroupGap = 16.dp
    val CardHorizontalPadding = 12.dp
    val CardVerticalPadding = 12.dp
    fun labelTopPadding(compact: Boolean) = if (compact) 2.dp else 4.dp
}
