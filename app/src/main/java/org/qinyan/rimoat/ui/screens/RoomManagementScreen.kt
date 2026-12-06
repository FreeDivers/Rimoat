@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.asString
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.RoomViewModel
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

private data class RoomPage(val room: String?, val assigning: Boolean = false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomManagementScreen(viewModel: RoomViewModel, onBack: () -> Unit) {
    val rooms by viewModel.rooms.collectAsStateWithLifecycle()
    val remotes by viewModel.allRemotes.collectAsStateWithLifecycle()
    val remotesByRoom = remember(remotes) { remotes.groupBy { it.room } }
    val error by viewModel.errorMessage.collectAsStateWithLifecycle()
    val displayedError = error?.asString()
    val active = LocalMotionActive.current
    val snackbar = remember { SnackbarHostState() }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var assigning by rememberSaveable { mutableStateOf(false) }
    var edit by rememberSaveable { mutableStateOf(false) }
    var editingError by remember(edit) { mutableStateOf<org.qinyan.rimoat.i18n.UiText?>(null) }
    var editingBusy by remember(edit) { mutableStateOf(false) }
    var oldName by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var removingBusy by remember(removing) { mutableStateOf(false) }
    var removingError by remember(removing) { mutableStateOf<org.qinyan.rimoat.i18n.UiText?>(null) }
    var movingRemote by rememberSaveable { mutableStateOf<String?>(null) }
    val wide = rememberWideLayout()
    val roomsScroll = rememberLazyListState()
    val assigningRoomsScroll = rememberLazyListState()
    var previousAssigning by remember { mutableStateOf(assigning) }
    val currentRoom = if (wide) selected?.takeIf { it.isBlank() || it in rooms } ?: rooms.firstOrNull().orEmpty() else selected
    LaunchedEffect(wide, rooms) {
        if (wide && selected != currentRoom) { selected = currentRoom; assigning = false }
    }
    LaunchedEffect(assigning) {
        if (previousAssigning != assigning) {
            if (assigning) assigningRoomsScroll.scrollToItem(roomsScroll.firstVisibleItemIndex, roomsScroll.firstVisibleItemScrollOffset)
            else roomsScroll.scrollToItem(assigningRoomsScroll.firstVisibleItemIndex, assigningRoomsScroll.firstVisibleItemScrollOffset)
            previousAssigning = assigning
        }
    }
    LaunchedEffect(active, error, displayedError, edit) { if (active && !edit && displayedError != null) { snackbar.showSnackbar(displayedError, duration = SnackbarDuration.Long); viewModel.clearError() } }
    val motion = AppMotion.current
    val page = RoomPage(currentRoom, assigning)
    fun back() { if (assigning) assigning = false else if (wide) onBack() else if (selected != null) selected = null else onBack() }
    val allRooms = rooms + ""
    ProvideExpressiveCanvas {
    MotionContent(
        page,
        contentKey = { if (wide) "wide:${it.assigning}" else "${it.room != null}:${it.assigning}" },
        isBack = { from, to -> to.room == null || (from.assigning && !to.assigning) },
        backTarget = if (assigning) RoomPage(currentRoom) else if (!wide && selected != null) RoomPage(null) else null,
        onBack = ::back,
        retainedSavedStateKeys = { dest ->
            if (wide) {
                if (dest.assigning) setOf("wide:false", "wide:true") else setOf("wide:false")
            } else when {
                dest.room == null -> setOf("false:false")
                dest.assigning -> setOf("false:false", "true:false", "true:true")
                else -> setOf("false:false", "true:false")
            }
        }
    ) { destination ->
        val roomListState = if (destination.assigning) assigningRoomsScroll else roomsScroll
        val narrowMemberListState = rememberLazyListState()
        val room = destination.room
        val members = remotesByRoom[room].orEmpty()
        val isPortraitBrowsing = !wide && !destination.assigning
        val canCollapseTopBar = isPortraitBrowsing && (room == null || members.isNotEmpty())
        val activeScrollState = if (room == null) roomListState else narrowMemberListState
        val scrollBehavior = rememberContentTopAppBarScrollBehavior(activeScrollState, enabled = canCollapseTopBar)
        val isDetailEmpty = room != null && (if (destination.assigning) remotes.isEmpty() else members.isEmpty())
        val showPortraitBottomBar = !wide && room != null && room.isNotBlank() && (destination.assigning || members.isNotEmpty())
        val showRoomActions = !destination.assigning && !room.isNullOrBlank()
        Scaffold(
            modifier = if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
            containerColor = ExpressiveSurface.canvas,
            topBar = {
                val titleText = if (destination.assigning) stringResource(R.string.screen_assign_remotes)
                    else room?.ifBlank { stringResource(R.string.screen_unassigned) }
                    ?: stringResource(R.string.screen_manage_rooms)
                ExpressivePageTopBar(
                    title = titleText,
                    wide = !isPortraitBrowsing,
                    scrollBehavior = scrollBehavior,
                    navigationIcon = {
                        ActionIconButton(stringResource(R.string.screen_back), ::back) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.screen_back))
                        }
                    },
                    actions = {
                        if (!wide && room == null) ActionIconButton(stringResource(R.string.screen_new_room), { oldName = null; name = ""; edit = true }) {
                            Icon(Icons.Rounded.Add, null)
                        }
                        FadeVisibility(visible = showRoomActions) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val actionRoom = room.orEmpty()
                                ActionIconButton(
                                    label = stringResource(R.string.screen_rename),
                                    onClick = { if (actionRoom.isNotBlank()) { oldName = actionRoom; name = actionRoom; edit = true } },
                                    enabled = showRoomActions
                                ) {
                                    Icon(Icons.Rounded.Edit, null)
                                }
                                ActionIconButton(
                                    label = stringResource(R.string.screen_remove_room),
                                    onClick = { if (actionRoom.isNotBlank()) removing = actionRoom },
                                    enabled = showRoomActions
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        null,
                                        tint = if (showRoomActions) MaterialTheme.colorScheme.error else LocalContentColor.current
                                    )
                                }
                            }
                        }
                    }
                )
            },
            bottomBar = {
                ExpandSection(visible = showPortraitBottomBar) {
                    Surface(color = ExpressiveSurface.canvas) {
                        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
                            RoomAssignmentButton(destination.assigning, { assigning = !destination.assigning })
                        }
                    }
                }
            },
            snackbarHost = { AppSnackbarHost(snackbar) }
        ) { padding ->
            val roomItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
                    if (wide && !destination.assigning) item(key = "new_room") {
                        FilledTonalButton(
                            onClick = { oldName = null; name = ""; edit = true },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).heightIn(min = 48.dp),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.screen_new_room))
                        }
                    }
                    itemsIndexed(allRooms, key = { _, item -> "room_$item" }) { index, item ->
                        val interactionSource = remember { MutableInteractionSource() }
                        val count = remotesByRoom[item]?.size ?: 0
                        val isSelected = wide && item == room
                        val color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card
                        val contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                        val supportingColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        ExpressiveSegmentedSurface(
                            index = index,
                            count = allRooms.size,
                            interactionSource = interactionSource,
                            containerColor = color,
                            modifier = Modifier.fillMaxWidth().animateItem(
                                fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(), fadeOutSpec = motion.fastEffectsSpec()
                            )
                        ) {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        item.ifBlank { stringResource(R.string.screen_unassigned) },
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = { Text(stringResource(R.string.screen_remote_count, count)) },
                                leadingContent = {
                                    CategoryIconBadge(
                                        icon = if (item.isBlank()) Icons.Rounded.DevicesOther else Icons.Rounded.MeetingRoom,
                                        size = 40.dp
                                    )
                                },
                                trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
                                colors = ListItemDefaults.colors(
                                    containerColor = Color.Transparent,
                                    headlineColor = contentColor,
                                    supportingColor = supportingColor,
                                    trailingIconColor = supportingColor
                                ),
                                modifier = Modifier
                                    .semantics { this.selected = isSelected }
                                    .clickable(interactionSource = interactionSource, indication = ripple(), role = Role.Button) {
                                        selected = item; assigning = false
                                    }
                                    .padding(vertical = 6.dp)
                            )
                        }
                    }
            }
            val detailItems: androidx.compose.foundation.lazy.LazyListScope.(String?, Boolean) -> Unit = { shownRoom, isAssigning ->
                val shownMembers = remotesByRoom[shownRoom].orEmpty()
                if (shownRoom != null && isAssigning) {
                    item {
                        SectionHeader(shownRoom, modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp))
                    }
                    itemsIndexed(remotes, key = { _, remote -> remote.id }) { index, remote ->
                        val interactionSource = remember { MutableInteractionSource() }
                        val checked = remote.room == shownRoom
                        val rowColor = if (checked) MaterialTheme.colorScheme.primaryContainer else ExpressiveSurface.card
                        val contentColor = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                        val supportingColor = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        ExpressiveSegmentedSurface(
                            index = index,
                            count = remotes.size,
                            interactionSource = interactionSource,
                            containerColor = rowColor,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        remote.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                supportingContent = { Text(remote.room.ifBlank { stringResource(R.string.screen_unassigned) }) },
                                leadingContent = {
                                    CategoryIconBadge(icon = getCategoryIcon(remote), size = 40.dp)
                                },
                                trailingContent = { Checkbox(checked, null) },
                                colors = ListItemDefaults.colors(
                                    containerColor = Color.Transparent,
                                    headlineColor = contentColor,
                                    supportingColor = supportingColor
                                ),
                                modifier = Modifier.toggleable(checked, interactionSource = interactionSource,
                                    indication = ripple(), role = Role.Checkbox) { viewModel.moveToRoom(remote.id, if (it) shownRoom else "") }
                            )
                        }
                    }
                } else if (shownRoom != null) {
                    item {
                        SectionHeader(
                            stringResource(R.string.screen_remote_count, shownMembers.size),
                            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 6.dp)
                        )
                    }
                    itemsIndexed(shownMembers, key = { _, remote -> remote.id }) { index, remote ->
                        ExpressiveSegmentedSurface(
                            index = index,
                            count = shownMembers.size,
                            modifier = Modifier.fillMaxWidth().animateItem(
                                fadeInSpec = motion.defaultEffectsSpec(), placementSpec = motion.defaultSpatialSpec(), fadeOutSpec = motion.fastEffectsSpec()
                            )
                        ) {
                            ListItem(
                                headlineContent = {
                                    Text(
                                        remote.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingContent = {
                                    CategoryIconBadge(icon = getCategoryIcon(remote), size = 40.dp)
                                },
                                trailingContent = {
                                    var expanded by remember { mutableStateOf(false) }
                                    Box {
                                        ActionIconButton(stringResource(R.string.screen_manage_name, remote.name), { expanded = true }) {
                                            Icon(Icons.Rounded.MoreVert, null)
                                        }
                                        ExpressiveDropdownMenu(expanded, { expanded = false }) {
                                            ExpressiveMenuItem(
                                                onClick = { expanded = false; movingRemote = remote.id },
                                                text = { Text(stringResource(R.string.room_action_move)) }, index = 0, count = 2
                                            )
                                            ExpressiveMenuItem(
                                                onClick = { expanded = false; viewModel.moveToRoom(remote.id, "") },
                                                text = { Text(stringResource(R.string.room_action_remove)) }, index = 1, count = 2,
                                                enabled = remote.room.isNotBlank()
                                            )
                                        }
                                    }
                                },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                            )
                        }
                    }
                }
            }
            if (wide) TwoPaneLayout(Modifier.fillMaxSize().padding(padding), primaryFraction = .4f, primaryMaxWidth = 320.dp,
                primary = {
                    LazyColumn(Modifier.fillMaxSize(), state = roomListState, verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap), content = roomItems)
                }, secondary = {
                    val fadeSpec = motion.slowEffectsSpec<Float>()
                    StateFade(
                        target = room to destination.assigning,
                        modifier = Modifier.fillMaxSize(),
                        enterSpec = fadeSpec,
                        exitSpec = fadeSpec
                    ) { (shownRoom, shownAssigning) ->
                        val detailListState = rememberLazyListState()
                        val shownMembers = remotesByRoom[shownRoom].orEmpty()
                        val isPaneEmpty = shownRoom != null && (if (shownAssigning) remotes.isEmpty() else shownMembers.isEmpty())
                        val showPaneBottomAction = !shownRoom.isNullOrBlank() && (shownAssigning || shownMembers.isNotEmpty())
                        Column(Modifier.fillMaxSize()) {
                            StateFade(
                                target = isPaneEmpty,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                enterSpec = fadeSpec,
                                exitSpec = fadeSpec
                            ) { empty ->
                                if (empty) {
                                    RoomEmptyState(
                                        showAssignAction = !shownAssigning && !shownRoom.isNullOrBlank(),
                                        onAssign = { assigning = true },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    LazyColumn(Modifier.fillMaxSize(), state = detailListState, verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                                        detailItems(shownRoom, shownAssigning)
                                    }
                                }
                            }
                            ExpandSection(visible = showPaneBottomAction) {
                                Surface(color = ExpressiveSurface.canvas) {
                                    RoomAssignmentButton(
                                        shownAssigning,
                                        { assigning = !shownAssigning },
                                        Modifier.navigationBarsPadding().padding(top = 12.dp, bottom = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                })
            else if (room == null) {
                LazyColumn(
                    Modifier.padding(padding).contentWidth().fillMaxHeight(),
                    state = roomListState,
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap),
                    content = roomItems
                )
            } else {
                val fadeSpec = motion.slowEffectsSpec<Float>()
                StateFade(
                    target = isDetailEmpty,
                    modifier = Modifier.padding(padding).fillMaxSize(),
                    enterSpec = fadeSpec,
                    exitSpec = fadeSpec
                ) { empty ->
                    if (empty) {
                        RoomEmptyState(
                            showAssignAction = !destination.assigning && room.isNotBlank(),
                            onAssign = { assigning = true },
                            modifier = Modifier.contentWidth().fillMaxHeight()
                        )
                    } else {
                        LazyColumn(
                            Modifier.contentWidth().fillMaxHeight(),
                            state = narrowMemberListState,
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                        ) {
                            detailItems(room, destination.assigning)
                        }
                    }
                }
            }
        }
    }
    }
    if (active && edit) MotionAlertDialog(onDismissRequest = { edit = false }, title = { Text(if (oldName == null) stringResource(R.string.screen_add_room) else stringResource(R.string.screen_rename_room)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ExpressiveTextField(name, { name = it.take(60); editingError = null }, label = { Text(stringResource(R.string.screen_room_name)) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                InlineNotice(editingError) {
                    Text(it.asString(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { Button(onClick = { editingBusy = true; editingError = null; viewModel.editRoom(oldName, name, onError = { editingError = it; editingBusy = false }) { if (selected == oldName && oldName != null) selected = name.trim(); edit = false } }, enabled = !editingBusy && name.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.screen_save)) } },
        dismissButton = { TextButton(onClick = { edit = false }, modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.screen_cancel)) } })
    if (active) removing?.let { room -> MotionAlertDialog(
        onDismissRequest = { if (!removingBusy) removing = null },
        title = { Text(stringResource(R.string.screen_remove_room_question, room)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.screen_keep_unassigned))
                InlineNotice(removingError) {
                    Text(it.asString(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { Button(
            onClick = {
                if (removingBusy) return@Button
                removingBusy = true
                removingError = null
                val remaining = rooms.filterNot { it == room }
                val next = remaining.getOrNull(rooms.indexOf(room).coerceAtMost((remaining.size - 1).coerceAtLeast(0))).orEmpty()
                viewModel.editRoom(room, null, onError = { removingError = it; removingBusy = false }) {
                    removing = null; selected = if (wide) next else null; assigning = false
                }
            },
            enabled = !removingBusy,
            colors = expressiveDestructiveButtonColors(),
            modifier = Modifier.heightIn(min = 48.dp),
            shapes = ButtonDefaults.shapes()
        ) { Text(stringResource(R.string.screen_remove)) } },
        dismissButton = { TextButton(onClick = { removing = null }, enabled = !removingBusy, modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.screen_cancel)) } }
    ) }
    if (active) remotes.firstOrNull { it.id == movingRemote }?.let { remote ->
        MotionAlertDialog(onDismissRequest = { movingRemote = null }, title = { Text(stringResource(R.string.screen_move_to_room)) },
            text = {
                LazyColumn(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)) {
                    itemsIndexed(allRooms) { index, room ->
                        ExpressiveSingleChoiceRow(
                            title = room.ifBlank { stringResource(R.string.screen_unassigned) }, selected = remote.room == room,
                            onClick = { if (remote.room != room) viewModel.moveToRoom(remote.id, room); movingRemote = null },
                            index = index, count = allRooms.size
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { movingRemote = null }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.screen_cancel)) } }
        )
    }
}

@Composable
private fun RoomEmptyState(
    showAssignAction: Boolean,
    onAssign: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(72.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.DevicesOther,
                    contentDescription = null,
                    modifier = Modifier.size(34.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
        Spacer(modifier = Modifier.height(Spacing.medium))
        Text(
            text = stringResource(R.string.screen_no_remotes),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (showAssignAction) {
            Spacer(modifier = Modifier.height(Spacing.large))
            Button(
                onClick = onAssign,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_assign_remotes), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun RoomAssignmentButton(assigning: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp), shapes = ButtonDefaults.shapes()) {
        Text(stringResource(if (assigning) R.string.screen_done else R.string.screen_assign_remotes))
    }
}
