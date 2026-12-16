package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.result.ResultEffect
import androidx.navigation3.runtime.result.ResultEventBus
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcTimerOptions
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.components.AcTimerBottomSheet
import org.qinyan.rimoat.ui.components.LocalTimerNowMillis
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardScreen
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.screens.AboutScreen
import org.qinyan.rimoat.ui.screens.AddRemoteScreen
import org.qinyan.rimoat.ui.screens.LauncherShortcutsScreen
import org.qinyan.rimoat.ui.screens.OpenSourceLicensesScreen
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.screens.RemoteListScreen
import org.qinyan.rimoat.ui.screens.RoomManagementScreen
import org.qinyan.rimoat.ui.screens.SettingsScreen
import org.qinyan.rimoat.ui.screens.TrashScreen
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.BackupViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import org.qinyan.rimoat.widget.WidgetRuntime

internal fun appDestinations(
    navigator: AppNavigator,
    resultBus: ResultEventBus,
    factories: AppViewModelFactories,
    cardFlight: CardFlightController,
    volumeKeyMapping: Boolean,
    externalOverlayActive: Boolean,
    onLanguageChanged: () -> Unit,
    pendingWidgetTimerRemoteIdState: State<String?>? = null,
    onConsumeWidgetTimer: () -> Unit = {},
    repository: RemoteRepository? = null,
    widgets: WidgetRuntime? = null
) = entryProvider<NavKey> {
    entry<AppScreen.RemoteList>(clazzContentKey = AppScreen::navContentKey) {
        val listViewModel = viewModel<RemoteListViewModel>(factory = factories.remoteList)
        val homeBackupViewModel = viewModel<BackupViewModel>(factory = factories.backup, key = "home_backup")
        if (repository != null && widgets != null) {
            ObservePortableBackupRestore(homeBackupViewModel, repository, widgets)
        }
        ResultEffect<HomeNavigationEvent>(resultBus) { event ->
            when (event) {
                is HomeNavigationEvent.RemoteCreated ->
                    listViewModel.ensureVisibleForCreatedRemote(event.profile)
                is HomeNavigationEvent.RoomEdited ->
                    listViewModel.onRoomEdited(event.oldName, event.newName)
                HomeNavigationEvent.ShortcutUnavailable ->
                    listViewModel.reportError(UiText.resource(R.string.shortcut_unavailable))
            }
        }
        RemoteListScreen(
            viewModel = listViewModel,
            backupViewModel = homeBackupViewModel,
            onSettingsClick = { navigator.pushScreen(AppScreen.Settings) },
            onRemoteClick = { id -> navigator.pushScreen(AppScreen.RemoteControl(id)) },
            onAddRemoteClick = { navigator.pushScreen(AppScreen.AddRemote()) },
            onBrandClick = { brand -> navigator.pushScreen(AppScreen.AddRemote(initialBrand = brand)) },
            onCatalogModelClick = { model ->
                navigator.pushScreen(
                    AppScreen.AddRemote(
                        initialBrand = model.toCatalogBrand(),
                        initialCategoryId = model.categoryId,
                        initialRemoteId = model.remoteId
                    )
                )
            },
            onLearnBrandClick = { brand ->
                navigator.pushScreen(AppScreen.CustomRemoteWizard(initialBrand = brand))
            },
            onEditBrandClick = { id ->
                navigator.pushScreen(AppScreen.EditRemoteBrand(id))
            },
            onManageRoomsClick = { navigator.pushScreen(AppScreen.Rooms) },
            onSearchNavigationStarting = navigator::armSearchNavigation,
            onLearnRemoteClick = { navigator.pushScreen(AppScreen.CustomRemoteWizard()) },
            flightRemoteId = cardFlight.flightRemoteId,
            hideFlightTarget = cardFlight.hideFlightTarget,
            highlightedRemoteId = cardFlight.highlightedRemoteId,
            onFlightTargetReady = cardFlight::onTargetReady,
            onFlightScrollCompleted = cardFlight::onScrollCompleted,
            onHighlightFinished = cardFlight::onHighlightFinished
        )
    }
    entry<AppScreen.Rooms>(clazzContentKey = AppScreen::navContentKey) {
        val roomFactory = remember(factories, resultBus) {
            factories.rooms { oldName, newName ->
                resultBus.sendResult<HomeNavigationEvent>(
                    HomeNavigationEvent.RoomEdited(oldName, newName)
                )
            }
        }
        RoomManagementScreen(
            viewModel = viewModel(factory = roomFactory),
            onBack = { navigator.popTopScreen() }
        )
    }
    entry<AppScreen.Trash>(clazzContentKey = AppScreen::navContentKey) {
        TrashScreen(
            viewModel = viewModel(factory = factories.trash),
            onBack = { navigator.popTopScreen() }
        )
    }
    entry<AppScreen.Settings>(clazzContentKey = AppScreen::navContentKey) {
        val settingsBackupViewModel = viewModel<BackupViewModel>(factory = factories.backup, key = "settings_backup")
        if (repository != null && widgets != null) {
            ObservePortableBackupRestore(settingsBackupViewModel, repository, widgets)
        }
        SettingsScreen(
            onLanguageChanged = onLanguageChanged,
            viewModel = viewModel(factory = factories.settings),
            backupViewModel = settingsBackupViewModel,
            onBack = { navigator.popTopScreen() },
            onLauncherShortcutsClick = { navigator.pushScreen(AppScreen.LauncherShortcuts) },
            onRoomsClick = { navigator.pushScreen(AppScreen.Rooms) },
            onTrashClick = { navigator.pushScreen(AppScreen.Trash) },
            onAboutClick = { navigator.pushScreen(AppScreen.About) }
        )
    }
    entry<AppScreen.LauncherShortcuts>(clazzContentKey = AppScreen::navContentKey) {
        LauncherShortcutsScreen(
            viewModel = viewModel(factory = factories.launcherShortcuts),
            onBack = { navigator.popTopScreen() }
        )
    }
    entry<AppScreen.About>(clazzContentKey = AppScreen::navContentKey) {
        AboutScreen(
            onBack = { navigator.popTopScreen() },
            onLicensesClick = { navigator.pushScreen(AppScreen.OpenSourceLicenses) }
        )
    }
    entry<AppScreen.OpenSourceLicenses>(clazzContentKey = AppScreen::navContentKey) {
        OpenSourceLicensesScreen(onBack = { navigator.popTopScreen() })
    }
    entry<AppScreen.EditRemoteBrand>(clazzContentKey = AppScreen::navContentKey) { screen ->
        val editBrandViewModel = viewModel<org.qinyan.rimoat.ui.viewmodel.EditRemoteBrandViewModel>(
            factory = remember(factories, screen) {
                factories.editRemoteBrand(screen)
            }
        )
        org.qinyan.rimoat.ui.screens.EditRemoteBrandScreen(
            viewModel = editBrandViewModel,
            onBack = { navigator.popTopScreen() }
        )
    }
    entry<AppScreen.AddRemote>(clazzContentKey = AppScreen::navContentKey) { screen ->
        val addViewModel = viewModel<AddRemoteViewModel>(
            factory = remember(factories, screen.initialBrand, screen.initialCategoryId, screen.initialRemoteId) {
                factories.addRemote(
                    initialBrand = screen.initialBrand,
                    initialCategoryId = screen.initialCategoryId,
                    initialRemoteId = screen.initialRemoteId
                )
            }
        )
        AddRemoteScreen(
            viewModel = addViewModel,
            onBack = { navigator.popTopScreen() },
            onRemoteCreated = { profile -> navigator.completeRemoteCreation(profile) },
            onRemoteCreatedWithBounds = { profile, startBounds, brandLabel ->
                navigator.completeRemoteCreation(profile, startBounds, brandLabel)
            },
            hideConfirmPreviewCard = cardFlight.hideFlightTarget
        )
    }
    entry<AppScreen.CustomRemoteWizard>(clazzContentKey = AppScreen::navContentKey) { screen ->
        val wizardViewModel = viewModel<CustomRemoteWizardViewModel>(
            factory = remember(factories, screen) { factories.wizard(screen) }
        )
        CustomRemoteWizardScreen(
            viewModel = wizardViewModel,
            routeKey = screen,
            rotationScreenKey = "wizard:${screen.sessionId}",
            onBack = { navigator.popTopScreen() },
            onRemoteCreated = { profile -> navigator.completeRemoteCreation(profile) },
            onRemoteCreatedWithBounds = { profile, startBounds, brandLabel ->
                navigator.completeRemoteCreation(profile, startBounds, brandLabel)
            },
            hideReviewPreviewCard = cardFlight.hideFlightTarget
        )
    }
    entry<AppScreen.RemoteControl>(clazzContentKey = AppScreen::navContentKey) { screen ->
        val controlViewModel = viewModel<RemoteControlViewModel>(
            factory = remember(factories, screen) { factories.remoteControl(screen) }
        )
        val remote by controlViewModel.remoteProfile.collectAsStateWithLifecycle()
        val isRepositoryLoaded by controlViewModel.isRepositoryLoaded.collectAsStateWithLifecycle()
        val acState by controlViewModel.acState.collectAsStateWithLifecycle()
        val isDemonstrating by controlViewModel.isDemonstrating.collectAsStateWithLifecycle()
        val isLearningMode by controlViewModel.isLearningMode.collectAsStateWithLifecycle()
        val timerOptions = remember(remote?.category, remote?.useStaticAcButtons, remote?.acProtocolId, acState.powerOn) {
            val profile = remote
            if (profile != null && profile.category == DeviceCategory.AC && !profile.useStaticAcButtons) {
                profile.acProtocolId?.let { AcTimerOptions.forProtocol(it, acState.powerOn) }.orEmpty()
            } else {
                emptyList()
            }
        }
        var showWidgetTimerSheet by rememberSaveable(screen.remoteId) { mutableStateOf(false) }
        val pendingWidgetTimerRemoteId = pendingWidgetTimerRemoteIdState?.value

        LaunchedEffect(isLearningMode) {
            if (isLearningMode) showWidgetTimerSheet = false
        }
        LaunchedEffect(pendingWidgetTimerRemoteId, screen.remoteId, remote, isRepositoryLoaded, timerOptions, isLearningMode) {
            if (pendingWidgetTimerRemoteId != screen.remoteId) return@LaunchedEffect
            val profile = remote
            if (profile == null) {
                if (isRepositoryLoaded) onConsumeWidgetTimer()
                return@LaunchedEffect
            }
            if (!isLearningMode && timerOptions.size >= 2) {
                showWidgetTimerSheet = true
            }
            onConsumeWidgetTimer()
        }

        val widgetTimerVisible = showWidgetTimerSheet && timerOptions.size >= 2
        RemoteControlScreen(
            viewModel = controlViewModel,
            onBack = { navigator.popTopScreen() },
            volumeKeyMappingEnabled = volumeKeyMapping,
            externalOverlayActive = externalOverlayActive || widgetTimerVisible
        )

        if (widgetTimerVisible) {
            val timerClock = LocalTimerNowMillis.current ?: controlViewModel.timerNowMillis
            if (timerClock != null) {
                AcTimerBottomSheet(
                    options = timerOptions,
                    currentMinutes = acState.timerMinutes,
                    powerOn = acState.powerOn,
                    onDismiss = { showWidgetTimerSheet = false },
                    onSend = { minutes -> controlViewModel.performAcAction(AcAction.TIMER, minutes) },
                    nowMillis = timerClock,
                    committedSettings = acState,
                    isDemonstrating = isDemonstrating
                )
            } else {
                AcTimerBottomSheet(
                    options = timerOptions,
                    currentMinutes = acState.timerMinutes,
                    powerOn = acState.powerOn,
                    onDismiss = { showWidgetTimerSheet = false },
                    onSend = { minutes -> controlViewModel.performAcAction(AcAction.TIMER, minutes) },
                    committedSettings = acState,
                    isDemonstrating = isDemonstrating
                )
            }
        }
    }
}

