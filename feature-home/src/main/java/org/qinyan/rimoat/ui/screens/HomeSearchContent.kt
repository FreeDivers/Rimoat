@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import kotlin.math.abs
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.components.CategoryIconBadge
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveEmptyState
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.components.scrollEdgeFade
import org.qinyan.rimoat.ui.learning.label
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.HomeSearchFilter
import org.qinyan.rimoat.ui.viewmodel.RoomSearchResult

private sealed interface HomeSearchPage {
    data object Results : HomeSearchPage
    data class Room(val name: String) : HomeSearchPage
}

@Composable
internal fun HomeSearchBody(
    searchQuery: String,
    trulyEmpty: Boolean,
    selectedFilters: Set<HomeSearchFilter>,
    activeSearchRoom: String?,
    remoteResults: List<RemoteProfile>,
    roomResults: List<RoomSearchResult>,
    brandResults: List<IrBrand>,
    activeRoomRemotes: List<RemoteProfile>,
    catalogBrands: Map<Int, IrBrand>,
    onToggleFilter: (HomeSearchFilter) -> Unit,
    onResetSearch: () -> Unit,
    onRemoteClick: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDeleteRemote: (String) -> Unit,
    onEditRemoteName: (String) -> Unit,
    onEditRemoteRoom: (String) -> Unit,
    onEditRemoteBrand: (String) -> Unit,
    onEditRemoteApplianceType: (String) -> Unit = {},
    onExportRemote: (RemoteProfile) -> Unit,
    onRoomClick: (String) -> Unit,
    onCloseRoom: () -> Unit,
    onManageRoomsClick: () -> Unit,
    onBrandClick: (IrBrand) -> Unit,
    onLearnBrandClick: (IrBrand) -> Unit = {},
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    topInsetPadding: PaddingValues = PaddingValues(),
    showFilterChips: Boolean = true,
    onScrollDismissKeyboard: () -> Unit = {},
    learningHardwareReady: Boolean = true,
    disabledLearningFeedback: HomeDisabledLearningFeedback? = null,
    snackbarHostState: SnackbarHostState? = null,
    modelResults: List<IrRemoteModel> = emptyList(),
    onCatalogModelClick: (IrRemoteModel) -> Unit = {}
) {
    val targetPage: HomeSearchPage = if (activeSearchRoom != null) {
        HomeSearchPage.Room(activeSearchRoom)
    } else {
        HomeSearchPage.Results
    }
    MotionContent(
        targetState = targetPage,
        contentKey = { page ->
            when (page) {
                HomeSearchPage.Results -> "results"
                is HomeSearchPage.Room -> "room:${page.name}"
            }
        },
        isBack = { from, to -> from is HomeSearchPage.Room && to == HomeSearchPage.Results },
        backTarget = if (targetPage is HomeSearchPage.Room) HomeSearchPage.Results else null,
        onBack = onCloseRoom,
        retain = { it == HomeSearchPage.Results },
        discardSavedStateOnExit = { it is HomeSearchPage.Room },
        opaqueWhenSettled = false
    ) { page ->
        when (page) {
            is HomeSearchPage.Room -> {
                HomeSearchRoomSubView(
                    roomName = page.name,
                    isCurrentRoom = activeSearchRoom == page.name,
                    remotes = activeRoomRemotes,
                    catalogBrands = catalogBrands,
                    onBack = onCloseRoom,
                    onManageRoomsClick = onManageRoomsClick,
                    onRemoteClick = onRemoteClick,
                    onToggleFavorite = onToggleFavorite,
                    onDeleteRemote = onDeleteRemote,
                    onEditRemoteName = onEditRemoteName,
                    onEditRemoteRoom = onEditRemoteRoom,
                    onEditRemoteBrand = onEditRemoteBrand,
                    onEditRemoteApplianceType = onEditRemoteApplianceType,
                    onExportRemote = onExportRemote,
                    topInsetPadding = topInsetPadding,
                    onScrollDismissKeyboard = onScrollDismissKeyboard
                )
            }
            HomeSearchPage.Results -> {
                HomeSearchResultsPage(
                    searchQuery = searchQuery,
                    trulyEmpty = trulyEmpty,
                    selectedFilters = selectedFilters,
                    remoteResults = remoteResults,
                    roomResults = roomResults,
                    brandResults = brandResults,
                    catalogBrands = catalogBrands,
                    onToggleFilter = onToggleFilter,
                    onResetSearch = onResetSearch,
                    onRemoteClick = onRemoteClick,
                    onToggleFavorite = onToggleFavorite,
                    onDeleteRemote = onDeleteRemote,
                    onEditRemoteName = onEditRemoteName,
                    onEditRemoteRoom = onEditRemoteRoom,
                    onEditRemoteBrand = onEditRemoteBrand,
                    onEditRemoteApplianceType = onEditRemoteApplianceType,
                    onExportRemote = onExportRemote,
                    onRoomClick = onRoomClick,
                    onManageRoomsClick = onManageRoomsClick,
                    onBrandClick = onBrandClick,
                    onLearnBrandClick = onLearnBrandClick,
                    onMatchRemote = onMatchRemote,
                    onLearnRemote = onLearnRemote,
                    topInsetPadding = topInsetPadding,
                    showFilterChips = showFilterChips,
                    onScrollDismissKeyboard = onScrollDismissKeyboard,
                    learningHardwareReady = learningHardwareReady,
                    disabledLearningFeedback = disabledLearningFeedback,
                    snackbarHostState = snackbarHostState,
                    modelResults = modelResults,
                    onCatalogModelClick = onCatalogModelClick
                )
            }
        }
    }
}

