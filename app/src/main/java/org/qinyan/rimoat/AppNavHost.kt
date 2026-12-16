package org.qinyan.rimoat

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.ViewModelStoreProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.result.ResultEventBus
import androidx.navigation3.ui.NavDisplay
import androidx.navigationevent.NavigationEvent
import kotlin.math.roundToInt
import org.qinyan.rimoat.data.isExternalIrActive
import org.qinyan.rimoat.data.selectColdStartRemote
import org.qinyan.rimoat.ui.components.ExternalUsbPermissionHost
import org.qinyan.rimoat.ui.components.ScreenRotationHost
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.SHARED_AXIS_ENTER_OFFSET_FRACTION

internal const val NAV_VIEW_MODEL_STORE_KEY = "org.qinyan.rimoat.nav3.ViewModelStoreProvider"

@Composable
internal fun AppNavHost(
    entry: MainEntryPoint,
    widgetDestination: AppScreen?,
    onWidgetDestinationConsumed: () -> Unit,
    allowColdStartAutoOpen: Boolean = false,
    onColdStartAutoOpenConsumed: () -> Unit = {},
    widgetTimerRemoteId: String? = null,
    onWidgetTimerConsumed: () -> Unit = {}
) {
    val repository = entry.repository
    val transmitterManager = entry.transmitterManager
    val themePreferences = entry.themePreferences
    val launchPreferences = entry.launchPreferences
    val factories = entry.factories
    val resolvedInitialColdStart = remember {
        allowColdStartAutoOpen &&
            widgetDestination == null &&
            repository.isLoaded.value
    }
    val initialEntries = remember {
        val targetId = if (resolvedInitialColdStart &&
            launchPreferences.openLastUsedRemoteOnLaunch.value &&
            repository.loadError.value == null
        ) {
            selectColdStartRemote(
                remotes = repository.remotes.value,
                hasLoadError = false
            )?.id
        } else {
            null
        }
        if (targetId != null) {
            arrayOf<NavKey>(AppScreen.RemoteList, AppScreen.RemoteControl(targetId))
        } else {
            arrayOf<NavKey>(AppScreen.RemoteList)
        }
    }
    val backStack = rememberNavBackStack(*initialEntries)
    var coldStartAutoOpenConsumed by rememberSaveable {
        mutableStateOf(!allowColdStartAutoOpen || resolvedInitialColdStart)
    }
    val latestAllowColdStart by rememberUpdatedState(allowColdStartAutoOpen)
    val latestWidgetDestination by rememberUpdatedState(widgetDestination)
    val latestOnColdStartConsumed by rememberUpdatedState(onColdStartAutoOpenConsumed)
    val resultBus = remember { ResultEventBus() }
    val leaveCoordinator = remember { NavigationLeaveCoordinator() }
    val cardFlight = rememberCardFlightController(androidx.compose.ui.platform.LocalContext.current.applicationContext)
    val navigator = remember(backStack, repository, resultBus, leaveCoordinator, cardFlight) {
        AppNavigator(backStack, repository, resultBus, leaveCoordinator, cardFlight)
    }
    val currentKey = backStack.lastOrNull()
    val searchHandoffTarget = navigator.searchHandoffTarget
    val pendingWidgetTimerRemoteIdState = rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(widgetDestination, widgetTimerRemoteId) {
        val destination = widgetDestination
        val timerRemoteId = widgetTimerRemoteId
        if (destination == null && timerRemoteId == null) return@LaunchedEffect
        coldStartAutoOpenConsumed = true
        latestOnColdStartConsumed()
        if (timerRemoteId != null) {
            pendingWidgetTimerRemoteIdState.value = timerRemoteId
        } else if (destination != null) {
            pendingWidgetTimerRemoteIdState.value = null
        }
        if (destination != null) {
            navigator.openExternal(destination)
            if (timerRemoteId != null &&
                !leaveCoordinator.isBlockingPromptVisible &&
                backStack.lastOrNull() != AppScreen.RemoteControl(timerRemoteId)
            ) {
                pendingWidgetTimerRemoteIdState.value = null
            }
        }
        onWidgetDestinationConsumed()
        onWidgetTimerConsumed()
    }

    LaunchedEffect(leaveCoordinator.isBlockingPromptVisible, currentKey, widgetDestination, widgetTimerRemoteId) {
        val pending = pendingWidgetTimerRemoteIdState.value ?: return@LaunchedEffect
        if (!leaveCoordinator.isBlockingPromptVisible &&
            widgetDestination == null &&
            widgetTimerRemoteId == null &&
            currentKey != AppScreen.RemoteControl(pending)
        ) {
            pendingWidgetTimerRemoteIdState.value = null
        }
    }

    LaunchedEffect(allowColdStartAutoOpen) {
        if (!allowColdStartAutoOpen) return@LaunchedEffect
        if (coldStartAutoOpenConsumed) {
            latestOnColdStartConsumed()
            return@LaunchedEffect
        }
        if (latestWidgetDestination != null) {
            coldStartAutoOpenConsumed = true
            latestOnColdStartConsumed()
            return@LaunchedEffect
        }
        coldStartAutoOpenConsumed = true
        if (launchPreferences.openLastUsedRemoteOnLaunch.value) {
            navigator.openColdStartLastUsedRemote(
                shouldProceed = {
                    latestAllowColdStart &&
                        latestWidgetDestination == null &&
                        launchPreferences.openLastUsedRemoteOnLaunch.value
                }
            )
        }
        latestOnColdStartConsumed()
    }

    val transmitterType by transmitterManager.transmitterType.collectAsStateWithLifecycle()
    val isTransmitterReady by transmitterManager.isReady.collectAsStateWithLifecycle()
    val isTransmitterMock by transmitterManager.forceMockMode.collectAsStateWithLifecycle()
    val volumeKeyMapping by themePreferences.volumeKeyMapping.collectAsStateWithLifecycle()
    val homeCardSubtitleMode by themePreferences.homeCardSubtitleMode.collectAsStateWithLifecycle()
    val learnerType by entry.learnerManager.learnerType.collectAsStateWithLifecycle()
    val isLearnerAvailable by entry.learnerManager.isAvailable.collectAsStateWithLifecycle()
    val isLearnerMock by entry.learnerManager.forceMockMode.collectAsStateWithLifecycle()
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
            loadBrand = { id -> entry.irDatabaseRepository.getBrandsById(setOf(id))[id] }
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
                        onBack = navigator::popTopScreen,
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
                        entryProvider = appDestinations(
                            navigator, resultBus, factories, cardFlight, volumeKeyMapping,
                            externalOverlayActive = usbPromptActive || rotationPromptVisible,
                            onLanguageChanged = entry.startup::refreshWidgets,
                            pendingWidgetTimerRemoteIdState = pendingWidgetTimerRemoteIdState,
                            onConsumeWidgetTimer = { pendingWidgetTimerRemoteIdState.value = null },
                            repository = repository,
                            widgets = entry.widgets
                        )
                    )
                }
            }
        }
    }
}
