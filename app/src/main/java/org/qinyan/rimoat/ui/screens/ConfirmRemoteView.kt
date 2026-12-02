@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.ui.components.ExpressiveAnchoredDropdownMenu
import org.qinyan.rimoat.ui.components.ExpressiveMenuItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.RoomPickerField
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState

// ---------------------------------------------------------------------------
// Step 4: Name Customization & Save Confirmation
// ---------------------------------------------------------------------------

@Composable
fun ConfirmRemoteView(
    state: AddRemoteUiState,
    onNameChange: (String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    rooms: List<String> = emptyList(),
    onRoomChange: (String) -> Unit = {},
    onDismissError: () -> Unit = {},
    onPreviewBoundsCaptured: (Rect) -> Unit = {},
    hidePreviewCard: Boolean = false,
    isSavingOverride: Boolean = false
) {
    val context = LocalContext.current
    LocalConfiguration.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val screenActive = LocalMotionActive.current
    val model = state.currentRemote
    val icon = getCategoryIcon(state.selectedCategory?.code.orEmpty())
    val committedName = (state.defaultRemoteName?.asString()?.take(100) ?: state.customRemoteName).take(100)
    val brandLabel = (model?.brandDisplayName(context) ?: state.selectedBrand?.displayName(context))
        ?.takeIf(String::isNotBlank)

    var isEditingName by rememberSaveable(state.sessionRevision, state.currentRemote?.remoteId) {
        mutableStateOf(false)
    }
    var nameDraft by rememberSaveable(
        state.sessionRevision,
        state.currentRemote?.remoteId,
        stateSaver = TextFieldValue.Saver
    ) {
        mutableStateOf(TextFieldValue(committedName, TextRange(committedName.length)))
    }
    var showRoomDialog by rememberSaveable(state.sessionRevision, state.currentRemote?.remoteId) {
        mutableStateOf(false)
    }
    var roomDraft by rememberSaveable(state.sessionRevision, state.currentRemote?.remoteId) {
        mutableStateOf(state.room)
    }
    var menuSuppressedForSave by rememberSaveable(state.sessionRevision, state.currentRemote?.remoteId) {
        mutableStateOf(false)
    }
    var latestCardBounds by remember { mutableStateOf<Rect?>(null) }
    val nameFocusRequester = remember { FocusRequester() }

    val effectiveSaving = state.isSaving || isSavingOverride
    LaunchedEffect(state.isSaving, state.error) {
        if (!state.isSaving && state.error != null) {
            menuSuppressedForSave = false
        }
    }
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
    val canSave = isNameValid && !state.isLoading && !effectiveSaving
    val menuExpanded = !isEditingName && !showRoomDialog && !effectiveSaving && !menuSuppressedForSave
    val menuOrigin = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        TransformOrigin(0f, 0f)
    } else {
        TransformOrigin(1f, 0f)
    }

    fun commitNameEdit() {
        val trimmedLimit = nameDraft.text.take(100)
        if (trimmedLimit.isBlank()) return
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        onNameChange(trimmedLimit)
        isEditingName = false
    }

    fun triggerSave() {
        if (!canSave) return
        if (isEditingName) {
            val committedDraft = nameDraft.text.take(100)
            if (committedDraft.isBlank()) return
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            onNameChange(committedDraft)
            isEditingName = false
        }
        latestCardBounds?.let(onPreviewBoundsCaptured)
        if (state.currentRemote != null) {
            menuSuppressedForSave = true
        }
        onSave()
    }

    val scrollState = rememberScrollState()
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        val viewportHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = viewportHeight)
                .verticalScroll(scrollState)
                .padding(horizontal = Spacing.large, vertical = Spacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(0.dp))

            // Keep the preview card fixed vertically while the anchored menu expands or collapses below it.
            val configuration = LocalConfiguration.current
            val reservedMenuSpace = remember(configuration.fontScale, configuration.densityDpi) {
                object { var px = 0 }
            }
            var textColumnBottomPx by remember { mutableIntStateOf(0) }
            Layout(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .padding(vertical = Spacing.small),
                content = {
                    Surface(
                        shape = RoundedCornerShape(ExpressiveShapeTokens.SegmentedOuterRadius),
                        color = ExpressiveSurface.card,
                        modifier = Modifier
                            .fillMaxWidth()
                            .animateLayoutChange()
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
                            icon = icon,
                            room = state.room,
                            visibleBrand = brandLabel,
                            isFavorite = false,
                            reserveFavoriteSpace = !isEditingName,
                            textColumnModifier = Modifier.onGloballyPositioned { coords ->
                                if (coords.isAttached && !isEditingName) {
                                    textColumnBottomPx = (coords.positionInParent().y + coords.size.height).roundToInt()
                                }
                            },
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
                                                onDismissError()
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
                            StateFade(isEditingName) { editing ->
                                if (editing) {
                                    FilledIconButton(
                                        onClick = ::commitNameEdit,
                                        shapes = IconButtonDefaults.shapes(),
                                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                        enabled = isNameValid && !state.isLoading && !effectiveSaving,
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
                                } else {
                                    IconButton(
                                        onClick = {},
                                        enabled = false,
                                        shapes = IconButtonDefaults.shapes(),
                                        colors = IconButtonDefaults.iconButtonColors(
                                            disabledContentColor = LocalContentColor.current
                                        ),
                                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = stringResource(R.string.screen_manage_name, committedName)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    ExpressiveAnchoredDropdownMenu(
                        expanded = menuExpanded,
                        transformOrigin = menuOrigin
                    ) {
                        val actionEnabled = !effectiveSaving && !state.isLoading
                        ExpressiveMenuItem(
                            onClick = {
                                nameDraft = TextFieldValue(
                                    text = committedName,
                                    selection = TextRange(committedName.length)
                                )
                                isEditingName = true
                            },
                            text = { Text(stringResource(R.string.screen_edit_name)) },
                            index = 0,
                            count = 2,
                            modifier = Modifier.heightIn(min = 48.dp),
                            enabled = actionEnabled,
                            leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) }
                        )
                        ExpressiveMenuItem(
                            onClick = {
                                roomDraft = state.room
                                showRoomDialog = true
                            },
                            text = { Text(stringResource(R.string.screen_edit_room)) },
                            index = 1,
                            count = 2,
                            modifier = Modifier.heightIn(min = 48.dp),
                            enabled = actionEnabled,
                            leadingIcon = { Icon(Icons.Rounded.MeetingRoom, contentDescription = null) }
                        )
                    }
                }
            ) { measurables, constraints ->
                val cardPlaceable = measurables[0].measure(constraints)
                val menuMeasurable = measurables.getOrNull(1)
                val menuPlaceable = menuMeasurable?.measure(
                    Constraints(maxWidth = cardPlaceable.width, maxHeight = constraints.maxHeight)
                )
                val anchorHeightPx = 48.dp.roundToPx()
                val menuEndInsetPx = 8.dp.roundToPx()
                val fallbackGapPx = 4.dp.roundToPx()
                // Match Material 3 MenuAnchorPosition.Below when clear of title/subtitle; otherwise float below the card.
                val anchorBottomY = ((cardPlaceable.height + anchorHeightPx) / 2).coerceAtMost(cardPlaceable.height)
                val estimatedTextBottom = if (textColumnBottomPx > 0) {
                    textColumnBottomPx
                } else {
                    cardPlaceable.height - 12.dp.roundToPx()
                }
                val menuTopY = if (estimatedTextBottom <= anchorBottomY) {
                    anchorBottomY
                } else {
                    cardPlaceable.height + fallbackGapPx
                }
                if (menuExpanded && menuPlaceable != null) {
                    reservedMenuSpace.px = menuPlaceable.height
                } else if (menuPlaceable != null && reservedMenuSpace.px == 0) {
                    reservedMenuSpace.px = menuPlaceable.height
                }
                val totalHeight = maxOf(cardPlaceable.height, menuTopY + reservedMenuSpace.px)
                layout(cardPlaceable.width, totalHeight) {
                    cardPlaceable.placeRelative(0, 0)
                    menuPlaceable?.placeRelative(
                        x = (cardPlaceable.width - menuPlaceable.width - menuEndInsetPx).coerceAtLeast(0),
                        y = menuTopY
                    )
                }
            }

            Column(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .padding(top = Spacing.medium),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium)
            ) {
                InlineNotice(state.error) { error ->
                    Text(
                        text = error.asString(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                Button(
                    onClick = ::triggerSave,
                    enabled = canSave,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    StateFade(effectiveSaving) { saving ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (saving) {
                                LoadingIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = LocalContentColor.current
                                )
                                Spacer(modifier = Modifier.width(Spacing.small))
                                Text(
                                    text = stringResource(R.string.screen_saving),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            } else {
                                Icon(Icons.Rounded.Check, contentDescription = null)
                                Spacer(modifier = Modifier.width(Spacing.small))
                                Text(
                                    text = stringResource(R.string.screen_save),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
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
                        enabled = !effectiveSaving && !state.isLoading
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRoomChange(roomDraft)
                        showRoomDialog = false
                    },
                    enabled = !effectiveSaving && !state.isLoading,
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

internal fun AddRemoteUiState.displayRemoteName(context: android.content.Context): String =
    defaultRemoteName?.resolve(context)?.take(100) ?: customRemoteName
