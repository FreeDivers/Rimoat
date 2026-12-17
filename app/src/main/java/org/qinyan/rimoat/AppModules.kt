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
import org.qinyan.rimoat.data.LaunchPreferences
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandJournal
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.RemoteTouchpadPreferences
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
    singleOf(::LaunchPreferences)
    singleOf(::AcSignalStore)
    single { IrDatabaseRepository(get(), get<AcSignalStore>()) }
    single {
        val catalog = get<IrDatabaseRepository>()
        RemoteRepository(get(), acSignals = get<AcSignalStore>(), upgradeCatalog = catalog::upgradeProfile)
    }
    singleOf(::BackupFileStore)
    singleOf(::RemoteShortcutManager)
    single {
        RemoteCommandJournal(
            file = File(get<Context>().filesDir, "remote-commands.json"),
            syncScope = get()
        )
    }
    single {
        RemoteCommandExecutor.create(
            repository = get(),
            encoder = get<AcSignalStore>(),
            transmitterManager = get(),
            journal = get(),
            invalidationScope = get()
        )
    }
}

private fun entryModule() = module {
    single { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    singleOf(::ShortcutSync)
    singleOf(::WidgetRuntime)
    singleOf(::WidgetEntryPoint)
    single {
        val context: Context = get()
        val scope: CoroutineScope = get()
        val repository: RemoteRepository = get()
        val themePreferences: ThemePreferences = get()
        val shortcutSync: ShortcutSync = get()
        val widgetRuntime: WidgetRuntime = get()
        val commandJournal: RemoteCommandJournal = get()
        registerPermanentDeletionCleanup(
            context = context,
            scope = scope,
            repository = repository,
            themePreferences = themePreferences,
            shortcutSync = shortcutSync,
            widgetRuntime = widgetRuntime,
            commandJournal = commandJournal
        )
        AppStartup(
            context = context,
            applicationScope = scope,
            shortcuts = shortcutSync,
            widgets = widgetRuntime,
            acSignals = get(),
            transmitterManager = get(),
            learnerManager = get()
        )
    }
    single { get<Context>().filesDir }
    singleOf(::AppViewModelFactories)
    singleOf(::MainEntryPoint)
}

internal fun registerPermanentDeletionCleanup(
    context: Context,
    scope: CoroutineScope,
    repository: RemoteRepository,
    themePreferences: ThemePreferences,
    shortcutSync: ShortcutSync,
    widgetRuntime: WidgetRuntime,
    commandJournal: RemoteCommandJournal? = null
): (Set<String>) -> Unit {
    val listener: (Set<String>) -> Unit = { deletedIds ->
        if (deletedIds.isNotEmpty()) {
            RemoteTouchpadPreferences.get(context).removeAll(deletedIds)
            val currentManual = themePreferences.manualShortcutIds.value
            val remainingManual = currentManual - deletedIds
            if (remainingManual != currentManual) {
                themePreferences.setManualShortcutIds(remainingManual)
            }
            shortcutSync.refresh()
            scope.launch {
                if (commandJournal != null) {
                    runCatching { commandJournal.removeRemotes(deletedIds) }
                }
                runCatching { widgetRuntime.pruneDeletedRemotes(deletedIds) }
            }
        }
    }
    repository.addPermanentDeletionListener(listener)
    return listener
}

internal class MainEntryPoint(
    val repository: RemoteRepository,
    val themePreferences: ThemePreferences,
    val launchPreferences: LaunchPreferences,
    val transmitterManager: IrTransmitterManager,
    val learnerManager: IrLearnerManager,
    val irDatabaseRepository: IrDatabaseRepository,
    val factories: AppViewModelFactories,
    val startup: AppStartup,
    val widgets: WidgetRuntime
)
