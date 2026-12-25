@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.motion.ExpandSection
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog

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
        null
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
                        description = null,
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
                val busyLabel = stringResource(R.string.home_share_direct_busy)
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
                            LoadingIndicator(Modifier.semantics {
                                contentDescription = busyLabel
                                liveRegion = LiveRegionMode.Polite
                            })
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
                                    text = if (busy) busyLabel else stringResource(R.string.home_share_direct)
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
                val busyLabel = stringResource(R.string.home_share_direct_busy)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 20.dp)
                ) {
                    ExpandSection(visible = busy) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            LoadingIndicator(Modifier.semantics {
                                contentDescription = busyLabel
                                liveRegion = LiveRegionMode.Polite
                            })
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
                                text = if (busy) busyLabel else stringResource(R.string.home_share_direct)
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
                            clipData = ClipData.newRawUri(context.getString(R.string.backup_export_clip_label), uri)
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
