@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.MenuDefaults
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuGroup
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuPopup
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration

private val RemoteMenuShadowMargin = 16.dp
private val RemoteMenuEdgeMargin = 8.dp
private val RemoteMenuSubmenuGap = 8.dp
private val RemoteMenuVerticalGap = 4.dp
private val RemoteMenuEstimatedParentWidth = 136.dp
private val RemoteMenuEstimatedSubmenuWidth = 96.dp

private class RemoteCardCascadingMenuPositionProvider(
    private val density: Density,
    private val openAbove: Boolean,
    private val submenuOnEnd: Boolean,
    private val stackVertically: Boolean,
    private val verticalGap: Dp = RemoteMenuVerticalGap,
    private val shadowMargin: Dp = RemoteMenuShadowMargin,
    private val horizontalEdgeMargin: Dp = RemoteMenuEdgeMargin,
    private val verticalEdgeMargin: Dp = RemoteMenuEdgeMargin
) : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(
        TransformOrigin(
            pivotFractionX = if (!stackVertically && submenuOnEnd) 0f else 1f,
            pivotFractionY = if (openAbove) 1f else 0f
        )
    )
        private set

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val gapPx = with(density) { verticalGap.roundToPx() }
        val shadowPx = with(density) { shadowMargin.roundToPx() }
        val horizontalMarginPx = with(density) { horizontalEdgeMargin.roundToPx() }
        val verticalMarginPx = with(density) { verticalEdgeMargin.roundToPx() }
        val estimatedParentPx = with(density) { RemoteMenuEstimatedParentWidth.roundToPx() }

        val desiredX = if (!stackVertically && submenuOnEnd) {
            if (layoutDirection == LayoutDirection.Ltr) {
                anchorBounds.right - estimatedParentPx - shadowPx
            } else {
                anchorBounds.left + estimatedParentPx + shadowPx - popupContentSize.width
            }
        } else {
            if (layoutDirection == LayoutDirection.Ltr) {
                anchorBounds.right + shadowPx - popupContentSize.width
            } else {
                anchorBounds.left - shadowPx
            }
        }
        val minX = (horizontalMarginPx - shadowPx).coerceAtLeast(0)
        val maxX = (windowSize.width - horizontalMarginPx + shadowPx - popupContentSize.width)
            .coerceAtLeast(minX)
        val x = desiredX.coerceIn(minX, maxX)

        val desiredY = if (openAbove) {
            anchorBounds.top - gapPx + shadowPx - popupContentSize.height
        } else {
            anchorBounds.bottom + gapPx - shadowPx
        }
        val minY = (verticalMarginPx - shadowPx).coerceAtLeast(0)
        val maxY = (windowSize.height - verticalMarginPx + shadowPx - popupContentSize.height)
            .coerceAtLeast(minY)
        val y = desiredY.coerceIn(minY, maxY)

        val pivotX = if (popupContentSize.width > 0) {
            ((anchorBounds.center.x - x).toFloat() / popupContentSize.width.toFloat()).coerceIn(0f, 1f)
        } else {
            if (layoutDirection == LayoutDirection.Ltr) 1f else 0f
        }
        transformOrigin = TransformOrigin(pivotX, if (openAbove) 1f else 0f)
        return IntOffset(x, y)
    }
}

