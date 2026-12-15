package org.qinyan.rimoat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.result.ResultEventBus
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.selectColdStartRemote

/** Owns back-stack mutations, external destinations and the search-to-page handoff. */
internal class AppNavigator(
    private val backStack: MutableList<NavKey>,
    private val repository: RemoteRepository,
    private val resultBus: ResultEventBus,
    private val leaveCoordinator: NavigationLeaveCoordinator,
    private val cardFlight: CardFlightController
) {
    private var searchHandoffArmed = false
    var searchHandoffTarget by mutableStateOf<AppScreen?>(null)
        private set

    fun armSearchNavigation() { searchHandoffArmed = true }

    fun pushScreen(destination: AppScreen) {
        val fromSearch = searchHandoffArmed &&
            backStack.lastOrNull() == AppScreen.RemoteList &&
            destination != AppScreen.RemoteList
        searchHandoffArmed = false
        searchHandoffTarget = if (fromSearch) destination else null
        AppBackStackOperations.push(backStack, destination)
    }

    fun popTopScreen() {
        searchHandoffArmed = false
        searchHandoffTarget = null
        val popped = AppBackStackOperations.pop(backStack)
        if (popped != null) {
            leaveCoordinator.onEntryPopped(popped)
        }
    }

    private fun returnToHome(runPopCleanup: Boolean = true) {
        searchHandoffArmed = false
        searchHandoffTarget = null
        val poppedKeys = backStack.drop(1).reversed()
        AppBackStackOperations.returnToRoot(backStack)
        if (runPopCleanup) {
            poppedKeys.forEach(leaveCoordinator::onEntryPopped)
        }
    }

    private fun applyExternalDestination(destination: AppScreen) {
        searchHandoffArmed = false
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

    suspend fun openExternal(destination: AppScreen) {
        repository.awaitLoaded()
        val intercepted = leaveCoordinator.interceptExternalNavigation(
            currentKey = backStack.lastOrNull(),
            destination = destination,
            onProceed = { applyExternalDestination(destination) }
        )
        if (!intercepted) {
            applyExternalDestination(destination)
        }
    }

    suspend fun openColdStartLastUsedRemote(
        shouldProceed: () -> Boolean = { true }
    ): Boolean {
        repository.awaitLoaded()
        if (!shouldProceed()) return false
        if (backStack.size != 1 || backStack.lastOrNull() != AppScreen.RemoteList) return false
        if (leaveCoordinator.isBlockingPromptVisible) return false
        val target = selectColdStartRemote(
            remotes = repository.remotes.value,
            hasLoadError = repository.loadError.value != null
        ) ?: return false
        searchHandoffArmed = false
        searchHandoffTarget = null
        AppBackStackOperations.push(backStack, AppScreen.RemoteControl(target.id))
        return true
    }
}
