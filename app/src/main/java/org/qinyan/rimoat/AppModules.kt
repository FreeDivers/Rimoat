package org.qinyan.rimoat

import android.app.Application
import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import org.koin.core.Koin
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.qinyan.rimoat.data.AcSignalStore
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.ui.HapticHelper
import org.qinyan.rimoat.widget.WidgetEntryPoint
import org.qinyan.rimoat.widget.WidgetRuntime

/** One isolated graph per Application, shared by foreground and background entry points. */
internal fun applicationGraph(application: Application): Koin = koinApplication {
    modules(module { single<Context> { application } }, hardwareModule(), storageModule(), entryModule())
}.koin

private fun hardwareModule() = module {
    single { IrTransmitterManager(get(), onTransmissionConfirmed = HapticHelper::performTransmissionConfirmed) }
    single { IrLearnerManager(get<Context>()) }
}

private fun storageModule() = module {
    singleOf(::ThemePreferences)
    singleOf(::AcSignalStore)
    single { IrDatabaseRepository(get(), get<AcSignalStore>()) }
    single {
        val catalog = get<IrDatabaseRepository>()
        RemoteRepository(get(), acSignals = get<AcSignalStore>(), upgradeCatalog = catalog::upgradeProfile)
    }
    singleOf(::BackupFileStore)
    singleOf(::RemoteShortcutManager)
    single { RemoteCommandJournal(File(get<Context>().filesDir, "remote-commands.json")) }
    single {
        val repository = get<RemoteRepository>()
        val transmitterManager = get<IrTransmitterManager>()
        RemoteCommandExecutor(
            readProfile = { id -> repository.awaitLoaded(); repository.getRemote(id) },
            commitSettings = repository::updateAcSettings,
            encoder = get<AcSignalStore>(),
            route = transmitterManager::currentTransmitterTypeAfterCheck,
            transmit = { signals, owner, route, before ->
                transmitterManager.transmitWithReceipt(signals, owner, route, before).getOrThrow()
            },
            journal = get()
        )
    }
}

private fun entryModule() = module {
    single { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    singleOf(::ShortcutSync)
    singleOf(::WidgetRuntime)
    singleOf(::WidgetEntryPoint)
    singleOf(::AppStartup)
    single { get<Context>().filesDir }
    singleOf(::AppViewModelFactories)
    singleOf(::MainEntryPoint)
}

internal class MainEntryPoint(
    val repository: RemoteRepository,
    val themePreferences: ThemePreferences,
    val transmitterManager: IrTransmitterManager,
    val learnerManager: IrLearnerManager,
    val irDatabaseRepository: IrDatabaseRepository,
    val factories: AppViewModelFactories,
    val startup: AppStartup
)
