package org.qinyan.rimoat

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.util.lerp
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.MotionContent
import org.qinyan.rimoat.ui.motion.MotionTransitionStyle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.isExternalIrActive
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.cardBrandLabel
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.ExternalUsbPermissionHost
import org.qinyan.rimoat.ui.components.ScreenRotationHost
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardScreen
import org.qinyan.rimoat.ui.learning.LeaveLearningDraftDialog
import org.qinyan.rimoat.ui.screens.AddRemoteScreen
import org.qinyan.rimoat.ui.screens.LauncherShortcutsScreen
import org.qinyan.rimoat.ui.screens.RemoteCardContent
import org.qinyan.rimoat.ui.screens.RemoteControlScreen
import org.qinyan.rimoat.ui.screens.RemoteGridCardContent
import org.qinyan.rimoat.ui.screens.SettingsScreen
import org.qinyan.rimoat.ui.screens.AboutScreen
import org.qinyan.rimoat.ui.screens.OpenSourceLicensesScreen
import org.qinyan.rimoat.ui.screens.RemoteListScreen
import org.qinyan.rimoat.ui.screens.RoomManagementScreen
import org.qinyan.rimoat.ui.screens.TrashScreen
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.sin

sealed interface AppScreen {
    object Rooms : AppScreen
    object SearchRooms : AppScreen
    object Trash : AppScreen
    object Settings : AppScreen
    object LauncherShortcuts : AppScreen
    object About : AppScreen
    object OpenSourceLicenses : AppScreen
    data class LibraryLicense(val libraryId: String) : AppScreen
    object RemoteList : AppScreen
    data class RemoteControl(val remoteId: String) : AppScreen
    object AddRemote : AppScreen
    data class CustomRemoteWizard(
        val category: DeviceCategory = DeviceCategory.CUSTOM,
        val sessionId: String = UUID.randomUUID().toString(),
        val initialBrand: IrBrand? = null
    ) : AppScreen
}

private val ScreenJson = Json { ignoreUnknownKeys = true }

internal fun encodeScreen(screen: AppScreen): List<String> = when (screen) {
    AppScreen.Rooms -> listOf("rooms")
    AppScreen.SearchRooms -> listOf("search_rooms")
    AppScreen.Trash -> listOf("trash")
    AppScreen.Settings -> listOf("settings")
    AppScreen.LauncherShortcuts -> listOf("launcher_shortcuts")
    AppScreen.About -> listOf("about")
    AppScreen.OpenSourceLicenses -> listOf("licenses")
    is AppScreen.LibraryLicense -> listOf("license", screen.libraryId)
    AppScreen.RemoteList -> listOf("list")
    AppScreen.AddRemote -> listOf("add")
    is AppScreen.RemoteControl -> listOf("control", screen.remoteId)
    is AppScreen.CustomRemoteWizard -> buildList {
        add("wizard")
        add(screen.category.name)
        add(screen.sessionId)
        screen.initialBrand?.let { add(ScreenJson.encodeToString(IrBrand.serializer(), it)) }
    }
}

internal fun decodeScreen(values: List<String>): AppScreen = when (values.firstOrNull()) {
    "control" -> AppScreen.RemoteControl(values[1])
    "rooms" -> AppScreen.Rooms
    "search_rooms" -> AppScreen.SearchRooms
    "trash" -> AppScreen.Trash
    "settings" -> AppScreen.Settings
    "launcher_shortcuts" -> AppScreen.LauncherShortcuts
    "about" -> AppScreen.About
    "licenses" -> AppScreen.OpenSourceLicenses
    "license" -> AppScreen.LibraryLicense(values[1])
    "add" -> AppScreen.AddRemote
    "wizard" -> AppScreen.CustomRemoteWizard(
        category = DeviceCategory.valueOf(values[1]),
        sessionId = values[2],
        initialBrand = values.getOrNull(3)?.let { encoded ->
            runCatching { ScreenJson.decodeFromString(IrBrand.serializer(), encoded) }.getOrNull()
        }
    )
    else -> AppScreen.RemoteList
}

private val ScreenSaver = listSaver<AppScreen, String>(
    save = { encodeScreen(it) },
    restore = ::decodeScreen
)

