package org.qinyan.rimoat

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.ShortcutSelectionMode
import org.qinyan.rimoat.data.ThemePreferences

internal class ShortcutSync(
    private val repository: RemoteRepository,
    private val themePreferences: ThemePreferences,
    private val shortcuts: RemoteShortcutManager,
    private val applicationScope: CoroutineScope
) {
    private data class ShortcutEntrySignature(
        val id: String,
        val name: String,
        val isFavorite: Boolean,
        val iconKey: String
    )

    private data class ShortcutSyncSignature(
        val entries: List<ShortcutEntrySignature>,
        val mode: ShortcutSelectionMode,
        val manualIds: Set<String>
    )

    private val shortcutMutex = Mutex()
    private var lastSyncedShortcutSignature: ShortcutSyncSignature? = null

    private suspend fun syncCurrentShortcuts(forcePlatformCheck: Boolean = false) {
        repository.awaitLoaded()
        val profiles = repository.remotes.value
        val mode = themePreferences.shortcutMode.value
        val manualIds = themePreferences.manualShortcutIds.value
        val effectiveManualIds = if (mode == ShortcutSelectionMode.MANUAL) manualIds else null
        val entries = profiles
            .sortedWith(compareByDescending<org.qinyan.rimoat.data.RemoteProfile> { it.isFavorite }.thenByDescending { it.lastUsedAt })
            .map {
                ShortcutEntrySignature(
                    id = it.id,
                    name = it.name,
                    isFavorite = it.isFavorite,
                    iconKey = org.qinyan.rimoat.data.shortcutIconKey(it)
                )
            }
        val signature = ShortcutSyncSignature(entries, mode, if (mode == ShortcutSelectionMode.MANUAL) manualIds else emptySet())
        shortcutMutex.withLock {
            if (!forcePlatformCheck && signature == lastSyncedShortcutSignature) return@withLock
            shortcuts.sync(profiles, effectiveManualIds)
                .onSuccess { lastSyncedShortcutSignature = signature }
                .onFailure { android.util.Log.w("RimoatShortcuts", "Shortcut sync deferred", it) }
        }
    }

    fun refresh() {
        applicationScope.launch { syncCurrentShortcuts(forcePlatformCheck = true) }
    }

    fun start() {
        applicationScope.launch {
            repository.awaitLoaded()
            combine(
                repository.remotes,
                themePreferences.shortcutMode,
                themePreferences.manualShortcutIds
            ) { _, _, _ -> Unit }.collect { syncCurrentShortcuts() }
        }
    }
}
