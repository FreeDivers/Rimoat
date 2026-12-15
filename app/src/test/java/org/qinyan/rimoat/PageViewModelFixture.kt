package org.qinyan.rimoat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.ui.viewmodel.*

/** Owns the independent page models used by navigation and screen interaction fixtures. */
class PageViewModelFixture(
    repository: RemoteRepository,
    transmitterManager: IrTransmitterManager,
    themePreferences: ThemePreferences,
    backupFiles: BackupFileStore? = null,
    loadBrands: suspend (Set<Int>) -> Map<Int, org.qinyan.rimoat.data.db.IrBrand> = { emptyMap() },
    learnerManager: IrLearnerManager? = null
) : ViewModel() {
    private val store = ViewModelStore()
    val home = RemoteListViewModel(
        repository = repository,
        transmitterManager = transmitterManager,
        loadBrands = loadBrands,
        homeCardSubtitleMode = themePreferences.homeCardSubtitleMode,
        learnerManager = learnerManager
    ).also { store.put("home", it) }
    val rooms = RoomViewModel(repository, home::onRoomEdited).also { store.put("rooms", it) }
    val trashModel = TrashViewModel(repository).also { store.put("trash", it) }
    val settings = SettingsViewModel(themePreferences, transmitterManager).also { store.put("settings", it) }
    val homeBackup = BackupViewModel(repository, backupFiles, themePreferences.isDynamicColorSupported).also { store.put("home_backup", it) }
    val backup = BackupViewModel(repository, backupFiles, themePreferences.isDynamicColorSupported).also { store.put("settings_backup", it) }
    override fun onCleared() { store.clear() }
}
