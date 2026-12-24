@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Date
import org.qinyan.rimoat.data.BackupImportUndoConflict
import org.qinyan.rimoat.data.BackupImportUndoConflictKind
import org.qinyan.rimoat.data.BackupImportUndoPreview
import org.qinyan.rimoat.data.UndoPreferenceField
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.viewmodel.PendingUndoImport

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackupUndoImportDialog(
    pending: PendingUndoImport,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val preview = pending.preview
    val listState = rememberLazyListState()
    val dateFormatter = rememberLocalizedDateTimeFormatter(includeDate = true)
    val bodyMediumLineHeight = MaterialTheme.typography.bodyMedium.lineHeight
    val warningIconTopPadding = with(LocalDensity.current) {
        ((bodyMediumLineHeight.toDp() - 20.dp) / 2f).coerceAtLeast(0.dp)
    }
    val inlineErrorText = pending.inlineError?.asString()
    val canCommit = preview is BackupImportUndoPreview.Ready && preview.canCommit
    val titleRes = when (preview) {
        is BackupImportUndoPreview.Ready -> R.string.backup_undo_dialog_title
        is BackupImportUndoPreview.LegacyUnscoped -> R.string.backup_undo_legacy_unscoped_title
        is BackupImportUndoPreview.Corrupted -> R.string.backup_undo_corrupted_title
        BackupImportUndoPreview.UncommittedOrMismatched -> R.string.backup_undo_uncommitted_title
        BackupImportUndoPreview.None -> R.string.backup_undo_dialog_title
    }
    val subtitleText = when (preview) {
        is BackupImportUndoPreview.Ready -> preview.committedAt.takeIf { it > 0L }?.let { ts ->
            stringResource(R.string.backup_undo_imported_at, dateFormatter.format(Date(ts)))
        }
        is BackupImportUndoPreview.LegacyUnscoped -> preview.snapshotAt.takeIf { it > 0L }?.let { ts ->
            stringResource(R.string.backup_undo_snapshot_at, dateFormatter.format(Date(ts)))
        }
        else -> null
    }

    MotionBasicAlertDialog(onDismissRequest = { if (!busy) onDismiss() }, animateSize = false) {
        SilenceWindowClickSounds()
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (subtitleText != null) {
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant
                        )
                    }
                }
                ExportScrollBoundaryDivider(visible = { listState.canScrollBackward })
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    contentPadding = PaddingValues(start = 24.dp, top = 4.dp, end = 24.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (preview) {
                        is BackupImportUndoPreview.Ready -> {
                            if (preview.canCommit) {
                                item(key = "undo_recoverable") {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        SectionHeader(
                                            stringResource(R.string.backup_undo_recoverable_header),
                                            modifier = Modifier.padding(start = 4.dp)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(16.dp),
                                            color = ExpressiveSurface.dialogCard,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (preview.remotesToRestore.isNotEmpty()) {
                                                    UndoRecoverableSummaryItem(
                                                        headline = pluralStringResource(
                                                            R.plurals.backup_undo_restore_overwritten_count,
                                                            preview.remotesToRestore.size,
                                                            preview.remotesToRestore.size
                                                        ),
                                                        names = preview.remotesToRestore.map { it.name }
                                                    )
                                                }
                                                val addedRemotes = preview.remotesToRemove.filter { !it.wasCopy }
                                                if (addedRemotes.isNotEmpty()) {
                                                    UndoRecoverableSummaryItem(
                                                        headline = pluralStringResource(
                                                            R.plurals.backup_undo_remove_added_count,
                                                            addedRemotes.size,
                                                            addedRemotes.size
                                                        ),
                                                        names = addedRemotes.map { it.name }
                                                    )
                                                }
                                                val copiedRemotes = preview.remotesToRemove.filter { it.wasCopy }
                                                if (copiedRemotes.isNotEmpty()) {
                                                    UndoRecoverableSummaryItem(
                                                        headline = pluralStringResource(
                                                            R.plurals.backup_undo_remove_copied_count,
                                                            copiedRemotes.size,
                                                            copiedRemotes.size
                                                        ),
                                                        names = copiedRemotes.map { it.name }
                                                    )
                                                }
                                                if (preview.roomsToRemove.isNotEmpty()) {
                                                    UndoRecoverableSummaryItem(
                                                        headline = pluralStringResource(
                                                            R.plurals.backup_undo_remove_rooms_count,
                                                            preview.roomsToRemove.size,
                                                            preview.roomsToRemove.size
                                                        ),
                                                        names = preview.roomsToRemove
                                                    )
                                                }
                                                if (preview.restoredPreferenceFields.isNotEmpty()) {
                                                    val fieldLabels = preview.restoredPreferenceFields.map {
                                                        undoPreferenceFieldLabel(it)
                                                    }
                                                    Text(
                                                        text = stringResource(
                                                            R.string.backup_undo_restore_preferences_detail,
                                                            joinLocalizedItems(fieldLabels)
                                                        ),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = colors.onSurface
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                item(key = "undo_nothing_safe") {
                                    UndoWarningCard(warningIconTopPadding = warningIconTopPadding) {
                                        Text(
                                            text = stringResource(R.string.backup_undo_nothing_safe),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.onErrorContainer
                                        )
                                    }
                                }
                            }

                            if (preview.conflicts.isNotEmpty()) {
                                item(key = "undo_conflicts") {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        SectionHeader(
                                            stringResource(R.string.backup_undo_conflicts_header),
                                            modifier = Modifier.padding(start = 4.dp)
                                        )
                                        UndoWarningCard(warningIconTopPadding = warningIconTopPadding) {
                                            val visibleConflicts = preview.conflicts.take(6)
                                            visibleConflicts.forEach { conflict ->
                                                Text(
                                                    text = undoConflictText(conflict),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = colors.onErrorContainer
                                                )
                                            }
                                            val remaining = preview.conflicts.size - visibleConflicts.size
                                            if (remaining > 0) {
                                                Text(
                                                    text = pluralStringResource(
                                                        R.plurals.backup_undo_items_more,
                                                        remaining,
                                                        remaining
                                                    ),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.onErrorContainer.copy(alpha = 0.9f)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        is BackupImportUndoPreview.LegacyUnscoped -> {
                            item(key = "undo_legacy") {
                                UndoWarningCard(warningIconTopPadding = warningIconTopPadding) {
                                    Text(
                                        text = stringResource(
                                            R.string.backup_undo_legacy_unscoped_body,
                                            preview.snapshotRemoteCount,
                                            preview.snapshotRoomCount
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onErrorContainer
                                    )
                                }
                            }
                        }
                        is BackupImportUndoPreview.Corrupted -> {
                            item(key = "undo_corrupted") {
                                UndoWarningCard(warningIconTopPadding = warningIconTopPadding) {
                                    Text(
                                        text = stringResource(R.string.backup_undo_corrupted_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onErrorContainer
                                    )
                                }
                            }
                        }
                        BackupImportUndoPreview.UncommittedOrMismatched -> {
                            item(key = "undo_uncommitted") {
                                UndoWarningCard(warningIconTopPadding = warningIconTopPadding) {
                                    Text(
                                        text = stringResource(R.string.backup_undo_uncommitted_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onErrorContainer
                                    )
                                }
                            }
                        }
                        BackupImportUndoPreview.None -> {
                            item(key = "undo_none") {
                                Text(
                                    text = stringResource(R.string.backup_undo_unavailable),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                ExportScrollBoundaryDivider(visible = { listState.canScrollForward })
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp)
                ) {
                    InlineNotice(inlineErrorText) { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.error,
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    ExpandSection(visible = busy) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            LoadingIndicator(Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(
                                stringResource(
                                    if (canCommit) R.string.cancel else R.string.screen_done
                                )
                            )
                        }
                        if (canCommit) {
                            Button(
                                onClick = onConfirm,
                                enabled = !busy,
                                colors = expressiveDestructiveButtonColors(),
                                modifier = Modifier.heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(
                                    text = stringResource(
                                        if (busy) R.string.backup_undo_busy else R.string.backup_undo_confirm
                                    ),
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UndoWarningCard(
    warningIconTopPadding: Dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = colors.onErrorContainer,
                modifier = Modifier.padding(top = warningIconTopPadding).size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content
            )
        }
    }
}

@Composable
private fun UndoRecoverableSummaryItem(
    headline: String,
    names: List<String>
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = headline,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface
        )
        val previewNames = names.take(4)
        if (previewNames.isNotEmpty()) {
            val joined = joinLocalizedItems(previewNames)
            val remaining = names.size - previewNames.size
            val detailText = if (remaining > 0) {
                stringResource(
                    R.string.backup_undo_list_join,
                    joined,
                    pluralStringResource(R.plurals.backup_undo_items_more, remaining, remaining)
                )
            } else {
                joined
            }
            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun joinLocalizedItems(items: List<String>): String {
    if (items.isEmpty()) return ""
    var joined = items.first()
    for (index in 1 until items.size) {
        joined = stringResource(R.string.backup_undo_list_join, joined, items[index])
    }
    return joined
}

@Composable
private fun undoPreferenceFieldLabel(field: UndoPreferenceField): String = when (field) {
    UndoPreferenceField.DYNAMIC_COLORS -> stringResource(R.string.backup_undo_pref_dynamic_colors)
    UndoPreferenceField.PURE_BLACK -> stringResource(R.string.backup_undo_pref_pure_black)
    UndoPreferenceField.VOLUME_KEY_MAPPING -> stringResource(R.string.backup_undo_pref_volume_key_mapping)
    UndoPreferenceField.HOME_CARD_SUBTITLE_MODE -> stringResource(R.string.backup_undo_pref_home_card_subtitle)
    UndoPreferenceField.TOUCHPAD_ENABLED_REMOTE_IDS -> stringResource(R.string.backup_undo_pref_touchpad_enabled)
}

@Composable
private fun undoConflictText(conflict: BackupImportUndoConflict): String {
    val label = conflict.displayName?.takeIf { it.isNotBlank() } ?: conflict.remoteId.orEmpty()
    return when (conflict.kind) {
        BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_EDITED ->
            stringResource(R.string.backup_undo_conflict_overwritten_edited, label)
        BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_DELETED ->
            stringResource(R.string.backup_undo_conflict_overwritten_deleted, label)
        BackupImportUndoConflictKind.OVERWRITTEN_BEFORE_UNAVAILABLE ->
            stringResource(R.string.backup_undo_conflict_overwritten_missing_before, label)
        BackupImportUndoConflictKind.ADDED_REMOTE_EDITED ->
            stringResource(R.string.backup_undo_conflict_added_edited, label)
        BackupImportUndoConflictKind.ADDED_REMOTE_DELETED ->
            stringResource(R.string.backup_undo_conflict_added_deleted, label)
        BackupImportUndoConflictKind.ID_COLLISION ->
            stringResource(R.string.backup_undo_conflict_id_collision, label)
        BackupImportUndoConflictKind.UNREADABLE_CURRENT_RECORD ->
            stringResource(R.string.backup_undo_conflict_unreadable, label)
        BackupImportUndoConflictKind.ROOM_IN_USE ->
            stringResource(R.string.backup_undo_conflict_room_in_use, conflict.roomName.orEmpty())
        BackupImportUndoConflictKind.ROOM_ALREADY_REMOVED ->
            stringResource(R.string.backup_undo_conflict_room_removed, conflict.roomName.orEmpty())
        BackupImportUndoConflictKind.PREFERENCE_CHANGED ->
            stringResource(
                R.string.backup_undo_conflict_preference_changed,
                conflict.preferenceField?.let { undoPreferenceFieldLabel(it) }.orEmpty()
            )
    }
}
