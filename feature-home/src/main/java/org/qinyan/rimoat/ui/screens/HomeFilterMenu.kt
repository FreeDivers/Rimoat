@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowRight
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.components.ActionTooltip
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuGroup
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuPopup
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.motion.AppMotion

internal enum class HomeFilterSubmenu {
    SORT,
    ROOM,
    CATEGORY
}

private val HomeFilterMenuVerticalGap = 14.dp
private val HomeFilterMenuShadowMargin = 16.dp
private val HomeFilterMenuEdgeMargin = 16.dp
private val HomeFilterSubmenuGap = 6.dp

/**
 * Anchors a fixed-size cascading menu canvas above the filter button with its visual trailing edge
 * aligned to the button's trailing edge, preventing window resizing and horizontal jumps while
 * submenus open, switch, or collapse.
 */
private class EndAlignedAboveMenuPositionProvider(
    private val density: Density,
    private val verticalGap: Dp = HomeFilterMenuVerticalGap,
    private val shadowMargin: Dp = HomeFilterMenuShadowMargin,
    private val horizontalEdgeMargin: Dp = HomeFilterMenuEdgeMargin,
    private val verticalEdgeMargin: Dp = HomeFilterMenuEdgeMargin
) : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(TransformOrigin(1f, 1f))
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

        val desiredX = if (layoutDirection == LayoutDirection.Ltr) {
            anchorBounds.right + shadowPx - popupContentSize.width
        } else {
            anchorBounds.left - shadowPx
        }
        val minX = (horizontalMarginPx - shadowPx).coerceAtLeast(0)
        val maxX = (windowSize.width - horizontalMarginPx + shadowPx - popupContentSize.width)
            .coerceAtLeast(minX)
        val x = desiredX.coerceIn(minX, maxX)

        val desiredY = anchorBounds.top - gapPx + shadowPx - popupContentSize.height
        val minY = (verticalMarginPx - shadowPx).coerceAtLeast(0)
        val maxY = (windowSize.height - verticalMarginPx + shadowPx - popupContentSize.height)
            .coerceAtLeast(minY)
        val y = desiredY.coerceIn(minY, maxY)

        val pivotX = if (popupContentSize.width > 0) {
            ((anchorBounds.center.x - x).toFloat() / popupContentSize.width.toFloat()).coerceIn(0f, 1f)
        } else {
            if (layoutDirection == LayoutDirection.Ltr) 1f else 0f
        }
        transformOrigin = TransformOrigin(pivotX, 1f)
        return IntOffset(x, y)
    }
}

@Composable
private fun HomeFilterParentMenuItem(
    label: String,
    submenu: HomeFilterSubmenu,
    expanded: Boolean,
    activeSubmenu: HomeFilterSubmenu?,
    targetOpenArrowAngle: Float,
    index: Int,
    count: Int,
    testTag: String,
    onActiveSubmenuChange: (HomeFilterSubmenu?) -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered, expanded) {
        if (expanded && hovered) {
            onActiveSubmenuChange(submenu)
        }
    }
    val submenuOpen = expanded && activeSubmenu == submenu
    val arrowRotation by animateFloatAsState(
        targetValue = if (submenuOpen) targetOpenArrowAngle else 0f,
        animationSpec = AppMotion.compactLayoutSpatialSpec(),
        label = "${submenu.name}SubmenuArrow"
    )
    ExpressiveSelectableMenuItem(
        selected = submenuOpen,
        onClick = {
            onActiveSubmenuChange(if (submenuOpen) null else submenu)
        },
        text = {
            Text(
                text = label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        leadingIcon = null,
        selectedLeadingIcon = null,
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowRight,
                contentDescription = null,
                modifier = Modifier
                    .size(MenuDefaults.TrailingIconSize)
                    .graphicsLayer { rotationZ = arrowRotation }
            )
        },
        index = index,
        count = count,
        interactionSource = interaction,
        modifier = Modifier.testTag(testTag)
    )
}

