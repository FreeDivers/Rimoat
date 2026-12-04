@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.ui.semantics.Role
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material3.FilledTonalButton
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.automirrored.rounded.Sort
import org.qinyan.rimoat.ui.components.ExpressiveDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveSelectableMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import org.qinyan.rimoat.ui.components.ActionIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.homeLabelRes
import org.qinyan.rimoat.ui.components.CompressibleHorizontalSlot
import org.qinyan.rimoat.ui.components.scrollEdgeFade
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.AnnotatedString

private data class CategoryOption(val category: DeviceCategory?, @androidx.annotation.StringRes val labelRes: Int)

private val categoryOptions = listOf(
    CategoryOption(null, R.string.screen_category_all),
    CategoryOption(DeviceCategory.TV, DeviceCategory.TV.homeLabelRes),
    CategoryOption(DeviceCategory.AC, DeviceCategory.AC.homeLabelRes),
    CategoryOption(DeviceCategory.FAN, DeviceCategory.FAN.homeLabelRes),
    CategoryOption(DeviceCategory.PROJECTOR, DeviceCategory.PROJECTOR.homeLabelRes),
    CategoryOption(DeviceCategory.AUDIO, DeviceCategory.AUDIO.homeLabelRes),
    CategoryOption(DeviceCategory.CUSTOM, DeviceCategory.CUSTOM.homeLabelRes)
)
internal val remoteCategoryFilters = categoryOptions.map { it.category }