@Composable
private fun HomeSearchResultsPage(
    searchQuery: String,
    trulyEmpty: Boolean,
    selectedFilters: Set<HomeSearchFilter>,
    remoteResults: List<RemoteProfile>,
    roomResults: List<RoomSearchResult>,
    brandResults: List<IrBrand>,
    catalogBrands: Map<Int, IrBrand>,
    onToggleFilter: (HomeSearchFilter) -> Unit,
    onResetSearch: () -> Unit,
    onRemoteClick: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDeleteRemote: (String) -> Unit,
    onEditRemoteName: (String) -> Unit,
    onEditRemoteRoom: (String) -> Unit,
    onEditRemoteBrand: (String) -> Unit,
    onEditRemoteApplianceType: (String) -> Unit,
    onExportRemote: (RemoteProfile) -> Unit,
    onRoomClick: (String) -> Unit,
    onManageRoomsClick: () -> Unit,
    onBrandClick: (IrBrand) -> Unit,
    onLearnBrandClick: (IrBrand) -> Unit,
    onMatchRemote: () -> Unit,
    onLearnRemote: () -> Unit,
    topInsetPadding: PaddingValues,
    showFilterChips: Boolean,
    onScrollDismissKeyboard: () -> Unit,
    learningHardwareReady: Boolean = true,
    disabledLearningFeedback: HomeDisabledLearningFeedback? = null,
    snackbarHostState: SnackbarHostState? = null,
    modelResults: List<IrRemoteModel> = emptyList(),
    onCatalogModelClick: (IrRemoteModel) -> Unit = {}
) {
    val motion = AppMotion.current
    val dismissKeyboardOnScroll = rememberDismissKeyboardOnScroll(onScrollDismissKeyboard)
    val layoutDirection = LocalLayoutDirection.current
    val startInset = topInsetPadding.calculateStartPadding(layoutDirection)
    val endInset = topInsetPadding.calculateEndPadding(layoutDirection)
    val topInset = topInsetPadding.calculateTopPadding()
    val hasQuery = searchQuery.isNotBlank()
    val hasFilters = selectedFilters.isNotEmpty()
    val hasAnyResults = remoteResults.isNotEmpty() ||
        roomResults.isNotEmpty() ||
        modelResults.isNotEmpty() ||
        brandResults.isNotEmpty()
    val showSectionHeaders = hasQuery || hasFilters

    Column(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (!hasAnyResults) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = startInset,
                            top = topInset,
                            end = endInset
                        )
                ) {
                    if (!hasQuery && selectedFilters == setOf(HomeSearchFilter.ROOMS)) {
                        HomeSearchEmptyRoomsState(onManageRoomsClick = onManageRoomsClick)
                    } else {
                        val showEmptyAsSearch = !trulyEmpty || hasQuery || hasFilters
                        EmptyStateView(
                            isSearch = showEmptyAsSearch,
                            hasSearchQuery = hasQuery,
                            showAddAction = true,
                            actionsEnabled = true,
                            learningHardwareReady = learningHardwareReady,
                            onDisabledLearnTap = disabledLearningFeedback?.let { feedback ->
                                { feedback.onDisabledTap() }
                            },
                            onShowDisabledLearnReason = disabledLearningFeedback?.let { feedback ->
                                { feedback.onShowReasonNow() }
                            },
                            onResetSearch = onResetSearch,
                            onMatchRemote = onMatchRemote,
                            onLearnRemote = onLearnRemote
                        )
                    }
                }
            } else {
                val listState = rememberLazyListState()
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(dismissKeyboardOnScroll)
                        .lazyListBottomEdgeFade(listState, fadeColor = ExpressiveSurface.canvas)
                        .testTag("home_search_results"),
                    contentPadding = PaddingValues(
                        start = 16.dp + startInset,
                        end = 16.dp + endInset,
                        top = 12.dp + topInset,
                        bottom = 12.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    if (remoteResults.isNotEmpty()) {
                        if (showSectionHeaders) {
                            item(key = "header_remotes") {
                                SectionHeader(
                                    text = stringResource(R.string.search_filter_remotes),
                                    modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp)
                                )
                            }
                        }
                        itemsIndexed(remoteResults, key = { _, item -> item.id }) { index, remote ->
                            RemoteCard(
                                remote = remote,
                                onClick = { onRemoteClick(remote.id) },
                                onToggleFavorite = { onToggleFavorite(remote.id) },
                                onDelete = { onDeleteRemote(remote.id) },
                                onEditName = { onEditRemoteName(remote.id) },
                                onEditRoom = { onEditRemoteRoom(remote.id) },
                                onEditBrand = { onEditRemoteBrand(remote.id) },
                                onEditApplianceType = { onEditRemoteApplianceType(remote.id) },
                                onExport = { onExportRemote(remote) },
                                index = index,
                                count = remoteResults.size,
                                catalogBrand = catalogBrands[remote.brandIdx],
                                modifier = Modifier.animateItem(
                                    fadeInSpec = motion.defaultEffectsSpec(),
                                    placementSpec = motion.defaultSpatialSpec(),
                                    fadeOutSpec = motion.fastEffectsSpec()
                                )
                            )
                        }
                    }

                    if (roomResults.isNotEmpty()) {
                        item(key = "header_rooms") {
                            SectionHeader(
                                text = stringResource(R.string.search_filter_rooms),
                                modifier = Modifier.padding(
                                    start = 4.dp,
                                    top = if (remoteResults.isNotEmpty()) 16.dp else 4.dp,
                                    bottom = 6.dp
                                )
                            )
                        }
                        itemsIndexed(roomResults, key = { _, room -> "room:${room.name}" }) { index, room ->
                            HomeSearchRoomRow(
                                room = room,
                                index = index,
                                count = roomResults.size,
                                onClick = { onRoomClick(room.name) },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = motion.defaultEffectsSpec(),
                                    placementSpec = motion.defaultSpatialSpec(),
                                    fadeOutSpec = motion.fastEffectsSpec()
                                )
                            )
                        }
                    }

                    if (modelResults.isNotEmpty()) {
                        item(key = "header_catalog_models") {
                            SectionHeader(
                                text = stringResource(R.string.search_section_catalog_models),
                                modifier = Modifier.padding(
                                    start = 4.dp,
                                    top = if (remoteResults.isNotEmpty() || roomResults.isNotEmpty()) 16.dp else 4.dp,
                                    bottom = 6.dp
                                )
                            )
                        }
                        itemsIndexed(modelResults, key = { _, model -> "model:${model.remoteId}" }) { index, model ->
                            HomeSearchCatalogModelRow(
                                model = model,
                                index = index,
                                count = modelResults.size,
                                onClick = { onCatalogModelClick(model) },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = motion.defaultEffectsSpec(),
                                    placementSpec = motion.defaultSpatialSpec(),
                                    fadeOutSpec = motion.fastEffectsSpec()
                                )
                            )
                        }
                    }

                    if (brandResults.isNotEmpty()) {
                        item(key = "header_brands") {
                            SectionHeader(
                                text = stringResource(
                                    if (!hasQuery) R.string.screen_popular_brands else R.string.search_filter_brands
                                ),
                                modifier = Modifier.padding(
                                    start = 4.dp,
                                    top = if (remoteResults.isNotEmpty() || roomResults.isNotEmpty() || modelResults.isNotEmpty()) 16.dp else 4.dp,
                                    bottom = 6.dp
                                )
                            )
                        }
                        itemsIndexed(brandResults, key = { _, brand -> "brand:${brand.brandIdx}" }) { index, brand ->
                            HomeSearchBrandRow(
                                brand = brand,
                                index = index,
                                count = brandResults.size,
                                onClick = { onBrandClick(brand) },
                                onLearnClick = { onLearnBrandClick(brand) },
                                learningHardwareReady = learningHardwareReady,
                                disabledLearningFeedback = disabledLearningFeedback,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = motion.defaultEffectsSpec(),
                                    placementSpec = motion.defaultSpatialSpec(),
                                    fadeOutSpec = motion.fastEffectsSpec()
                                )
                            )
                        }
                    }
                }
            }
            if (snackbarHostState != null) {
                AppSnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = startInset, end = endInset)
                        .testTag("home_search_snackbar_host")
                )
            }
        }

        if (showFilterChips) {
            HomeSearchFilterChipsRow(
                selectedFilters = selectedFilters,
                onToggleFilter = onToggleFilter,
                horizontalInsetPadding = PaddingValues(start = startInset, end = endInset)
            )
        }
    }
}