private val NullableScreenSaver = listSaver<AppScreen?, String>(
    save = { screen -> screen?.let(::encodeScreen).orEmpty() },
    restore = { values -> if (values.isEmpty()) null else decodeScreen(values) }
)

internal data class AddRemoteRotationState(val step: AddRemoteStep, val brandIdx: Int?)

private fun AddRemoteUiState.rotationState() = AddRemoteRotationState(step, selectedBrand?.brandIdx)

internal fun Flow<AddRemoteUiState>.rotationStates(): Flow<AddRemoteRotationState> =
    map { it.rotationState() }.distinctUntilChanged()

@Composable
internal fun rememberAddRemoteRotationState(uiState: StateFlow<AddRemoteUiState>): AddRemoteRotationState {
    val states = remember(uiState) { uiState.rotationStates() }
    return states.collectAsStateWithLifecycle(initialValue = uiState.value.rotationState()).value
}

private data class CardFlightSession(
    val id: Long,
    val profile: RemoteProfile,
    val brandLabel: String?,
    val startBoundsInRoot: Rect?,
    val animationsEnabled: Boolean,
    val targetBoundsInRoot: Rect? = null,
    val targetIndex: Int = 0,
    val targetCount: Int = 1,
    val scrollCompleted: Boolean = false
)

