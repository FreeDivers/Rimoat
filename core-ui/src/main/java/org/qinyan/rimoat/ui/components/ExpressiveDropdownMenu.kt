@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SelectableMenuItemColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.SoundEffectOnInteraction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds

/** Shared elevation for floating menus, matching the floating toolbar shadow for borderless separation. */
val ExpressiveMenuShadowElevation: Dp = 6.dp

// Keeps Android PopupWindow bounds wider than the menu surface so 6dp elevation shadows are not clipped.
private val ExpressiveMenuShadowPadding: Dp = 16.dp

private class ShadowPaddedMenuPositionProvider(
    private val delegate: DropdownMenuPopupPositionProvider,
    private val shadowPaddingPx: Int
) : DropdownMenuPopupPositionProvider {
    override val transformOrigin: TransformOrigin
        get() = delegate.transformOrigin

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val visualSize = IntSize(
            width = (popupContentSize.width - shadowPaddingPx * 2).coerceAtLeast(0),
            height = (popupContentSize.height - shadowPaddingPx * 2).coerceAtLeast(0)
        )
        val visualOffset = delegate.calculatePosition(
            anchorBounds = anchorBounds,
            windowSize = windowSize,
            layoutDirection = layoutDirection,
            popupContentSize = visualSize
        )
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(
            x = (visualOffset.x - shadowPaddingPx).coerceIn(0, maxX),
            y = (visualOffset.y - shadowPaddingPx).coerceIn(0, maxY)
        )
    }
}

private val LocalMenuInteractive = compositionLocalOf { true }

@androidx.annotation.VisibleForTesting
data class MenuGroupPosition(
    val isFirstGroup: Boolean = true,
    val isLastGroup: Boolean = true
)

private val LocalMenuGroupPosition = compositionLocalOf { MenuGroupPosition() }

// Concentric with MenuDefaults.groupShape outer (16dp) and inner (8dp) corners minus 4dp group padding.
private val MenuItemOuterCornerRadius = 12.dp
private val MenuItemInnerCornerRadius = 4.dp

@androidx.annotation.VisibleForTesting
fun segmentedMenuItemShape(
    index: Int,
    count: Int,
    groupPosition: MenuGroupPosition
): RoundedCornerShape {
    val topRadius = if (index == 0 && groupPosition.isFirstGroup) {
        MenuItemOuterCornerRadius
    } else {
        MenuItemInnerCornerRadius
    }
    val bottomRadius = if (index == count - 1 && groupPosition.isLastGroup) {
        MenuItemOuterCornerRadius
    } else {
        MenuItemInnerCornerRadius
    }
    return RoundedCornerShape(
        topStart = topRadius,
        topEnd = topRadius,
        bottomStart = bottomRadius,
        bottomEnd = bottomRadius
    )
}

/**
 * MD3 Expressive segmented menu popup host that silences platform click sounds inside
 * the new popup window and freezes item interaction during the exit transition.
 */
