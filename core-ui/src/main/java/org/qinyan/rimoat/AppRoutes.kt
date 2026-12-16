package org.qinyan.rimoat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavKey
import java.util.UUID
import kotlinx.serialization.Serializable
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand

@Serializable
sealed interface AppScreen : NavKey {
    @Serializable data object RemoteList : AppScreen
    @Serializable data object Rooms : AppScreen
    @Serializable data object Trash : AppScreen
    @Serializable data object Settings : AppScreen
    @Serializable data object LauncherShortcuts : AppScreen
    @Serializable data object About : AppScreen
    @Serializable data object OpenSourceLicenses : AppScreen
    @Serializable data class RemoteControl(val remoteId: String) : AppScreen
    @Serializable data class EditRemoteBrand(val remoteId: String) : AppScreen
    @Serializable data class AddRemote(
        val sessionId: String = UUID.randomUUID().toString(),
        val initialBrand: IrBrand? = null,
        val initialCategoryId: Int? = null,
        val initialRemoteId: String? = null
    ) : AppScreen
    @Serializable data class CustomRemoteWizard(
        val category: DeviceCategory = DeviceCategory.CUSTOM,
        val sessionId: String = UUID.randomUUID().toString(),
        val initialBrand: IrBrand? = null
    ) : AppScreen
}

fun AppScreen.navContentKey(): String = when (this) {
    AppScreen.RemoteList -> "list"
    AppScreen.Rooms -> "rooms"
    AppScreen.Trash -> "trash"
    AppScreen.Settings -> "settings"
    AppScreen.LauncherShortcuts -> "launcher_shortcuts"
    AppScreen.About -> "about"
    AppScreen.OpenSourceLicenses -> "licenses"
    is AppScreen.RemoteControl -> "control:$remoteId"
    is AppScreen.EditRemoteBrand -> "edit_brand:$remoteId"
    is AppScreen.AddRemote -> "add:$sessionId"
    is AppScreen.CustomRemoteWizard -> "wizard:$sessionId"
}

/**
 * Pure back-stack operations on the top-level Navigation 3 stack.
 * [AppScreen.RemoteList] is always kept as the root entry so system back on Home returns to Launcher.
 */
object AppBackStackOperations {
    fun push(backStack: MutableList<NavKey>, destination: AppScreen) {
        if (destination == AppScreen.RemoteList) {
            returnToRoot(backStack)
            return
        }
        if (backStack.lastOrNull() == destination) return
        backStack.add(destination)
    }

    fun pop(backStack: MutableList<NavKey>): NavKey? {
        if (backStack.size <= 1) return null
        return backStack.removeAt(backStack.lastIndex)
    }

    fun returnToRoot(backStack: MutableList<NavKey>) {
        if (backStack.isEmpty()) {
            backStack.add(AppScreen.RemoteList)
            return
        }
        while (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
        if (backStack[0] != AppScreen.RemoteList) {
            backStack[0] = AppScreen.RemoteList
        }
    }

    fun replaceWithExternalDestination(backStack: MutableList<NavKey>, destination: AppScreen) {
        if (backStack.lastOrNull() == destination) return
        returnToRoot(backStack)
        if (destination != AppScreen.RemoteList) {
            backStack.add(destination)
        }
    }
}

/**
 * Navigation results delivered back to the root [AppScreen.RemoteList] entry via Navigation 3's
 * [androidx.navigation3.runtime.result.ResultEventBus], avoiding ViewModel hoisting in [AppNavHost].
 */
sealed interface HomeNavigationEvent {
    data class RemoteCreated(val profile: RemoteProfile) : HomeNavigationEvent
    data class RoomEdited(val oldName: String?, val newName: String?) : HomeNavigationEvent
    data object ShortcutUnavailable : HomeNavigationEvent
}

/**
 * Decouples screen-specific exit rules (such as discarding or prompting on an unsaved learning draft)
 * from [AppNavHost], so the navigation host never inspects or casts screen ViewModels.
 */
class NavigationLeaveCoordinator {
    private val popCleanups = mutableMapOf<NavKey, () -> Unit>()
    private var externalInterceptor: (suspend (AppScreen, () -> Unit) -> Boolean)? = null
    private var externalInterceptorKey: NavKey? = null
    var isBlockingPromptVisible by mutableStateOf(false)

    fun registerPopCleanup(key: NavKey, cleanup: () -> Unit) {
        popCleanups[key] = cleanup
    }

    fun unregisterPopCleanup(key: NavKey) {
        popCleanups.remove(key)
    }

    fun onEntryPopped(key: NavKey) {
        popCleanups.remove(key)?.invoke()
    }

    fun registerExternalInterceptor(
        key: NavKey,
        interceptor: suspend (destination: AppScreen, onProceed: () -> Unit) -> Boolean
    ) {
        externalInterceptorKey = key
        externalInterceptor = interceptor
    }

    fun unregisterExternalInterceptor(key: NavKey) {
        if (externalInterceptorKey == key) {
            externalInterceptorKey = null
            externalInterceptor = null
        }
    }

    /**
     * Gives the currently active screen a chance to intercept an external navigation request
     * (e.g. a widget tap while a draft is in progress). Returns true if intercepted.
     */
    suspend fun interceptExternalNavigation(
        currentKey: NavKey?,
        destination: AppScreen,
        onProceed: () -> Unit
    ): Boolean {
        val interceptor = externalInterceptor?.takeIf { externalInterceptorKey == currentKey } ?: return false
        return interceptor(destination, onProceed)
    }
}

val LocalNavigationLeaveCoordinator = compositionLocalOf<NavigationLeaveCoordinator?> { null }

@Composable
fun RegisterPopCleanup(
    routeKey: NavKey,
    onPop: () -> Unit
) {
    val coordinator = LocalNavigationLeaveCoordinator.current ?: return
    val latestOnPop by rememberUpdatedState(onPop)
    DisposableEffect(coordinator, routeKey) {
        coordinator.registerPopCleanup(routeKey) { latestOnPop() }
        onDispose { coordinator.unregisterPopCleanup(routeKey) }
    }
}

@Composable
fun RegisterExternalLeaveInterceptor(
    routeKey: NavKey,
    interceptor: suspend (destination: AppScreen, onProceed: () -> Unit) -> Boolean
) {
    val coordinator = LocalNavigationLeaveCoordinator.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestInterceptor by rememberUpdatedState(interceptor)
    DisposableEffect(coordinator, routeKey, lifecycle) {
        fun sync() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                coordinator.registerExternalInterceptor(routeKey) { dest, proceed ->
                    latestInterceptor(dest, proceed)
                }
            } else {
                coordinator.unregisterExternalInterceptor(routeKey)
            }
        }
        val observer = LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer)
        sync()
        onDispose {
            lifecycle.removeObserver(observer)
            coordinator.unregisterExternalInterceptor(routeKey)
        }
    }
}
