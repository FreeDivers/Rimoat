package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.components.CategoryIconBadge
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.contentWidth
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.displayText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*
import org.qinyan.rimoat.ui.components.getCategoryIcon
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.screens.RemoteCardContent

@Composable
internal fun learningDefaultRemoteName(page: CustomRemoteWizardUiState): String {
    val visibleBrand = page.catalogBrand?.displayText?.asString()
        ?: page.brand.trim().takeIf { it.isNotBlank() }
    val applianceLabel = page.selectedApplianceType.label()
    return if (visibleBrand != null) {
        stringResource(R.string.screen_default_remote_name, visibleBrand, applianceLabel)
    } else {
        applianceLabel
    }
}

/** Review aligns with ConfirmRemoteView: live preview card, segmented edit rows, learned keys, and adaptive bottom actions. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
@androidx.annotation.VisibleForTesting
fun LearningReviewContent(
    page: CustomRemoteWizardUiState,
    onContinue: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    rooms: List<String> = emptyList(),
    onRoomChange: (String) -> Unit = {},
    portraitScroll: LazyListState = rememberLazyListState(),
    onNameChange: (String) -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onBrandChange: (String) -> Unit = {},
    onPickBrand: () -> Unit = {},
    onPreviewBoundsCaptured: (Rect) -> Unit = {},
    hidePreviewCard: Boolean = false,
    isSavingOverride: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val wide = rememberWideLayout()
    val screenActive = isLifecycleResumed()
    val nameFocusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val visibleBrand = page.catalogBrand?.displayText?.asString()
        ?: page.brand.trim().takeIf { it.isNotBlank() }
    val defaultName = learningDefaultRemoteName(page)
    val committedName = page.remoteName.trim().ifBlank { defaultName }.take(100)
    val categoryIcon = getCategoryIcon(page.selectedApplianceType.catalogCode)

    var isEditingName by rememberSaveable { mutableStateOf(false) }
    var nameDraft by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(committedName, TextRange(committedName.length)))
    }
    var showRoomDialog by rememberSaveable { mutableStateOf(false) }
    var roomDraft by rememberSaveable { mutableStateOf(page.room) }
    var latestCardBounds by remember { mutableStateOf<Rect?>(null) }
    val effectiveSaving = page.isSaving || isSavingOverride

    LaunchedEffect(isEditingName, screenActive) {
        if (isEditingName && screenActive) {
            nameFocusRequester.requestFocus()
            keyboard?.show()
        }
    }

    BackHandler(enabled = screenActive && isEditingName && !effectiveSaving) {
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        isEditingName = false
    }

    val activeName = if (isEditingName) nameDraft.text else committedName
    val isNameValid = activeName.isNotBlank()
    val needsRerecord = page.firstKeyToRerecord >= 0
    val canSave = page.learnedCount > 0 && !needsRerecord && isNameValid && !effectiveSaving

    fun commitNameEdit() {
        val trimmed = nameDraft.text.trim().take(100)
        if (trimmed.isBlank()) return
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        if (trimmed != committedName || page.remoteName.isNotBlank()) {
            onNameChange(trimmed)
        }
        isEditingName = false
    }

    fun finishInlineEditBeforeAction() {
        if (!isEditingName) return
        val trimmed = nameDraft.text.trim().take(100)
        if (trimmed.isNotBlank() && (trimmed != committedName || page.remoteName.isNotBlank())) {
            onNameChange(trimmed)
        }
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        isEditingName = false
    }

    fun triggerSave() {
        if (!canSave) return
        HapticHelper.performSelection(haptic, context)
        if (isEditingName) {
            val trimmed = nameDraft.text.trim().take(100)
            if (trimmed.isBlank()) return
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            if (trimmed != committedName || page.remoteName.isNotBlank()) {
                onNameChange(trimmed)
            }
            isEditingName = false
        } else {
            keyboard?.hide()
        }
        latestCardBounds?.let(onPreviewBoundsCaptured)
        onSave()
    }

    val previewAndEditRows: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium)
        ) {
            Surface(
                shape = RoundedCornerShape(ExpressiveShapeTokens.SegmentedOuterRadius),
                color = ExpressiveSurface.card,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { alpha = if (hidePreviewCard) 0f else 1f }
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            val bounds = coords.boundsInRoot()
                            latestCardBounds = bounds
                            onPreviewBoundsCaptured(bounds)
                        }
                    }
            ) {
                RemoteCardContent(
                    name = committedName,
                    icon = categoryIcon,
                    room = page.room,
                    visibleBrand = visibleBrand,
                    isFavorite = false,
                    reserveFavoriteSpace = !isEditingName,
                    titleContent = {
                        StateSwap(isEditingName) { editing ->
                            if (editing) {
                                ExpressiveTextField(
                                    value = nameDraft,
                                    onValueChange = { updated ->
                                        val clamped = updated.text.take(100)
                                        nameDraft = if (clamped.length == updated.text.length) {
                                            updated
                                        } else {
                                            updated.copy(
                                                text = clamped,
                                                selection = TextRange(
                                                    updated.selection.start.coerceAtMost(clamped.length),
                                                    updated.selection.end.coerceAtMost(clamped.length)
                                                )
                                            )
                                        }
                                    },
                                    enabled = !effectiveSaving,
                                    label = { Text(stringResource(R.string.screen_remote_name)) },
                                    singleLine = false,
                                    maxLines = 3,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = {
                                        if (isNameValid && !effectiveSaving) commitNameEdit()
                                    }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = Spacing.compact)
                                        .focusRequester(nameFocusRequester)
                                        .onPreviewKeyEvent { event ->
                                            if (event.key == Key.Enter || event.key == Key.NumPadEnter) {
                                                if (event.type == KeyEventType.KeyUp && isNameValid && !effectiveSaving) {
                                                    commitNameEdit()
                                                }
                                                true
                                            } else {
                                                false
                                            }
                                        }
                                )
                            } else {
                                Text(
                                    text = committedName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    softWrap = true
                                )
                            }
                        }
                    }
                ) {
                    val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                    StateFade(isEditingName, enterSpec = fadeSpec, exitSpec = fadeSpec) { editing ->
                        if (editing) {
                            FilledIconButton(
                                onClick = ::commitNameEdit,
                                shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                enabled = isNameValid && !effectiveSaving,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = stringResource(R.string.screen_confirm_name)
                                )
                            }
                        }
                    }
                }
            }

            val actionEnabled = !effectiveSaving
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                val editNameEnabled = actionEnabled && !isEditingName
                ExpressiveSegmentedListItem(
                    index = 0,
                    count = 3,
                    enabled = editNameEnabled,
                    minHeight = 56.dp,
                    onClick = {
                        nameDraft = TextFieldValue(
                            text = committedName,
                            selection = TextRange(committedName.length)
                        )
                        isEditingName = true
                    },
                    headlineContent = { Text(stringResource(R.string.screen_edit_name)) },
                    leadingContent = { Icon(Icons.Rounded.Edit, contentDescription = null) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                )

                ExpressiveSegmentedListItem(
                    index = 1,
                    count = 3,
                    enabled = actionEnabled,
                    minHeight = 56.dp,
                    onClick = {
                        finishInlineEditBeforeAction()
                        keyboard?.hide()
                        onPickBrand()
                    },
                    headlineContent = { Text(stringResource(R.string.screen_edit_brand_optional)) },
                    leadingContent = { Icon(Icons.Rounded.Label, contentDescription = null) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                )

                ExpressiveSegmentedListItem(
                    index = 2,
                    count = 3,
                    enabled = actionEnabled,
                    minHeight = 56.dp,
                    onClick = {
                        finishInlineEditBeforeAction()
                        roomDraft = page.room
                        showRoomDialog = true
                    },
                    headlineContent = { Text(stringResource(R.string.screen_edit_room_optional)) },
                    leadingContent = { Icon(Icons.Rounded.MeetingRoom, contentDescription = null) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                )
            }
        }
    }

    val actions: @Composable () -> Unit = {
        LearningReviewActions(
            errorMessage = page.errorMessage ?: if (needsRerecord) UiText.Resource(R.string.learning_demo_review) else null,
            effectiveSaving = effectiveSaving,
            canSave = canSave,
            onContinue = {
                finishInlineEditBeforeAction()
                keyboard?.hide()
                HapticHelper.performSelection(haptic, context)
                onContinue()
            },
            onSave = ::triggerSave
        )
    }

    val learnedItems = remember(page.keyQueue) {
        page.keyQueue.filter { it.status == KeyLearnStatus.LEARNED || it.needsRerecord }
    }
    val learnedHeader: LazyListScope.() -> Unit = {
        item(key = "learned_count_header") {
            SectionHeader(
                text = stringResource(R.string.screen_learned_count, page.learnedCount),
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .padding(bottom = Spacing.small)
            )
        }
    }
    val learned: LazyListScope.() -> Unit = {
        itemsIndexed(learnedItems, key = { _, key -> key.id }) { index, key ->
            val icon = resolveButtonIcon(key.key, key.iconName) ?: Icons.Rounded.Tune
            ExpressiveSegmentedListItem(
                index = index,
                count = learnedItems.size,
                minHeight = 64.dp,
                headlineContent = { Text(key.displayLabel()) },
                supportingContent = if (key.needsRerecord) {
                    { Text(stringResource(R.string.learning_demo_rerecord)) }
                } else null,
                leadingContent = {
                    CategoryIconBadge(icon = icon, size = 40.dp, highlighted = true)
                },
                trailingContent = {
                    Icon(
                        if (key.needsRerecord) Icons.Rounded.Replay else Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (key.needsRerecord) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
            )
        }
    }

    if (wide) {
        TwoPaneLayout(
            modifier.fillMaxSize().imePadding(),
            primaryFraction = .44f,
            primary = {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.small),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    previewAndEditRows()
                    actions()
                }
            },
            secondary = {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    learnedHeader()
                    learned()
                }
            }
        )
    } else {
        Column(modifier.fillMaxSize().imePadding()) {
            LazyColumn(
                modifier = Modifier.weight(1f).contentWidth(),
                state = portraitScroll,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                item(key = "review_metadata_card") {
                    Box(Modifier.padding(bottom = Spacing.large)) { previewAndEditRows() }
                }
                learnedHeader()
                learned()
            }
            Surface(
                color = ExpressiveSurface.card,
                shape = RoundedCornerShape(
                    topStart = ExpressiveShapeTokens.LargeContainerRadius,
                    topEnd = ExpressiveShapeTokens.LargeContainerRadius
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier
                        .contentWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = Spacing.page, vertical = Spacing.medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    actions()
                }
            }
        }
    }

    if (showRoomDialog && screenActive) {
        MotionAlertDialog(
            onDismissRequest = { showRoomDialog = false },
            modifier = Modifier.safeDrawingPadding(),
            properties = DialogProperties(decorFitsSystemWindows = false),
            title = { Text(stringResource(R.string.screen_edit_room)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RoomPickerField(
                        room = roomDraft,
                        rooms = rooms,
                        onRoomChange = { roomDraft = it },
                        enabled = !effectiveSaving,
                        showLabel = false
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRoomChange(roomDraft)
                        showRoomDialog = false
                    },
                    enabled = !effectiveSaving,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRoomDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    Text(stringResource(R.string.screen_cancel))
                }
            }
        )
    }
}