@Composable
fun ExpressiveDropdownMenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    anchorPosition: MenuAnchorPosition = MenuAnchorPosition.Below,
    offset: DpOffset = DpOffset.Zero,
    popupPositionProvider: DropdownMenuPopupPositionProvider? = null,
    properties: PopupProperties = MenuDefaults.DefaultMenuProperties,
    content: @Composable ColumnScope.() -> Unit
) {
    val baseMotionScheme = MaterialTheme.motionScheme
    val popupMotionScheme = AppMotion.menuPopupMotionScheme()
    val needsShadowPadding = popupPositionProvider == null
    val shadowPaddingPx = with(LocalDensity.current) { ExpressiveMenuShadowPadding.roundToPx() }
    val defaultPositionProvider = MenuDefaults.rememberDropdownMenuPopupPositionProvider(
        dropdownMenuAnchorPosition = anchorPosition,
        offset = offset
    )
    val effectivePositionProvider = popupPositionProvider
        ?: remember(defaultPositionProvider, shadowPaddingPx) {
            ShadowPaddedMenuPositionProvider(
                delegate = defaultPositionProvider,
                shadowPaddingPx = shadowPaddingPx
            )
        }
    val currentOnDismissRequest by rememberUpdatedState(onDismissRequest)
    val currentExpanded by rememberUpdatedState(expanded)
    MaterialTheme(motionScheme = popupMotionScheme) {
        DropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            popupPositionProvider = effectivePositionProvider,
            properties = properties
        ) {
            SilenceWindowClickSounds()
            MaterialTheme(motionScheme = baseMotionScheme) {
                CompositionLocalProvider(LocalMenuInteractive provides expanded) {
                    SoundEffectOnInteraction(enabled = false) {
                        if (needsShadowPadding) {
                            Box(
                                modifier = Modifier
                                    .pointerInput(Unit) {
                                        detectTapGestures {
                                            if (currentExpanded) currentOnDismissRequest()
                                        }
                                    }
                                    .padding(ExpressiveMenuShadowPadding)
                            ) {
                                Column(
                                    modifier = Modifier.pointerInput(Unit) { detectTapGestures { } },
                                    verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing),
                                    content = content
                                )
                            }
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing),
                                content = content
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Convenience single-group MD3 Expressive dropdown menu with vertical scroll support.
 */
@Composable
fun ExpressiveDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    anchorPosition: MenuAnchorPosition = MenuAnchorPosition.Below,
    offset: DpOffset = DpOffset.Zero,
    properties: PopupProperties = MenuDefaults.DefaultMenuProperties,
    scrollState: ScrollState = rememberScrollState(),
    selectable: Boolean = false,
    containerColor: Color = ExpressiveSurface.menu,
    shadowElevation: Dp = ExpressiveMenuShadowElevation,
    content: @Composable ColumnScope.() -> Unit
) {
    ExpressiveDropdownMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        anchorPosition = anchorPosition,
        offset = offset,
        properties = properties
    ) {
        ExpressiveDropdownMenuGroup(
            index = 0,
            count = 1,
            containerColor = containerColor,
            shadowElevation = shadowElevation,
            contentModifier = Modifier
                .verticalScroll(scrollState)
                .let { if (selectable) it.selectableGroup() else it },
            content = content
        )
    }
}

/**
 * In-page MD3 Expressive segmented dropdown menu anchored directly inside screen layout
 * without creating a modal popup window that blocks outside taps or back navigation.
 */
@Composable
fun ExpressiveAnchoredDropdownMenu(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    transformOrigin: TransformOrigin = TransformOrigin(1f, 0f),
    containerColor: Color = ExpressiveSurface.menu,
    shadowElevation: Dp = ExpressiveMenuShadowElevation,
    content: @Composable ColumnScope.() -> Unit
) {
    val expandedState = remember { MutableTransitionState(expanded) }
    expandedState.targetState = expanded
    if (expandedState.currentState || expandedState.targetState || !expandedState.isIdle) {
        val motion = AppMotion.current
        val transition = updateTransition(expandedState, label = "AnchoredDropdownMenu")
        val scale by transition.animateFloat(
            transitionSpec = {
                if (targetState) AppMotion.menuEnterSpatialSpec() else AppMotion.compactLayoutSpatialSpec()
            },
            label = "AnchoredMenuScale"
        ) { targetExpanded -> if (targetExpanded) 1f else 0.8f }
        val alpha by transition.animateFloat(
            transitionSpec = { motion.fastEffectsSpec() },
            label = "AnchoredMenuAlpha"
        ) { targetExpanded -> if (targetExpanded) 1f else 0f }
        val isInspecting = LocalInspectionMode.current
        CompositionLocalProvider(LocalMenuInteractive provides expanded) {
            SoundEffectOnInteraction(enabled = false) {
                Column(
                    modifier = modifier
                        .width(IntrinsicSize.Max)
                        .graphicsLayer {
                            scaleX = if (isInspecting) (if (expanded) 1f else 0.8f) else scale
                            scaleY = if (isInspecting) (if (expanded) 1f else 0.8f) else scale
                            this.alpha = if (isInspecting) (if (expanded) 1f else 0f) else alpha
                            this.transformOrigin = transformOrigin
                        },
                    verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing)
                ) {
                    ExpressiveDropdownMenuGroup(
                        index = 0,
                        count = 1,
                        containerColor = containerColor,
                        shadowElevation = shadowElevation,
                        content = content
                    )
                }
            }
        }
    }
}

/**
 * Segmented container group inside an [ExpressiveDropdownMenuPopup], applying MD3E
 * group corner radii, elevated surface hierarchy, and standard spacing between items.
 */
@Composable
fun ExpressiveDropdownMenuGroup(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    containerColor: Color = ExpressiveSurface.menu,
    shadowElevation: Dp = ExpressiveMenuShadowElevation,
    content: @Composable ColumnScope.() -> Unit
) {
    val groupPosition = MenuGroupPosition(
        isFirstGroup = index == 0,
        isLastGroup = index == count - 1
    )
    DropdownMenuGroup(
        shapes = MenuDefaults.groupShape(index, count),
        modifier = modifier,
        containerColor = containerColor,
        shadowElevation = shadowElevation
    ) {
        CompositionLocalProvider(LocalMenuGroupPosition provides groupPosition) {
            Column(
                modifier = contentModifier,
                verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing),
                content = content
            )
        }
    }
}