@Composable
internal fun HomeFilterCascadingMenuButton(
    rooms: List<String>,
    selectedRoom: String?,
    selectedCategory: DeviceCategory?,
    recentFirst: Boolean,
    expanded: Boolean,
    activeSubmenu: HomeFilterSubmenu?,
    onExpandedChange: (Boolean) -> Unit,
    onActiveSubmenuChange: (HomeFilterSubmenu?) -> Unit,
    onSelectRoom: (String?) -> Unit,
    onSelectCategory: (DeviceCategory?) -> Unit,
    onSetRecentFirst: (Boolean) -> Unit,
    onResetFilters: () -> Unit,
    selectedApplianceType: ApplianceType? = null,
    specificApplianceTypesByCategory: Map<DeviceCategory, List<ApplianceType>> = emptyMap(),
    onSelectApplianceType: (ApplianceType?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val effectsSpec = AppMotion.current.defaultEffectsSpec<Color>()
    val hasRooms = rooms.isNotEmpty()
    val isFiltered = recentFirst || selectedCategory != null || selectedApplianceType != null || selectedRoom != null
    val filterLabel = stringResource(R.string.home_filter_and_sort)
    val sortModeLabel = stringResource(R.string.home_sort_mode)
    val roomLabel = stringResource(R.string.screen_room)
    val allRoomsLabel = stringResource(R.string.screen_all_rooms)
    val applianceTypeLabel = stringResource(R.string.screen_appliance_type)
    val sortValueLabel = stringResource(if (recentFirst) R.string.screen_recent else R.string.screen_default_sort)
    val roomValueLabel = selectedRoom ?: allRoomsLabel
    val categoryValueLabel = selectedApplianceType?.label() ?: stringResource(
        homeCategoryOptions.firstOrNull { it.category == selectedCategory }?.labelRes
            ?: R.string.screen_category_all
    )
    val stateSummary = if (hasRooms) {
        stringResource(
            R.string.home_filter_state_summary_with_room,
            sortValueLabel,
            roomValueLabel,
            categoryValueLabel
        )
    } else {
        stringResource(R.string.home_filter_state_summary, sortValueLabel, categoryValueLabel)
    }
    val containerColor by animateColorAsState(
        targetValue = if (isFiltered) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = effectsSpec,
        label = "HomeFilterButtonContainer"
    )
    val contentColor by animateColorAsState(
        targetValue = if (isFiltered) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = effectsSpec,
        label = "HomeFilterButtonContent"
    )

    val motion = AppMotion.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val stackSubmenuVertically = configuration.screenWidthDp.dp < 350.dp || density.fontScale >= 1.6f
    var anchorBoundsInWindow by remember { mutableStateOf<IntRect?>(null) }

    val screenWidthDp = configuration.screenWidthDp.dp
    val screenHeightDp = configuration.screenHeightDp.dp
    val measuredAnchor = anchorBoundsInWindow
    val availableVisualWidth = remember(measuredAnchor, screenWidthDp, layoutDirection, density) {
        val rawWidth = if (measuredAnchor != null) {
            with(density) {
                if (layoutDirection == LayoutDirection.Ltr) {
                    measuredAnchor.right.toDp() - HomeFilterMenuEdgeMargin
                } else {
                    screenWidthDp - measuredAnchor.left.toDp() - HomeFilterMenuEdgeMargin
                }
            }
        } else {
            screenWidthDp - HomeFilterMenuEdgeMargin * 2
        }
        rawWidth.coerceIn(180.dp, 400.dp)
    }
    val availableVisualHeight = remember(measuredAnchor, screenHeightDp, density) {
        val rawHeight = if (measuredAnchor != null) {
            with(density) {
                measuredAnchor.top.toDp() - HomeFilterMenuVerticalGap - 56.dp
            }
        } else {
            screenHeightDp - 136.dp
        }
        rawHeight.coerceIn(160.dp, 480.dp)
    }
    val parentMaxWidth = if (stackSubmenuVertically) {
        availableVisualWidth
    } else {
        (availableVisualWidth * 0.52f).coerceAtLeast(148.dp)
    }

    val liveCategoryOptions = remember(specificApplianceTypesByCategory, selectedApplianceType) {
        buildHomeApplianceFilterOptions(
            specificApplianceTypesByCategory = specificApplianceTypesByCategory,
            selectedApplianceType = selectedApplianceType
        )
    }
    var latchedIsFiltered by remember { mutableStateOf(isFiltered) }
    var latchedHasRooms by remember { mutableStateOf(hasRooms) }
    var displayedSubmenu by remember { mutableStateOf(activeSubmenu) }
    var latchedCategoryOptions by remember { mutableStateOf(liveCategoryOptions) }
    if (expanded) {
        latchedIsFiltered = isFiltered
        latchedHasRooms = hasRooms
        displayedSubmenu = activeSubmenu
        latchedCategoryOptions = liveCategoryOptions
    }

    val submenuContent: @Composable (HomeFilterSubmenu) -> Unit = { submenu ->
        val scrollState = rememberScrollState()
        ExpressiveDropdownMenuGroup(
            index = 0,
            count = 1,
            modifier = Modifier
                .widthIn(max = availableVisualWidth)
                .width(IntrinsicSize.Max),
            contentModifier = Modifier
                .heightIn(max = availableVisualHeight)
                .verticalScroll(scrollState)
                .selectableGroup()
        ) {
            when (submenu) {
                HomeFilterSubmenu.SORT -> {
                    val sortOptions = listOf(
                        false to stringResource(R.string.screen_default_sort),
                        true to stringResource(R.string.screen_recent)
                    )
                    sortOptions.forEachIndexed { index, (recent, label) ->
                        ExpressiveSelectableMenuItem(
                            selected = recentFirst == recent,
                            onClick = { onSetRecentFirst(recent) },
                            text = {
                                Text(
                                    text = label,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            index = index,
                            count = sortOptions.size
                        )
                    }
                }
                HomeFilterSubmenu.ROOM -> {
                    val roomOptions = buildList(rooms.size + 1) {
                        add(null to allRoomsLabel)
                        rooms.forEach { add(it to it) }
                    }
                    roomOptions.forEachIndexed { index, (room, label) ->
                        ExpressiveSelectableMenuItem(
                            selected = selectedRoom == room,
                            onClick = { onSelectRoom(room) },
                            text = {
                                Text(
                                    text = label,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            index = index,
                            count = roomOptions.size
                        )
                    }
                }
                HomeFilterSubmenu.CATEGORY -> {
                    val categoryOptions = latchedCategoryOptions
                    categoryOptions.forEachIndexed { index, option ->
                        when (option) {
                            HomeApplianceFilterOption.All -> {
                                ExpressiveSelectableMenuItem(
                                    selected = selectedCategory == null && selectedApplianceType == null,
                                    onClick = { onSelectCategory(null) },
                                    text = {
                                        Text(
                                            text = stringResource(R.string.screen_category_all),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    index = index,
                                    count = categoryOptions.size,
                                    modifier = Modifier.testTag("home_filter_category_all")
                                )
                            }
                            is HomeApplianceFilterOption.BroadCategory -> {
                                ExpressiveSelectableMenuItem(
                                    selected = selectedCategory == option.category && selectedApplianceType == null,
                                    onClick = { onSelectCategory(option.category) },
                                    text = {
                                        Text(
                                            text = stringResource(option.category.homeLabelRes),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    index = index,
                                    count = categoryOptions.size,
                                    modifier = Modifier.testTag("home_filter_category_${option.category.name.lowercase()}")
                                )
                            }
                            is HomeApplianceFilterOption.SpecificType -> {
                                val subtypeLabel = option.applianceType.label()
                                val parentCategoryLabel = stringResource(option.applianceType.category.homeLabelRes)
                                val subtypeDescription = stringResource(
                                    R.string.home_filter_subtype_under_category,
                                    subtypeLabel,
                                    parentCategoryLabel
                                )
                                ExpressiveSelectableMenuItem(
                                    selected = selectedApplianceType == option.applianceType,
                                    onClick = { onSelectApplianceType(option.applianceType) },
                                    text = {
                                        Text(
                                            text = subtypeLabel,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = getCategoryIcon(option.applianceType.catalogCode),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    contentPadding = PaddingValues(start = 24.dp, end = 12.dp),
                                    index = index,
                                    count = categoryOptions.size,
                                    modifier = Modifier
                                        .testTag("home_filter_appliance_${option.applianceType.catalogCode}")
                                        .semantics { contentDescription = subtypeDescription }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val parentMenuColumn: @Composable () -> Unit = {
        val showResetGroup = latchedIsFiltered
        val showRoomEntry = latchedHasRooms
        val groupCount = if (showResetGroup) 2 else 1
        val parentItemCount = if (showRoomEntry) 3 else 2
        val targetOpenArrowAngle = if (stackSubmenuVertically) -90f else 180f
        Column(
            modifier = Modifier
                .widthIn(max = parentMaxWidth)
                .width(IntrinsicSize.Max)
                .pointerInput(Unit) { detectTapGestures { } },
            verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing)
        ) {
            ExpressiveDropdownMenuGroup(index = 0, count = groupCount) {
                HomeFilterParentMenuItem(
                    label = sortModeLabel,
                    submenu = HomeFilterSubmenu.SORT,
                    expanded = expanded,
                    activeSubmenu = activeSubmenu,
                    targetOpenArrowAngle = targetOpenArrowAngle,
                    index = 0,
                    count = parentItemCount,
                    testTag = "home_filter_parent_sort",
                    onActiveSubmenuChange = onActiveSubmenuChange
                )
                if (showRoomEntry) {
                    HomeFilterParentMenuItem(
                        label = roomLabel,
                        submenu = HomeFilterSubmenu.ROOM,
                        expanded = expanded,
                        activeSubmenu = activeSubmenu,
                        targetOpenArrowAngle = targetOpenArrowAngle,
                        index = 1,
                        count = parentItemCount,
                        testTag = "home_filter_parent_room",
                        onActiveSubmenuChange = onActiveSubmenuChange
                    )
                }
                HomeFilterParentMenuItem(
                    label = applianceTypeLabel,
                    submenu = HomeFilterSubmenu.CATEGORY,
                    expanded = expanded,
                    activeSubmenu = activeSubmenu,
                    targetOpenArrowAngle = targetOpenArrowAngle,
                    index = if (showRoomEntry) 2 else 1,
                    count = parentItemCount,
                    testTag = "home_filter_parent_category",
                    onActiveSubmenuChange = onActiveSubmenuChange
                )
            }

            if (showResetGroup) {
                ExpressiveDropdownMenuGroup(index = 1, count = 2) {
                    ExpressiveMenuItem(
                        onClick = onResetFilters,
                        text = {
                            Text(
                                text = stringResource(R.string.screen_reset_filters),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        index = 0,
                        count = 1,
                        modifier = Modifier.testTag("home_filter_reset_item")
                    )
                }
            }
        }
    }

    val popupPositionProvider = remember(density) {
        EndAlignedAboveMenuPositionProvider(density = density)
    }

    Box(
        modifier = modifier.onGloballyPositioned { coordinates ->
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
        ActionTooltip(filterLabel) {
            FilledIconToggleButton(
                checked = isFiltered,
                onCheckedChange = { onExpandedChange(!expanded) },
                shapes = homeToolbarFilterButtonShapes(),
                colors = IconButtonDefaults.filledIconToggleButtonColors(
                    containerColor = containerColor,
                    contentColor = contentColor,
                    checkedContainerColor = containerColor,
                    checkedContentColor = contentColor
                ),
                modifier = Modifier
                    .size(HomeToolbarButtonSize)
                    .testTag("home_filter_menu_button")
                    .semantics {
                        contentDescription = filterLabel
                        stateDescription = stateSummary
                    }
            ) {
                Icon(
                    imageVector = Icons.Rounded.FilterAlt,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // Fixed-size canvas keeps Popup window bounds invariant while submenus animate so the
        // parent menu stays locked above the filter button without window relayout flicker.
        ExpressiveDropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            popupPositionProvider = popupPositionProvider
        ) {
            val popupWidth = availableVisualWidth + HomeFilterMenuShadowMargin * 2
            val popupHeight = availableVisualHeight + HomeFilterMenuShadowMargin * 2
            val submenuOrigin = if (stackSubmenuVertically) {
                TransformOrigin(0.5f, 1f)
            } else {
                TransformOrigin(1f, 1f)
            }
            Box(
                modifier = Modifier.size(width = popupWidth, height = popupHeight)
            ) {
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
                        .padding(HomeFilterMenuShadowMargin),
                    contentAlignment = Alignment.BottomEnd
                ) {
                    val submenuAnimatedHost: @Composable (Modifier) -> Unit = { hostModifier ->
                        AnimatedContent(
                            targetState = displayedSubmenu,
                            modifier = hostModifier,
                            contentAlignment = Alignment.BottomEnd,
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
                            label = "HomeFilterSubmenuTransition"
                        ) { target ->
                            if (target != null) {
                                Box(
                                    modifier = Modifier
                                        .padding(
                                            end = if (stackSubmenuVertically) 0.dp else HomeFilterSubmenuGap,
                                            bottom = if (stackSubmenuVertically) HomeFilterSubmenuGap else 0.dp
                                        )
                                        .pointerInput(Unit) { detectTapGestures { } }
                                ) {
                                    submenuContent(target)
                                }
                            }
                        }
                    }

                    if (stackSubmenuVertically) {
                        Column(horizontalAlignment = Alignment.End) {
                            submenuAnimatedHost(Modifier.weight(1f, fill = false))
                            parentMenuColumn()
                        }
                    } else {
                        Row(verticalAlignment = Alignment.Bottom) {
                            submenuAnimatedHost(Modifier.weight(1f, fill = false))
                            parentMenuColumn()
                        }
                    }
                }
            }
        }
    }
}
