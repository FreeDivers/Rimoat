package org.qinyan.rimoat.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Isolated launch-behavior preferences kept separate from remote profiles and backup state.
 */
class LaunchPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _openLastUsedRemoteOnLaunch = MutableStateFlow(
        prefs.getBoolean(KEY_OPEN_LAST_USED_REMOTE_ON_LAUNCH, false)
    )
    val openLastUsedRemoteOnLaunch: StateFlow<Boolean> = _openLastUsedRemoteOnLaunch.asStateFlow()

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_OPEN_LAST_USED_REMOTE_ON_LAUNCH || key == null) {
            _openLastUsedRemoteOnLaunch.value =
                prefs.getBoolean(KEY_OPEN_LAST_USED_REMOTE_ON_LAUNCH, false)
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    fun setOpenLastUsedRemoteOnLaunch(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OPEN_LAST_USED_REMOTE_ON_LAUNCH, enabled).apply()
        _openLastUsedRemoteOnLaunch.value = enabled
    }

    companion object {
        const val PREFS_NAME = "rimoat_launch_prefs"
        const val KEY_OPEN_LAST_USED_REMOTE_ON_LAUNCH = "open_last_used_remote_on_launch"
    }
}

/**
 * Picks the target remote for normal cold-start auto-open from a loaded repository snapshot.
 * Prefers the most recently used valid remote, falling back to the sole valid remote when only
 * one remote exists. Returns null when loading failed, the library is empty, or multiple remotes
 * exist with no recorded recent usage.
 */
fun selectColdStartRemote(
    remotes: List<RemoteProfile>,
    hasLoadError: Boolean = false
): RemoteProfile? {
    if (hasLoadError) return null
    val valid = remotes.filter { it.id.isNotBlank() }
    if (valid.isEmpty()) return null
    val recentlyUsed = valid.filter { it.lastUsedAt > 0L }
    if (recentlyUsed.isNotEmpty()) {
        return recentlyUsed.minWith(
            compareByDescending<RemoteProfile> { it.lastUsedAt }
                .thenByDescending { it.isFavorite }
                .thenByDescending { it.updatedAt }
                .thenBy { it.id }
        )
    }
    return valid.singleOrNull()
}
