@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowRight
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarScrollBehavior
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorPosition
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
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
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.components.ActionTooltip
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuGroup
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuPopup
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

internal data class CategoryOption(
    val category: DeviceCategory?,
    @StringRes val labelRes: Int
)

internal val homeCategoryOptions = listOf(
    CategoryOption(null, R.string.screen_category_all),
    CategoryOption(DeviceCategory.TV, DeviceCategory.TV.homeLabelRes),
    CategoryOption(DeviceCategory.AC, DeviceCategory.AC.homeLabelRes),
    CategoryOption(DeviceCategory.FAN, DeviceCategory.FAN.homeLabelRes),
    CategoryOption(DeviceCategory.PROJECTOR, DeviceCategory.PROJECTOR.homeLabelRes),
    CategoryOption(DeviceCategory.AUDIO, DeviceCategory.AUDIO.homeLabelRes),
    CategoryOption(DeviceCategory.CUSTOM, DeviceCategory.CUSTOM.homeLabelRes)
)

internal val remoteCategoryFilters = homeCategoryOptions.map { it.category }

private enum class HomeFilterSubmenu {
    SORT,
    CATEGORY
}

internal val HomeFloatingToolbarHeight = FloatingToolbarDefaults.ContainerSize
private val HomeFloatingToolbarElevation = 6.dp
private val HomeFloatingToolbarHorizontalPadding = 8.dp
private val HomeToolbarButtonSize = 48.dp
private val HomeToolbarItemGap = 4.dp
private val HomeWideSearchPillWidth = 188.dp

@Composable
private fun homeToolbarFilterButtonShapes() = IconButtonDefaults.toggleableShapes(
    shape = CircleShape,
    checkedShape = CircleShape
)

/**
 * Computes the home screen top bar subtitle, combining active filters and visible count
 * without `U+00B7` separators. Returns `null` when the library is truly empty.
 */
@Composable
internal fun homeTopBarSubtitle(
    trulyEmpty: Boolean,
    allCount: Int,
    filteredCount: Int,
    selectedRoom: String?,
    selectedCategory: DeviceCategory?,
    recentFirst: Boolean
): String? {
    if (trulyEmpty) return null
    val hasFilter = selectedRoom != null || selectedCategory != null
    val displayedCount = if (hasFilter) filteredCount else allCount
    val countText = stringResource(R.string.screen_remote_count, displayedCount)
    val parts = buildList {
        if (selectedRoom != null) add(selectedRoom)
        if (selectedCategory != null) add(stringResource(selectedCategory.homeLabelRes))
        if (recentFirst) add(stringResource(R.string.screen_recent))
        add(countText)
    }
    var combined = parts.first()
    for (i in 1 until parts.size) {
        combined = stringResource(R.string.home_subtitle_filtered, combined, parts[i])
    }
    return combined
}

