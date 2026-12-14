package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.result.ResultEffect
import androidx.navigation3.runtime.result.ResultEventBus
import org.qinyan.rimoat.i18n.UiText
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
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel

internal fun appDestinations(
    navigator: AppNavigator,
    resultBus: ResultEventBus,
    factories: AppViewModelFactories,
    cardFlight: CardFlightController,
    volumeKeyMapping: Boolean,
    externalOverlayActive: Boolean,
    onLanguageChanged: () -> Unit
) = entryProvider<NavKey> {
    entry<AppScreen.RemoteList>(clazzContentKey = AppScreen::navContentKey) {
        val listViewModel = viewModel<RemoteListViewModel>(factory = factories.remoteList)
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
            backupViewModel = viewModel(factory = factories.backup, key = "home_backup"),
            onSettingsClick = { navigator.pushScreen(AppScreen.Settings) },
            onRemoteClick = { id -> navigator.pushScreen(AppScreen.RemoteControl(id)) },
            onAddRemoteClick = { navigator.pushScreen(AppScreen.AddRemote()) },
            onBrandClick = { brand -> navigator.pushScreen(AppScreen.AddRemote(initialBrand = brand)) },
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
        SettingsScreen(
            onLanguageChanged = onLanguageChanged,
            viewModel = viewModel(factory = factories.settings),
            backupViewModel = viewModel(factory = factories.backup, key = "settings_backup"),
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
            factory = remember(factories, screen.initialBrand) {
                factories.addRemote(screen.initialBrand)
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
        RemoteControlScreen(
            viewModel = controlViewModel,
            onBack = { navigator.popTopScreen() },
            volumeKeyMappingEnabled = volumeKeyMapping,
            externalOverlayActive = externalOverlayActive
        )
    }
}
