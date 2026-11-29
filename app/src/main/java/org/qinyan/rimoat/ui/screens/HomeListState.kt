package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.data.RemoteProfile

internal fun homeAnchorIndex(remotes: List<RemoteProfile>, anchorId: String?): Int? =
    if (remotes.isEmpty()) null else remotes.indexOfFirst { it.id == anchorId }.coerceAtLeast(0)

internal fun remoteExportFileName(name: String): String {
    val cleaned = name.map { character ->
        if (character.isISOControl() || character in "<>:\"/\\|?*") '_' else character
    }.joinToString("").trim().trim('.').take(80).trimEnd('.', ' ').ifBlank { "remote" }
    return "Rimoat-$cleaned.json"
}