@Composable
internal fun HomeSearchFilterChipsRow(
    selectedFilters: Set<HomeSearchFilter>,
    onToggleFilter: (HomeSearchFilter) -> Unit,
    horizontalInsetPadding: PaddingValues = PaddingValues(),
    inline: Boolean = false
) {
    val scroll = rememberScrollState()
    val layoutDirection = LocalLayoutDirection.current
    val startInset = horizontalInsetPadding.calculateStartPadding(layoutDirection)
    val endInset = horizontalInsetPadding.calculateEndPadding(layoutDirection)
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = ExpressiveSurface.card,
        labelColor = MaterialTheme.colorScheme.onSurface,
        iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
        selectedContainerColor = ExpressiveSurface.selectedCard,
        selectedLabelColor = ExpressiveSurface.onSelectedCard,
        selectedLeadingIconColor = ExpressiveSurface.onSelectedCard
    )
    Row(
        modifier = Modifier
            .then(if (inline) Modifier else Modifier.fillMaxWidth())
            .scrollEdgeFade(scroll, fadeColor = ExpressiveSurface.canvas)
            .horizontalScroll(scroll)
            .then(
                if (inline) {
                    Modifier
                } else {
                    Modifier.padding(
                        start = 16.dp + startInset,
                        end = 16.dp + endInset,
                        top = 4.dp,
                        bottom = 4.dp
                    )
                }
            )
            .testTag("home_search_filter_chips"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val items = listOf(
            Triple(HomeSearchFilter.REMOTES, R.string.search_filter_remotes, "home_search_chip_remotes"),
            Triple(HomeSearchFilter.ROOMS, R.string.search_filter_rooms, "home_search_chip_rooms"),
            Triple(HomeSearchFilter.BRANDS, R.string.search_filter_brands, "home_search_chip_brands")
        )
        items.forEach { (filter, labelRes, tag) ->
            val selected = filter in selectedFilters
            FilterChip(
                selected = selected,
                onClick = { onToggleFilter(filter) },
                label = { Text(stringResource(labelRes), maxLines = 1) },
                leadingIcon = if (selected) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize)
                        )
                    }
                } else {
                    null
                },
                shape = CircleShape,
                border = null,
                colors = chipColors,
                modifier = Modifier.testTag(tag)
            )
        }
    }
}

