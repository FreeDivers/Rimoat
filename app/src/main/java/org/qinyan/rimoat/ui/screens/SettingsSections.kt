@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.motion.ExpandSection
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal class SettingsSectionScope {
    data class Entry(
        val visible: Boolean,
        val render: @Composable (index: Int, count: Int) -> Unit
    )

    val entries = mutableListOf<Entry>()

    fun item(visible: Boolean = true, content: @Composable (index: Int, count: Int) -> Unit) {
        entries += Entry(visible = visible, render = content)
    }
}

@Composable
internal fun SettingsSection(title: String, block: SettingsSectionScope.() -> Unit) {
    val scope = SettingsSectionScope().apply(block)
    val count = scope.entries.size
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(
            text = title,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            scope.entries.forEachIndexed { index, entry ->
                if (index == 0) {
                    if (entry.visible) {
                        entry.render(index, count)
                    }
                } else {
                    ExpandSection(visible = entry.visible) {
                        Column(Modifier.fillMaxWidth()) {
                            Spacer(Modifier.height(ExpressiveShapeTokens.SegmentedGap))
                            entry.render(index, count)
                        }
                    }
                }
            }
        }
    }
}
