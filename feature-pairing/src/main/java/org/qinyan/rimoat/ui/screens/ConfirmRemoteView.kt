@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveTextField
import org.qinyan.rimoat.ui.components.RoomPickerField
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.Spacing
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.PairingSaveSummary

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
    val screenActive = isLifecycleResumed()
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
    var latestCardBounds by remember { mutableStateOf<Rect?>(null) }
    val nameFocusRequester = remember { FocusRequester() }

    val effectiveSaving = state.isSaving || isSavingOverride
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

            Column(
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .padding(vertical = Spacing.small),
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
                        icon = icon,
                        room = state.room,
                        visibleBrand = brandLabel,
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
                        val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                        StateFade(isEditingName, enterSpec = fadeSpec, exitSpec = fadeSpec) { editing ->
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
                            }
                        }
                    }
                }

                val actionEnabled = !effectiveSaving && !state.isLoading
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    val editNameEnabled = actionEnabled && !isEditingName
                    ExpressiveSegmentedListItem(
                        index = 0,
                        count = 2,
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
                        count = 2,
                        enabled = actionEnabled,
                        minHeight = 56.dp,
                        onClick = {
                            roomDraft = state.room
                            showRoomDialog = true
                        },
                        headlineContent = { Text(stringResource(R.string.screen_edit_room_optional)) },
                        leadingContent = { Icon(Icons.Rounded.MeetingRoom, contentDescription = null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                    )
                }

                val saveSummary = remember(
                    state.primaryTestKey,
                    state.secondaryTestKey,
                    state.allPreviewButtons,
                    state.observations
                ) { state.pairingSaveSummary() }
                if (saveSummary.totalCount > 0) {
                    ConfirmMatchSummaryCard(summary = saveSummary)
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
                        .heightIn(min = 52.dp),
                    shapes = ButtonDefaults.shapes()
                ) {
                    val fadeSpec = AppMotion.current.fastEffectsSpec<Float>()
                    StateFade(effectiveSaving, enterSpec = fadeSpec, exitSpec = fadeSpec) { saving ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (saving) {
                                ExpressiveButtonLoadingIndicator()
                                Spacer(modifier = Modifier.width(Spacing.small))
                                Text(
                                    text = stringResource(R.string.screen_saving),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            } else {
                                Icon(Icons.Rounded.Check, contentDescription = null)
                                Spacer(modifier = Modifier.width(Spacing.small))
                                Text(
                                    text = stringResource(R.string.screen_save),
                                    style = MaterialTheme.typography.labelLarge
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
                        enabled = !effectiveSaving && !state.isLoading,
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

@Composable
private fun ConfirmMatchSummaryCard(
    summary: PairingSaveSummary,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LocalConfiguration.current
    val separator = stringResource(R.string.match_list_separator)
    val invalidLabels = remember(summary.allInvalid, context, separator) {
        if (summary.allInvalid.isEmpty()) {
            null
        } else {
            val preview = summary.allInvalid.take(4).map { localizedButtonLabel(it, context) }
            val extra = summary.allInvalid.size - preview.size
            if (extra > 0) {
                preview.joinToString(separator) + " " + context.getString(R.string.match_list_more_suffix, extra)
            } else {
                preview.joinToString(separator)
            }
        }
    }
    val statusNoteRes = when {
        summary.invalidCount > 0 -> R.string.match_summary_partial_with_invalid
        summary.userVerifiedCount == 0 && summary.inferredCount == 0 -> R.string.match_summary_none_tested
        summary.untestedCount > 0 -> R.string.match_summary_partial_untested
        else -> R.string.match_summary_all_verified
    }
    Surface(
        shape = RoundedCornerShape(ExpressiveShapeTokens.ContentCardRadius),
        color = ExpressiveSurface.card,
        modifier = modifier
            .fillMaxWidth()
            .testTag("confirm_match_summary_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.large),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            SectionHeader(stringResource(R.string.match_summary_title))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                verticalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                MatchSummaryMetricChip(
                    icon = Icons.Rounded.CheckCircle,
                    text = stringResource(R.string.match_summary_verified_count, summary.userVerifiedCount),
                    containerColor = if (summary.userVerifiedCount > 0) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    contentColor = if (summary.userVerifiedCount > 0) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("confirm_summary_verified")
                )
                MatchSummaryMetricChip(
                    icon = Icons.Rounded.Cancel,
                    text = stringResource(R.string.match_summary_invalid_count, summary.invalidCount),
                    containerColor = if (summary.invalidCount > 0) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    contentColor = if (summary.invalidCount > 0) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("confirm_summary_invalid")
                )
                MatchSummaryMetricChip(
                    icon = Icons.Rounded.RadioButtonUnchecked,
                    text = stringResource(R.string.match_summary_untested_count, summary.untestedCount),
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("confirm_summary_untested")
                )
                if (summary.inferredCount > 0) {
                    MatchSummaryMetricChip(
                        icon = Icons.Rounded.AutoAwesome,
                        text = stringResource(R.string.match_summary_inferred_count, summary.inferredCount),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.testTag("confirm_summary_inferred")
                    )
                }
            }
            if (invalidLabels != null) {
                Text(
                    text = stringResource(R.string.match_summary_invalid_keys, invalidLabels),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text(
                text = stringResource(statusNoteRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun MatchSummaryMetricChip(
    icon: ImageVector,
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
