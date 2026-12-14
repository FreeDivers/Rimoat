@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import org.qinyan.rimoat.data.RemoteProfile
import androidx.compose.foundation.lazy.grid.LazyGridState

private class HomeScrollAnchor(
    var remoteId: String? = null,
    var offset: Int = 0
)

private val HomeScrollAnchorSaver = listSaver<HomeScrollAnchor, Any?>(
    save = { listOf(it.remoteId, it.offset) },
    restore = { HomeScrollAnchor(it.getOrNull(0) as? String, (it.getOrNull(1) as? Int) ?: 0) }
)

@Composable
internal fun rememberHomeGridState(wide: Boolean, remotes: List<RemoteProfile>): LazyGridState {
    val gridState = rememberLazyGridState()
    var previousWide by rememberSaveable { mutableStateOf(wide) }
    val scrollAnchor = rememberSaveable(saver = HomeScrollAnchorSaver) { HomeScrollAnchor() }
    val currentRemotes by rememberUpdatedState(remotes)

    LaunchedEffect(wide) {
        if (previousWide != wide) {
            homeAnchorIndex(currentRemotes, scrollAnchor.remoteId)?.let { index ->
                gridState.scrollToItem(index, scrollAnchor.offset)
            }
            if (currentRemotes.isEmpty()) {
                scrollAnchor.remoteId = null
                scrollAnchor.offset = 0
            }
            previousWide = wide
        }
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.let { it.key to gridState.firstVisibleItemScrollOffset }
        }.collect { position ->
            if (position?.first is String) {
                scrollAnchor.remoteId = position.first as String
                scrollAnchor.offset = position.second
            } else if (currentRemotes.isEmpty()) {
                scrollAnchor.remoteId = null
                scrollAnchor.offset = 0
            }
        }
    }

    return gridState
}
