package org.qinyan.rimoat

import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.getBrandsForApplianceType
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.learning.WizardDrafts
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.EditRemoteBrandViewModel
import org.qinyan.rimoat.ui.viewmodel.LauncherShortcutsViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.ui.viewmodel.RoomViewModel
import org.qinyan.rimoat.ui.viewmodel.SettingsViewModel
import org.qinyan.rimoat.ui.viewmodel.TrashViewModel

internal class AppViewModelFactories(private val app: IrRemoteApplication) {
    val remoteList by lazy {
        viewModelFactory {
            initializer {
                RemoteListViewModel(
                    repository = app.repository,
                    transmitterManager = app.transmitterManager,
                    loadBrands = app.irDatabaseRepository::getBrandsById,
                    searchCatalogBrands = app.irDatabaseRepository::searchBrands,
                    loadPopularBrands = app.irDatabaseRepository::getPopularBrands,
                    homeCardSubtitleMode = app.themePreferences.homeCardSubtitleMode
                )
            }
        }
    }

    fun rooms(onRoomEdited: (String?, String?) -> Unit) = viewModelFactory {
        initializer { RoomViewModel(app.repository, onRoomEdited) }
    }

    val trash by lazy { viewModelFactory { initializer { TrashViewModel(app.repository) } } }

    val settings by lazy {
        viewModelFactory { initializer { SettingsViewModel(app.themePreferences, app.transmitterManager) } }
    }

    val launcherShortcuts by lazy {
        viewModelFactory {
            initializer { LauncherShortcutsViewModel(app.repository, app.themePreferences, app.shortcuts) }
        }
    }

    val backup by lazy {
        viewModelFactory {
            initializer {
                BackupViewModel(app.repository, BackupFileStore(app), app.themePreferences.isDynamicColorSupported)
            }
        }
    }

    fun addRemote(initialBrand: IrBrand? = null) = viewModelFactory {
        initializer {
            AddRemoteViewModel(
                irDbRepository = app.irDatabaseRepository,
                remoteRepository = app.repository,
                transmitterManager = app.transmitterManager,
                savedStateHandle = createSavedStateHandle(),
                initialBrand = initialBrand
            )
        }
    }

    fun remoteControl(screen: AppScreen.RemoteControl) = viewModelFactory {
        initializer {
            RemoteControlViewModel(
                remoteId = screen.remoteId,
                initialProfile = app.repository.remotes.value.firstOrNull { it.id == screen.remoteId },
                repository = app.repository,
                transmitterManager = app.transmitterManager,
                learnerManager = app.learnerManager,
                acSignalEncoder = app.acSignals,
                commandExecutor = app.commands
            )
        }
    }

    fun editRemoteBrand(screen: AppScreen.EditRemoteBrand) = viewModelFactory {
        initializer {
            EditRemoteBrandViewModel(
                remoteId = screen.remoteId,
                repository = app.repository,
                loadBrandsForAppliance = app.irDatabaseRepository::getBrandsForApplianceType,
                loadBrandsById = app.irDatabaseRepository::getBrandsById
            )
        }
    }

    fun wizard(screen: AppScreen.CustomRemoteWizard) = viewModelFactory {
        initializer {
            CustomRemoteWizardViewModel(
                repository = app.repository,
                transmitterManager = app.transmitterManager,
                learnerManager = app.learnerManager,
                initialCategory = screen.category,
                draftFile = WizardDrafts.file(app.filesDir, screen.sessionId),
                brandLibrary = app.irDatabaseRepository,
                initialBrand = screen.initialBrand
            )
        }
    }
}
