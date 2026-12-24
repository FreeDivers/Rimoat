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
        val updated = if (enabled) _enabledRemoteIds.value + remoteId else _enabledRemoteIds.value - remoteId
        if (updated == _enabledRemoteIds.value) return
        prefs.edit().putStringSet(KEY_ENABLED_IDS, LinkedHashSet(updated)).apply()
        _enabledRemoteIds.value = updated
    }

    fun removeAll(remoteIds: Set<String>) {
        if (remoteIds.isEmpty()) return
        val updated = _enabledRemoteIds.value - remoteIds
        if (updated == _enabledRemoteIds.value) return
        prefs.edit().putStringSet(KEY_ENABLED_IDS, LinkedHashSet(updated)).apply()
        _enabledRemoteIds.value = updated
    }

    fun mergeEnabled(remoteIds: Set<String>) {
        val cleaned = remoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }
        if (cleaned.isEmpty()) return
        val updated = _enabledRemoteIds.value + cleaned
        if (updated == _enabledRemoteIds.value) return
        prefs.edit().putStringSet(KEY_ENABLED_IDS, LinkedHashSet(updated)).apply()
        _enabledRemoteIds.value = updated
    }

    fun replaceAll(remoteIds: Set<String>) {
        val updated = remoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }.toSet()
        if (updated == _enabledRemoteIds.value) return
        prefs.edit().putStringSet(KEY_ENABLED_IDS, LinkedHashSet(updated)).apply()
        _enabledRemoteIds.value = updated
    }

    /** Updates the in-memory StateFlow after an external synchronous commit or rollback. */
    internal fun syncEnabledRemoteIds(remoteIds: Set<String>) {
        _enabledRemoteIds.value = remoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }.toSet()
    }

    private fun readIds(): Set<String> =
        prefs.getStringSet(KEY_ENABLED_IDS, null)?.filterTo(linkedSetOf()) { it.isNotBlank() }?.toSet() ?: emptySet()

    companion object {
        private const val PREFS_NAME = "rimoat_touchpad_prefs"
        private const val KEY_ENABLED_IDS = "touchpad_enabled_remote_ids"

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
