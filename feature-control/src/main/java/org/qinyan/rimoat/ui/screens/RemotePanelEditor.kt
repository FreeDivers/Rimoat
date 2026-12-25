@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.components.openStorageSettings
import org.qinyan.rimoat.ui.components.showAppError
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.zIndex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.localizedAcRawButtonLabel
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.Spacing

private data class PanelEntry(
    val id: String,
    val label: String,
    val icon: ImageVector?,
    val button: RemoteButton? = null
)

private data class PanelGroup(@StringRes val title: Int, val entries: List<PanelEntry>) {
    val ids = entries.map { it.id }
}

private data class PanelEditorLabels(
    val buttons: Map<String, String>,
    val rawButtons: Map<String, String>,
    val actions: Map<AcAction, String>,
    val presets: List<String>
)

private val PanelLayoutSaver = Saver<RemotePanelLayout, String>(
    save = { Json.encodeToString(it) },
    restore = { Json.decodeFromString(it) }
)

private fun buttonEntry(button: RemoteButton, label: String) =
    PanelEntry(panelKey(button), label, resolveButtonIcon(button), button)

private fun panelEditorGroups(
    profile: RemoteProfile,
    available: Set<AcAction>,
    labels: PanelEditorLabels
): List<PanelGroup> = buildList {
    val dynamic = profile.effectiveCategory() == DeviceCategory.AC && !profile.useStaticAcButtons && profile.acProtocolId != null
    if (dynamic) {
        val main = setOf(AcAction.MODE, AcAction.FAN, AcAction.SWING, AcAction.HORIZONTAL_SWING, AcAction.WIND_DIRECTION)
        val actions = acPanelActions(profile.copy(panelLayout = RemotePanelLayout()), available, false)
        val defaults = AcSettings()
        fun actionEntry(action: AcAction) = PanelEntry(panelAction(action), labels.actions.getValue(action), defaults.controlIcon(action))
        add(PanelGroup(R.string.panel_group_controls, actions.filter { it in main }.map(::actionEntry)))
        add(PanelGroup(R.string.panel_group_ac_actions, actions.filter { it !in main }.map(::actionEntry)))
        add(PanelGroup(R.string.panel_group_raw_keys, acRawExtensionButtons(profile).map { buttonEntry(it, labels.rawButtons.getValue(it.id)) }))
        add(PanelGroup(R.string.panel_group_presets, listOf(
            PanelEntry("preset:0", labels.presets[0], Icons.Rounded.Refresh),
            PanelEntry("preset:1", labels.presets[1], Icons.Rounded.AcUnit),
            PanelEntry("preset:2", labels.presets[2], Icons.Rounded.WbSunny))))
    } else {
        val fixed = fixedPanelKeys(profile)
        val editable = profile.buttons.filter { it.id !in fixed }
        fun entry(button: RemoteButton) = buttonEntry(button, labels.buttons.getValue(button.id))
        if (profile.effectiveCategory() == DeviceCategory.TV) {
            val standard = tvStandardButtons(profile)
            val top = listOfNotNull(standard.source, standard.mute)
            val nav = standard.navigation
            add(PanelGroup(R.string.panel_group_controls, top.map(::entry)))
            add(PanelGroup(R.string.panel_group_navigation, nav.map(::entry)))
            add(PanelGroup(R.string.panel_group_extensions, (editable - top.toSet() - nav.toSet()).map(::entry)))
        } else add(PanelGroup(R.string.panel_group_controls, editable.map(::entry)))
    }
}.filter { it.entries.isNotEmpty() }

