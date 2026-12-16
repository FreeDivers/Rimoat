@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.theme.ExpressiveSurface

@androidx.annotation.VisibleForTesting
data class CollapsedSearchMetrics(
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

@androidx.annotation.VisibleForTesting
sealed interface HomeApplianceFilterOption {
    data object All : HomeApplianceFilterOption
    data class BroadCategory(val category: DeviceCategory) : HomeApplianceFilterOption
    data class SpecificType(val applianceType: ApplianceType) : HomeApplianceFilterOption
}

@androidx.annotation.VisibleForTesting
fun buildHomeApplianceFilterOptions(
    specificApplianceTypesByCategory: Map<DeviceCategory, List<ApplianceType>>,
    selectedApplianceType: ApplianceType? = null
): List<HomeApplianceFilterOption> = buildList {
    add(HomeApplianceFilterOption.All)
    homeCategoryOptions.forEach { option ->
        val category = option.category ?: return@forEach
        add(HomeApplianceFilterOption.BroadCategory(category))
        val subtypes = buildList {
            specificApplianceTypesByCategory[category].orEmpty()
                .filter { it.isSpecificSubtype && it.category == category }
                .forEach(::add)
            if (selectedApplianceType != null &&
                selectedApplianceType.isSpecificSubtype &&
                selectedApplianceType.category == category &&
                selectedApplianceType !in this
            ) {
                add(selectedApplianceType)
            }
        }.distinct().sortedBy { it.ordinal }
        subtypes.forEach { subtype ->
            add(HomeApplianceFilterOption.SpecificType(subtype))
        }
    }
}

internal val HomeFloatingToolbarHeight = FloatingToolbarDefaults.ContainerSize
private val HomeCollapsedToolbarHeight = 44.dp
private val HomeFloatingToolbarElevation = 6.dp
private val HomeFloatingToolbarHorizontalPadding = 8.dp
internal val HomeToolbarButtonSize = 48.dp
private val HomeToolbarItemGap = 4.dp
private val HomeWideSearchPillWidth = 188.dp

@Composable
internal fun homeToolbarFilterButtonShapes() = IconButtonDefaults.toggleableShapes(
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
    recentFirst: Boolean,
    selectedApplianceType: ApplianceType? = null
): String? {
    if (trulyEmpty) return null
    val hasFilter = selectedRoom != null || selectedCategory != null || selectedApplianceType != null
    val displayedCount = if (hasFilter) filteredCount else allCount
    val countText = stringResource(R.string.screen_remote_count, displayedCount)
    val parts = buildList {
        if (selectedRoom != null) add(selectedRoom)
        when {
            selectedApplianceType != null -> add(selectedApplianceType.label())
            selectedCategory != null -> add(stringResource(selectedCategory.homeLabelRes))
        }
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
@androidx.annotation.VisibleForTesting
fun HomeBottomFloatingToolbar(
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
    selectedApplianceType: ApplianceType? = null,
    specificApplianceTypesByCategory: Map<DeviceCategory, List<ApplianceType>> = emptyMap(),
    onSelectApplianceType: (ApplianceType?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val screenActive = isLifecycleResumed()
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
                                    },
                                    selectedApplianceType = selectedApplianceType,
                                    specificApplianceTypesByCategory = specificApplianceTypesByCategory,
                                    onSelectApplianceType = { applianceType ->
                                        activeSubmenu = null
                                        showFilterMenu = false
                                        onSelectApplianceType(applianceType)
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
