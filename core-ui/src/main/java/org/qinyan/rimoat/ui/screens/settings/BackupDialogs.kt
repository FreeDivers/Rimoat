@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens.settings

import org.qinyan.rimoat.i18n.R
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.qinyan.rimoat.data.BackupExportIssue
import org.qinyan.rimoat.data.BackupExportOption
import org.qinyan.rimoat.data.BackupExportOptionKind
import org.qinyan.rimoat.data.BackupImportUndoConflict
import org.qinyan.rimoat.data.BackupImportUndoConflictKind
import org.qinyan.rimoat.data.BackupImportUndoPreview
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.UndoPreferenceField
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.rememberLocalizedDateTimeFormatter
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.components.SectionHeader
import org.qinyan.rimoat.ui.components.expressiveDestructiveButtonColors
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds
import org.qinyan.rimoat.ui.viewmodel.PendingExportResolution
import org.qinyan.rimoat.ui.viewmodel.PendingUndoImport
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

enum class RemoteExportFormat {
    RIMOAT_JSON,
    FLIPPER_IR
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RemoteExportFormatDialog(
    onDismiss: () -> Unit,
    onConfirm: (RemoteExportFormat) -> Unit,
    initialFormat: RemoteExportFormat = RemoteExportFormat.RIMOAT_JSON,
    onDirectShare: ((RemoteExportFormat) -> Unit)? = null,
    flipperIrEnabled: Boolean = true,
    flipperIrDisabledReason: String? = null,
    busy: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val initialSelection = if (!flipperIrEnabled && initialFormat == RemoteExportFormat.FLIPPER_IR) {
        RemoteExportFormat.RIMOAT_JSON
    } else {
        initialFormat
    }
    var selectedFormat by rememberSaveable(flipperIrEnabled) { mutableStateOf(initialSelection) }
    val effectiveFormat = if (!flipperIrEnabled && selectedFormat == RemoteExportFormat.FLIPPER_IR) {
        RemoteExportFormat.RIMOAT_JSON
    } else {
        selectedFormat
    }
    val scrollState = rememberScrollState()
    val flipperDescription = if (flipperIrEnabled) {
        stringResource(R.string.migration_export_format_flipper_ir_desc)
    } else {
        flipperIrDisabledReason ?: stringResource(R.string.migration_ir_export_no_signals)
    }

    MotionBasicAlertDialog(onDismissRequest = { if (!busy) onDismiss() }, animateSize = false) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (onDirectShare != null) R.string.home_share_dialog_title
                            else R.string.migration_export_format_title
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                ExportScrollBoundaryDivider(visible = { scrollState.canScrollBackward })
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(scrollState)
                        .padding(start = 24.dp, top = 4.dp, end = 24.dp, bottom = 12.dp)
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                ) {
                    ExpressiveSingleChoiceRow(
                        title = stringResource(R.string.migration_export_format_json),
                        description = stringResource(R.string.migration_export_format_json_desc),
                        selected = effectiveFormat == RemoteExportFormat.RIMOAT_JSON,
                        enabled = !busy,
                        onClick = { selectedFormat = RemoteExportFormat.RIMOAT_JSON },
                        index = 0,
                        count = 2,
                        icon = Icons.Rounded.Description,
                        modifier = Modifier.testTag("export_format_json")
                    )
                    ExpressiveSingleChoiceRow(
                        title = stringResource(R.string.migration_export_format_flipper_ir),
                        description = flipperDescription,
                        selected = flipperIrEnabled && effectiveFormat == RemoteExportFormat.FLIPPER_IR,
                        enabled = !busy && flipperIrEnabled,
                        onClick = { if (flipperIrEnabled) selectedFormat = RemoteExportFormat.FLIPPER_IR },
                        index = 1,
                        count = 2,
                        icon = Icons.Rounded.SettingsInputAntenna,
                        modifier = Modifier.testTag("export_format_flipper_ir")
                    )
                }
                ExportScrollBoundaryDivider(visible = { scrollState.canScrollForward })
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp)
                ) {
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
                            Text(stringResource(R.string.screen_cancel))
                        }
                        if (onDirectShare != null) {
                            FilledTonalButton(
                                onClick = { onConfirm(effectiveFormat) },
                                enabled = !busy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("export_save_to_device_button"),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.home_share_save_to_device))
                            }
                            Button(
                                onClick = { onDirectShare(effectiveFormat) },
                                enabled = !busy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("export_direct_share_button"),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(ButtonDefaults.IconSize)
                                )
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(
                                    text = stringResource(
                                        if (busy) R.string.home_share_direct_busy
                                        else R.string.home_share_direct
                                    ),
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                        } else {
                            Button(
                                onClick = { onConfirm(effectiveFormat) },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.migration_export_confirm))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackupExportActionDialog(
    onDismiss: () -> Unit,
    onDirectShare: () -> Unit,
    onSaveToDevice: () -> Unit,
    busy: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val scrollState = rememberScrollState()
    MotionBasicAlertDialog(onDismissRequest = { if (!busy) onDismiss() }, animateSize = false) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_share_backup_dialog_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(scrollState)
                        .padding(start = 24.dp, top = 4.dp, end = 24.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_share_backup_dialog_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp)
                ) {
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
                            Text(stringResource(R.string.screen_cancel))
                        }
                        FilledTonalButton(
                            onClick = onSaveToDevice,
                            enabled = !busy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backup_export_save_to_device_button"),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text(stringResource(R.string.home_share_save_to_device))
                        }
                        Button(
                            onClick = onDirectShare,
                            enabled = !busy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("backup_export_direct_share_button"),
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.IconSize)
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(
                                text = stringResource(
                                    if (busy) R.string.home_share_direct_busy
                                    else R.string.home_share_direct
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

@Composable
fun BackupSavedDialog(
    savedUri: String,
    onDismiss: () -> Unit,
    onError: (AppError) -> Unit,
    mimeType: String = "application/json"
) {
    val context = LocalContext.current
    val shareTitle = stringResource(R.string.screen_share_backup)
    val fileName = backupDisplayName(context, savedUri, mimeType)
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.screen_backup_saved)) },
        text = { Text(stringResource(R.string.screen_backup_saved_file, fileName)) },
        confirmButton = {
            Button(
                onClick = {
                    try {
                        val uri = savedUri.toUri()
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = mimeType
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri("Rimoat export", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, shareTitle))
                    } catch (e: ActivityNotFoundException) {
                        onError(e.toAppError(R.string.screen_share_unavailable))
                    } catch (e: Exception) {
                        onError(e.toAppError(R.string.screen_share_failed))
                    }
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) { Text(stringResource(R.string.screen_share)) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_done))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackupExportResolutionDialog(
    resolution: PendingExportResolution,
    busy: Boolean,
    onDismiss: () -> Unit,
    onExportOption: (BackupExportOption) -> Unit,
    onReload: (() -> Unit)? = null,
    onDirectShareOption: ((BackupExportOption) -> Unit)? = null
) {
    val context = LocalContext.current
    LocalConfiguration.current
    val colors = MaterialTheme.colorScheme
    val blocked = resolution.blocked
    val options = blocked.options
    val defaultOptionId = remember(options, resolution.completedOptionIds) {
        options.firstOrNull { it.id !in resolution.completedOptionIds }?.id
            ?: options.firstOrNull()?.id
    }
    var selectedOptionId by rememberSaveable(
        options.map { it.id },
        resolution.completedOptionIds.sorted()
    ) {
        mutableStateOf(defaultOptionId)
    }
    val selectedOption = options.firstOrNull { it.id == selectedOptionId } ?: options.firstOrNull()
    val hasUnreadable = blocked.unreadableRecords.isNotEmpty()
    val listState = rememberLazyListState()
    val bodyMediumLineHeight = MaterialTheme.typography.bodyMedium.lineHeight
    val warningIconTopPadding = with(LocalDensity.current) {
        ((bodyMediumLineHeight.toDp() - 20.dp) / 2f).coerceAtLeast(0.dp)
    }
    val savedPartNotice = resolution.lastSavedOption?.let { savedOption ->
        val savedLabel = exportOptionTitle(savedOption)
        stringResource(R.string.backup_export_saved_part_notice, savedLabel)
    }
    val inlineErrorText = resolution.inlineError?.asString()

    MotionBasicAlertDialog(onDismissRequest = { if (!busy) onDismiss() }, animateSize = false) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 12.dp)
                ) {
                    Text(
                        text = stringResource(
                            if (hasUnreadable) R.string.backup_export_unreadable_title
                            else R.string.backup_export_blocked_title
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                ExportScrollBoundaryDivider(visible = { listState.canScrollBackward })
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    contentPadding = PaddingValues(start = 24.dp, top = 4.dp, end = 24.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "issue_summary") {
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
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    blocked.issues.forEach { issue ->
                                        Text(
                                            text = exportIssueText(context, issue),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = colors.onErrorContainer
                                        )
                                    }
                                    if (blocked.oversizedRemoteNames.isNotEmpty()) {
                                        val previewNames = blocked.oversizedRemoteNames.take(3).joinToString(", ")
                                        Text(
                                            text = pluralStringResource(
                                                R.plurals.backup_export_oversized_single_notice,
                                                blocked.oversizedRemoteNames.size,
                                                blocked.oversizedRemoteNames.size,
                                                previewNames
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.onErrorContainer
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.backup_export_file_unchanged),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onErrorContainer.copy(alpha = 0.88f)
                                    )
                                }
                            }
                        }
                    }

                    if (hasUnreadable) {
                        item(key = "unreadable_records") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SectionHeader(
                                    stringResource(R.string.backup_export_unreadable_records_header),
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
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        val visibleRecords = blocked.unreadableRecords.take(5)
                                        visibleRecords.forEach { record ->
                                            val label = if (!record.displayName.isNullOrBlank() && record.displayName != record.id) {
                                                "${record.displayName} (${record.id})"
                                            } else {
                                                record.id
                                            }
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        val remaining = blocked.unreadableRecords.size - visibleRecords.size
                                        if (remaining > 0) {
                                            Text(
                                                text = pluralStringResource(
                                                    R.plurals.backup_export_unreadable_more,
                                                    remaining,
                                                    remaining
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (options.isNotEmpty()) {
                        item(key = "export_options") {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SectionHeader(
                                    stringResource(R.string.backup_export_options_header),
                                    modifier = Modifier.padding(start = 4.dp)
                                )
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectableGroup(),
                                    verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
                                ) {
                                    options.forEachIndexed { index, option ->
                                        val completed = option.id in resolution.completedOptionIds
                                        val icon = when {
                                            completed -> Icons.Rounded.CheckCircle
                                            option.kind == BackupExportOptionKind.BY_ROOM -> Icons.Rounded.MeetingRoom
                                            option.kind == BackupExportOptionKind.OMIT_UNUSED_ROOMS -> Icons.Rounded.Tune
                                            option.kind == BackupExportOptionKind.READABLE_SUBSET -> Icons.Rounded.Info
                                            else -> Icons.Rounded.Description
                                        }
                                        ExpressiveSingleChoiceRow(
                                            title = exportOptionTitle(option),
                                            description = exportOptionDescription(context, option, completed),
                                            selected = option.id == selectedOption?.id,
                                            enabled = !busy,
                                            onClick = { selectedOptionId = option.id },
                                            index = index,
                                            count = options.size,
                                            icon = icon
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        item(key = "no_options_hint") {
                            Text(
                                text = stringResource(R.string.backup_export_no_options_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
                ExportScrollBoundaryDivider(visible = { listState.canScrollForward })
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp)
                ) {
                    InlineNotice(savedPartNotice) { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.primary,
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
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
                                    if (resolution.completedOptionIds.isNotEmpty()) R.string.screen_done
                                    else R.string.cancel
                                )
                            )
                        }
                        if (onReload != null) {
                            FilledTonalButton(
                                onClick = onReload,
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp),
                                shapes = ButtonDefaults.shapes()
                            ) {
                                Text(stringResource(R.string.error_action_reload))
                            }
                        }
                        if (options.isNotEmpty()) {
                            if (onDirectShareOption != null) {
                                FilledTonalButton(
                                    onClick = { selectedOption?.let(onExportOption) },
                                    enabled = !busy && selectedOption != null,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(stringResource(R.string.home_share_save_to_device))
                                }
                                Button(
                                    onClick = { selectedOption?.let(onDirectShareOption) },
                                    enabled = !busy && selectedOption != null,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = null,
                                        modifier = Modifier.size(ButtonDefaults.IconSize)
                                    )
                                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                    Text(
                                        text = stringResource(
                                            if (busy) R.string.home_share_direct_busy
                                            else R.string.home_share_direct
                                        ),
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                            } else {
                                Button(
                                    onClick = { selectedOption?.let(onExportOption) },
                                    enabled = !busy && selectedOption != null,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (busy) R.string.backup_export_busy
                                            else R.string.migration_export_confirm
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
}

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
                                                Text(
                                                    text = stringResource(R.string.backup_undo_preserve_new_data_note),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.onSurfaceVariant
                                                )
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
                                            Text(
                                                text = stringResource(R.string.backup_undo_conflicts_protected_note),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.onErrorContainer.copy(alpha = 0.9f)
                                            )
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
    warningIconTopPadding: androidx.compose.ui.unit.Dp,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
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

@Composable
private fun ExportScrollBoundaryDivider(visible: () -> Boolean) {
    val motion = AppMotion.current
    val shown by remember { derivedStateOf(visible) }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = motion.fastEffectsSpec(),
        label = "ExportDialogScrollDivider"
    )
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.graphicsLayer { this.alpha = alpha }
    )
}

@Composable
private fun exportIssueText(context: Context, issue: BackupExportIssue): String = when (issue) {
    is BackupExportIssue.UnreadableRecords -> pluralStringResource(
        R.plurals.backup_export_summary_unreadable,
        issue.unreadableCount,
        issue.unreadableCount
    )
    is BackupExportIssue.TooManyRemotes -> stringResource(
        R.string.backup_export_summary_remote_limit,
        issue.actualCount,
        issue.maxCount
    )
    is BackupExportIssue.TooManyRooms -> stringResource(
        R.string.backup_export_summary_room_limit,
        issue.actualCount,
        issue.maxCount
    )
    is BackupExportIssue.PayloadTooLarge -> stringResource(
        R.string.backup_export_summary_size_limit,
        formatBackupByteSize(context, issue.actualBytes, roundUpOverLimit = true),
        formatBackupByteSize(context, issue.maxBytes)
    )
    is BackupExportIssue.InvalidContent -> issue.detail.asString()
}

@Composable
private fun exportOptionTitle(option: BackupExportOption): String = when (option.kind) {
    BackupExportOptionKind.BATCH_PART -> stringResource(
        R.string.backup_export_option_batch_title,
        option.partIndex ?: 1,
        option.partTotal ?: 1
    )
    BackupExportOptionKind.OMIT_UNUSED_ROOMS -> stringResource(
        R.string.backup_export_option_omit_empty_rooms_title
    )
    BackupExportOptionKind.BY_ROOM -> stringResource(
        R.string.backup_export_option_by_room_title,
        option.roomName.orEmpty()
    )
    BackupExportOptionKind.READABLE_SUBSET -> stringResource(
        R.string.backup_export_option_readable_subset_title
    )
}

@Composable
private fun exportOptionDescription(
    context: Context,
    option: BackupExportOption,
    completed: Boolean
): String {
    val sizeText = formatBackupByteSize(context, option.estimatedBytes)
    val base = if (option.remoteCount == 0 && option.roomCount > 0) {
        stringResource(R.string.backup_export_option_detail_rooms_only, option.roomCount, sizeText)
    } else {
        stringResource(R.string.backup_export_option_detail, option.remoteCount, option.roomCount, sizeText)
    }
    val status = when {
        completed -> stringResource(R.string.backup_export_status_exported)
        option.unreadableExcludedCount > 0 -> pluralStringResource(
            R.plurals.backup_export_status_excludes_unreadable,
            option.unreadableExcludedCount,
            option.unreadableExcludedCount
        )
        else -> null
    }
    return if (status != null) {
        stringResource(R.string.backup_export_option_detail_with_status, base, status)
    } else {
        base
    }
}

internal fun formatBackupByteSize(
    context: Context,
    bytes: Int,
    roundUpOverLimit: Boolean = false
): String {
    val locale = context.resources.configuration.locales.let { list ->
        if (list.isEmpty) Locale.getDefault() else list[0]
    }
    val formatter = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 2
    }
    return if (bytes >= 1024 * 1024) {
        val rawMb = bytes.toDouble() / (1024.0 * 1024.0)
        val displayMb = if (roundUpOverLimit && bytes > RemoteBackupCodec.MAX_BYTES) {
            maxOf(8.01, ceil(rawMb * 100.0) / 100.0)
        } else {
            rawMb
        }
        context.getString(R.string.backup_export_size_mb, formatter.format(displayMb))
    } else {
        val kb = (bytes / 1024.0).coerceAtLeast(1.0)
        formatter.maximumFractionDigits = 0
        context.getString(R.string.backup_export_size_kb, formatter.format(ceil(kb)))
    }
}

internal fun backupDisplayName(
    context: Context,
    savedUri: String,
    mimeType: String = "application/json"
): String {
    val uri = savedUri.toUri()
    if (uri.scheme == "content") {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
            }
        }.getOrNull()
        if (!queried.isNullOrBlank()) return queried
    }
    val segment = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    val fallback = if (mimeType == "application/json") "rimoat_backup.json" else "remote.ir"
    return segment ?: fallback
}