@Composable
internal fun RemoteCardOverflowMenuButton(
    remoteName: String,
    isFavorite: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onToggleFavorite: () -> Unit,
    onEditName: () -> Unit,
    onEditRoom: () -> Unit,
    onEditBrand: () -> Unit,
    onEditApplianceType: () -> Unit = {},
    onExport: () -> Unit,
    onDelete: () -> Unit,
    iconTint: Color = Color.Unspecified
) {
    val motion = AppMotion.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val popupExpanded = isLifecycleResumed() && expanded

    var actionAfterDismiss by remember { mutableStateOf<(() -> Unit)?>(null) }
    var editSubmenuOpen by remember { mutableStateOf(false) }
    val displayedSubmenuOpenRef = remember { booleanArrayOf(false) }
    var anchorBoundsInWindow by remember { mutableStateOf<IntRect?>(null) }

    LaunchedEffect(popupExpanded) {
        if (!popupExpanded) {
            editSubmenuOpen = false
        }
    }
    val displayedSubmenuOpen = if (popupExpanded) editSubmenuOpen else displayedSubmenuOpenRef[0]
    SideEffect {
        if (popupExpanded) {
            displayedSubmenuOpenRef[0] = editSubmenuOpen
        }
    }

    val closeWithAction: (() -> Unit) -> Unit = { action ->
        if (expanded) {
            actionAfterDismiss = action
            onExpandedChange(false)
        }
    }

    val screenWidthDp = configuration.screenWidthDp.dp
    val screenHeightDp = configuration.screenHeightDp.dp
    val stackSubmenuVertically = screenWidthDp < 360.dp || density.fontScale >= 1.6f
    val measuredAnchor = anchorBoundsInWindow

    val submenuOnEnd = remember(measuredAnchor, screenWidthDp, layoutDirection, density, stackSubmenuVertically) {
        if (stackSubmenuVertically || measuredAnchor == null) {
            false
        } else {
            val spaceAtEnd = with(density) {
                if (layoutDirection == LayoutDirection.Ltr) {
                    screenWidthDp - measuredAnchor.right.toDp() - RemoteMenuEdgeMargin
                } else {
                    measuredAnchor.left.toDp() - RemoteMenuEdgeMargin
                }
            }
            spaceAtEnd >= RemoteMenuEstimatedSubmenuWidth + RemoteMenuSubmenuGap
        }
    }

    val openAbove = remember(measuredAnchor, screenHeightDp, density, stackSubmenuVertically) {
        if (measuredAnchor == null) {
            false
        } else {
            val spaceBelow = with(density) {
                screenHeightDp - measuredAnchor.bottom.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
            }
            val spaceAbove = with(density) {
                measuredAnchor.top.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
            }
            val neededHeight = if (stackSubmenuVertically) 420.dp else 260.dp
            spaceBelow < neededHeight && spaceAbove > spaceBelow
        }
    }

    val availableVisualWidth = remember(measuredAnchor, screenWidthDp, layoutDirection, density, stackSubmenuVertically, submenuOnEnd) {
        val rawWidth = if (stackSubmenuVertically) {
            (screenWidthDp - RemoteMenuEdgeMargin * 2).coerceAtMost(280.dp)
        } else if (measuredAnchor != null) {
            with(density) {
                if (submenuOnEnd) {
                    val leftEdge = (measuredAnchor.right.toDp() - RemoteMenuEstimatedParentWidth)
                        .coerceAtLeast(RemoteMenuEdgeMargin)
                    screenWidthDp - leftEdge - RemoteMenuEdgeMargin
                } else if (layoutDirection == LayoutDirection.Ltr) {
                    measuredAnchor.right.toDp() - RemoteMenuEdgeMargin
                } else {
                    screenWidthDp - measuredAnchor.left.toDp() - RemoteMenuEdgeMargin
                }
            }
        } else {
            screenWidthDp - RemoteMenuEdgeMargin * 2
        }
        rawWidth.coerceIn(200.dp, 400.dp)
    }

    val availableVisualHeight = remember(measuredAnchor, screenHeightDp, density, openAbove) {
        val rawHeight = if (measuredAnchor != null) {
            with(density) {
                if (openAbove) {
                    measuredAnchor.top.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
                } else {
                    screenHeightDp - measuredAnchor.bottom.toDp() - RemoteMenuVerticalGap - RemoteMenuEdgeMargin
                }
            }
        } else {
            screenHeightDp - 120.dp
        }
        rawHeight.coerceIn(200.dp, 460.dp)
    }

    val parentMaxWidth = if (stackSubmenuVertically) {
        availableVisualWidth
    } else {
        (availableVisualWidth * 0.56f).coerceAtLeast(124.dp)
    }

    val verticalArrowSign = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
    val targetOpenArrowAngle = when {
        stackSubmenuVertically && openAbove -> -90f * verticalArrowSign
        stackSubmenuVertically -> 90f * verticalArrowSign
        submenuOnEnd -> 0f
        else -> 180f
    }

    val popupPositionProvider = remember(density, openAbove, submenuOnEnd, stackSubmenuVertically) {
        RemoteCardCascadingMenuPositionProvider(
            density = density,
            openAbove = openAbove,
            submenuOnEnd = submenuOnEnd,
            stackVertically = stackSubmenuVertically
        )
    }

    val editInteraction = remember { MutableInteractionSource() }
    val editHovered by editInteraction.collectIsHoveredAsState()
    LaunchedEffect(editHovered, popupExpanded) {
        if (popupExpanded && editHovered) {
            editSubmenuOpen = true
        }
    }
    val editArrowRotation by animateFloatAsState(
        targetValue = if (popupExpanded && editSubmenuOpen) targetOpenArrowAngle else 0f,
        animationSpec = AppMotion.compactLayoutSpatialSpec(),
        label = "RemoteEditSubmenuArrow"
    )

    val manageLabel = stringResource(R.string.screen_manage_name, remoteName)
    Box(
        modifier = Modifier.onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            val intBounds = IntRect(
                left = bounds.left.toInt(),
                top = bounds.top.toInt(),
                right = bounds.right.toInt(),
                bottom = bounds.bottom.toInt()
            )
            if (intBounds.width > 0 && intBounds.height > 0) {
                anchorBoundsInWindow = intBounds
            }
        }
    ) {
        ActionIconButton(manageLabel, onClick = { onExpandedChange(true) }) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = manageLabel,
                tint = if (iconTint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else iconTint
            )
        }
        ExpressiveDropdownMenuPopup(
            expanded = popupExpanded,
            onDismissRequest = { onExpandedChange(false) },
            popupPositionProvider = popupPositionProvider
        ) {
            // DropdownMenuPopup keeps its content alive for the exit transition.
            // Apply mutations only after it leaves composition: reordering a
            // favorite must not move the anchor or change a fading menu's text.
            DisposableEffect(Unit) {
                onDispose {
                    val action = actionAfterDismiss
                    actionAfterDismiss = null
                    action?.invoke()
                }
            }
            val popupWidth = availableVisualWidth + RemoteMenuShadowMargin * 2
            val popupHeight = availableVisualHeight + RemoteMenuShadowMargin * 2
            val submenuOrigin = when {
                stackSubmenuVertically && openAbove -> TransformOrigin(0.5f, 1f)
                stackSubmenuVertically -> TransformOrigin(0.5f, 0f)
                submenuOnEnd -> TransformOrigin(0f, if (openAbove) 1f else 0f)
                else -> TransformOrigin(1f, if (openAbove) 1f else 0f)
            }
            val contentAlignment = when {
                stackSubmenuVertically && openAbove -> Alignment.BottomEnd
                stackSubmenuVertically -> Alignment.TopEnd
                submenuOnEnd && openAbove -> Alignment.BottomStart
                submenuOnEnd -> Alignment.TopStart
                openAbove -> Alignment.BottomEnd
                else -> Alignment.TopEnd
            }

            val parentMenuColumn: @Composable () -> Unit = {
                Column(
                    modifier = Modifier
                        .widthIn(max = parentMaxWidth)
                        .width(IntrinsicSize.Max)
                        .pointerInput(Unit) { detectTapGestures { } },
                    verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing)
                ) {
                    ExpressiveDropdownMenuGroup(index = 0, count = 2) {
                        ExpressiveMenuItem(
                            onClick = { closeWithAction(onToggleFavorite) },
                            text = { Text(if (isFavorite) stringResource(R.string.screen_unfavorite) else stringResource(R.string.screen_favorite)) },
                            index = 0,
                            count = 3
                        )
                        ExpressiveSelectableMenuItem(
                            selected = popupExpanded && editSubmenuOpen,
                            onClick = { editSubmenuOpen = !editSubmenuOpen },
                            text = { Text(stringResource(R.string.screen_edit)) },
                            index = 1,
                            count = 3,
                            leadingIcon = null,
                            selectedLeadingIcon = null,
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowRight,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(MenuDefaults.TrailingIconSize)
                                        .graphicsLayer { rotationZ = editArrowRotation }
                                )
                            },
                            interactionSource = editInteraction,
                            modifier = Modifier.testTag("remote_menu_edit")
                        )
                        ExpressiveMenuItem(
                            onClick = { closeWithAction(onExport) },
                            text = { Text(stringResource(R.string.home_share_or_export_remote)) },
                            index = 2,
                            count = 3,
                            modifier = Modifier.testTag("remote_menu_export")
                        )
                    }
                    ExpressiveDropdownMenuGroup(index = 1, count = 2) {
                        ExpressiveMenuItem(
                            onClick = { closeWithAction(onDelete) },
                            text = { Text(stringResource(R.string.screen_trash_remote)) },
                            index = 0,
                            count = 1,
                            colors = MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.error
                            )
                        )
                    }
                }
            }

            val submenuAnimatedHost: @Composable (Modifier) -> Unit = { hostModifier ->
                AnimatedContent(
                    targetState = displayedSubmenuOpen,
                    modifier = hostModifier,
                    contentAlignment = contentAlignment,
                    transitionSpec = {
                        val enter = fadeIn(motion.fastEffectsSpec()) + scaleIn(
                            initialScale = 0.92f,
                            transformOrigin = submenuOrigin,
                            animationSpec = AppMotion.menuEnterSpatialSpec()
                        )
                        val exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(
                            targetScale = 0.92f,
                            transformOrigin = submenuOrigin,
                            animationSpec = AppMotion.compactLayoutSpatialSpec()
                        )
                        (enter togetherWith exit).using(null)
                    },
                    label = "RemoteEditSubmenuTransition"
                ) { showSubmenu ->
                    if (showSubmenu) {
                        val scrollState = rememberScrollState()
                        Box(
                            modifier = Modifier
                                .padding(
                                    start = if (!stackSubmenuVertically && submenuOnEnd) RemoteMenuSubmenuGap else 0.dp,
                                    end = if (!stackSubmenuVertically && !submenuOnEnd) RemoteMenuSubmenuGap else 0.dp,
                                    top = if (stackSubmenuVertically && !openAbove) RemoteMenuSubmenuGap else 0.dp,
                                    bottom = if (stackSubmenuVertically && openAbove) RemoteMenuSubmenuGap else 0.dp
                                )
                                .pointerInput(Unit) { detectTapGestures { } }
                        ) {
                            ExpressiveDropdownMenuGroup(
                                index = 0,
                                count = 1,
                                modifier = Modifier
                                    .width(IntrinsicSize.Max)
                                    .testTag("remote_menu_edit_submenu"),
                                contentModifier = Modifier
                                    .heightIn(max = availableVisualHeight)
                                    .verticalScroll(scrollState)
                            ) {
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditName) },
                                    text = { Text(stringResource(R.string.screen_name)) },
                                    index = 0,
                                    count = 4,
                                    modifier = Modifier.testTag("remote_menu_edit_name")
                                )
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditRoom) },
                                    text = { Text(stringResource(R.string.screen_room)) },
                                    index = 1,
                                    count = 4,
                                    modifier = Modifier.testTag("remote_menu_edit_room")
                                )
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditBrand) },
                                    text = { Text(stringResource(R.string.screen_brand)) },
                                    index = 2,
                                    count = 4,
                                    modifier = Modifier.testTag("remote_menu_edit_brand")
                                )
                                ExpressiveMenuItem(
                                    onClick = { closeWithAction(onEditApplianceType) },
                                    text = { Text(stringResource(R.string.home_edit_appliance_type_menu)) },
                                    index = 3,
                                    count = 4,
                                    modifier = Modifier.testTag("remote_menu_edit_appliance_type")
                                )
                            }
                        }
                    }
                }
            }

            Box(modifier = Modifier.size(width = popupWidth, height = popupHeight)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures { onExpandedChange(false) }
                        }
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(RemoteMenuShadowMargin),
                    contentAlignment = contentAlignment
                ) {
                    when {
                        stackSubmenuVertically && openAbove -> {
                            Column(horizontalAlignment = Alignment.End) {
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                                parentMenuColumn()
                            }
                        }
                        stackSubmenuVertically -> {
                            Column(horizontalAlignment = Alignment.End) {
                                parentMenuColumn()
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                            }
                        }
                        submenuOnEnd -> {
                            Row(verticalAlignment = if (openAbove) Alignment.Bottom else Alignment.Top) {
                                parentMenuColumn()
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                            }
                        }
                        else -> {
                            Row(verticalAlignment = if (openAbove) Alignment.Bottom else Alignment.Top) {
                                submenuAnimatedHost(Modifier.weight(1f, fill = false))
                                parentMenuColumn()
                            }
                        }
                    }
                }
            }
        }
    }
}
