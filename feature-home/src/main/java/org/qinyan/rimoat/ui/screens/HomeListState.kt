package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.ui.screens.settings.RemoteExportFormat

@androidx.annotation.VisibleForTesting
fun homeAnchorIndex(remotes: List<RemoteProfile>, anchorId: String?): Int? =
    if (remotes.isEmpty()) null else remotes.indexOfFirst { it.id == anchorId }.coerceAtLeast(0)

@androidx.annotation.VisibleForTesting
fun remoteExportFileName(
    name: String,
    format: RemoteExportFormat = RemoteExportFormat.RIMOAT_JSON
): String {
    val cleaned = name.map { character ->
        if (character.isISOControl() || character in "<>:\"/\\|?*") '_' else character
    }.joinToString("").trim().trim('.').take(80).trimEnd('.', ' ').ifBlank { "remote" }
    return when (format) {
        RemoteExportFormat.RIMOAT_JSON -> "Rimoat-$cleaned.json"
        RemoteExportFormat.FLIPPER_IR -> "$cleaned.ir"
    }
}
