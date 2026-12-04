@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExpressiveSingleChoiceRow
import org.qinyan.rimoat.ui.motion.MotionAlertDialog

internal enum class RemoteExportFormat {
    RIMOAT_JSON,
    FLIPPER_IR
}

@Composable
internal fun RemoteExportFormatDialog(
    onDismiss: () -> Unit,
    onConfirm: (RemoteExportFormat) -> Unit,
    initialFormat: RemoteExportFormat = RemoteExportFormat.RIMOAT_JSON
) {
    var selectedFormat by rememberSaveable { mutableStateOf(initialFormat) }
    MotionAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.migration_export_format_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                ExpressiveSingleChoiceRow(
                    title = stringResource(R.string.migration_export_format_json),
                    description = stringResource(R.string.migration_export_format_json_desc),
                    selected = selectedFormat == RemoteExportFormat.RIMOAT_JSON,
                    onClick = { selectedFormat = RemoteExportFormat.RIMOAT_JSON },
                    index = 0,
                    count = 2,
                    icon = Icons.Rounded.Description
                )
                ExpressiveSingleChoiceRow(
                    title = stringResource(R.string.migration_export_format_flipper_ir),
                    description = stringResource(R.string.migration_export_format_flipper_ir_desc),
                    selected = selectedFormat == RemoteExportFormat.FLIPPER_IR,
                    onClick = { selectedFormat = RemoteExportFormat.FLIPPER_IR },
                    index = 1,
                    count = 2,
                    icon = Icons.Rounded.SettingsInputAntenna
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(selectedFormat) },
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.migration_export_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes()
            ) {
                Text(stringResource(R.string.screen_cancel))
            }
        }
    )
}

@Composable
internal fun BackupSavedDialog(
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