/** The preview and editable groups share the same saved visibility and ordering. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RemotePanelEditor(
    profile: RemoteProfile,
    available: Set<AcAction>,
    onSave: (RemotePanelLayout) -> Unit,
    onBack: () -> Unit,
    saveError: UiText? = null,
    saveAppError: AppError? = null,
    onRetrySave: () -> Unit = {},
    onDismissSaveError: () -> Unit = {},
    onAddButton: ((label: String, semanticKey: ButtonKey?, onAdded: (RemoteButton) -> Unit) -> Unit)? = null,
    onRenameButton: ((buttonId: String, newLabel: String) -> Unit)? = null,
    onDeleteButton: ((buttonId: String) -> Unit)? = null,
    onLearnButton: ((RemoteButton) -> Unit)? = null,
    receiveCapability: ControlReceiveCapability = ControlReceiveCapability.Unmanaged
) {
    val motion = AppMotion.current
    var layout by rememberSaveable(profile.id, stateSaver = PanelLayoutSaver) {
        mutableStateOf(profile.panelLayout)
    }
    var draggingId by remember(profile.id) { mutableStateOf<String?>(null) }
    var dragMoved by remember(profile.id) { mutableStateOf(false) }
    val committedLayout by rememberUpdatedState(profile.panelLayout)
    LaunchedEffect(profile.id, profile.panelLayout) {
        if (draggingId == null) layout = profile.panelLayout
    }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var renamingButtonId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingButtonId by rememberSaveable { mutableStateOf<String?>(null) }
    var newlyAddedButtonId by rememberSaveable(profile.id) { mutableStateOf<String?>(null) }
    val isDynamicAc = profile.effectiveCategory() == DeviceCategory.AC && !profile.useStaticAcButtons && profile.acProtocolId != null
    val supportsAddButton = !isDynamicAc && onAddButton != null
    val supportsTileActions = !isDynamicAc && (onRenameButton != null || onDeleteButton != null || onLearnButton != null)
    val newlyAddedButton = remember(profile.buttons, newlyAddedButtonId) {
        newlyAddedButtonId?.let { id -> profile.buttons.firstOrNull { it.id == id } }
    }
    val renamingButton = remember(profile.buttons, renamingButtonId) {
        renamingButtonId?.let { id -> profile.buttons.firstOrNull { it.id == id } }
    }
    val deletingButton = remember(profile.buttons, deletingButtonId) {
        deletingButtonId?.let { id -> profile.buttons.firstOrNull { it.id == id } }
    }
    val wide = rememberWideLayout()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val screenActive = isLifecycleResumed()
    val learningHardwareReady = receiveCapability.isLearningHardwareReady
    val disabledLearningFeedback = rememberControlLearningUnavailableFeedback(
        receiveCapability = receiveCapability,
        snackbarHostState = snackbarHostState,
        active = screenActive
    )
    val activeSaveError = saveAppError ?: saveError?.let { AppError.Resource(it) }
    LaunchedEffect(screenActive, activeSaveError) {
        if (screenActive) activeSaveError?.let { appError ->
            draggingId = null
            dragMoved = false
            layout = profile.panelLayout
            val result = snackbarHostState.showAppError(context, appError)
            onDismissSaveError()
            if (result == SnackbarResult.ActionPerformed) {
                when (appError.action) {
                    is ErrorAction.Retry -> onRetrySave()
                    is ErrorAction.OpenStorageSettings -> openStorageSettings(context)
                    else -> Unit
                }
            }
        }
    }
    fun update(value: RemotePanelLayout, persist: Boolean = true) {
        layout = value
        if (persist) {
            if (activeSaveError != null) onDismissSaveError()
            onSave(value)
        }
    }

    val configuration = LocalConfiguration.current
    val presetLabels = listOf(stringResource(R.string.screen_resend), stringResource(R.string.screen_cool_preset),
        stringResource(R.string.screen_heat_preset))
    val labels = remember(profile.buttons, context, configuration, presetLabels) {
        PanelEditorLabels(
            buttons = profile.buttons.associate { it.id to localizedButtonLabel(it, context) },
            rawButtons = profile.buttons.associate { it.id to localizedAcRawButtonLabel(it, context) },
            actions = AcAction.entries.associateWith { context.getString(it.labelRes) },
            presets = presetLabels
        )
    }
    val baseGroups = remember(profile, available, labels) { panelEditorGroups(profile, available, labels) }
    val groups = remember(baseGroups, layout.order) {
        baseGroups.map { group -> group.copy(entries = group.entries.sortedBy { layout.rank(it.id) }) }
    }
    val entryLabels = remember(baseGroups) { baseGroups.flatMap { group -> group.entries.map { it.label } } }

    val haptic = LocalHapticFeedback.current
    val gridState = rememberLazyGridState()
    val previewState = rememberLazyListState()
    val currentBaseGroups by rememberUpdatedState(baseGroups)
    var dragOrigin by remember { mutableStateOf(Offset.Zero) }
    var dragDelta by remember { mutableStateOf(Offset.Zero) }
    var lastSwapLayoutInfo by remember { mutableStateOf<Any?>(null) }
    var lastSwapTarget by remember { mutableStateOf<String?>(null) }

    fun reorder(ids: List<String>, from: Int, to: Int, persist: Boolean) {
        if (from !in ids.indices || to !in ids.indices || from == to) return
        val order = ids.toMutableList().apply { add(to, removeAt(from)) }
        update(layout.copy(order = layout.order.filter { it !in order } + order), persist)
    }
    fun itemInfo(id: String): LazyGridItemInfo? = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
    fun groupIds(id: String): List<String> =
        currentBaseGroups.firstOrNull { group -> group.entries.any { it.id == id } }
            ?.entries
            ?.sortedBy { layout.rank(it.id) }
            ?.map { it.id }
            .orEmpty()
    fun followPointer() {
        val id = draggingId ?: return
        val layoutInfo = gridState.layoutInfo
        val self = layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        val ids = groupIds(id)
        val center = dragOrigin + dragDelta + Offset(self.size.width / 2f, self.size.height / 2f)
        val target = layoutInfo.visibleItemsInfo.firstOrNull { info ->
            info.key != id && info.key in ids &&
                center.x >= info.offset.x && center.x < info.offset.x + info.size.width &&
                center.y >= info.offset.y && center.y < info.offset.y + info.size.height
        } ?: return
        val targetId = target.key as? String ?: return
        // Avoid ping-ponging on repeated pointer moves before the grid lays out the swapped slots.
        if (lastSwapLayoutInfo === layoutInfo && lastSwapTarget == targetId) return
        lastSwapLayoutInfo = layoutInfo
        lastSwapTarget = targetId
        reorder(ids, ids.indexOf(id), ids.indexOf(targetId), persist = false)
        dragMoved = true
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    fun finishDrag() {
        if (draggingId == null) return
        draggingId = null
        dragDelta = Offset.Zero
        lastSwapLayoutInfo = null
        lastSwapTarget = null
        if (dragMoved) update(layout) else layout = committedLayout
        dragMoved = false
    }
    LaunchedEffect(wide) { finishDrag() }

    // Edge auto-scroll keeps long groups reachable while the dragged slot stays on screen.
    LaunchedEffect(draggingId) {
        val id = draggingId ?: return@LaunchedEffect
        while (draggingId == id) {
            withFrameNanos { }
            val self = itemInfo(id) ?: continue
            val height = gridState.layoutInfo.viewportSize.height.toFloat()
            val zone = self.size.height / 2f
            val y = dragOrigin.y + dragDelta.y + self.size.height / 2f
            val step = when {
                y < zone && self.offset.y + self.size.height < height -> -(zone - y).coerceAtMost(zone) / 4f
                y > height - zone && self.offset.y > 0 -> (y - (height - zone)).coerceAtMost(zone) / 4f
                else -> 0f
            }
            if (step != 0f) {
                val consumed = gridState.scrollBy(step)
                dragOrigin -= Offset(0f, consumed)
                dragDelta += Offset(0f, consumed)
                followPointer()
            }
        }
    }

    ProvideExpressiveCanvas {
    Scaffold(
        containerColor = ExpressiveSurface.canvas,
        snackbarHost = { AppSnackbarHost(snackbarHostState) },
        topBar = {
            ExpressiveCompactTopBar(
                title = stringResource(R.string.panel_edit_title),
                navigationIcon = {
                    ActionIconButton(stringResource(R.string.screen_back), onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.screen_back))
                    }
                },
                actions = {
                    if (supportsAddButton) {
                        ActionIconButton(
                            label = stringResource(R.string.panel_editor_add_button),
                            onClick = { showAddDialog = true },
                            modifier = Modifier.testTag("panel_editor_add_top_action")
                        ) {
                            Icon(Icons.Rounded.Add, stringResource(R.string.panel_editor_add_button))
                        }
                    }
                }
            )
        }
    ) { padding ->
        val editor: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = if (wide) extensionColumns(entryLabels, maxWidth, labelHorizontalPadding = 12.dp)
            .coerceAtMost((maxWidth.value / 88).toInt().coerceAtLeast(1))
        else extensionColumns(entryLabels, maxWidth - 40.dp, labelHorizontalPadding = 12.dp).coerceIn(1, 3)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize().testTag("panel_editor_controls"),
            contentPadding = PaddingValues(horizontal = if (wide) 0.dp else 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(org.qinyan.rimoat.ui.components.RemoteControlSizes.ColumnGap),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (supportsAddButton) {
                item(key = "newly_added_banner", span = { GridItemSpan(maxLineSpan) }, contentType = "banner") {
                    ExpandSection(visible = newlyAddedButton != null, compact = true) {
                        newlyAddedButton?.let { added ->
                            val addedLabel = localizedButtonLabel(added, context)
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = ExpressiveSurface.card,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .testTag("panel_editor_added_banner")
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(Spacing.medium),
                                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Spacing.small)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.panel_editor_added_banner, addedLabel),
                                            style = MaterialTheme.typography.bodyMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ActionIconButton(
                                            label = stringResource(R.string.screen_close),
                                            onClick = { newlyAddedButtonId = null }
                                        ) {
                                            Icon(Icons.Rounded.Close, stringResource(R.string.screen_close))
                                        }
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                                        verticalArrangement = Arrangement.spacedBy(Spacing.small)
                                    ) {
                                        if (onLearnButton != null) {
                                            val reasonActionLabel = stringResource(R.string.control_show_reason)
                                            val disabledByHardware = !learningHardwareReady
                                            val baseColors = ButtonDefaults.filledTonalButtonColors()
                                            val learnColors = if (disabledByHardware) {
                                                ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = baseColors.disabledContainerColor,
                                                    contentColor = baseColors.disabledContentColor,
                                                    disabledContainerColor = baseColors.disabledContainerColor,
                                                    disabledContentColor = baseColors.disabledContentColor
                                                )
                                            } else {
                                                baseColors
                                            }
                                            val restingShape = ButtonDefaults.filledTonalShape
                                            val learnShapes = if (disabledByHardware) {
                                                ButtonDefaults.shapes(shape = restingShape, pressedShape = restingShape)
                                            } else {
                                                ButtonDefaults.shapes()
                                            }
                                            val currentRipple = LocalRippleConfiguration.current
                                            CompositionLocalProvider(
                                                LocalRippleConfiguration provides if (disabledByHardware) null else currentRipple
                                            ) {
                                                FilledTonalButton(
                                                    onClick = {
                                                        if (learningHardwareReady) {
                                                            newlyAddedButtonId = null
                                                            onLearnButton(added)
                                                        } else {
                                                            disabledLearningFeedback.onDisabledTap()
                                                        }
                                                    },
                                                    colors = learnColors,
                                                    elevation = if (disabledByHardware) null else ButtonDefaults.filledTonalButtonElevation(),
                                                    shapes = learnShapes,
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("panel_editor_added_learn")
                                                        .then(
                                                            if (disabledByHardware) {
                                                                Modifier
                                                                    .focusProperties { canFocus = false }
                                                                    .semantics {
                                                                        disabled()
                                                                        customActions = listOf(
                                                                            CustomAccessibilityAction(reasonActionLabel) {
                                                                                disabledLearningFeedback.onShowReasonNow()
                                                                            }
                                                                        )
                                                                    }
                                                            } else {
                                                                Modifier
                                                            }
                                                        )
                                                ) {
                                                    Icon(
                                                        imageVector = if (learningHardwareReady) Icons.Rounded.School else Icons.Rounded.SensorsOff,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Spacer(Modifier.width(Spacing.compact))
                                                    Text(stringResource(R.string.panel_editor_action_learn_now))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            groups.forEach { group ->
                item(key = "title_${group.title}", span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                    SectionHeader(stringResource(group.title),
                        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                }
                itemsIndexed(group.entries, key = { _, entry -> entry.id }, contentType = { _, _ -> "key" }) { index, entry ->
                    val ids = group.ids
                    val dragged = draggingId == entry.id
                    val visible = entry.id !in layout.hidden
                    val moveBefore = stringResource(R.string.panel_move_before, entry.label)
                    val moveAfter = stringResource(R.string.panel_move_after, entry.label)
                    val renameActionLabel = stringResource(R.string.button_action_rename)
                    val deleteActionLabel = stringResource(R.string.panel_editor_delete_action)
                    val entryButton = entry.button
                    DisposableEffect(entry.id) { onDispose { if (draggingId == entry.id) finishDrag() } }
                    PanelTile(
                        entry = entry, visible = visible, dragged = dragged,
                        onToggle = { show ->
                            update(layout.copy(hidden = if (show) layout.hidden - entry.id else layout.hidden + entry.id))
                        },
                        onLearn = if (supportsTileActions && entryButton != null && onLearnButton != null) {
                            { onLearnButton(entryButton) }
                        } else null,
                        learningHardwareReady = learningHardwareReady,
                        disabledLearningFeedback = disabledLearningFeedback,
                        onRename = if (supportsTileActions && entryButton != null && onRenameButton != null) {
                            { renamingButtonId = entryButton.id }
                        } else null,
                        onDelete = if (supportsTileActions && entryButton != null && onDeleteButton != null) {
                            { deletingButtonId = entryButton.id }
                        } else null,
                        modifier = Modifier
                            .animateItem(fadeInSpec = null, fadeOutSpec = null,
                                placementSpec = if (dragged) null else motion.defaultSpatialSpec())
                            .zIndex(if (dragged) 1f else 0f)
                            .graphicsLayer {
                                if (dragged) itemInfo(entry.id)?.let { info ->
                                    val shift = dragOrigin + dragDelta - info.offset.toOffset()
                                    translationX = shift.x
                                    translationY = shift.y
                                }
                            }
                            .semantics {
                                customActions = buildList {
                                    if (index > 0) add(CustomAccessibilityAction(moveBefore) {
                                        val currentIds = groupIds(entry.id)
                                        val from = currentIds.indexOf(entry.id)
                                        reorder(currentIds, from, from - 1, true)
                                        true
                                    })
                                    if (index < ids.lastIndex) add(CustomAccessibilityAction(moveAfter) {
                                        val currentIds = groupIds(entry.id)
                                        val from = currentIds.indexOf(entry.id)
                                        reorder(currentIds, from, from + 1, true)
                                        true
                                    })
                                    if (supportsTileActions && entryButton != null && onRenameButton != null) {
                                        add(CustomAccessibilityAction(renameActionLabel) {
                                            renamingButtonId = entryButton.id
                                            true
                                        })
                                    }
                                    if (supportsTileActions && entryButton != null && onDeleteButton != null) {
                                        add(CustomAccessibilityAction(deleteActionLabel) {
                                            deletingButtonId = entryButton.id
                                            true
                                        })
                                    }
                                }
                            },
                        // Inside the toggle so a finished drag consumes its release before the tap handler sees it.
                        gestures = Modifier.pointerInput(entry.id) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        itemInfo(entry.id)?.let { info ->
                                            dragOrigin = info.offset.toOffset()
                                            dragDelta = Offset.Zero
                                            dragMoved = false
                                            draggingId = entry.id
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                    },
                                    onDrag = { change, amount ->
                                        change.consume()
                                        dragDelta += amount
                                        followPointer()
                                    },
                                    onDragEnd = ::finishDrag,
                                    onDragCancel = ::finishDrag
                                )
                            }
                    )
                }
            }
            if (supportsAddButton) {
                item(key = "add_custom", span = { GridItemSpan(maxLineSpan) }, contentType = "add_custom") {
                    FilledTonalButton(
                        onClick = { showAddDialog = true },
                        modifier = Modifier
                            .padding(top = 20.dp)
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("panel_editor_add_button"),
                        shapes = ButtonDefaults.shapes()
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.small))
                        Text(stringResource(R.string.panel_editor_add_button))
                    }
                }
            }
            item(key = "restore", span = { GridItemSpan(maxLineSpan) }, contentType = "restore") {
                FilledTonalButton(
                    onClick = { confirmReset = true },
                    modifier = Modifier
                        .padding(top = if (supportsAddButton) 8.dp else 24.dp)
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.panel_restore_default))
                }
            }
        }
        }
        }
        if (wide) {
            TwoPaneLayout(Modifier.padding(padding), primary = {
                val presented = remember(profile, layout) { profile.copy(panelLayout = layout).withPanelPresentation() }
                Column(Modifier.fillMaxSize()) {
                    SectionHeader(stringResource(R.string.panel_preview_title),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    Box(Modifier.weight(1f).clearAndSetSemantics {}.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                // Block presses before controls see them; leave movement to the preview's scroll container.
                                event.changes.filter { it.pressed != it.previousPressed }.forEach { it.consume() }
                            }
                        }
                    }) {
                        LazyColumn(Modifier.fillMaxSize().testTag("panel_editor_preview"), state = previewState,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                            when {
                                profile.hasAcControlPanel() -> item {
                                    AcRemoteLayout(presented, profile.acSettings, false, {}, {}, {}, {}, {}, available,
                                        onAction = { _, _ -> }, onSendButton = {}, inlineExtensions = true)
                                }
                                else -> dispatchStaticRemoteItems(presented, onSendButton = {}, inlineExtensions = true)
                            }
                        }
                    }
                }
            }, secondary = editor)
        } else Box(Modifier.fillMaxSize().padding(padding)) { editor() }
    }
    }
    if (isLifecycleResumed() && confirmReset) MotionAlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(stringResource(R.string.panel_restore_default)) },
        text = { Text(stringResource(R.string.panel_restore_confirm)) },
        confirmButton = {
            Button(
                onClick = { update(layout.copy(order = emptyList(), hidden = emptySet())); confirmReset = false },
                colors = expressiveDestructiveButtonColors(),
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.panel_restore_default)) }
        },
        dismissButton = { TextButton(onClick = { confirmReset = false }, modifier = Modifier.heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_cancel)) } })

    if (isLifecycleResumed() && showAddDialog && onAddButton != null) {
        AddCustomButtonDialog(
            onConfirm = { label, semanticKey ->
                showAddDialog = false
                onAddButton(label, semanticKey) { created ->
                    newlyAddedButtonId = created.id
                }
            },
            onDismiss = { showAddDialog = false }
        )
    }

    if (isLifecycleResumed() && renamingButton != null && onRenameButton != null) {
        RenameButtonDialog(
            initialLabel = localizedButtonLabel(renamingButton, context),
            onConfirm = { newLabel ->
                val targetId = renamingButton.id
                renamingButtonId = null
                onRenameButton(targetId, newLabel)
            },
            onDismiss = { renamingButtonId = null }
        )
    }

    if (isLifecycleResumed() && deletingButton != null && onDeleteButton != null) {
        DeleteButtonConfirmDialog(
            buttonLabel = localizedButtonLabel(deletingButton, context),
            onConfirm = {
                val targetId = deletingButton.id
                deletingButtonId = null
                if (newlyAddedButtonId == targetId) newlyAddedButtonId = null
                onDeleteButton(targetId)
            },
            onDismiss = { deletingButtonId = null }
        )
    }
}

/** A key preview with the same circle and label as the panel; the corner mark shows whether it is on the panel. */
@Composable
private fun PanelTile(
    entry: PanelEntry,
    visible: Boolean,
    dragged: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    gestures: Modifier = Modifier,
    onLearn: (() -> Unit)? = null,
    learningHardwareReady: Boolean = true,
    disabledLearningFeedback: ControlDisabledLearningFeedback? = null,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    val motion = AppMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val tileShape = rememberExpressiveShape(interactionSource, RoundedCornerShape(18.dp), RoundedCornerShape(24.dp))
    val keyShape = rememberExpressiveShape(interactionSource, RoundedCornerShape(50))
    val colors = MaterialTheme.colorScheme
    val scale by animateFloatAsState(
        if (dragged) 1.04f else 1f,
        AppMotion.panelTileDragSpatialSpec(),
        label = "PanelTileScale"
    )
    val elevation by animateDpAsState(
        if (dragged) 6.dp else 0.dp,
        motion.fastEffectsSpec(),
        label = "PanelTileElevation"
    )
    val hiddenTile = lerp(ExpressiveSurface.canvas, ExpressiveSurface.card, 0.45f)
    val tileContainer by animateColorAsState(if (visible) ExpressiveSurface.card else hiddenTile, motion.defaultEffectsSpec(), label = "PanelTileBg")
    val container by animateColorAsState(if (visible) colors.secondaryContainer else Color.Transparent, motion.defaultEffectsSpec(), label = "PanelTileColor")
    val content = if (visible) colors.onSecondaryContainer else colors.onSurface.copy(alpha = .38f)
    val description = stringResource(R.string.panel_show_control, entry.label)
    val active = isLifecycleResumed()
    val hasTileMenu = onLearn != null || onRename != null || onDelete != null
    var menuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (!active) menuExpanded = false
    }
    val needsSignal = entry.button != null && !entry.button.hasSignal
    Surface(
        shape = tileShape,
        color = tileContainer,
        modifier = modifier
            .clip(tileShape)
            .toggleable(value = visible, interactionSource = interactionSource, indication = ripple(), role = Role.Checkbox, onValueChange = onToggle)
            .semantics { contentDescription = description }
            .then(gestures)
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 10.dp)
                    .clearAndSetSemantics {},
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
                    Surface(
                        shape = keyShape, color = container, contentColor = content,
                        border = if (visible) null else BorderStroke(1.dp, colors.outline.copy(alpha = .6f)),
                        shadowElevation = elevation, modifier = Modifier.padding(4.dp).size(64.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            RemoteKeyGlyph(entry.label, entry.icon)
                        }
                    }
                }
                Text(
                    entry.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (visible) colors.onSurface else colors.onSurface.copy(alpha = .38f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp).clearAndSetSemantics {}
                )
                if (needsSignal) {
                    Text(
                        text = stringResource(R.string.panel_editor_needs_signal),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tertiary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp).clearAndSetSemantics {}
                    )
                }
            }
            if (hasTileMenu && entry.button != null) {
                val optionsLabel = stringResource(R.string.panel_editor_tile_options, entry.label)
                val menuInteractionSource = remember { MutableInteractionSource() }
                Box(modifier = Modifier.align(Alignment.TopStart)) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(
                                interactionSource = menuInteractionSource,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = optionsLabel,
                                onClick = { menuExpanded = true }
                            )
                            .semantics { contentDescription = optionsLabel }
                            .testTag("panel_tile_menu_${entry.button.id}"),
                        contentAlignment = Alignment.TopStart
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = colors.surfaceContainerHighest,
                            contentColor = colors.onSurfaceVariant,
                            modifier = Modifier
                                .padding(4.dp)
                                .size(28.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .indication(menuInteractionSource, ripple())
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    val menuItems = buildList {
                        if (onLearn != null) add("learn")
                        if (onRename != null) add("rename")
                        if (onDelete != null) add("delete")
                    }
                    // Anchor the dropdown to the visible 28dp pill so its placement stays aligned with the pill.
                    Box(modifier = Modifier.padding(4.dp).size(28.dp)) {
                    ExpressiveDropdownMenu(
                        expanded = active && menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        menuItems.forEachIndexed { idx, action ->
                            when (action) {
                                "learn" -> {
                                    val reasonActionLabel = stringResource(R.string.control_show_reason)
                                    val disabledTint = colors.onSurface.copy(alpha = 0.38f)
                                    val learnMenuColors = if (learningHardwareReady) {
                                        MenuDefaults.itemColors()
                                    } else {
                                        MenuDefaults.itemColors(
                                            textColor = disabledTint,
                                            leadingIconColor = disabledTint,
                                            disabledTextColor = disabledTint,
                                            disabledLeadingIconColor = disabledTint
                                        )
                                    }
                                    val currentRipple = LocalRippleConfiguration.current
                                    CompositionLocalProvider(
                                        LocalRippleConfiguration provides if (learningHardwareReady) currentRipple else null
                                    ) {
                                        ExpressiveMenuItem(
                                            onClick = {
                                                if (learningHardwareReady) {
                                                    menuExpanded = false
                                                    onLearn?.invoke()
                                                } else if (disabledLearningFeedback?.onDisabledTap() == true) {
                                                    menuExpanded = false
                                                }
                                            },
                                            text = { Text(stringResource(R.string.button_action_ir_learn)) },
                                            enabled = learningHardwareReady || disabledLearningFeedback != null,
                                            colors = learnMenuColors,
                                            index = idx,
                                            count = menuItems.size,
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = if (learningHardwareReady) {
                                                        Icons.Rounded.School
                                                    } else {
                                                        Icons.Rounded.SensorsOff
                                                    },
                                                    contentDescription = null
                                                )
                                            },
                                            modifier = Modifier
                                                .testTag("panel_tile_action_learn_${entry.button.id}")
                                                .focusProperties { canFocus = learningHardwareReady }
                                                .then(
                                                    if (!learningHardwareReady) {
                                                        Modifier.semantics {
                                                            disabled()
                                                            if (disabledLearningFeedback != null) {
                                                                customActions = listOf(
                                                                    CustomAccessibilityAction(reasonActionLabel) {
                                                                        val shown = disabledLearningFeedback.onShowReasonNow()
                                                                        if (shown) menuExpanded = false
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
                                "rename" -> ExpressiveMenuItem(
                                    onClick = {
                                        menuExpanded = false
                                        onRename?.invoke()
                                    },
                                    text = { Text(stringResource(R.string.button_action_rename)) },
                                    index = idx,
                                    count = menuItems.size,
                                    leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                                    modifier = Modifier.testTag("panel_tile_action_rename_${entry.button.id}")
                                )
                                "delete" -> ExpressiveMenuItem(
                                    onClick = {
                                        menuExpanded = false
                                        onDelete?.invoke()
                                    },
                                    text = { Text(stringResource(R.string.panel_editor_delete_action)) },
                                    index = idx,
                                    count = menuItems.size,
                                    leadingIcon = { Icon(Icons.Rounded.DeleteOutline, contentDescription = null) },
                                    colors = MenuDefaults.itemColors(
                                        textColor = colors.error,
                                        leadingIconColor = colors.error
                                    ),
                                    modifier = Modifier.testTag("panel_tile_action_delete_${entry.button.id}")
                                )
                            }
                        }
                    }
                    }
                }
            }
            Surface(
                shape = CircleShape,
                color = if (visible) colors.primary else colors.surfaceContainerHighest,
                contentColor = if (visible) colors.onPrimary else colors.onSurfaceVariant,
                border = BorderStroke(2.dp, tileContainer),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(if (visible) Icons.Rounded.Check else Icons.Rounded.VisibilityOff, contentDescription = null, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}
