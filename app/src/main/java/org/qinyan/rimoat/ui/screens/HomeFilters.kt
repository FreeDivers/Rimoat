@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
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
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.motion.StateSwap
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
                shapes = IconButtonDefaults.toggleableShapes(),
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
    val stackSubmenuVertically = configuration.screenWidthDp.dp < 350.dp || density.fontScale >= 1.6f
    val submenuMaxHeight = (configuration.screenHeightDp.dp - 136.dp).coerceAtLeast(160.dp)
    var latchedIsFiltered by remember { mutableStateOf(isFiltered) }
    var lastSubmenu by remember { mutableStateOf(activeSubmenu) }
    if (expanded) {
        latchedIsFiltered = isFiltered
        if (activeSubmenu != null) {
            lastSubmenu = activeSubmenu
        }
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
                        val icon = option.category?.let(::getCategoryIcon) ?: Icons.Rounded.Apps
                        ExpressiveSelectableMenuItem(
                            selected = selectedCategory == option.category,
                            onClick = { onSelectCategory(option.category) },
                            text = { Text(stringResource(option.labelRes)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(MenuDefaults.LeadingIconSize)
                                )
                            },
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
            modifier = Modifier.width(IntrinsicSize.Max),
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
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                            contentDescription = null,
                            modifier = Modifier.size(MenuDefaults.LeadingIconSize)
                        )
                    },
                    selectedLeadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                            contentDescription = null,
                            modifier = Modifier.size(MenuDefaults.LeadingIconSize)
                        )
                    },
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
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Category,
                            contentDescription = null,
                            modifier = Modifier.size(MenuDefaults.LeadingIconSize)
                        )
                    },
                    selectedLeadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Category,
                            contentDescription = null,
                            modifier = Modifier.size(MenuDefaults.LeadingIconSize)
                        )
                    },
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
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = null,
                                modifier = Modifier.size(MenuDefaults.LeadingIconSize)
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

    Box(modifier = modifier) {
        ActionTooltip(filterLabel) {
            FilledIconToggleButton(
                checked = isFiltered,
                onCheckedChange = { onExpandedChange(!expanded) },
                shapes = IconButtonDefaults.toggleableShapes(),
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
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // Render parent menu and cascading submenu inside a single bottom-anchored popup so
        // the submenu stays aligned right beside the parent menu in the thumb zone across all APIs.
        ExpressiveDropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            anchorPosition = MenuAnchorPosition.Above,
            offset = DpOffset(0.dp, (-14).dp)
        ) {
            if (stackSubmenuVertically) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ExpandSection(
                        visible = expanded && activeSubmenu != null,
                        compact = true,
                        expandFrom = Alignment.Bottom
                    ) {
                        lastSubmenu?.let { target ->
                            StateSwap(
                                target = target,
                                compact = true,
                                contentAlignment = Alignment.BottomEnd
                            ) { submenuContent(it) }
                        }
                    }
                    parentMenuColumn()
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    AnimatedVisibility(
                        visible = expanded && activeSubmenu != null,
                        enter = expandHorizontally(
                            animationSpec = AppMotion.menuEnterSpatialSpec(),
                            expandFrom = Alignment.End
                        ) + fadeIn(motion.fastEffectsSpec()),
                        exit = shrinkHorizontally(
                            animationSpec = AppMotion.compactLayoutSpatialSpec(),
                            shrinkTowards = Alignment.End
                        ) + fadeOut(motion.fastEffectsSpec())
                    ) {
                        lastSubmenu?.let { target ->
                            StateSwap(
                                target = target,
                                compact = true,
                                contentAlignment = Alignment.BottomEnd
                            ) { submenuContent(it) }
                        }
                    }
                    parentMenuColumn()
                }
            }
        }
    }
}
