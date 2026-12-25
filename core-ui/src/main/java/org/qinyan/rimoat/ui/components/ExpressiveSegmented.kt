@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package org.qinyan.rimoat.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.EnsureSilentInteraction
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveSheetSurface
import org.qinyan.rimoat.ui.theme.ProvideStandardMotionScheme

/**
 * Aligns official Material 3 [ListItemDefaults.segmentedShapes] with the app's
 * 20dp outer / 4dp inner / 14dp pressed corner tokens so [SegmentedListItem] rows
 * match custom composite cards without corner mismatches.
 */
@Composable
fun expressiveSegmentedListItemShapes(
    index: Int,
    count: Int,
    outerRadius: Dp = ExpressiveShapeTokens.SegmentedOuterRadius,
    innerRadius: Dp = ExpressiveShapeTokens.SegmentedInnerRadius,
    pressedRadius: Dp = ExpressiveShapeTokens.SegmentedPressedRadius,
    selectedShape: Shape? = null
): ListItemShapes {
    val resting = segmentedItemShape(index, count, outerRadius, innerRadius)
    val pressed = if (pressedRadius == ExpressiveShapeTokens.SegmentedPressedRadius) {
        ExpressiveShapeTokens.SegmentedPressed
    } else {
        remember(pressedRadius) { RoundedCornerShape(pressedRadius) }
    }
    return ListItemDefaults.segmentedShapes(index = index, count = count).copy(
        shape = resting,
        selectedShape = selectedShape ?: resting,
        pressedShape = pressed,
        focusedShape = resting,
        hoveredShape = resting
    )
}

/** Shared [ListItemDefaults.segmentedColors] preserving elevated card contrast when disabled. */
@Composable
fun expressiveSegmentedListItemColors(
    containerColor: Color = ExpressiveSurface.card,
    contentColor: Color = contentColorFor(containerColor),
    supportingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    leadingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    selectedContainerColor: Color = ExpressiveSurface.selectedCard,
    selectedContentColor: Color = ExpressiveSurface.onSelectedCard,
    selectedSupportingContentColor: Color = ExpressiveSurface.onSelectedCard.copy(alpha = 0.85f),
    selectedLeadingContentColor: Color = ExpressiveSurface.onSelectedCard,
    selectedTrailingContentColor: Color = ExpressiveSurface.onSelectedCard,
    preserveEnabledColorsWhenDisabled: Boolean = false,
    preserveSelectedWhenDisabled: Boolean = false
): ListItemColors {
    val preserveSelected = preserveEnabledColorsWhenDisabled && preserveSelectedWhenDisabled
    val disabledContainerColor = if (preserveSelected) selectedContainerColor else containerColor
    val disabledContentColor = when {
        preserveSelected -> selectedContentColor
        preserveEnabledColorsWhenDisabled -> contentColor
        else -> contentColor.copy(alpha = 0.38f)
    }
    val disabledLeadingColor = when {
        preserveSelected -> selectedLeadingContentColor
        preserveEnabledColorsWhenDisabled -> leadingContentColor
        else -> leadingContentColor.copy(alpha = 0.38f)
    }
    val disabledTrailingColor = when {
        preserveSelected -> selectedTrailingContentColor
        preserveEnabledColorsWhenDisabled -> trailingContentColor
        else -> trailingContentColor.copy(alpha = 0.38f)
    }
    val disabledSupportingColor = when {
        preserveSelected -> selectedSupportingContentColor
        preserveEnabledColorsWhenDisabled -> supportingContentColor
        else -> supportingContentColor.copy(alpha = 0.38f)
    }
    return ListItemDefaults.segmentedColors(
        containerColor = containerColor,
        contentColor = contentColor,
        leadingContentColor = leadingContentColor,
        trailingContentColor = trailingContentColor,
        overlineContentColor = supportingContentColor,
        supportingContentColor = supportingContentColor,
        disabledContainerColor = disabledContainerColor,
        disabledContentColor = disabledContentColor,
        disabledLeadingContentColor = disabledLeadingColor,
        disabledTrailingContentColor = disabledTrailingColor,
        disabledOverlineContentColor = disabledSupportingColor,
        disabledSupportingContentColor = disabledSupportingColor,
        selectedContainerColor = selectedContainerColor,
        selectedContentColor = selectedContentColor,
        selectedLeadingContentColor = selectedLeadingContentColor,
        selectedTrailingContentColor = selectedTrailingContentColor,
        selectedOverlineContentColor = selectedSupportingContentColor,
        selectedSupportingContentColor = selectedSupportingContentColor
    )
}