@Composable
private fun ObservePortableBackupRestore(
    backupViewModel: BackupViewModel,
    repository: RemoteRepository,
    widgets: WidgetRuntime
) {
    val pendingImport by backupViewModel.pendingImport.collectAsStateWithLifecycle()
    val transferBusy by backupViewModel.transferBusy.collectAsStateWithLifecycle()
    val transferMessage by backupViewModel.transferMessage.collectAsStateWithLifecycle()
    var pendingBackup by remember { mutableStateOf<RemoteBackup?>(null) }

    LaunchedEffect(pendingImport) {
        if (pendingImport != null) {
            pendingBackup = pendingImport?.backup
        }
    }

    LaunchedEffect(pendingImport, transferBusy, transferMessage) {
        val candidate = pendingBackup ?: return@LaunchedEffect
        if (pendingImport == null && !transferBusy) {
            pendingBackup = null
            if (transferMessage != null) {
                val hasPortableExtras = candidate.widgetBindings.isNotEmpty() ||
                    candidate.preferences?.touchpadEnabledRemoteIds?.isNotEmpty() == true
                if (hasPortableExtras) {
                    val activeIds = repository.remotes.value.mapTo(HashSet()) { it.id }
                    widgets.restorePortableBackup(candidate, activeIds)
                }
            }
        }
    }
}
