package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.ui.components.contentWidth
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.components.getCategoryIcon
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import org.qinyan.rimoat.ui.theme.Spacing

/** Step 1: Appliance type picker grid; tapping a category immediately starts learning. */
@Composable
@androidx.annotation.VisibleForTesting
fun LearningSetupContent(
    page: CustomRemoteWizardUiState,
    onCategory: (ApplianceType) -> Unit,
    modifier: Modifier = Modifier,
    portraitScroll: LazyListState = rememberLazyListState()
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val wide = rememberWideLayout()
    val textMeasurer = rememberTextMeasurer()
    val categoryLabelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val categoryLabels = ApplianceType.entries.map { it to it.label() }
    val density = LocalDensity.current
    val labelWidth = remember(categoryLabels, categoryLabelStyle, density, textMeasurer) {
        categoryLabels.maxOfOrNull { (_, label) ->
            textMeasurer.measure(label, categoryLabelStyle, softWrap = false).size.width
        } ?: 0
    }
    val minimumCardWidth = with(density) { labelWidth.toDp() } + Spacing.extraLarge
    val containerModifier = if (wide) {
        modifier.fillMaxSize()
    } else {
        modifier.fillMaxSize().contentWidth(720.dp)
    }
    BoxWithConstraints(containerModifier) {
        val availableWidth = (maxWidth - Spacing.large * 2).coerceAtLeast(0.dp)
        val columns = ((availableWidth + Spacing.medium) / (minimumCardWidth + Spacing.medium)).toInt().coerceIn(1, 3)
        val rows = remember(categoryLabels, columns) { categoryLabels.chunked(columns) }
        LazyColumn(
            modifier = Modifier.fillMaxSize().selectableGroup(),
            state = portraitScroll,
            contentPadding = PaddingValues(horizontal = Spacing.large, vertical = Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            itemsIndexed(rows, key = { idx, row -> row.firstOrNull()?.first?.name ?: idx }) { _, row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    row.forEach { (category, label) ->
                        val selected = page.hasLearningProgress && page.selectedApplianceType == category
                        ApplianceTypeCard(
                            label = label,
                            icon = getCategoryIcon(category.catalogCode),
                            selected = selected,
                            selectable = true,
                            onClick = {
                                HapticHelper.performSelection(haptic, context)
                                onCategory(category)
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
