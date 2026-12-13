package org.qinyan.rimoat

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.result.ResultEffect
import androidx.navigation3.runtime.result.ResultEventBus
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent
import kotlin.math.roundToInt
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.isExternalIrActive
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.components.ExternalUsbPermissionHost
import org.qinyan.rimoat.ui.components.ScreenRotationHost
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardScreen
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.SHARED_AXIS_ENTER_OFFSET_FRACTION
import org.qinyan.rimoat.ui.motion.isLifecycleResumed
import org.qinyan.rimoat.ui.screens.AboutScreen
import org.qinyan.rimoat.ui.screens.AddRemoteScreen
import org.qinyan.rimoat.ui.screens.LauncherShortcutsScreen
import org.qinyan.rimoat.ui.screens.OpenSourceLicensesScreen
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.screens.RemoteListScreen
import org.qinyan.rimoat.ui.screens.RoomManagementScreen
import org.qinyan.rimoat.ui.screens.SettingsScreen
import org.qinyan.rimoat.ui.screens.TrashScreen
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.LocalExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel

internal const val NAV_VIEW_MODEL_STORE_KEY = "org.qinyan.rimoat.nav3.ViewModelStoreProvider"

@Composable
internal fun AppNavHost(
    app: IrRemoteApplication,
    widgetDestination: AppScreen?,
    onWidgetDestinationConsumed: () -> Unit
) {
    val repository = app.repository
    val transmitterManager = app.transmitterManager
    val themePreferences = app.themePreferences
    val factories = remember(app) { AppViewModelFactories(app) }
    val backStack = rememberNavBackStack(AppScreen.RemoteList)
    val resultBus = remember { ResultEventBus() }
    val leaveCoordinator = remember { NavigationLeaveCoordinator() }
    val cardFlight = rememberCardFlightController(app)

    val searchHandoffArmed = remember { object { var value = false } }
    var searchHandoffTarget by remember { mutableStateOf<AppScreen?>(null) }

    val currentKey = backStack.lastOrNull()

    fun pushScreen(destination: AppScreen) {
        val fromSearch = searchHandoffArmed.value &&
            currentKey == AppScreen.RemoteList &&
            destination != AppScreen.RemoteList
        searchHandoffArmed.value = false
        searchHandoffTarget = if (fromSearch) destination else null
        AppBackStackOperations.push(backStack, destination)
    }

    fun popTopScreen() {
        searchHandoffArmed.value = false
        searchHandoffTarget = null
        val popped = AppBackStackOperations.pop(backStack)
        if (popped != null) {
            leaveCoordinator.onEntryPopped(popped)
        }
    }

    fun returnToHome(runPopCleanup: Boolean = true) {
        searchHandoffArmed.value = false
        searchHandoffTarget = null
        val poppedKeys = backStack.drop(1).reversed()
        AppBackStackOperations.returnToRoot(backStack)
        if (runPopCleanup) {
            poppedKeys.forEach(leaveCoordinator::onEntryPopped)
        }
    }

    fun applyExternalDestination(destination: AppScreen) {
        searchHandoffArmed.value = false
        searchHandoffTarget = null
        val target = if (destination is AppScreen.RemoteControl &&
            repository.remotes.value.none { it.id == destination.remoteId }
        ) {
            resultBus.sendResult<HomeNavigationEvent>(HomeNavigationEvent.ShortcutUnavailable)
            AppScreen.RemoteList
        } else {
            destination
        }
        val previousTop = backStack.lastOrNull()
        val poppedKeys = if (previousTop != target) backStack.drop(1).reversed() else emptyList()
        AppBackStackOperations.replaceWithExternalDestination(backStack, target)
        poppedKeys.forEach(leaveCoordinator::onEntryPopped)
    }

    fun completeRemoteCreation(
        profile: RemoteProfile,
        startBounds: androidx.compose.ui.geometry.Rect? = null,
        brandLabel: String? = null
    ) {
        resultBus.sendResult<HomeNavigationEvent>(HomeNavigationEvent.RemoteCreated(profile))
        if (startBounds != null) {
            cardFlight.startFlight(profile, startBounds, brandLabel)
        }
        returnToHome(runPopCleanup = false)
    }

    LaunchedEffect(widgetDestination) {
        val destination = widgetDestination ?: return@LaunchedEffect
        repository.awaitLoaded()
        val intercepted = leaveCoordinator.interceptExternalNavigation(
            currentKey = backStack.lastOrNull(),
            destination = destination,
            onProceed = { applyExternalDestination(destination) }
        )
        if (!intercepted) {
            applyExternalDestination(destination)
        }
        onWidgetDestinationConsumed()
    }

    val transmitterType by transmitterManager.transmitterType.collectAsStateWithLifecycle()
    val isTransmitterReady by transmitterManager.isReady.collectAsStateWithLifecycle()
    val isTransmitterMock by transmitterManager.forceMockMode.collectAsStateWithLifecycle()
    val volumeKeyMapping by themePreferences.volumeKeyMapping.collectAsStateWithLifecycle()
    val homeCardSubtitleMode by themePreferences.homeCardSubtitleMode.collectAsStateWithLifecycle()
    val learnerType by app.learnerManager.learnerType.collectAsStateWithLifecycle()
    val isLearnerAvailable by app.learnerManager.isAvailable.collectAsStateWithLifecycle()
    val isLearnerMock by app.learnerManager.forceMockMode.collectAsStateWithLifecycle()
    val isExternalConnected = isExternalIrActive(
        transmitterType = transmitterType,
        isTransmitterReady = isTransmitterReady,
        isTransmitterForceMock = isTransmitterMock,
        learnerType = learnerType,
        isLearnerAvailable = isLearnerAvailable,
        isLearnerForceMock = isLearnerMock
    )

    var rotationPromptVisible by remember { mutableStateOf(false) }
    val motion = AppMotion.current
    val layoutDirection = LocalLayoutDirection.current
    val horizontalDirection = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f

    val activityViewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current)
    val navViewModelStoreProvider = remember(activityViewModelStoreOwner) {
        ViewModelStoreProvider(
            parentOwner = activityViewModelStoreOwner,
            parentKey = NAV_VIEW_MODEL_STORE_KEY
        )
    }

    CompositionLocalProvider(LocalNavigationLeaveCoordinator provides leaveCoordinator) {
        CardFlightHost(
            controller = cardFlight,
            isHomeActive = currentKey == AppScreen.RemoteList,
            homeCardSubtitleMode = homeCardSubtitleMode,
            loadBrand = { id -> app.irDatabaseRepository.getBrandsById(setOf(id))[id] }
        ) {
            ExternalUsbPermissionHost(
                themePreferences = themePreferences,
                transmitterManager = transmitterManager,
                externalPromptBlocking = rotationPromptVisible || leaveCoordinator.isBlockingPromptVisible
            ) { usbPromptActive ->
                ScreenRotationHost(
                    themePreferences = themePreferences,
                    isExternalIrConnected = isExternalConnected,
                    deferPrompt = usbPromptActive,
                    onPromptVisibilityChanged = { rotationPromptVisible = it }
                ) {
                    NavDisplay(
                        backStack = backStack,
                        onBack = { popTopScreen() },
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(navViewModelStoreProvider),
                            rememberNavEntryInteractionGuardDecorator()
                        ),
                        transitionSpec = {
                            val targetKey = targetState.entries.lastOrNull()?.contentKey
                            val isSearchEnter = searchHandoffTarget != null &&
                                targetKey == searchHandoffTarget?.navContentKey()
                            if (isSearchEnter) {
                                ContentTransform(
                                    targetContentEnter = slideInHorizontally(AppMotion.pageSpatialSpec()) { width ->
                                        (horizontalDirection * width * SHARED_AXIS_ENTER_OFFSET_FRACTION).roundToInt()
                                    },
                                    initialContentExit = fadeOut(snap()),
                                    targetContentZIndex = 2f
                                )
                            } else {
                                ContentTransform(
                                    targetContentEnter = slideInHorizontally(AppMotion.pageSpatialSpec()) { width ->
                                        (horizontalDirection * width).roundToInt()
                                    },
                                    initialContentExit = slideOutHorizontally(AppMotion.pageSpatialSpec()) { width ->
                                        (-horizontalDirection * width * 0.25f).roundToInt()
                                    },
                                    targetContentZIndex = 2f
                                )
                            }
                        },
                        popTransitionSpec = {
                            val targetKey = targetState.entries.lastOrNull()?.contentKey
                            if (cardFlight.hideFlightTarget && targetKey == AppScreen.RemoteList.navContentKey()) {
                                ContentTransform(
                                    targetContentEnter = EnterTransition.None,
                                    initialContentExit = fadeOut(motion.defaultEffectsSpec()),
                                    targetContentZIndex = -1f
                                )
                            } else {
                                ContentTransform(
                                    targetContentEnter = slideInHorizontally(AppMotion.pageSpatialSpec()) { width ->
                                        (-horizontalDirection * width * 0.25f).roundToInt()
                                    },
                                    initialContentExit = slideOutHorizontally(AppMotion.pageSpatialSpec()) { width ->
                                        (horizontalDirection * width).roundToInt()
                                    },
                                    targetContentZIndex = -1f
                                )
                            }
                        },
                        predictivePopTransitionSpec = { swipeEdge ->
                            val swipeDirection = if (swipeEdge == NavigationEvent.EDGE_RIGHT) -1f else 1f
                            ContentTransform(
                                targetContentEnter = slideInHorizontally(tween(easing = LinearEasing)) { width ->
                                    (-swipeDirection * width * 0.25f).roundToInt()
                                },
                                initialContentExit = slideOutHorizontally(tween(easing = LinearEasing)) { width ->
                                    (swipeDirection * width).roundToInt()
                                },
                                targetContentZIndex = -1f
                            )
                        },
                        entryProvider = entryProvider {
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
                                    onSettingsClick = { pushScreen(AppScreen.Settings) },
                                    onRemoteClick = { id -> pushScreen(AppScreen.RemoteControl(id)) },
                                    onAddRemoteClick = { pushScreen(AppScreen.AddRemote()) },
                                    onBrandClick = { brand -> pushScreen(AppScreen.AddRemote(initialBrand = brand)) },
                                    onLearnBrandClick = { brand ->
                                        pushScreen(AppScreen.CustomRemoteWizard(initialBrand = brand))
                                    },
                                    onEditBrandClick = { id ->
                                        pushScreen(AppScreen.EditRemoteBrand(id))
                                    },
                                    onManageRoomsClick = { pushScreen(AppScreen.Rooms) },
                                    onSearchNavigationStarting = { searchHandoffArmed.value = true },
                                    onLearnRemoteClick = { pushScreen(AppScreen.CustomRemoteWizard()) },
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
                                    onBack = { popTopScreen() }
                                )
                            }
                            entry<AppScreen.Trash>(clazzContentKey = AppScreen::navContentKey) {
                                TrashScreen(
                                    viewModel = viewModel(factory = factories.trash),
                                    onBack = { popTopScreen() }
                                )
                            }
                            entry<AppScreen.Settings>(clazzContentKey = AppScreen::navContentKey) {
                                SettingsScreen(
                                    viewModel = viewModel(factory = factories.settings),
                                    backupViewModel = viewModel(factory = factories.backup, key = "settings_backup"),
                                    onBack = { popTopScreen() },
                                    onLauncherShortcutsClick = { pushScreen(AppScreen.LauncherShortcuts) },
                                    onRoomsClick = { pushScreen(AppScreen.Rooms) },
                                    onTrashClick = { pushScreen(AppScreen.Trash) },
                                    onAboutClick = { pushScreen(AppScreen.About) }
                                )
                            }
                            entry<AppScreen.LauncherShortcuts>(clazzContentKey = AppScreen::navContentKey) {
                                LauncherShortcutsScreen(
                                    viewModel = viewModel(factory = factories.launcherShortcuts),
                                    onBack = { popTopScreen() }
                                )
                            }
                            entry<AppScreen.About>(clazzContentKey = AppScreen::navContentKey) {
                                AboutScreen(
                                    onBack = { popTopScreen() },
                                    onLicensesClick = { pushScreen(AppScreen.OpenSourceLicenses) }
                                )
                            }
                            entry<AppScreen.OpenSourceLicenses>(clazzContentKey = AppScreen::navContentKey) {
                                OpenSourceLicensesScreen(onBack = { popTopScreen() })
                            }
                            entry<AppScreen.EditRemoteBrand>(clazzContentKey = AppScreen::navContentKey) { screen ->
                                val editBrandViewModel = viewModel<org.qinyan.rimoat.ui.viewmodel.EditRemoteBrandViewModel>(
                                    factory = remember(factories, screen) {
                                        factories.editRemoteBrand(screen)
                                    }
                                )
                                org.qinyan.rimoat.ui.screens.EditRemoteBrandScreen(
                                    viewModel = editBrandViewModel,
                                    onBack = { popTopScreen() }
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
                                    onBack = { popTopScreen() },
                                    onRemoteCreated = { profile -> completeRemoteCreation(profile) },
                                    onRemoteCreatedWithBounds = { profile, startBounds, brandLabel ->
                                        completeRemoteCreation(profile, startBounds, brandLabel)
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
                                    onBack = { popTopScreen() },
                                    onRemoteCreated = { profile -> completeRemoteCreation(profile) },
                                    onRemoteCreatedWithBounds = { profile, startBounds, brandLabel ->
                                        completeRemoteCreation(profile, startBounds, brandLabel)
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
                                    onBack = { popTopScreen() },
                                    volumeKeyMappingEnabled = volumeKeyMapping,
                                    externalOverlayActive = usbPromptActive || rotationPromptVisible
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}

/**
 * Container-level interaction guard driven solely by each NavEntry's standard [LocalLifecycleOwner].
 * Any entering, exiting, or backgrounded entry drops below RESUMED and automatically blocks pointer
 * bleed, focus retention, IME persistence, and accessibility semantics without custom CompositionLocals.
 */
@Composable
private fun rememberNavEntryInteractionGuardDecorator(): NavEntryDecorator<NavKey> = remember {
    NavEntryDecorator { entry ->
        val resumed = isLifecycleResumed()
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        var pageHasFocus by remember { mutableStateOf(false) }
        LaunchedEffect(resumed, pageHasFocus) {
            if (!resumed && pageHasFocus) {
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    if (LocalExpressiveCanvas.current) ExpressiveSurface.canvas
                    else MaterialTheme.colorScheme.background
                )
                .focusProperties { canFocus = resumed }
                .onFocusChanged { pageHasFocus = it.hasFocus }
                .then(if (resumed) Modifier else Modifier.clearAndSetSemantics { })
        ) {
            entry.Content()
            if (!resumed) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                }
                            }
                        }
                )
            }
        }
    }
}
