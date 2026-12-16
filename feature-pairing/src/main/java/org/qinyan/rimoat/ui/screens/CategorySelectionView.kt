@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.ui.components.ApplianceTypeCard
import org.qinyan.rimoat.ui.components.getCategoryIcon
import androidx.compose.foundation.layout.fillMaxHeight
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import java.util.Locale
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.StateFade

// ---------------------------------------------------------------------------
// Step 1: Category Selection Grid
// ---------------------------------------------------------------------------

/** Filters out pure-custom and zero-model categories so pairing only offers matchable offline catalog types. */
internal fun filterMatchableCategories(
    categories: List<IrCategory>,
    populatedCategoryIds: Set<Int>? = null
): List<IrCategory> = categories.filter { category ->
    val code = category.code.trim().lowercase(Locale.ROOT)
    if (code.isEmpty() || ApplianceType.fromCatalogCode(code) == ApplianceType.CUSTOM) {
        return@filter false
    }
    populatedCategoryIds == null || category.id in populatedCategoryIds
}

@Composable
fun CategorySelectionView(
    categories: List<IrCategory>,
    isLoading: Boolean,
    onCategoryClick: (IrCategory) -> Unit,
    categoryGridState: LazyGridState = rememberLazyGridState(),
    populatedCategoryIds: Set<Int>? = null,
    headerContent: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val locales = LocalConfiguration.current.locales.toLanguageTags()
    val density = LocalDensity.current
    val matchableCategories = remember(categories, populatedCategoryIds) {
        filterMatchableCategories(categories, populatedCategoryIds)
    }
    val categoryLabels = remember(matchableCategories, locales, context) {
        matchableCategories.map { it to it.displayName(context) }
    }
    val minimumCardWidth = remember(categoryLabels, labelStyle, density, textMeasurer) {
        val labelWidth = categoryLabels.maxOfOrNull { (_, label) ->
            textMeasurer.measure(label, labelStyle, softWrap = false).size.width
        } ?: 0
        with(density) { labelWidth.toDp() } + Spacing.extraLarge
    }
    val categoriesContent: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val availableWidth = (maxWidth - Spacing.large * 2).coerceAtLeast(0.dp)
            val columns = ((availableWidth + Spacing.medium) / (minimumCardWidth + Spacing.medium)).toInt().coerceIn(1, 3)
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = categoryGridState,
                contentPadding = PaddingValues(horizontal = Spacing.large, vertical = Spacing.medium),
                horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium),
                modifier = Modifier.fillMaxSize()
            ) {
                if (headerContent != null) {
                    item(
                        key = "category_header",
                        span = { GridItemSpan(maxLineSpan) }
                    ) {
                        headerContent()
                    }
                }
                items(categoryLabels, key = { (cat, _) -> cat.id }) { (cat, label) ->
                    CategoryGridCard(category = cat, label = label, onClick = { onCategoryClick(cat) })
                }
            }
        }
    }
    val fadeSpec = AppMotion.current.slowEffectsSpec<Float>()
    StateFade(isLoading && matchableCategories.isEmpty(), Modifier.fillMaxSize(), enterSpec = fadeSpec, exitSpec = fadeSpec) { loading ->
        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ContainedLoadingIndicator()
            }
        } else {
            Box(Modifier.contentWidth(720.dp).fillMaxHeight()) { categoriesContent() }
        }
    }
}

@Composable
fun CategoryGridCard(
    category: IrCategory,
    onClick: () -> Unit,
    label: String = category.displayName(LocalContext.current)
) {
    ApplianceTypeCard(
        label = label,
        icon = getCategoryIcon(category.code),
        onClick = onClick
    )
}

// ---------------------------------------------------------------------------
// Step 3: Code Matching Wizard
// ---------------------------------------------------------------------------
