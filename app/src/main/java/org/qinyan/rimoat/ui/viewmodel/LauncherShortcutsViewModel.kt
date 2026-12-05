package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.flow.StateFlow
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.ShortcutSelectionMode
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.planRemoteShortcuts

class LauncherShortcutsViewModel(
    repository: RemoteRepository,
    private val themePreferences: ThemePreferences,
    val maxShortcutCount: Int
) : OperationViewModel() {
    constructor(
        repository: RemoteRepository,
        themePreferences: ThemePreferences,
        shortcutManager: RemoteShortcutManager
    ) : this(repository, themePreferences, shortcutManager.maxRemoteShortcutCount())

    val remotes: StateFlow<List<RemoteProfile>> = repository.remotes
    val shortcutMode: StateFlow<ShortcutSelectionMode> = themePreferences.shortcutMode
    val manualShortcutIds: StateFlow<Set<String>> = themePreferences.manualShortcutIds

    fun setMode(mode: ShortcutSelectionMode) {
        if (mode == ShortcutSelectionMode.MANUAL && !themePreferences.hasManualShortcutSelection.value) {
            val autoSelected = planRemoteShortcuts(remotes.value, emptyList(), maxShortcutCount)
                .dynamic
                .mapTo(linkedSetOf()) { it.id }
            themePreferences.enableManualShortcuts(autoSelected)
        } else {
            themePreferences.setShortcutMode(mode)
        }
    }

    fun toggleRemote(remoteId: String) {
        if (remoteId.isBlank()) return
        val activeIds = remotes.value.mapTo(mutableSetOf()) { it.id }
        if (remoteId !in activeIds) return
        val current = manualShortcutIds.value.filterTo(linkedSetOf()) { it in activeIds }
        if (remoteId in current) {
            current.remove(remoteId)
            themePreferences.setManualShortcutIds(current)
        } else if (current.size < maxShortcutCount) {
            current.add(remoteId)
            themePreferences.setManualShortcutIds(current)
        }
    }
}
