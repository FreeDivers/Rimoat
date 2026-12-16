package org.qinyan.rimoat

import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.io.File
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.LaunchPreferences
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.getBrandsForApplianceType
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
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

internal class AppViewModelFactories(
    private val repository: RemoteRepository,
    private val transmitterManager: IrTransmitterManager,
    private val learnerManager: IrLearnerManager,
    private val themePreferences: ThemePreferences,
    private val launchPreferences: LaunchPreferences,
    private val irDatabaseRepository: IrDatabaseRepository,
    private val acSignals: AcSignalStore,
    private val commands: RemoteCommandExecutor,
    private val shortcuts: RemoteShortcutManager,
    private val backupFiles: BackupFileStore,
    private val filesDir: File
) {
    val remoteList by lazy {
        viewModelFactory {
            initializer {
                RemoteListViewModel(
                    repository = repository,
                    transmitterManager = transmitterManager,
                    loadBrands = irDatabaseRepository::getBrandsById,
                    searchCatalogBrands = irDatabaseRepository::searchBrands,
                    loadPopularBrands = irDatabaseRepository::getPopularBrands,
                    homeCardSubtitleMode = themePreferences.homeCardSubtitleMode,
                    learnerManager = learnerManager,
                    searchCatalogModels = { query, limit ->
                        irDatabaseRepository.searchModels(searchQuery = query, limit = limit)
                    }
                )
            }
        }
    }

    fun rooms(onRoomEdited: (String?, String?) -> Unit) = viewModelFactory {
        initializer { RoomViewModel(repository, onRoomEdited) }
    }

    val trash by lazy { viewModelFactory { initializer { TrashViewModel(repository) } } }

    val settings by lazy {
        viewModelFactory {
            initializer { SettingsViewModel(themePreferences, transmitterManager, launchPreferences) }
        }
    }

    val launcherShortcuts by lazy {
        viewModelFactory {
            initializer { LauncherShortcutsViewModel(repository, themePreferences, shortcuts) }
        }
    }

    val backup by lazy {
        viewModelFactory {
            initializer {
                BackupViewModel(repository, backupFiles, themePreferences.isDynamicColorSupported)
            }
        }
    }

    fun addRemote(
        initialBrand: IrBrand? = null,
        initialCategoryId: Int? = null,
        initialRemoteId: String? = null
    ) = viewModelFactory {
        initializer {
            AddRemoteViewModel(
                irDbRepository = irDatabaseRepository,
                remoteRepository = repository,
                transmitterManager = transmitterManager,
                savedStateHandle = createSavedStateHandle(),
                initialBrand = initialBrand,
                initialCategoryId = initialCategoryId,
                initialRemoteId = initialRemoteId
            )
        }
    }

    fun remoteControl(screen: AppScreen.RemoteControl) = viewModelFactory {
        initializer {
            RemoteControlViewModel(
                remoteId = screen.remoteId,
                initialProfile = repository.remotes.value.firstOrNull { it.id == screen.remoteId },
                repository = repository,
                transmitterManager = transmitterManager,
                learnerManager = learnerManager,
                acSignalEncoder = acSignals,
                commandExecutor = commands,
                irCatalog = irDatabaseRepository
            )
        }
    }

    fun editRemoteBrand(screen: AppScreen.EditRemoteBrand) = viewModelFactory {
        initializer {
            EditRemoteBrandViewModel(
                remoteId = screen.remoteId,
                repository = repository,
                loadBrandsForAppliance = irDatabaseRepository::getBrandsForApplianceType,
                loadBrandsById = irDatabaseRepository::getBrandsById
            )
        }
    }

    fun wizard(screen: AppScreen.CustomRemoteWizard) = viewModelFactory {
        initializer {
            CustomRemoteWizardViewModel(
                repository = repository,
                transmitterManager = transmitterManager,
                learnerManager = learnerManager,
                initialCategory = screen.category,
                draftFile = WizardDrafts.file(filesDir, screen.sessionId),
                brandLibrary = irDatabaseRepository,
                initialBrand = screen.initialBrand
            )
        }
    }
}
