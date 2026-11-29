package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.data.RemoteProfile

internal fun homeAnchorIndex(remotes: List<RemoteProfile>, anchorId: String?): Int? =
    if (remotes.isEmpty()) null else remotes.indexOfFirst { it.id == anchorId }.coerceAtLeast(0)