@Composable
internal fun AppNavHost(
    app: IrRemoteApplication,
    pageViewModels: PageViewModelStores,
    widgetDestination: AppScreen?,
    onWidgetDestinationConsumed: () -> Unit,
    isChangingConfigurations: () -> Boolean
) {
    val repository = app.repository
    val transmitterManager = app.transmitterManager
    val themePreferences = app.themePreferences
    val factories = remember(app) { AppViewModelFactories(app) }
    var currentScreen by rememberSaveable(stateSaver = ScreenSaver) {
        mutableStateOf<AppScreen>(AppScreen.RemoteList)
    }
    var addFlowInitialized by rememberSaveable { mutableStateOf(false) }
    val pendingAddBrand = remember { object { var value: IrBrand? = null } }
    val searchHandoffArmed = remember { object { var value = false } }
    var searchHandoffTargetKey by remember { mutableStateOf<String?>(null) }
    var pendingExternalDestination by rememberSaveable(stateSaver = NullableScreenSaver) {
        mutableStateOf<AppScreen?>(null)
    }

    // A recreated Activity only restores the current page, even if it rotated mid-transition.
    LaunchedEffect(Unit) { pageViewModels.releaseExcept(currentScreen) }

    val navigate = remember(pageViewModels, factories) {
        { destination: AppScreen, discardWizardDraft: Boolean ->
            val fromSearch = searchHandoffArmed.value &&
                currentScreen == AppScreen.RemoteList &&
                destination != AppScreen.RemoteList
            searchHandoffArmed.value = false
            if (destination != currentScreen) {
                val wizard = currentScreen as? AppScreen.CustomRemoteWizard
                if (wizard != null) {
                    pageViewModels.findOwner(wizard)?.let { owner ->
                        val vm = factories.wizardViewModel(wizard, owner)
                        if (discardWizardDraft) vm.discardDraft() else vm.onScreenStopped()
                    }
                }
                searchHandoffTargetKey = if (fromSearch) destination.motionKey() else null
                pendingExternalDestination = null
                currentScreen = destination
            } else {
                searchHandoffTargetKey = null
            }
        }
    }

    val listViewModel = viewModel<RemoteListViewModel>(
        factory = factories.remoteList
    )

    val addViewModel: AddRemoteViewModel? = if (addFlowInitialized || currentScreen == AppScreen.AddRemote) {
        viewModel<AddRemoteViewModel>(
            factory = factories.addRemote
        )
    } else null

    // Synchronously apply a cold-created AddRemoteViewModel's initial brand on the very first frame
    // so AddRemoteScreen never flashes the generic CATEGORY screen before LaunchedEffect runs.
    if (addViewModel != null && currentScreen == AppScreen.AddRemote) {
        pendingAddBrand.value?.let { brand ->
            pendingAddBrand.value = null
            addViewModel.startFromBrand(brand)
        }
    }

    fun applyExternalDestination(destination: AppScreen, discardWizardDraft: Boolean) {
        if (destination is AppScreen.RemoteControl && repository.remotes.value.none { it.id == destination.remoteId }) {
            navigate(AppScreen.RemoteList, discardWizardDraft)
            listViewModel.reportError(UiText.resource(R.string.shortcut_unavailable))
        } else {
            if (destination == AppScreen.AddRemote) {
                addViewModel?.reset()
                addFlowInitialized = true
            }
            navigate(destination, discardWizardDraft)
        }
    }

    LaunchedEffect(widgetDestination) {
        val destination = widgetDestination ?: return@LaunchedEffect
        repository.awaitLoaded()
        val wizard = currentScreen as? AppScreen.CustomRemoteWizard
        if (wizard != null && destination != wizard) {
            val wizardVm = pageViewModels.findOwner(wizard)?.let { owner -> factories.wizardViewModel(wizard, owner) }
            if (wizardVm != null) {
                if (wizardVm.uiState.value.isRestoring || wizardVm.uiState.value.isSaving) {
                    wizardVm.uiState.first { !it.isRestoring && !it.isSaving }
                }
                if (currentScreen == wizard && destination != currentScreen && wizardVm.uiState.value.hasDraftProgress) {
                    wizardVm.onScreenStopped()
                    pendingExternalDestination = destination
                    onWidgetDestinationConsumed()
                    return@LaunchedEffect
                }
            }
            applyExternalDestination(destination, discardWizardDraft = wizardVm != null)
        } else {
            applyExternalDestination(destination, discardWizardDraft = true)
        }
        onWidgetDestinationConsumed()
    }
    val addRotationState = addViewModel?.let { rememberAddRemoteRotationState(it.uiState) }
    val transmitterType by transmitterManager.transmitterType.collectAsStateWithLifecycle()
    val isTransmitterReady by transmitterManager.isReady.collectAsStateWithLifecycle()
    val isTransmitterMock by transmitterManager.forceMockMode.collectAsStateWithLifecycle()
    val volumeKeyMapping by themePreferences.volumeKeyMapping.collectAsStateWithLifecycle()
    val homeCardSubtitleMode by themePreferences.homeCardSubtitleMode.collectAsStateWithLifecycle()
    val learnerType by app.learnerManager.learnerType.collectAsStateWithLifecycle()
    val isLearnerAvailable by app.learnerManager.isAvailable.collectAsStateWithLifecycle()
    val isLearnerMock by app.learnerManager.forceMockMode.collectAsStateWithLifecycle()

    val isTargetRotationScreen = when (currentScreen) {
        is AppScreen.RemoteControl -> true
        is AppScreen.CustomRemoteWizard -> true
        AppScreen.AddRemote -> addRotationState?.step == AddRemoteStep.WIZARD
        else -> false
    }
    val targetScreenKey = when (val s = currentScreen) {
        is AppScreen.RemoteControl -> "control:${s.remoteId}"
        is AppScreen.CustomRemoteWizard -> "wizard:${s.sessionId}"
        AppScreen.AddRemote -> if (addRotationState?.step == AddRemoteStep.WIZARD) {
            "add_matching:${addRotationState.brandIdx ?: 0}"
        } else ""
        else -> ""
    }
    val isExternalConnected = isExternalIrActive(
        transmitterType = transmitterType,
        isTransmitterReady = isTransmitterReady,
        isTransmitterForceMock = isTransmitterMock,
        learnerType = learnerType,
        isLearnerAvailable = isLearnerAvailable,
        isLearnerForceMock = isLearnerMock
    )
    val wide = rememberWideLayout()
    var flightSeq by remember { mutableLongStateOf(0L) }
    var pendingCardFlight by remember { mutableStateOf<CardFlightSession?>(null) }
    var highlightedRemoteId by remember { mutableStateOf<String?>(null) }
    var overlayCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(currentScreen) {
        if (currentScreen != AppScreen.RemoteList) {
            pendingCardFlight = null
            highlightedRemoteId = null
        }
    }

    val motion = AppMotion.current
    val flight = pendingCardFlight
    var flightDestination by remember(flight?.id) { mutableStateOf<CardFlightSession?>(null) }
    val flightProgress = remember(flight?.id) { Animatable(0f) }
    val flightShadowProgress = remember(flight?.id) { Animatable(0f) }
    val flightOverlayAlpha = remember(flight?.id) { Animatable(1f) }
    LaunchedEffect(flight?.id) {
        val activeFlight = flight ?: return@LaunchedEffect
        val composeScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val canAnimate = activeFlight.animationsEnabled && composeScale != 0f && activeFlight.startBoundsInRoot != null
        if (!canAnimate) {
            withTimeoutOrNull(600L) {
                snapshotFlow { pendingCardFlight?.takeIf { it.id == activeFlight.id }?.scrollCompleted == true }
                    .first { it }
            }
            if (pendingCardFlight?.id == activeFlight.id) {
                pendingCardFlight = null
            }
            return@LaunchedEffect
        }
        val measured = withTimeoutOrNull(600L) {
            snapshotFlow { pendingCardFlight?.takeIf { it.id == activeFlight.id && it.targetBoundsInRoot != null } }
                .first { it != null }
        }
        if (pendingCardFlight?.id != activeFlight.id) return@LaunchedEffect
        if (measured?.targetBoundsInRoot == null) {
            flightOverlayAlpha.animateTo(0f, motion.fastEffectsSpec())
            if (pendingCardFlight?.id == activeFlight.id) {
                pendingCardFlight = null
            }
            return@LaunchedEffect
        }
        flightDestination = measured
        coroutineScope {
            launch { flightShadowProgress.animateTo(1f, motion.slowEffectsSpec()) }
            flightProgress.animateTo(1f, AppMotion.cardFlightSpatialSpec())
        }
        if (pendingCardFlight?.id == activeFlight.id) {
            highlightedRemoteId = activeFlight.profile.id
            pendingCardFlight = null
        }
    }

    var rotationPromptVisible by remember { mutableStateOf(false) }
    val leaveDraftPromptVisible = pendingExternalDestination != null && currentScreen is AppScreen.CustomRemoteWizard

    fun launchRemoteCreatedFlight(profile: RemoteProfile, startBounds: Rect?, brandLabel: String?) {
        listViewModel.ensureVisibleForCreatedRemote(profile)
        val systemScale = runCatching {
            Settings.Global.getFloat(
                app.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
        highlightedRemoteId = null
        pendingCardFlight = CardFlightSession(
            id = ++flightSeq,
            profile = profile,
            brandLabel = brandLabel,
            startBoundsInRoot = startBounds,
            animationsEnabled = systemScale != 0f
        )
        navigate(AppScreen.RemoteList, true)
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { overlayCoords = it }) {
    ExternalUsbPermissionHost(
        themePreferences = themePreferences,
        transmitterManager = transmitterManager,
        externalPromptBlocking = rotationPromptVisible || leaveDraftPromptVisible
    ) { usbPromptActive ->
    ScreenRotationHost(
        themePreferences = themePreferences,
        isTargetRotationScreen = isTargetRotationScreen,
        targetScreenKey = targetScreenKey,
        isExternalIrConnected = isExternalConnected,
        deferPrompt = usbPromptActive,
        onPromptVisibilityChanged = { rotationPromptVisible = it }
    ) {
    MotionContent(
        targetState = currentScreen,
        contentKey = AppScreen::motionKey,
        isBack = { from, to -> to == from.backDestination(wide) },
        backTarget = currentScreen.backDestination(wide),
        onBack = {
            val from = currentScreen
            currentScreen.backDestination(wide)?.let { destination ->
                if (from == AppScreen.AddRemote && destination == AppScreen.RemoteList) {
                    addViewModel?.reset()
                }
                navigate(destination, true)
            }
        },
        retain = { it == AppScreen.RemoteList },
        discardSavedStateOnExit = {
            it is AppScreen.RemoteControl || it is AppScreen.CustomRemoteWizard || it is AppScreen.AddRemote
        },
        retainedSavedStateKeys = { it.ancestorMotionKeys(wide) },
        transitionStyle = { from, to ->
            when {
                (from == AppScreen.AddRemote || from is AppScreen.CustomRemoteWizard) &&
                    to == AppScreen.RemoteList &&
                    pendingCardFlight?.let { it.animationsEnabled && it.startBoundsInRoot != null } == true -> {
                    MotionTransitionStyle.CROSSFADE
                }
                from == AppScreen.RemoteList &&
                    to != AppScreen.RemoteList &&
                    to.motionKey() == searchHandoffTargetKey -> {
                    MotionTransitionStyle.SHARED_AXIS_ENTER
                }
                else -> MotionTransitionStyle.SLIDE
            }
        }
    ) { screen ->
        when (screen) {
            is AppScreen.RemoteList -> {
                RemoteListScreen(
                    viewModel = listViewModel,
                    backupViewModel = viewModel(factory = factories.backup, key = "home_backup"),
                    onSettingsClick = { navigate(AppScreen.Settings, true) },
                    onRemoteClick = { id -> navigate(AppScreen.RemoteControl(id), true) },
                    onAddRemoteClick = {
                        pendingAddBrand.value = null
                        addViewModel?.reset()
                        addFlowInitialized = true
                        navigate(AppScreen.AddRemote, true)
                    },
                    onBrandClick = { brand ->
                        if (addViewModel != null) {
                            pendingAddBrand.value = null
                            addViewModel.startFromBrand(brand)
                        } else {
                            pendingAddBrand.value = brand
                        }
                        addFlowInitialized = true
                        navigate(AppScreen.AddRemote, true)
                    },
                    onLearnBrandClick = { brand ->
                        navigate(AppScreen.CustomRemoteWizard(initialBrand = brand), true)
                    },
                    onManageRoomsClick = {
                        navigate(AppScreen.SearchRooms, true)
                    },
                    onSearchNavigationStarting = {
                        searchHandoffArmed.value = true
                    },
                    onLearnRemoteClick = {
                        navigate(AppScreen.CustomRemoteWizard(), true)
                    },
                    flightRemoteId = pendingCardFlight?.profile?.id,
                    hideFlightTarget = pendingCardFlight?.let { it.animationsEnabled && it.startBoundsInRoot != null } == true,
                    highlightedRemoteId = highlightedRemoteId,
                    onFlightTargetReady = { id, bounds, index, count ->
                        pendingCardFlight = pendingCardFlight?.takeIf { it.profile.id == id }
                            ?.copy(targetBoundsInRoot = bounds, targetIndex = index, targetCount = count)
                    },
                    onFlightScrollCompleted = { id ->
                        pendingCardFlight = pendingCardFlight?.takeIf { it.profile.id == id }
                            ?.copy(scrollCompleted = true)
                    },
                    onHighlightFinished = { id ->
                        if (highlightedRemoteId == id) highlightedRemoteId = null
                    }
                )
            }
            AppScreen.Rooms, AppScreen.SearchRooms -> {
                val roomFactory = remember(factories, listViewModel) { factories.rooms(listViewModel::onRoomEdited) }
                val backDest = screen.backDestination(wide) ?: AppScreen.Settings
                RoomManagementScreen(viewModel(factory = roomFactory)) { navigate(backDest, true) }
            }
            AppScreen.Trash -> TrashScreen(viewModel(factory = factories.trash)) { navigate(AppScreen.Settings, true) }
            AppScreen.Settings -> {
                SettingsScreen(viewModel(factory = factories.settings),
                    backupViewModel = viewModel(factory = factories.backup, key = "settings_backup"), onBack = { navigate(AppScreen.RemoteList, true) },
                    onLauncherShortcutsClick = { navigate(AppScreen.LauncherShortcuts, true) },
                    onRoomsClick = { navigate(AppScreen.Rooms, true) }, onTrashClick = { navigate(AppScreen.Trash, true) },
                    onAboutClick = { navigate(AppScreen.About, true) })
            }
            AppScreen.LauncherShortcuts -> LauncherShortcutsScreen(
                viewModel = viewModel(factory = factories.launcherShortcuts),
                onBack = { navigate(AppScreen.Settings, true) }
            )
            AppScreen.About -> AboutScreen(onBack = { navigate(AppScreen.Settings, true) },
                onLicensesClick = { navigate(AppScreen.OpenSourceLicenses, true) })
            AppScreen.OpenSourceLicenses, is AppScreen.LibraryLicense -> OpenSourceLicensesScreen(
                libraryId = (screen as? AppScreen.LibraryLicense)?.libraryId,
                onBack = { navigate(screen.backDestination(wide) ?: AppScreen.About, true) },
                onLibraryClick = { navigate(AppScreen.LibraryLicense(it), true) })
            is AppScreen.AddRemote -> {
                val resolvedAddVm = addViewModel ?: viewModel<AddRemoteViewModel>(
                    factory = factories.addRemote
                )
                AddRemoteScreen(
                    viewModel = resolvedAddVm,
                    onBack = {
                        resolvedAddVm.reset()
                        navigate(AppScreen.RemoteList, true)
                    },
                    onRemoteCreated = { profile ->
                        listViewModel.ensureVisibleForCreatedRemote(profile)
                        resolvedAddVm.reset()
                        navigate(AppScreen.RemoteList, true)
                    },
                    onRemoteCreatedWithBounds = { profile, startBounds, brandLabel ->
                        resolvedAddVm.reset()
                        launchRemoteCreatedFlight(profile, startBounds, brandLabel)
                    },
                    hideConfirmPreviewCard = pendingCardFlight?.let {
                        it.animationsEnabled && it.startBoundsInRoot != null
                    } == true
                )
            }
            is AppScreen.CustomRemoteWizard -> {
                val owner = pageViewModelOwner(screen, pageViewModels, isChangingConfigurations)
                val wizardViewModel = remember(owner) { factories.wizardViewModel(screen, owner) }

                CustomRemoteWizardScreen(
                    viewModel = wizardViewModel,
                    onBack = { navigate(AppScreen.RemoteList, true) },
                    onRemoteCreated = { profile ->
                        if (currentScreen == screen) {
                            listViewModel.ensureVisibleForCreatedRemote(profile)
                            navigate(AppScreen.RemoteList, true)
                        }
                    },
                    onRemoteCreatedWithBounds = { profile, startBounds, brandLabel ->
                        if (currentScreen == screen) {
                            launchRemoteCreatedFlight(profile, startBounds, brandLabel)
                        }
                    },
                    hideReviewPreviewCard = pendingCardFlight?.let {
                        it.animationsEnabled && it.startBoundsInRoot != null
                    } == true
                )
            }
            is AppScreen.RemoteControl -> {
                val controlViewModel = viewModel<RemoteControlViewModel>(
                    viewModelStoreOwner = pageViewModelOwner(screen, pageViewModels, isChangingConfigurations),
                    factory = remember(factories, screen) { factories.remoteControl(screen) }
                )

                RemoteControlScreen(
                    viewModel = controlViewModel,
                    onBack = { navigate(AppScreen.RemoteList, true) },
                    volumeKeyMappingEnabled = volumeKeyMapping,
                    externalOverlayActive = usbPromptActive || rotationPromptVisible
                )
            }
        }
    }
    }
    }
    if (flight != null && flight.animationsEnabled && flight.startBoundsInRoot != null) {
        val density = LocalDensity.current
        val context = LocalContext.current
        val catalogBrands by listViewModel.catalogBrands.collectAsStateWithLifecycle()
        val settledDestination = flightDestination
        val destination = if (settledDestination != null && flight.targetBoundsInRoot != null) {
            flight
        } else {
            settledDestination
        }
        val overlayOrigin = overlayCoords?.positionInRoot() ?: Offset.Zero
        val startRect = flight.startBoundsInRoot.translate(-overlayOrigin)
        val measuredTargetRect = (settledDestination?.targetBoundsInRoot ?: flight.startBoundsInRoot).translate(-overlayOrigin)
        val targetRect = (destination?.targetBoundsInRoot ?: flight.startBoundsInRoot).translate(-overlayOrigin)
        val contentWidth = measuredTargetRect.width.coerceAtLeast(1f)
        val contentHeight = measuredTargetRect.height.coerceAtLeast(1f)
        val targetTopRadius = ExpressiveShapeTokens.SegmentedOuterRadius
        val targetBottomRadius = ExpressiveShapeTokens.SegmentedOuterRadius
        val resolvedBrand = flight.brandLabel
            ?: flight.profile.cardBrandLabel(catalogBrands[flight.profile.brandIdx], context)
        ProvideExpressiveCanvas {
            Surface(
                color = ExpressiveSurface.card,
                modifier = Modifier
                    .cardFlightLayer(
                        start = startRect,
                        target = targetRect,
                        targetTopRadius = targetTopRadius,
                        targetBottomRadius = targetBottomRadius,
                        progress = { flightProgress.value },
                        shadow = { flightShadowProgress.value },
                        opacity = { flightOverlayAlpha.value },
                        baseWidth = contentWidth,
                        baseHeight = contentHeight
                    )
                    .size(
                        width = with(density) { contentWidth.toDp() },
                        height = with(density) { contentHeight.toDp() }
                    )
                    .testTag("shared_flight_card_overlay")
            ) {
                Box(Modifier.fillMaxSize()) {
                    RemoteCardContent(
                        name = flight.profile.name,
                        icon = getCategoryIcon(flight.profile),
                        room = flight.profile.room,
                        visibleBrand = resolvedBrand,
                        isFavorite = false,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = (1f - flightShadowProgress.value / 0.45f).coerceIn(0f, 1f)
                            }
                    ) {
                        Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = null,
                                tint = LocalContentColor.current
                            )
                        }
                    }
                    RemoteGridCardContent(
                        name = flight.profile.name,
                        icon = getCategoryIcon(flight.profile),
                        room = flight.profile.room,
                        visibleBrand = resolvedBrand,
                        isFavorite = false,
                        showRoom = homeCardSubtitleMode.showRoom,
                        showBrand = homeCardSubtitleMode.showBrand,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = ((flightShadowProgress.value - 0.15f) / 0.55f).coerceIn(0f, 1f)
                            }
                    ) {
                        Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = null,
                                tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
    }
    val pendingTarget = pendingExternalDestination
    if (pendingTarget != null && currentScreen is AppScreen.CustomRemoteWizard) {
        LeaveLearningDraftDialog(
            onConfirmDiscard = {
                pendingExternalDestination = null
                applyExternalDestination(pendingTarget, discardWizardDraft = true)
            },
            onDismiss = {
                pendingExternalDestination = null
            }
        )
    }
}

internal fun Modifier.cardFlightLayer(
    start: Rect,
    target: Rect,
    targetTopRadius: Dp,
    targetBottomRadius: Dp,
    progress: () -> Float,
    shadow: () -> Float,
    opacity: () -> Float,
    baseWidth: Float = target.width,
    baseHeight: Float = target.height
): Modifier = graphicsLayer {
    val fraction = progress()
    translationX = lerp(start.left, target.left, fraction)
    translationY = lerp(start.top, target.top, fraction)
    scaleX = lerp(start.width, target.width, fraction).coerceAtLeast(1f) / baseWidth.coerceAtLeast(1f)
    scaleY = lerp(start.height, target.height, fraction).coerceAtLeast(1f) / baseHeight.coerceAtLeast(1f)
    transformOrigin = TransformOrigin(0f, 0f)
    val outerRadius = ExpressiveShapeTokens.SegmentedOuterRadius
    val topRadius = lerpDp(outerRadius, targetTopRadius, fraction).coerceAtLeast(0.dp)
    val bottomRadius = lerpDp(outerRadius, targetBottomRadius, fraction).coerceAtLeast(0.dp)
    shape = RoundedCornerShape(topRadius, topRadius, bottomRadius, bottomRadius)
    shadowElevation = (2f * sin(shadow() * PI.toFloat())).coerceAtLeast(0f).dp.toPx()
    alpha = opacity().coerceIn(0f, 1f)
    clip = true
}

@Composable
private fun pageViewModelOwner(
    screen: AppScreen,
    pageViewModels: PageViewModelStores,
    isChangingConfigurations: () -> Boolean
): ViewModelStoreOwner {
    val owner = remember(screen) { pageViewModels.ownerFor(screen) }
    DisposableEffect(screen) {
        onDispose {
            if (!isChangingConfigurations()) pageViewModels.release(screen)
        }
    }
    return owner
}