/** Wrapping choices keep every category reachable in a narrow landscape pane. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CategoryFilterChips(
    selectedCategory: DeviceCategory?,
    onSelectCategory: (DeviceCategory?) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        categoryOptions.forEach { (category, labelRes) ->
            val checked = selectedCategory == category
            ToggleButton(
                checked = checked,
                onCheckedChange = { onSelectCategory(category) },
                colors = ToggleButtonDefaults.colors(
                    containerColor = ExpressiveSurface.card,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    checkedContainerColor = MaterialTheme.colorScheme.primary,
                    checkedContentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    selected = checked
                    role = Role.RadioButton
                }
            ) { Text(stringResource(labelRes)) }
        }
    }
}

private val CategoryButtonRigidHorizontalPadding = 6.dp
private val CategoryButtonCompressibleHorizontalPadding = 10.dp
private val CategoryButtonCompressionLimit = 6.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryFilterBar(
    selectedCategory: DeviceCategory?,
    onSelectCategory: (DeviceCategory?) -> Unit
) {
    val categories = categoryOptions
    val buttonPadding = PaddingValues(
        horizontal = CategoryButtonRigidHorizontalPadding,
        vertical = 8.dp
    )

    val scroll = rememberScrollState()
    ButtonGroup(
        overflowIndicator = {},
        modifier = Modifier.fillMaxWidth().scrollEdgeFade(scroll).horizontalScroll(scroll)
            .padding(horizontal = 16.dp).selectableGroup(),
        expandedRatio = .08f,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        categories.forEach { (category, labelRes) ->
            customItem(
                buttonGroupContent = {
                    val checked = selectedCategory == category
                    val interactionSource = remember { MutableInteractionSource() }
                    val bringIntoView = remember { BringIntoViewRequester() }
                    LaunchedEffect(checked) {
                        if (checked) {
                            withFrameNanos { }
                            bringIntoView.bringIntoView()
                        }
                    }
                    ToggleButton(
                        checked = checked,
                        onCheckedChange = { onSelectCategory(category) },
                        interactionSource = interactionSource,
                        colors = ToggleButtonDefaults.colors(
                            containerColor = ExpressiveSurface.card,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            checkedContainerColor = MaterialTheme.colorScheme.primary,
                            checkedContentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        contentPadding = buttonPadding,
                        modifier = Modifier.heightIn(min = 48.dp)
                            .animateWidth(interactionSource, compressionLimit = CategoryButtonCompressionLimit)
                            .bringIntoViewRequester(bringIntoView).semantics {
                                selected = checked
                                role = Role.RadioButton
                            }
                    ) {
                        CompressibleHorizontalSlot(CategoryButtonCompressibleHorizontalPadding) {
                            Text(stringResource(labelRes), maxLines = 1, softWrap = false)
                        }
                    }
                },
                menuContent = {}
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomAndSortBar(
    rooms: List<String>,
    selectedRoom: String?,
    recentFirst: Boolean,
    onSelectRoom: (String?) -> Unit,
    onSetRecentFirst: (Boolean) -> Unit,
    horizontalPadding: Dp = 16.dp
) {
    val screenActive = LocalMotionActive.current
    var showRooms by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    val roomLabel = stringResource(R.string.screen_room)
    val allRoomsLabel = stringResource(R.string.screen_all_rooms)
    val selectedRoomLabel = selectedRoom ?: allRoomsLabel
    val roomExpansionLabel = stringResource(R.string.screen_room_expansion, selectedRoomLabel,
        stringResource(if (showRooms) R.string.screen_expanded else R.string.screen_collapsed))
    val sortLabel = stringResource(R.string.screen_sort)
    val sortStateLabel = stringResource(if (recentFirst) R.string.screen_recent else R.string.screen_default_sort)
    LaunchedEffect(screenActive) {
        if (!screenActive) {
            showRooms = false
            showSort = false
        }
    }

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val motion = AppMotion.current
    val labelStyle = MaterialTheme.typography.labelLarge
    val roomTextWidth = textMeasurer.measure(AnnotatedString(selectedRoomLabel), labelStyle, maxLines = 1).size.width
    val sortTextWidth = textMeasurer.measure(AnnotatedString(sortStateLabel), labelStyle, maxLines = 1).size.width
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = horizontalPadding)) {
        val rawRoomWidth = with(density) { roomTextWidth.toDp() } + 78.dp
        val wrapsRoomLabel = rawRoomWidth > maxWidth
        val targetRoomWidth = rawRoomWidth.coerceAtMost(maxWidth)
        val animatedRoomWidth by animateDpAsState(
            targetValue = targetRoomWidth,
            animationSpec = motion.defaultSpatialSpec(),
            label = "RoomFilterWidth"
        )
        val expandedSortWidth = maxOf(
            ButtonDefaults.MinWidth,
            with(density) { sortTextWidth.toDp() } + 56.dp
        )
        val expandedSort = maxWidth >= 300.dp && targetRoomWidth + 8.dp + expandedSortWidth <= maxWidth
        val targetSortWidth = (if (expandedSort) expandedSortWidth else ButtonDefaults.MinWidth)
            .coerceAtMost(maxWidth)
        val animatedSortWidth by animateDpAsState(
            targetValue = targetSortWidth,
            animationSpec = motion.defaultSpatialSpec(),
            label = "SortFilterWidth"
        )
        val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
        Box(Modifier.width(animatedRoomWidth)) {
            val roomActive = selectedRoom != null
            FilledTonalButton(
                onClick = { showRooms = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                    contentDescription = roomLabel
                    stateDescription = roomExpansionLabel
                },
                contentPadding = buttonPadding,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (roomActive) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card,
                    contentColor = if (roomActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                ),
                shapes = ButtonDefaults.shapes()
            ) {
                Icon(
                    Icons.Rounded.MeetingRoom,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = selectedRoomLabel,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = if (wrapsRoomLabel) 2 else 1,
                    softWrap = wrapsRoomLabel,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            val roomOptions = buildList {
                add(null to allRoomsLabel)
                rooms.forEach { add(it to it) }
            }
            ExpressiveDropdownMenu(
                expanded = screenActive && showRooms,
                onDismissRequest = { showRooms = false },
                selectable = true
            ) {
                roomOptions.forEachIndexed { index, (room, label) ->
                    ExpressiveSelectableMenuItem(
                        selected = selectedRoom == room,
                        onClick = {
                            showRooms = false
                            onSelectRoom(room)
                        },
                        text = { Text(label) },
                        index = index,
                        count = roomOptions.size
                    )
                }
            }
        }
        Box(Modifier.width(animatedSortWidth)) {
            val sortActive = recentFirst
            FilledTonalButton(
                onClick = { showSort = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                    contentDescription = sortLabel
                    stateDescription = sortStateLabel
                },
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (sortActive) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card,
                    contentColor = if (sortActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                ),
                contentPadding = buttonPadding,
                shapes = ButtonDefaults.shapes()
            ) {
                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
                if (expandedSort) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = sortStateLabel,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val sortOptions = listOf(
                false to stringResource(R.string.screen_default_sort),
                true to stringResource(R.string.screen_recent)
            )
            ExpressiveDropdownMenu(
                expanded = screenActive && showSort,
                onDismissRequest = { showSort = false },
                selectable = true
            ) {
                sortOptions.forEachIndexed { index, (recent, label) ->
                    ExpressiveSelectableMenuItem(
                        selected = recentFirst == recent,
                        onClick = {
                            showSort = false
                            onSetRecentFirst(recent)
                        },
                        text = { Text(label) },
                        index = index,
                        count = sortOptions.size
                    )
                }
            }
        }
    }
}
}