@Composable
private fun HomeSearchRoomRow(
    room: RoomSearchResult,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val subtitle = if (room.remoteCount == 0) {
        stringResource(R.string.search_room_empty_short)
    } else {
        pluralStringResource(R.plurals.search_room_remote_count, room.remoteCount, room.remoteCount)
    }
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        onClick = onClick,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIconBadge(
                icon = Icons.Rounded.MeetingRoom,
                size = 40.dp
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = room.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HomeSearchCatalogModelRow(
    model: IrRemoteModel,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val applianceType = remember(model.categoryId, model.remoteId) { model.resolvedApplianceType() }
    val brandName = model.brandDisplayName(context)
    val realModel = model.realModelName ?: model.modelName
    val title = if (brandName.isNotBlank()) {
        stringResource(R.string.screen_default_remote_name, brandName, realModel)
    } else {
        realModel
    }
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_search_catalog_model_${model.remoteId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIconBadge(
                icon = getCategoryIcon(applianceType),
                size = 40.dp
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = applianceType.label(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HomeSearchBrandRow(
    brand: IrBrand,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    onLearnClick: () -> Unit,
    learningHardwareReady: Boolean = true,
    disabledLearningFeedback: HomeDisabledLearningFeedback? = null,
    modifier: Modifier = Modifier
) {
    var showActions by remember { mutableStateOf(false) }
    val reasonActionLabel = stringResource(R.string.control_show_reason)
    val defaultMenuColors = MenuDefaults.itemColors()
    val learnMenuColors = if (learningHardwareReady) {
        defaultMenuColors
    } else {
        MenuDefaults.itemColors(
            textColor = defaultMenuColors.disabledTextColor,
            leadingIconColor = defaultMenuColors.disabledLeadingIconColor,
            trailingIconColor = defaultMenuColors.disabledTrailingIconColor,
            disabledTextColor = defaultMenuColors.disabledTextColor,
            disabledLeadingIconColor = defaultMenuColors.disabledLeadingIconColor,
            disabledTrailingIconColor = defaultMenuColors.disabledTrailingIconColor
        )
    }
    val currentRipple = LocalRippleConfiguration.current
    ExpressiveSegmentedSurface(
        index = index,
        count = count,
        onClick = onClick,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrandMark(brand)
            Spacer(Modifier.width(14.dp))
            Text(
                text = brand.displayText.asString(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Box {
                ActionIconButton(
                    label = stringResource(R.string.control_more_options),
                    onClick = { showActions = true }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = null
                    )
                }
                ExpressiveDropdownMenu(
                    expanded = isLifecycleResumed() && showActions,
                    onDismissRequest = { showActions = false }
                ) {
                    ExpressiveMenuItem(
                        onClick = {
                            showActions = false
                            onClick()
                        },
                        text = { Text(stringResource(R.string.home_action_match_remote)) },
                        leadingIcon = { Icon(Icons.Rounded.SettingsRemote, contentDescription = null) },
                        index = 0,
                        count = 2
                    )
                    CompositionLocalProvider(
                        LocalRippleConfiguration provides if (learningHardwareReady) currentRipple else null
                    ) {
                        ExpressiveMenuItem(
                            onClick = {
                                if (learningHardwareReady) {
                                    showActions = false
                                    onLearnClick()
                                } else if (disabledLearningFeedback?.onDisabledTap() == true) {
                                    showActions = false
                                }
                            },
                            text = { Text(stringResource(R.string.home_action_learn_remote)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (learningHardwareReady) {
                                        Icons.Rounded.Sensors
                                    } else {
                                        Icons.Rounded.SensorsOff
                                    },
                                    contentDescription = null
                                )
                            },
                            enabled = learningHardwareReady || disabledLearningFeedback != null,
                            colors = learnMenuColors,
                            index = 1,
                            count = 2,
                            modifier = Modifier
                                .testTag("home_search_brand_learn_remote")
                                .focusProperties { canFocus = learningHardwareReady }
                                .then(
                                    if (!learningHardwareReady) {
                                        Modifier.semantics {
                                            disabled()
                                            if (disabledLearningFeedback != null) {
                                                customActions = listOf(
                                                    CustomAccessibilityAction(reasonActionLabel) {
                                                        val shown = disabledLearningFeedback.onShowReasonNow()
                                                        if (shown) showActions = false
                                                        shown
                                                    }
                                                )
                                            }
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSearchRoomSubView(
    roomName: String,
    isCurrentRoom: Boolean,
    remotes: List<RemoteProfile>,
    catalogBrands: Map<Int, IrBrand>,
    onBack: () -> Unit,
    onManageRoomsClick: () -> Unit,
    onRemoteClick: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDeleteRemote: (String) -> Unit,
    onEditRemoteName: (String) -> Unit,
    onEditRemoteRoom: (String) -> Unit,
    onEditRemoteBrand: (String) -> Unit,
    onEditRemoteApplianceType: (String) -> Unit,
    onExportRemote: (RemoteProfile) -> Unit,
    topInsetPadding: PaddingValues,
    onScrollDismissKeyboard: () -> Unit
) {
    val motion = AppMotion.current
    val dismissKeyboardOnScroll = rememberDismissKeyboardOnScroll(onScrollDismissKeyboard)
    val layoutDirection = LocalLayoutDirection.current
    val startInset = topInsetPadding.calculateStartPadding(layoutDirection)
    val endInset = topInsetPadding.calculateEndPadding(layoutDirection)
    val topInset = topInsetPadding.calculateTopPadding()
    val lastDisplayedRemotes = remember(roomName) { LatchedValue(remotes) }
    val displayedRemotes = if (isCurrentRoom) remotes else lastDisplayedRemotes.value
    SideEffect {
        if (isCurrentRoom) {
            lastDisplayedRemotes.value = remotes
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 12.dp + startInset,
                    end = 12.dp + endInset,
                    top = 8.dp + topInset,
                    bottom = 8.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ActionIconButton(
                label = stringResource(R.string.screen_back),
                modifier = Modifier.testTag("home_search_room_back"),
                onClick = onBack
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = roomName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(
                onClick = onManageRoomsClick,
                modifier = Modifier.heightIn(min = 48.dp).testTag("home_search_manage_rooms"),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.search_manage_rooms))
            }
        }

        if (displayedRemotes.isEmpty()) {
            ExpressiveEmptyState(
                message = stringResource(R.string.search_room_empty),
                icon = Icons.Rounded.MeetingRoom,
                badgeSize = 72.dp,
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        } else {
            val roomListState = rememberLazyListState()
            LazyColumn(
                state = roomListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(dismissKeyboardOnScroll)
                    .lazyListBottomEdgeFade(roomListState, fadeColor = ExpressiveSurface.canvas)
                    .testTag("home_search_room_results"),
                contentPadding = PaddingValues(
                    start = 16.dp + startInset,
                    end = 16.dp + endInset,
                    top = 8.dp,
                    bottom = 12.dp
                ),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                itemsIndexed(displayedRemotes, key = { _, item -> item.id }) { index, remote ->
                    RemoteCard(
                        remote = remote,
                        onClick = { onRemoteClick(remote.id) },
                        onToggleFavorite = { onToggleFavorite(remote.id) },
                        onDelete = { onDeleteRemote(remote.id) },
                        onEditName = { onEditRemoteName(remote.id) },
                        onEditRoom = { onEditRemoteRoom(remote.id) },
                        onEditBrand = { onEditRemoteBrand(remote.id) },
                        onEditApplianceType = { onEditRemoteApplianceType(remote.id) },
                        onExport = { onExportRemote(remote) },
                        index = index,
                        count = displayedRemotes.size,
                        catalogBrand = catalogBrands[remote.brandIdx],
                        modifier = Modifier.animateItem(
                            fadeInSpec = motion.defaultEffectsSpec(),
                            placementSpec = motion.defaultSpatialSpec(),
                            fadeOutSpec = motion.fastEffectsSpec()
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberDismissKeyboardOnScroll(
    onDismiss: () -> Unit
): NestedScrollConnection = remember(onDismiss) {
    object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && abs(available.y) > 0.5f) {
                onDismiss()
            }
            return Offset.Zero
        }
    }
}

private fun Modifier.lazyListBottomEdgeFade(
    state: LazyListState,
    fadeColor: Color
): Modifier = drawWithCache {
    val transparent = fadeColor.copy(alpha = 0f)
    val edge = 16.dp.toPx().coerceAtMost(size.height / 2f)
    val bottomBrush = Brush.verticalGradient(
        colors = listOf(transparent, fadeColor),
        startY = size.height - edge,
        endY = size.height
    )
    onDrawWithContent {
        drawContent()
        if (state.canScrollForward && edge > 0f) {
            drawRect(
                brush = bottomBrush,
                topLeft = Offset(0f, size.height - edge),
                size = Size(size.width, edge)
            )
        }
    }
}

@Composable
private fun HomeSearchEmptyRoomsState(
    onManageRoomsClick: () -> Unit
) {
    ExpressiveEmptyState(
        message = stringResource(R.string.search_no_rooms),
        icon = Icons.Rounded.MeetingRoom,
        badgeSize = 72.dp,
        actions = {
            FilledTonalButton(
                onClick = onManageRoomsClick,
                modifier = Modifier.heightIn(min = 48.dp).testTag("home_search_manage_rooms"),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.search_manage_rooms))
            }
        }
    )
}