/** Clickable official MD3E [SegmentedListItem] with silent clicks, standard spring morphing, and button role. */
@Composable
fun ExpressiveSegmentedListItem(
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    minHeight: Dp = 64.dp,
    containerColor: Color = ExpressiveSurface.card,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    supportingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    leadingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    contentPadding: PaddingValues = ListItemDefaults.ContentPadding,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    overlineContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    headlineContent: @Composable () -> Unit
) {
    val interactive = isLifecycleResumed()
    val effectiveEnabled = enabled && interactive
    val shapes = expressiveSegmentedListItemShapes(index, count)
    // Keep active ink while blocking clicks during page transitions.
    val colors = expressiveSegmentedListItemColors(
        containerColor = containerColor,
        contentColor = contentColor,
        supportingContentColor = supportingContentColor,
        leadingContentColor = leadingContentColor,
        trailingContentColor = trailingContentColor,
        preserveEnabledColorsWhenDisabled = enabled && !interactive
    )
    val semanticsModifier = if (role != null || onClickLabel != null) {
        Modifier.semantics {
            if (role != null) this.role = role
            if (onClickLabel != null && effectiveEnabled) {
                onClick(label = onClickLabel, action = null)
            }
        }
    } else {
        Modifier
    }
    EnsureSilentInteraction {
        ProvideStandardMotionScheme {
            SegmentedListItem(
                onClick = onClick,
                shapes = shapes,
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeight)
                    .then(semanticsModifier),
                enabled = effectiveEnabled,
                leadingContent = leadingContent,
                trailingContent = trailingContent,
                overlineContent = overlineContent,
                supportingContent = supportingContent,
                verticalAlignment = verticalAlignment,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                colors = colors,
                contentPadding = contentPadding,
                content = headlineContent
            )
        }
    }
}

/** Non-interactive official MD3E [SegmentedListItem] for read-only rows or rows with inline action buttons. */
@Composable
fun ExpressiveSegmentedListItem(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = 64.dp,
    containerColor: Color = ExpressiveSurface.card,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    supportingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    leadingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailingContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    verticalAlignment: Alignment.Vertical = Alignment.CenterVertically,
    contentPadding: PaddingValues = ListItemDefaults.ContentPadding,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    overlineContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    headlineContent: @Composable () -> Unit
) {
    val shapes = expressiveSegmentedListItemShapes(index, count)
    val colors = expressiveSegmentedListItemColors(
        containerColor = containerColor,
        contentColor = contentColor,
        supportingContentColor = supportingContentColor,
        leadingContentColor = leadingContentColor,
        trailingContentColor = trailingContentColor
    )
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = minHeight),
        enabled = enabled,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        overlineContent = overlineContent,
        supportingContent = supportingContent,
        verticalAlignment = verticalAlignment,
        colors = colors,
        contentPadding = contentPadding,
        content = headlineContent
    )
}

/** Consistent segmented card wrapper retained for composite containers (cards, expandable rows, custom grids). */
@Composable
fun ExpressiveSegmentedSurface(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
    containerColor: Color = ExpressiveSurface.card,
    contentColor: Color = contentColorFor(containerColor),
    border: BorderStroke? = null,
    outerRadius: Dp = ExpressiveShapeTokens.SegmentedOuterRadius,
    innerRadius: Dp = ExpressiveShapeTokens.SegmentedInnerRadius,
    content: @Composable () -> Unit
) {
    val shape: Shape = if (interactionSource != null) {
        rememberSegmentedExpressiveShape(interactionSource, index, count, outerRadius, innerRadius)
    } else {
        segmentedItemShape(index, count, outerRadius, innerRadius)
    }
    Surface(
        modifier = modifier,
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        content = content
    )
}

/** Clickable variant shares the segmented shape, button semantics and silent interaction policy. */
@Composable
fun ExpressiveSegmentedSurface(
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberSegmentedExpressiveShape(interactionSource, index, count)
    EnsureSilentInteraction {
        Surface(
            onClick = onClick,
            enabled = enabled,
            interactionSource = interactionSource,
            modifier = modifier.semantics { role = Role.Button },
            shape = shape,
            color = ExpressiveSurface.card,
            content = content
        )
    }
}

/**
 * Cohesive segmented single-choice row backed by official MD3E [SegmentedListItem] when no
 * inline [footer] is present, preserving [Role.RadioButton] and `selected` semantics.
 */
