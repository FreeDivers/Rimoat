package org.qinyan.rimoat.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Per-remote presentation choice for the gesture touchpad. It is kept outside remote JSON,
 * so toggling it never rewrites saved signals, backup data or the remote's update time.
 */
class RemoteTouchpadPreferences private constructor(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _enabledRemoteIds = MutableStateFlow(readIds())
    val enabledRemoteIds: StateFlow<Set<String>> = _enabledRemoteIds.asStateFlow()

    fun isEnabled(remoteId: String): Boolean = remoteId in _enabledRemoteIds.value

    fun setEnabled(remoteId: String, enabled: Boolean) {
        if (remoteId.isBlank()) return
        mutate { current -> if (enabled) current + remoteId else current - remoteId }
    }

    fun removeAll(remoteIds: Set<String>) {
        if (remoteIds.isEmpty()) return
        mutate { current -> current - remoteIds }
    }

    fun mergeEnabled(remoteIds: Set<String>) {
        val cleaned = remoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }
        if (cleaned.isEmpty()) return
        mutate { current -> current + cleaned }
    }

    fun replaceAll(remoteIds: Set<String>) {
        val updated = remoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }.toSet()
        mutate { updated }
    }

    /** Updates the in-memory StateFlow after an external synchronous commit or rollback. */
    internal fun syncEnabledRemoteIds(remoteIds: Set<String>) {
        val cleaned = remoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }.toSet()
        synchronized(writeLock) {
            _enabledRemoteIds.value = cleaned
        }
    }

    private inline fun mutate(transform: (Set<String>) -> Set<String>) {
        synchronized(writeLock) {
            val current = _enabledRemoteIds.value
            val updated = transform(current)
            if (updated == current) return
            prefs.edit().putStringSet(KEY_ENABLED_IDS, LinkedHashSet(updated)).apply()
            _enabledRemoteIds.value = updated
        }
    }

    private fun readIds(): Set<String> =
        prefs.getStringSet(KEY_ENABLED_IDS, null)?.filterTo(linkedSetOf()) { it.isNotBlank() }?.toSet() ?: emptySet()

    companion object {
        private const val PREFS_NAME = "rimoat_touchpad_prefs"
        private const val KEY_ENABLED_IDS = "touchpad_enabled_remote_ids"
        internal val writeLock = Any()

        @Volatile private var cached: Pair<Context, RemoteTouchpadPreferences>? = null

        /** One instance per application object; a new application (for example in tests) gets fresh state. */
        fun get(context: Context): RemoteTouchpadPreferences {
            val app = context.applicationContext ?: context
            cached?.let { (owner, instance) -> if (owner === app) return instance }
            return synchronized(this) {
                cached?.takeIf { it.first === app }?.second
                    ?: RemoteTouchpadPreferences(app).also { cached = app to it }
            }
        }
    }
}
