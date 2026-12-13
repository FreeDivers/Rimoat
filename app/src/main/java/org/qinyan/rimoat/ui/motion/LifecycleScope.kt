package org.qinyan.rimoat.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.rememberLifecycleOwner

/**
 * Observes the nearest [LocalLifecycleOwner] and returns true only while it is at least [Lifecycle.State.RESUMED].
 * Navigation 3 caps transitioning and back-stack entries below RESUMED automatically, and in-screen
 * sub-containers use [ProvideScopedLifecycle] so all UI components share one standard lifecycle signal.
 */
@Composable
fun isLifecycleResumed(): Boolean {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return state.isAtLeast(Lifecycle.State.RESUMED)
}

/**
 * Provides a child [LocalLifecycleOwner] whose state is capped below the parent lifecycle whenever
 * an in-screen sub-scene or pane is transitioning (`STARTED`) or hidden (`CREATED`).
 */
@Composable
fun ProvideScopedLifecycle(
    active: Boolean,
    visible: Boolean = true,
    content: @Composable () -> Unit
) {
    val maxLifecycle = when {
        active -> Lifecycle.State.RESUMED
        visible -> Lifecycle.State.STARTED
        else -> Lifecycle.State.CREATED
    }
    val scopedOwner = rememberLifecycleOwner(maxLifecycle = maxLifecycle)
    CompositionLocalProvider(LocalLifecycleOwner provides scopedOwner) {
        content()
    }
}