/**
 * MD3 Expressive selectable menu item colors aligned with Rimoat's surface hierarchy:
 * transparent unselected backgrounds preserve the elevated [ExpressiveSurface.menu] container,
 * while active selections use `primaryContainer` / `onPrimaryContainer`.
 */
@Composable
fun expressiveSelectableMenuItemColors(): SelectableMenuItemColors {
    val colorScheme = MaterialTheme.colorScheme
    return MenuDefaults.selectableItemColors(
        containerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
        selectedContainerColor = colorScheme.primaryContainer,
        selectedTextColor = colorScheme.onPrimaryContainer,
        selectedLeadingIconColor = colorScheme.onPrimaryContainer,
        selectedTrailingContentColor = colorScheme.onPrimaryContainer
    )
}

/**
 * MD3 Expressive selectable menu item with segmented shape morphing, primary container
 * selection highlight, and leading check indicator.
 */
@Composable
fun ExpressiveSelectableMenuItem(
    selected: Boolean,
    onClick: () -> Unit,
    text: @Composable () -> Unit,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    selectedLeadingIcon: (@Composable () -> Unit)? = {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            modifier = Modifier.size(MenuDefaults.LeadingIconSize)
        )
    },
    trailingContent: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: SelectableMenuItemColors = expressiveSelectableMenuItemColors(),
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuSelectableItemContentPadding,
    interactionSource: MutableInteractionSource? = null
) {
    val interactive = LocalMenuInteractive.current
    // Preserve active colors while ignoring repeated taps during the exit transition.
    val effectiveColors = if (!interactive && enabled) {
        colors.copy(
            disabledTextColor = if (selected) colors.selectedTextColor else colors.textColor,
            disabledContainerColor = if (selected) colors.selectedContainerColor else colors.containerColor,
            disabledLeadingIconColor = if (selected) colors.selectedLeadingIconColor else colors.leadingIconColor,
            disabledTrailingContentColor = if (selected) colors.selectedTrailingContentColor else colors.trailingContentColor
        )
    } else {
        colors
    }
    SelectableDropdownMenuItem(
        selected = selected,
        onClick = onClick,
        text = text,
        shapes = MenuDefaults.itemShapes(
            shape = segmentedMenuItemShape(index, count, LocalMenuGroupPosition.current)
        ),
        modifier = modifier,
        leadingIcon = leadingIcon,
        selectedLeadingIcon = selectedLeadingIcon,
        trailingContent = trailingContent,
        supportingText = supportingText,
        enabled = enabled && interactive,
        colors = effectiveColors,
        contentPadding = contentPadding,
        interactionSource = interactionSource
    )
}

/**
 * MD3 Expressive action menu item with segmented group item shape.
 */
@Composable
fun ExpressiveMenuItem(
    onClick: () -> Unit,
    text: @Composable () -> Unit,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors = MenuDefaults.itemColors(),
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
    interactionSource: MutableInteractionSource? = null
) {
    val interactive = LocalMenuInteractive.current
    val effectiveColors = if (!interactive && enabled) {
        MenuDefaults.itemColors(
            textColor = colors.textColor,
            leadingIconColor = colors.leadingIconColor,
            trailingIconColor = colors.trailingIconColor,
            disabledTextColor = colors.textColor,
            disabledLeadingIconColor = colors.leadingIconColor,
            disabledTrailingIconColor = colors.trailingIconColor
        )
    } else {
        colors
    }
    DropdownMenuItem(
        onClick = onClick,
        text = text,
        shape = segmentedMenuItemShape(index, count, LocalMenuGroupPosition.current),
        modifier = modifier,
        leadingIcon = leadingIcon,
        trailingContent = trailingContent,
        supportingText = supportingText,
        enabled = enabled && interactive,
        colors = effectiveColors,
        contentPadding = contentPadding,
        interactionSource = interactionSource
    )
}