/**
 * Standard-surface MD3 Expressive bottom floating toolbar hosting:
 * 1. An embedded concentric floating search capsule anchored to [searchBarState].
 * 2. A room single-icon button that smoothly appears only when rooms exist.
 * 3. A sort-and-category single-icon button opening an MD3E cascading menu (`MenuWithCascadingMenus`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeBottomFloatingToolbar(
    searchBarState: SearchBarState,
    searchPlaceholder: String,
    searchCapsuleColor: Color,
    onSearchClick: () -> Unit,
    rooms: List<String>,
    selectedRoom: String?,
    selectedCategory: DeviceCategory?,
    recentFirst: Boolean,
    onSelectRoom: (String?) -> Unit,
    onSelectCategory: (DeviceCategory?) -> Unit,
    onSetRecentFirst: (Boolean) -> Unit,
    onResetFilters: () -> Unit,
    maxAvailableWidth: Dp,
    wide: Boolean,
    dismissMenusSignal: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    scrollBehavior: FloatingToolbarScrollBehavior?,
    modifier: Modifier = Modifier
) {
    val motion = AppMotion.current
    val screenActive = LocalMotionActive.current
    val hasRooms = rooms.isNotEmpty()
    var showRoomsMenu by remember { mutableStateOf(false) }
    var showFilterMenu by remember { mutableStateOf(false) }
    var activeSubmenu by remember { mutableStateOf<HomeFilterSubmenu?>(null) }

    LaunchedEffect(screenActive, dismissMenusSignal) {
        if (!screenActive || dismissMenusSignal) {
            showRoomsMenu = false
            showFilterMenu = false
            activeSubmenu = null
        }
    }
    LaunchedEffect(hasRooms) {
        if (!hasRooms) {
            showRoomsMenu = false
        }
    }
    val anyMenuOpen = showRoomsMenu || showFilterMenu
    LaunchedEffect(anyMenuOpen) {
        onMenuOpenChange(anyMenuOpen)
    }

    val toolbarContainerColor = if (ExpressiveSurface.isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        ExpressiveSurface.card
    }
    val innerMaxWidth = (maxAvailableWidth - HomeFloatingToolbarHorizontalPadding * 2)
        .coerceAtLeast(HomeToolbarButtonSize * 2 + HomeToolbarItemGap)
    val visibleActionSlotsWidth = HomeToolbarButtonSize + HomeToolbarItemGap +
        if (hasRooms) (HomeToolbarButtonSize + HomeToolbarItemGap) else 0.dp
    val availableSearchWidth = (innerMaxWidth - visibleActionSlotsWidth)
        .coerceAtLeast(HomeToolbarButtonSize)
    val effectiveSearchWidth = if (wide) {
        minOf(HomeWideSearchPillWidth, availableSearchWidth)
    } else {
        availableSearchWidth
    }

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val placeholderStyle = MaterialTheme.typography.bodyLarge
    val placeholderTextWidth = remember(searchPlaceholder, placeholderStyle, density, textMeasurer) {
        textMeasurer.measure(AnnotatedString(searchPlaceholder), placeholderStyle, maxLines = 1).size.width
    }
    val minPillWidthForLabel = with(density) { placeholderTextWidth.toDp() } + 52.dp
    val showSearchLabel = effectiveSearchWidth >= minPillWidthForLabel
    val animatedSearchWidth by animateDpAsState(
        targetValue = effectiveSearchWidth,
        animationSpec = AppMotion.compactLayoutSpatialSpec(),
        label = "HomeSearchCapsuleWidth"
    )

    val collapsedFraction = scrollBehavior?.state?.let { state ->
        if (state.offsetLimit < 0f) (state.offset / state.offsetLimit).coerceIn(0f, 1f) else 0f
    } ?: 0f
    val dynamicElevation = HomeFloatingToolbarElevation * (1f - collapsedFraction)

    HorizontalFloatingToolbar(
        expanded = true,
        modifier = modifier
            .height(HomeFloatingToolbarHeight)
            .widthIn(max = maxAvailableWidth)
            .testTag("home_floating_toolbar"),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = toolbarContainerColor,
            toolbarContentColor = MaterialTheme.colorScheme.onSurface
        ),
        contentPadding = PaddingValues(horizontal = HomeFloatingToolbarHorizontalPadding),
        scrollBehavior = scrollBehavior,
        expandedShadowElevation = dynamicElevation,
        collapsedShadowElevation = dynamicElevation,
        leadingContent = {
            // Placing SearchBar in leadingContent keeps hasVisibleLeadingContent = true so
            // M3's MinimumInteractiveBalancedPaddingNode skips bogus vertical padding and keeps
            // the testTag outside parentSemantics merging.
            val searchInteraction = remember { MutableInteractionSource() }
            SearchBar(
                state = searchBarState,
                modifier = Modifier
                    .width(animatedSearchWidth)
                    .height(HomeToolbarButtonSize)
                    .graphicsLayer {
                        val lifted = searchBarState.currentValue == SearchBarValue.Expanded ||
                            searchBarState.progress > 0.01f
                        alpha = if (lifted) 0f else 1f
                    }
                    .testTag("home_search_bar"),
                shape = CircleShape,
                colors = SearchBarDefaults.colors(containerColor = searchCapsuleColor),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                inputField = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = HomeToolbarButtonSize)
                            .clip(CircleShape)
                            .clickable(
                                interactionSource = searchInteraction,
                                indication = ripple(),
                                role = Role.Button,
                                onClickLabel = searchPlaceholder,
                                onClick = onSearchClick
                            )
                            .padding(horizontal = if (showSearchLabel) 14.dp else 0.dp)
                            .testTag("home_search_collapsed_input")
                            .semantics {
                                contentDescription = searchPlaceholder
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (showSearchLabel) {
                            Arrangement.spacedBy(8.dp, Alignment.Start)
                        } else {
                            Arrangement.Center
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        if (showSearchLabel) {
                            Text(
                                text = searchPlaceholder,
                                modifier = Modifier.testTag("home_search_collapsed_placeholder"),
                                style = placeholderStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            )
        }
    ) {
        AnimatedVisibility(
            visible = hasRooms,
            enter = expandHorizontally(
                animationSpec = AppMotion.compactLayoutSpatialSpec(),
                expandFrom = Alignment.End
            ) + fadeIn(motion.fastEffectsSpec()),
            exit = shrinkHorizontally(
                animationSpec = AppMotion.compactLayoutSpatialSpec(),
                shrinkTowards = Alignment.End
            ) + fadeOut(motion.fastEffectsSpec())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(HomeToolbarItemGap))
                HomeRoomFilterButton(
                    rooms = rooms,
                    selectedRoom = selectedRoom,
                    expanded = screenActive && showRoomsMenu,
                    onExpandedChange = { open ->
                        showRoomsMenu = open
                        if (open) {
                            showFilterMenu = false
                            activeSubmenu = null
                        }
                    },
                    onSelectRoom = { room ->
                        showRoomsMenu = false
                        onSelectRoom(room)
                    }
                )
            }
        }

        Spacer(Modifier.width(HomeToolbarItemGap))

        HomeFilterCascadingMenuButton(
            selectedCategory = selectedCategory,
            recentFirst = recentFirst,
            expanded = screenActive && showFilterMenu,
            activeSubmenu = activeSubmenu,
            onExpandedChange = { open ->
                showFilterMenu = open
                if (open) {
                    showRoomsMenu = false
                } else {
                    activeSubmenu = null
                }
            },
            onActiveSubmenuChange = { activeSubmenu = it },
            onSelectCategory = { category ->
                activeSubmenu = null
                showFilterMenu = false
                onSelectCategory(category)
            },
            onSetRecentFirst = { recent ->
                activeSubmenu = null
                showFilterMenu = false
                onSetRecentFirst(recent)
            },
            onResetFilters = {
                activeSubmenu = null
                showFilterMenu = false
                onResetFilters()
            }
        )
    }
}

@Composable
internal fun HomeRoomFilterButton(
    rooms: List<String>,
    selectedRoom: String?,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelectRoom: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val effectsSpec = AppMotion.current.defaultEffectsSpec<Color>()
    val roomActive = selectedRoom != null
    val roomLabel = stringResource(R.string.screen_room)
    val allRoomsLabel = stringResource(R.string.screen_all_rooms)
    val selectedRoomLabel = selectedRoom ?: allRoomsLabel
    val roomExpansionLabel = stringResource(
        R.string.screen_room_expansion,
        selectedRoomLabel,
        stringResource(if (expanded) R.string.screen_expanded else R.string.screen_collapsed)
    )
    val containerColor by animateColorAsState(
        targetValue = if (roomActive) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = effectsSpec,
        label = "HomeRoomButtonContainer"
    )
    val contentColor by animateColorAsState(
        targetValue = if (roomActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = effectsSpec,
        label = "HomeRoomButtonContent"
    )

    Box(modifier = modifier) {
        ActionTooltip(roomLabel) {
            FilledIconToggleButton(
                checked = roomActive,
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
                    .testTag("home_room_filter_button")
                    .semantics {
                        contentDescription = roomLabel
                        stateDescription = roomExpansionLabel
                    }
            ) {
                Icon(
                    imageVector = Icons.Rounded.MeetingRoom,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        ExpressiveDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            anchorPosition = MenuAnchorPosition.Above,
            offset = DpOffset(0.dp, (-14).dp),
            selectable = true
        ) {
            val roomOptions = buildList(rooms.size + 1) {
                add(null to allRoomsLabel)
                rooms.forEach { add(it to it) }
            }
            roomOptions.forEachIndexed { index, (room, label) ->
                ExpressiveSelectableMenuItem(
                    selected = selectedRoom == room,
                    onClick = { onSelectRoom(room) },
                    text = { Text(label) },
                    index = index,
                    count = roomOptions.size
                )
            }
        }
    }
}

private val HomeFilterMenuVerticalGap = 14.dp
private val HomeFilterMenuShadowMargin = 8.dp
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
private fun HomeFilterCascadingMenuButton(
    selectedCategory: DeviceCategory?,
    recentFirst: Boolean,
    expanded: Boolean,
    activeSubmenu: HomeFilterSubmenu?,
    onExpandedChange: (Boolean) -> Unit,
    onActiveSubmenuChange: (HomeFilterSubmenu?) -> Unit,
    onSelectCategory: (DeviceCategory?) -> Unit,
    onSetRecentFirst: (Boolean) -> Unit,
    onResetFilters: () -> Unit,
    modifier: Modifier = Modifier
) {
    val effectsSpec = AppMotion.current.defaultEffectsSpec<Color>()
    val isFiltered = recentFirst || selectedCategory != null
    val filterLabel = stringResource(R.string.home_filter_and_sort)
    val sortModeLabel = stringResource(R.string.home_sort_mode)
    val applianceTypeLabel = stringResource(R.string.screen_appliance_type)
    val sortValueLabel = stringResource(if (recentFirst) R.string.screen_recent else R.string.screen_default_sort)
    val categoryValueLabel = stringResource(
        homeCategoryOptions.firstOrNull { it.category == selectedCategory }?.labelRes
            ?: R.string.screen_category_all
    )
    val stateSummary = stringResource(R.string.home_filter_state_summary, sortValueLabel, categoryValueLabel)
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
    val submenuMaxHeight = if (stackSubmenuVertically) {
        (availableVisualHeight - 180.dp).coerceAtLeast(120.dp)
    } else {
        availableVisualHeight
    }

    var latchedIsFiltered by remember { mutableStateOf(isFiltered) }
    var displayedSubmenu by remember { mutableStateOf(activeSubmenu) }
    if (expanded) {
        latchedIsFiltered = isFiltered
        displayedSubmenu = activeSubmenu
    }

    val submenuContent: @Composable (HomeFilterSubmenu) -> Unit = { submenu ->
        val scrollState = rememberScrollState()
        ExpressiveDropdownMenuGroup(
            index = 0,
            count = 1,
            modifier = Modifier.width(IntrinsicSize.Max),
            contentModifier = Modifier
                .heightIn(max = submenuMaxHeight)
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
                            text = { Text(label) },
                            index = index,
                            count = sortOptions.size
                        )
                    }
                }
                HomeFilterSubmenu.CATEGORY -> {
                    homeCategoryOptions.forEachIndexed { index, option ->
                        ExpressiveSelectableMenuItem(
                            selected = selectedCategory == option.category,
                            onClick = { onSelectCategory(option.category) },
                            text = { Text(stringResource(option.labelRes)) },
                            index = index,
                            count = homeCategoryOptions.size
                        )
                    }
                }
            }
        }
    }

    val parentMenuColumn: @Composable () -> Unit = {
        val showResetGroup = latchedIsFiltered
        val groupCount = if (showResetGroup) 2 else 1
        val targetOpenArrowAngle = if (stackSubmenuVertically) -90f else 180f
        Column(
            modifier = Modifier
                .width(IntrinsicSize.Max)
                .pointerInput(Unit) { detectTapGestures { } },
            verticalArrangement = Arrangement.spacedBy(MenuDefaults.GroupSpacing)
        ) {
            ExpressiveDropdownMenuGroup(index = 0, count = groupCount) {
                val sortInteraction = remember { MutableInteractionSource() }
                val sortHovered by sortInteraction.collectIsHoveredAsState()
                LaunchedEffect(sortHovered, expanded) {
                    if (expanded && sortHovered) {
                        onActiveSubmenuChange(HomeFilterSubmenu.SORT)
                    }
                }
                val sortSubmenuOpen = expanded && activeSubmenu == HomeFilterSubmenu.SORT
                val sortArrowRotation by animateFloatAsState(
                    targetValue = if (sortSubmenuOpen) targetOpenArrowAngle else 0f,
                    animationSpec = AppMotion.compactLayoutSpatialSpec(),
                    label = "SortSubmenuArrow"
                )
                ExpressiveSelectableMenuItem(
                    selected = sortSubmenuOpen,
                    onClick = {
                        onActiveSubmenuChange(if (sortSubmenuOpen) null else HomeFilterSubmenu.SORT)
                    },
                    text = { Text(sortModeLabel) },
                    supportingText = { Text(sortValueLabel) },
                    leadingIcon = null,
                    selectedLeadingIcon = null,
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowRight,
                            contentDescription = null,
                            modifier = Modifier
                                .size(MenuDefaults.TrailingIconSize)
                                .graphicsLayer { rotationZ = sortArrowRotation }
                        )
                    },
                    index = 0,
                    count = 2,
                    interactionSource = sortInteraction,
                    modifier = Modifier.testTag("home_filter_parent_sort")
                )

                val categoryInteraction = remember { MutableInteractionSource() }
                val categoryHovered by categoryInteraction.collectIsHoveredAsState()
                LaunchedEffect(categoryHovered, expanded) {
                    if (expanded && categoryHovered) {
                        onActiveSubmenuChange(HomeFilterSubmenu.CATEGORY)
                    }
                }
                val categorySubmenuOpen = expanded && activeSubmenu == HomeFilterSubmenu.CATEGORY
                val categoryArrowRotation by animateFloatAsState(
                    targetValue = if (categorySubmenuOpen) targetOpenArrowAngle else 0f,
                    animationSpec = AppMotion.compactLayoutSpatialSpec(),
                    label = "CategorySubmenuArrow"
                )
                ExpressiveSelectableMenuItem(
                    selected = categorySubmenuOpen,
                    onClick = {
                        onActiveSubmenuChange(if (categorySubmenuOpen) null else HomeFilterSubmenu.CATEGORY)
                    },
                    text = { Text(applianceTypeLabel) },
                    supportingText = { Text(categoryValueLabel) },
                    leadingIcon = null,
                    selectedLeadingIcon = null,
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowRight,
                            contentDescription = null,
                            modifier = Modifier
                                .size(MenuDefaults.TrailingIconSize)
                                .graphicsLayer { rotationZ = categoryArrowRotation }
                        )
                    },
                    index = 1,
                    count = 2,
                    interactionSource = categoryInteraction,
                    modifier = Modifier.testTag("home_filter_parent_category")
                )
            }

            if (showResetGroup) {
                ExpressiveDropdownMenuGroup(index = 1, count = 2) {
                    ExpressiveMenuItem(
                        onClick = onResetFilters,
                        text = { Text(stringResource(R.string.screen_reset_filters)) },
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
                            submenuAnimatedHost(Modifier)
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
