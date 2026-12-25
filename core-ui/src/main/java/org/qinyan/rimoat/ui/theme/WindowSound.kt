package org.qinyan.rimoat.ui.theme

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.util.WeakHashMap

private class WindowSoundState(
    var refCount: Int,
    val originalEnabled: Boolean
)

private val silencedWindowStates = WeakHashMap<View, WindowSoundState>()

/** Silence controls owned by a new window, including the sheet's built-in drag handle. */
@Composable
fun SilenceWindowClickSounds() {
    val view = LocalView.current
    DisposableEffect(view) {
        val state = synchronized(silencedWindowStates) {
            val existing = silencedWindowStates[view]
            if (existing == null) {
                WindowSoundState(refCount = 1, originalEnabled = view.isSoundEffectsEnabled)
                    .also { silencedWindowStates[view] = it }
            } else {
                existing.refCount += 1
                existing
            }
        }
        view.isSoundEffectsEnabled = false
        onDispose {
            val restoreEnabled = synchronized(silencedWindowStates) {
                state.refCount -= 1
                if (state.refCount <= 0) {
                    silencedWindowStates.remove(view)
                    state.originalEnabled
                } else {
                    null
                }
            }
            if (restoreEnabled != null) {
                view.isSoundEffectsEnabled = restoreEnabled
            } else {
                view.isSoundEffectsEnabled = false
            }
        }
    }
}
