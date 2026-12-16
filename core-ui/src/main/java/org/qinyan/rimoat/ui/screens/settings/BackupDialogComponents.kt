package org.qinyan.rimoat.ui.screens.settings

import android.content.Context
import android.provider.OpenableColumns
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.ceil
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.motion.AppMotion

@Composable
internal fun ExportScrollBoundaryDivider(visible: () -> Boolean) {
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

@VisibleForTesting
fun formatBackupByteSize(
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

@VisibleForTesting
fun backupDisplayName(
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