@Composable
fun ExpressiveSingleChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int = 0,
    count: Int = 1,
    description: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    iconShape: Shape = CircleShape,
    footer: (@Composable ColumnScope.() -> Unit)? = null
) {
    val motion = AppMotion.current
    val colors = MaterialTheme.colorScheme
    val inDialog = LocalExpressiveDialogSurface.current
    val inSheet = LocalExpressiveSheetSurface.current
    val isDark = ExpressiveSurface.isDark
    val unselectedContainer = when {
        inDialog -> ExpressiveSurface.dialogCard
        inSheet -> ExpressiveSurface.sheetCard
        else -> ExpressiveSurface.card
    }
    val unselectedIconContainer = when {
        isDark && inSheet -> colors.surfaceContainerHigh
        else -> colors.surfaceContainer
    }
    val iconContainer by animateColorAsState(
        targetValue = if (selected) colors.primary else unselectedIconContainer,
        animationSpec = motion.fastEffectsSpec(),
        label = "ChoiceIconBadge"
    )
    val iconTint = if (selected) colors.onPrimary else colors.onSurfaceVariant
    val contentColor = if (selected) ExpressiveSurface.onSelectedCard else colors.onSurface
    val supportingColor = if (selected) ExpressiveSurface.onSelectedCard.copy(alpha = 0.85f) else colors.onSurfaceVariant

    val leading: (@Composable () -> Unit)? = icon?.let {
        {
            Surface(
                shape = iconShape,
                color = iconContainer,
                contentColor = iconTint,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(it, contentDescription = null, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
    val trailing: (@Composable () -> Unit)? = if (selected) {
        {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(22.dp)
            )
        }
    } else null
    val headline: @Composable () -> Unit = {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
    val supporting: (@Composable () -> Unit)? = description?.let {
        { Text(it, style = MaterialTheme.typography.bodyMedium, color = supportingColor) }
    }

    val interactive = isLifecycleResumed()
    val effectiveEnabled = enabled && interactive
    val preserveEnabledColors = enabled && !interactive
    if (footer == null) {
        val shapes = expressiveSegmentedListItemShapes(index, count)
        val itemColors = expressiveSegmentedListItemColors(
            containerColor = unselectedContainer,
            contentColor = colors.onSurface,
            supportingContentColor = colors.onSurfaceVariant,
            leadingContentColor = colors.onSurface,
            trailingContentColor = colors.onSurface,
            selectedContainerColor = ExpressiveSurface.selectedCard,
            selectedContentColor = ExpressiveSurface.onSelectedCard,
            selectedSupportingContentColor = ExpressiveSurface.onSelectedCard.copy(alpha = 0.85f),
            selectedLeadingContentColor = ExpressiveSurface.onSelectedCard,
            selectedTrailingContentColor = ExpressiveSurface.onSelectedCard,
            preserveEnabledColorsWhenDisabled = preserveEnabledColors,
            preserveSelectedWhenDisabled = preserveEnabledColors && selected
        )
        EnsureSilentInteraction {
            ProvideStandardMotionScheme {
                SegmentedListItem(
                    selected = selected,
                    onClick = onClick,
                    shapes = shapes,
                    modifier = modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp),
                    enabled = effectiveEnabled,
                    leadingContent = leading,
                    trailingContent = trailing,
                    supportingContent = supporting,
                    verticalAlignment = Alignment.CenterVertically,
                    colors = itemColors,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    content = headline
                )
            }
        }
        return
    }

    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberSegmentedExpressiveShape(interactionSource, index, count)
    val containerColor by animateColorAsState(
        targetValue = if (selected) ExpressiveSurface.selectedCard else unselectedContainer,
        animationSpec = motion.fastEffectsSpec(),
        label = "ChoiceContainer"
    )
    EnsureSilentInteraction {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape),
            shape = shape,
            color = containerColor,
            contentColor = contentColor
        ) {
            Column(Modifier.fillMaxWidth()) {
                ListItem(
                    modifier = Modifier
                        .heightIn(min = 64.dp)
                        .selectable(
                            selected = selected,
                            interactionSource = interactionSource,
                            indication = ripple(),
                            enabled = effectiveEnabled,
                            role = Role.RadioButton,
                            onClick = onClick
                        ),
                    headlineContent = headline,
                    supportingContent = supporting,
                    leadingContent = leading,
                    trailingContent = trailing,
                    colors = ListItemDefaults.colors(
                        containerColor = Color.Transparent,
                        headlineColor = contentColor,
                        supportingColor = supportingColor,
                        leadingIconColor = contentColor,
                        trailingIconColor = contentColor
                    )
                )
                footer()
            }
        }
    }
}
