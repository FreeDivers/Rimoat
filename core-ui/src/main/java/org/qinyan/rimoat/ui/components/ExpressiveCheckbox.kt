@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package org.qinyan.rimoat.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveDialogSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveSheetSurface

private val ExpressiveCheckboxSize = 22.dp
private val ExpressiveCheckboxCornerRadius = 6.dp
private val ExpressiveCheckboxBorderWidth = 2.dp
private val ExpressiveCheckboxCheckSize = 16.dp
private val ExpressiveCheckboxShape = RoundedCornerShape(ExpressiveCheckboxCornerRadius)

/**
 * Rounded-square Material 3 Expressive checkbox aligned with [ExpressiveSingleChoiceRow].
 * Keeps a distinct square silhouette for multi-select controls while replacing the sharp 2dp box
 * with a softer 6dp corner radius and MD3E spring feedback.
 */
@Composable
fun ExpressiveCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    hapticFeedback: Boolean = true
) {
    val motion = AppMotion.current
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val resolvedInteractionSource = interactionSource ?: remember { MutableInteractionSource() }

    val targetBoxColor = when {
        checked && enabled -> colors.primary
        checked -> colors.onSurface.copy(alpha = 0.38f)
        else -> Color.Transparent
    }
    val targetBorderColor = when {
        checked && enabled -> colors.primary
        checked -> Color.Transparent
        enabled -> colors.onSurfaceVariant
        else -> colors.onSurface.copy(alpha = 0.38f)
    }
    val targetCheckColor = if (enabled) colors.onPrimary else colors.surface

    val boxColor by animateColorAsState(
        targetValue = targetBoxColor,
        animationSpec = motion.fastEffectsSpec(),
        label = "ExpressiveCheckboxBoxColor"
    )
    val borderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = motion.fastEffectsSpec(),
        label = "ExpressiveCheckboxBorderColor"
    )
    val checkColor by animateColorAsState(
        targetValue = targetCheckColor,
        animationSpec = motion.fastEffectsSpec(),
        label = "ExpressiveCheckboxCheckColor"
    )
    val checkAlpha by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = motion.fastEffectsSpec(),
        label = "ExpressiveCheckboxCheckAlpha"
    )
    val checkScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0.6f,
        animationSpec = if (checked) motion.fastSpatialSpec() else AppMotion.compactLayoutSpatialSpec(),
        label = "ExpressiveCheckboxCheckScale"
    )

    val boxScale = remember { Animatable(1f) }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(checked) {
        if (!initialized) {
            initialized = true
            return@LaunchedEffect
        }
        if (checked) {
            boxScale.snapTo(0.88f)
            boxScale.animateTo(1f, motion.fastSpatialSpec())
        } else {
            boxScale.animateTo(1f, AppMotion.compactLayoutSpatialSpec())
        }
    }

    val interactive = isLifecycleResumed()
    val effectiveEnabled = enabled && interactive
    val boxModifier = if (onCheckedChange != null) {
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .toggleable(
                value = checked,
                interactionSource = resolvedInteractionSource,
                indication = ripple(bounded = false, radius = 20.dp),
                enabled = effectiveEnabled,
                role = Role.Checkbox,
                onValueChange = { next ->
                    if (hapticFeedback) {
                        HapticHelper.performSelection(haptic, context)
                    }
                    onCheckedChange(next)
                }
            )
    } else {
        modifier
    }

    val glyph: @Composable () -> Unit = {
        Box(
            modifier = boxModifier,
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(ExpressiveCheckboxSize)
                    .graphicsLayer {
                        val s = boxScale.value.coerceAtLeast(0f)
                        scaleX = s
                        scaleY = s
                    }
                    .clip(ExpressiveCheckboxShape)
                    .background(boxColor, ExpressiveCheckboxShape)
                    .then(
                        if (borderColor != Color.Transparent) {
                            Modifier.border(
                                width = ExpressiveCheckboxBorderWidth,
                                color = borderColor,
                                shape = ExpressiveCheckboxShape
                            )
                        } else {
                            Modifier
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (checkAlpha > 0.01f) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = checkColor,
                        modifier = Modifier
                            .size(ExpressiveCheckboxCheckSize)
                            .graphicsLayer {
                                val s = checkScale.coerceAtLeast(0f)
                                scaleX = s
                                scaleY = s
                                alpha = checkAlpha.coerceIn(0f, 1f)
                            }
                    )
                }
            }
        }
    }

    if (onCheckedChange != null) {
        SoundEffectOnInteraction(enabled = false) {
            glyph()
        }
    } else {
        glyph()
    }
}

/**
 * Cohesive segmented multi-choice row mirroring [ExpressiveSingleChoiceRow].
 * Adapts its unselected surface to Canvas / Sheet / Dialog hosts, highlights selected rows with
 * `primaryContainer` and `primary` icon badges, places [ExpressiveCheckbox] on the trailing edge,
 * and preserves [Role.Checkbox] semantics on the full row.
 */
