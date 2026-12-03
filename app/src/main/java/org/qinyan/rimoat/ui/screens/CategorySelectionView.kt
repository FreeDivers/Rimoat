@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.ui.components.rememberExpressiveShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import org.qinyan.rimoat.ui.components.getCategoryIcon
import androidx.compose.foundation.layout.fillMaxHeight
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.R
import org.qinyan.rimoat.ui.theme.Spacing
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material3.Card
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import org.qinyan.rimoat.data.db.IrCategory
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

// ---------------------------------------------------------------------------
// Step 1: Category Selection Grid
// ---------------------------------------------------------------------------

@Composable
fun CategorySelectionView(
    categories: List<IrCategory>,
    isLoading: Boolean,
    onCategoryClick: (IrCategory) -> Unit,
    onCustomWizardClick: () -> Unit = {},
    categoryGridState: LazyGridState = rememberLazyGridState()
) {
    val context = LocalContext.current
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val locales = LocalConfiguration.current.locales.toLanguageTags()
    val density = LocalDensity.current
    val categoryLabels = remember(categories, locales, context) {
        categories.map { it to it.displayName(context) }
    }
    val minimumCardWidth = remember(categoryLabels, labelStyle, density, textMeasurer) {
        val labelWidth = categoryLabels.maxOfOrNull { (_, label) ->
            textMeasurer.measure(label, labelStyle, softWrap = false).size.width
        } ?: 0
        with(density) { labelWidth.toDp() } + Spacing.extraLarge
    }
    val learnEntry: @Composable () -> Unit = {
                val interactionSource = remember { MutableInteractionSource() }
                val shape = rememberExpressiveShape(interactionSource, RoundedCornerShape(20.dp), RoundedCornerShape(ExpressiveShapeTokens.LargeContainerRadius))
                Card(
                    shape = shape, interactionSource = interactionSource,
                    onClick = onCustomWizardClick,
                    colors = CardDefaults.cardColors(containerColor = ExpressiveSurface.card),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = Spacing.compact)
                        .semantics(mergeDescendants = true) { role = Role.Button }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.large),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = androidx.compose.foundation.shape.CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Sensors,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(Spacing.large))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.screen_learn_physical),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Spacer(modifier = Modifier.width(Spacing.small))

                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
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
                item(key = "learn_physical_hero", span = { GridItemSpan(maxLineSpan) }) { learnEntry() }
                items(categoryLabels, key = { (cat, _) -> cat.id }) { (cat, label) ->
                    CategoryGridCard(category = cat, label = label, onClick = { onCategoryClick(cat) })
                }
            }
        }
    }
    val fadeSpec = AppMotion.current.slowEffectsSpec<Float>()
    StateFade(isLoading && categories.isEmpty(), Modifier.fillMaxSize(), enterSpec = fadeSpec, exitSpec = fadeSpec) { loading ->
        if (loading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator()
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
    val icon = getCategoryIcon(category.code)
    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberExpressiveShape(interactionSource, RoundedCornerShape(20.dp), RoundedCornerShape(ExpressiveShapeTokens.LargeContainerRadius))

    Card(
        shape = shape, interactionSource = interactionSource,
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = ExpressiveSurface.card),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .semantics(mergeDescendants = true) { role = Role.Button }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth().heightIn(min = 96.dp)
                .padding(Spacing.medium),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(modifier = Modifier.height(Spacing.small))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Step 3: Code Matching Wizard
// ---------------------------------------------------------------------------
