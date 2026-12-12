@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SearchBar
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarState
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.components.ActionTooltip
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuGroup
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenuPopup
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

internal data class CollapsedSearchMetrics(
    val boundsInWindow: IntRect,
    val iconCenterOffsetPx: Float? = null,
    val placeholderStartOffsetPx: Float? = null
)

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
    ROOM,
    CATEGORY
}

internal val HomeFloatingToolbarHeight = FloatingToolbarDefaults.ContainerSize
private val HomeCollapsedToolbarHeight = 44.dp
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
 * 2. A sort-and-filter single-icon button opening an MD3E cascading menu (`MenuWithCascadingMenus`),
 *    which exposes sort, room (when rooms exist), and appliance type submenus.
 *
 * When [expanded] transitions to `false`, the toolbar smoothly collapses horizontally toward the
 * trailing FAB slot (by [collapseTuckDistance]) while tapering vertically inside the FAB silhouette.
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
    expanded: Boolean = true,
    fabEndReserve: Dp = 0.dp,
    collapseTuckDistance: Dp = 0.dp,
    isSearchDialogVisibleOnScreen: () -> Boolean = { true },
    isSearchDialogHoldingForIme: () -> Boolean = { false },
    onSearchBoundsChanged: (IntRect) -> Unit = {},
    onSearchMetricsChanged: (CollapsedSearchMetrics) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenActive = LocalMotionActive.current
    val hasRooms = rooms.isNotEmpty()
    var showFilterMenu by remember { mutableStateOf(false) }
    var activeSubmenu by remember { mutableStateOf<HomeFilterSubmenu?>(null) }

    LaunchedEffect(screenActive, dismissMenusSignal, expanded) {
        if (!screenActive || dismissMenusSignal || !expanded) {
            showFilterMenu = false
            activeSubmenu = null
        }
    }
    LaunchedEffect(hasRooms) {
        if (!hasRooms && activeSubmenu == HomeFilterSubmenu.ROOM) {
            activeSubmenu = null
        }
    }
    LaunchedEffect(showFilterMenu) {
        onMenuOpenChange(showFilterMenu)
    }

    val toolbarContainerColor = if (ExpressiveSurface.isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        ExpressiveSurface.card
    }
    val toolbarColors = FloatingToolbarDefaults.standardFloatingToolbarColors(
        toolbarContainerColor = toolbarContainerColor,
        toolbarContentColor = MaterialTheme.colorScheme.onSurface
    )
    val toolbarShape = FloatingToolbarDefaults.ContainerShape
    val innerMaxWidth = (maxAvailableWidth - HomeFloatingToolbarHorizontalPadding * 2)
        .coerceAtLeast(HomeToolbarButtonSize * 2 + HomeToolbarItemGap)
    val visibleActionSlotsWidth = HomeToolbarButtonSize + HomeToolbarItemGap
    val availableSearchWidth = (innerMaxWidth - visibleActionSlotsWidth)
        .coerceAtLeast(HomeToolbarButtonSize)
    val effectiveSearchWidth = if (wide) {
        minOf(HomeWideSearchPillWidth, availableSearchWidth)
    } else {
        availableSearchWidth
    }
    val fullToolbarWidth = HomeFloatingToolbarHorizontalPadding * 2 +
        effectiveSearchWidth +
        HomeToolbarItemGap +
        HomeToolbarButtonSize

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val placeholderStyle = MaterialTheme.typography.bodyLarge
    val placeholderTextWidth = remember(searchPlaceholder, placeholderStyle, density, textMeasurer) {
        textMeasurer.measure(AnnotatedString(searchPlaceholder), placeholderStyle, maxLines = 1).size.width
    }
    val minPillWidthForLabel = with(density) { placeholderTextWidth.toDp() } + 52.dp
    val showSearchLabel = effectiveSearchWidth >= minPillWidthForLabel

    val motion = AppMotion.current
    val expandTransition = updateTransition(targetState = expanded, label = "HomeFloatingToolbarExpand")
    val expandProgress by expandTransition.animateFloat(
        transitionSpec = {
            if (targetState) {
                motion.defaultSpatialSpec()
            } else {
                AppMotion.layoutSpatialSpec()
            }
        },
        label = "HomeFloatingToolbarExpandProgress"
    ) { isExpanded -> if (isExpanded) 1f else 0f }

    val toolbarInteractive = expanded && expandProgress >= 0.85f
    val fullWidthPx = with(density) { fullToolbarWidth.roundToPx() }
    val fullHeightPx = with(density) { HomeFloatingToolbarHeight.roundToPx() }
    val collapsedHeightPx = with(density) { HomeCollapsedToolbarHeight.roundToPx() }
    val fabEndReservePx = with(density) { fabEndReserve.roundToPx() }
    val tuckShiftPx = with(density) { collapseTuckDistance.toPx() }

    Layout(
        modifier = modifier,
        content = {
            Box(
                modifier = Modifier
                    .testTag("home_floating_toolbar")
                    .graphicsLayer {
                        val elevationFraction = ((expandProgress - 0.12f) / 0.88f).coerceIn(0f, 1f)
                        shadowElevation = (HomeFloatingToolbarElevation * elevationFraction).toPx()
                        shape = toolbarShape
                        clip = true
                        alpha = (expandProgress / 0.10f).coerceIn(0f, 1f)
                    }
                    .background(color = toolbarColors.toolbarContainerColor, shape = toolbarShape)
            ) {
                Layout(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        .focusProperties { canFocus = toolbarInteractive },
                    content = {
                        CompositionLocalProvider(LocalContentColor provides toolbarColors.toolbarContentColor) {
                            Row(
                                modifier = Modifier
                                    .width(fullToolbarWidth)
                                    .height(HomeFloatingToolbarHeight)
                                    .padding(horizontal = HomeFloatingToolbarHorizontalPadding),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val searchInteraction = remember { MutableInteractionSource() }
                                val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                                val metricsHolder = remember {
                                    object {
                                        var barCoords: LayoutCoordinates? = null
                                        var iconCoords: LayoutCoordinates? = null
                                        var placeholderCoords: LayoutCoordinates? = null
                                        var hasLabel: Boolean = showSearchLabel
                                        var rtl: Boolean = isRtl
                                    }
                                }
                                metricsHolder.hasLabel = showSearchLabel
                                metricsHolder.rtl = isRtl
                                if (!showSearchLabel) {
                                    metricsHolder.placeholderCoords = null
                                }
                                fun emitSearchMetrics() {
                                    val bar = metricsHolder.barCoords?.takeIf { it.isAttached } ?: return
                                    val b = bar.boundsInWindow()
                                    val rect = IntRect(
                                        left = b.left.roundToInt(),
                                        top = b.top.roundToInt(),
                                        right = b.right.roundToInt(),
                                        bottom = b.bottom.roundToInt()
                                    )
                                    onSearchBoundsChanged(rect)
                                    val barW = bar.size.width.toFloat()
                                    val iconOffset = metricsHolder.iconCoords?.takeIf { it.isAttached }?.let { icon ->
                                        val pos = bar.localPositionOf(icon, Offset.Zero)
                                        val cx = pos.x + icon.size.width / 2f
                                        if (metricsHolder.rtl) barW - cx else cx
                                    }
                                    val placeholderOffset = if (metricsHolder.hasLabel) {
                                        metricsHolder.placeholderCoords?.takeIf { it.isAttached }?.let { ph ->
                                            val pos = bar.localPositionOf(ph, Offset.Zero)
                                            if (metricsHolder.rtl) barW - (pos.x + ph.size.width) else pos.x
                                        }
                                    } else {
                                        null
                                    }
                                    onSearchMetricsChanged(
                                        CollapsedSearchMetrics(
                                            boundsInWindow = rect,
                                            iconCenterOffsetPx = iconOffset,
                                            placeholderStartOffsetPx = placeholderOffset
                                        )
                                    )
                                }
                                SearchBar(
                                    state = searchBarState,
                                    modifier = Modifier
                                        .width(effectiveSearchWidth)
                                        .height(HomeToolbarButtonSize)
                                        .onGloballyPositioned { coords ->
                                            metricsHolder.barCoords = coords
                                            emitSearchMetrics()
                                        }
                                        .graphicsLayer {
                                            val lifted = searchBarState.currentValue == SearchBarValue.Expanded &&
                                                isSearchDialogVisibleOnScreen() &&
                                                !isSearchDialogHoldingForIme()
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
                                                    enabled = toolbarInteractive,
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
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .onGloballyPositioned { coords ->
                                                        metricsHolder.iconCoords = coords
                                                        emitSearchMetrics()
                                                    }
                                            )
                                            if (showSearchLabel) {
                                                Text(
                                                    text = searchPlaceholder,
                                                    modifier = Modifier
                                                        .onGloballyPositioned { coords ->
                                                            metricsHolder.placeholderCoords = coords
                                                            emitSearchMetrics()
                                                        }
                                                        .testTag("home_search_collapsed_placeholder"),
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

                                Spacer(Modifier.width(HomeToolbarItemGap))

                                HomeFilterCascadingMenuButton(
                                    rooms = rooms,
                                    selectedRoom = selectedRoom,
                                    selectedCategory = selectedCategory,
                                    recentFirst = recentFirst,
                                    expanded = screenActive && toolbarInteractive && showFilterMenu,
                                    activeSubmenu = activeSubmenu,
                                    onExpandedChange = { open ->
                                        if (!open || toolbarInteractive) {
                                            showFilterMenu = open
                                            if (!open) {
                                                activeSubmenu = null
                                            }
                                        }
                                    },
                                    onActiveSubmenuChange = { activeSubmenu = it },
                                    onSelectRoom = { room ->
                                        activeSubmenu = null
                                        showFilterMenu = false
                                        onSelectRoom(room)
                                    },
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
                    }
                ) { innerMeasurables, innerConstraints ->
                    val contentPlaceable = innerMeasurables[0].measure(
                        Constraints.fixed(fullWidthPx, fullHeightPx)
                    )
                    layout(innerConstraints.maxWidth, innerConstraints.maxHeight) {
                        if (innerConstraints.maxWidth > 0 && innerConstraints.maxHeight > 0) {
                            val contentX = ((innerConstraints.maxWidth - fullWidthPx).coerceAtLeast(0)) / 2
                            val contentY = (innerConstraints.maxHeight - fullHeightPx) / 2
                            contentPlaceable.placeRelativeWithLayer(x = contentX, y = contentY) {
                                alpha = ((expandProgress - 0.18f) / 0.42f).coerceIn(0f, 1f)
                            }
                        }
                    }
                }
            }
        }
    ) { measurables, constraints ->
        val rawProgress = expandProgress
        val pillWidthPx = (fullWidthPx * rawProgress).roundToInt().coerceAtLeast(0)
        val pillHeightPx = lerp(collapsedHeightPx.toFloat(), fullHeightPx.toFloat(), rawProgress)
            .roundToInt()
            .coerceAtLeast(0)
        val pillPlaceable = measurables[0].measure(
            Constraints.fixed(pillWidthPx, pillHeightPx)
        )
        val outerWidthPx = (fullWidthPx + fabEndReservePx).coerceAtMost(constraints.maxWidth)
        val pillRightPx = (fullWidthPx + (1f - rawProgress) * tuckShiftPx).roundToInt()
        val pillLeftPx = pillRightPx - pillWidthPx
        val pillTopPx = (fullHeightPx - pillHeightPx) / 2
        layout(outerWidthPx, fullHeightPx) {
            pillPlaceable.placeRelative(x = pillLeftPx, y = pillTopPx)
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
        text = { Text(label) },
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
private fun HomeFilterCascadingMenuButton(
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
    modifier: Modifier = Modifier
) {
    val effectsSpec = AppMotion.current.defaultEffectsSpec<Color>()
    val hasRooms = rooms.isNotEmpty()
    val isFiltered = recentFirst || selectedCategory != null || selectedRoom != null
    val filterLabel = stringResource(R.string.home_filter_and_sort)
    val sortModeLabel = stringResource(R.string.home_sort_mode)
    val roomLabel = stringResource(R.string.screen_room)
    val allRoomsLabel = stringResource(R.string.screen_all_rooms)
    val applianceTypeLabel = stringResource(R.string.screen_appliance_type)
    val sortValueLabel = stringResource(if (recentFirst) R.string.screen_recent else R.string.screen_default_sort)
    val roomValueLabel = selectedRoom ?: allRoomsLabel
    val categoryValueLabel = stringResource(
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

    var latchedIsFiltered by remember { mutableStateOf(isFiltered) }
    var latchedHasRooms by remember { mutableStateOf(hasRooms) }
    var displayedSubmenu by remember { mutableStateOf(activeSubmenu) }
    if (expanded) {
        latchedIsFiltered = isFiltered
        latchedHasRooms = hasRooms
        displayedSubmenu = activeSubmenu
    }

    val submenuContent: @Composable (HomeFilterSubmenu) -> Unit = { submenu ->
        val scrollState = rememberScrollState()
        ExpressiveDropdownMenuGroup(
            index = 0,
            count = 1,
            modifier = Modifier.width(IntrinsicSize.Max),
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
                            text = { Text(label) },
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