@Composable
fun ExpressiveCheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    index: Int = 0,
    count: Int = 1,
    description: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    iconShape: Shape = MaterialTheme.shapes.medium,
    iconSize: Dp = 40.dp,
    titleStyle: TextStyle? = null,
    titleMaxLines: Int = Int.MAX_VALUE,
    descriptionMaxLines: Int = 1,
    hapticFeedback: Boolean = true
) {
    val inDialog = LocalExpressiveDialogSurface.current
    val hasRichContent = icon != null || description != null
    val resolvedTitleStyle = titleStyle ?: when {
        hasRichContent -> MaterialTheme.typography.titleMedium
        inDialog -> MaterialTheme.typography.bodyMedium
        else -> MaterialTheme.typography.bodyLarge
    }
    ExpressiveCheckboxRowContainer(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        index = index,
        count = count,
        hasRichContent = hasRichContent,
        enabled = enabled,
        icon = icon,
        iconShape = iconShape,
        iconSize = iconSize,
        hapticFeedback = hapticFeedback
    ) { primaryColor, supportingColor ->
        Text(
            text = title,
            style = resolvedTitleStyle,
            fontWeight = if (checked) FontWeight.SemiBold else resolvedTitleStyle.fontWeight,
            color = primaryColor,
            maxLines = titleMaxLines,
            overflow = TextOverflow.Ellipsis
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = supportingColor,
                maxLines = descriptionMaxLines,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Rich-text overload of [ExpressiveCheckboxRow] for rows that style primary and secondary spans
 * within a single title (such as backup preference items with values).
 */
@Composable
fun ExpressiveCheckboxRow(
    styledTitle: @Composable (primaryColor: Color, secondaryColor: Color) -> AnnotatedString,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    index: Int = 0,
    count: Int = 1,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    iconShape: Shape = MaterialTheme.shapes.medium,
    iconSize: Dp = 40.dp,
    titleStyle: TextStyle? = null,
    titleMaxLines: Int = Int.MAX_VALUE,
    hapticFeedback: Boolean = true
) {
    val inDialog = LocalExpressiveDialogSurface.current
    val hasRichContent = icon != null
    val resolvedTitleStyle = titleStyle ?: when {
        hasRichContent -> MaterialTheme.typography.titleMedium
        inDialog -> MaterialTheme.typography.bodyMedium
        else -> MaterialTheme.typography.bodyLarge
    }
    ExpressiveCheckboxRowContainer(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        index = index,
        count = count,
        hasRichContent = hasRichContent,
        enabled = enabled,
        icon = icon,
        iconShape = iconShape,
        iconSize = iconSize,
        hapticFeedback = hapticFeedback
    ) { primaryColor, supportingColor ->
        val text = styledTitle(primaryColor, supportingColor)
        Text(
            text = text,
            style = resolvedTitleStyle,
            color = primaryColor,
            maxLines = titleMaxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ExpressiveCheckboxRowContainer(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier,
    index: Int,
    count: Int,
    hasRichContent: Boolean,
    enabled: Boolean,
    icon: ImageVector?,
    iconShape: Shape,
    iconSize: Dp,
    hapticFeedback: Boolean,
    textContent: @Composable (primaryColor: Color, supportingColor: Color) -> Unit
) {
    val motion = AppMotion.current
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val shape = rememberSegmentedExpressiveShape(interactionSource, index, count)

    val inDialog = LocalExpressiveDialogSurface.current
    val inSheet = LocalExpressiveSheetSurface.current
    val unselectedContainer = when {
        inDialog -> ExpressiveSurface.dialogCard
        inSheet -> ExpressiveSurface.sheetCard
        else -> ExpressiveSurface.card
    }
    val containerColor by animateColorAsState(
        targetValue = if (checked) ExpressiveSurface.selectedCard else unselectedContainer,
        animationSpec = motion.fastEffectsSpec(),
        label = "CheckboxRowContainer"
    )
    val basePrimaryColor = if (checked) ExpressiveSurface.onSelectedCard else colors.onSurface
    val baseSupportingColor = if (checked) {
        ExpressiveSurface.onSelectedCard.copy(alpha = 0.85f)
    } else {
        colors.onSurfaceVariant
    }
    val primaryColor = if (enabled) basePrimaryColor else basePrimaryColor.copy(alpha = 0.38f)
    val supportingColor = if (enabled) baseSupportingColor else baseSupportingColor.copy(alpha = 0.38f)

    val iconContainer by animateColorAsState(
        targetValue = if (checked) colors.primary else colors.surfaceContainerHigh,
        animationSpec = motion.fastEffectsSpec(),
        label = "CheckboxRowIconBadge"
    )
    val iconTint = if (checked) colors.onPrimary else colors.onSurfaceVariant

    val interactive = isLifecycleResumed()
    val effectiveEnabled = enabled && interactive
    val minHeight = if (hasRichContent) 64.dp else 52.dp

    SoundEffectOnInteraction(enabled = false) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape),
            shape = shape,
            color = containerColor,
            contentColor = primaryColor
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeight)
                    .toggleable(
                        value = checked,
                        interactionSource = interactionSource,
                        indication = ripple(),
                        enabled = effectiveEnabled,
                        role = Role.Checkbox,
                        onValueChange = { next ->
                            if (hapticFeedback) {
                                HapticHelper.performSelection(haptic, context)
                            }
                            onCheckedChange(next)
                        }
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (icon != null) {
                    Surface(
                        shape = iconShape,
                        color = iconContainer,
                        contentColor = iconTint,
                        modifier = Modifier
                            .size(iconSize)
                            .alpha(if (enabled) 1f else 0.38f)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                modifier = Modifier.size(iconSize / 2)
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    textContent(primaryColor, supportingColor)
                }
                ExpressiveCheckbox(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    hapticFeedback = false
                )
            }
        }
    }
}
