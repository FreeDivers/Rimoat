package org.qinyan.rimoat.data

import android.content.Context
import android.content.SharedPreferences
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R

/** Explicit three-state internal update: null leaves a field untouched, emptySet clears touchpad IDs. */
internal data class PortablePreferencePatch(
    val dynamicColors: Boolean? = null,
    val pureBlack: Boolean? = null,
    val volumeKeyMapping: Boolean? = null,
    val homeCardSubtitleMode: HomeCardSubtitleMode? = null,
    val touchpadEnabledRemoteIds: Set<String>? = null
) {
    val hasThemeWrites: Boolean
        get() = dynamicColors != null ||
            pureBlack != null ||
            volumeKeyMapping != null ||
            homeCardSubtitleMode != null

    val hasTouchpadWrite: Boolean
        get() = touchpadEnabledRemoteIds != null

    fun hasAny(): Boolean = hasThemeWrites || hasTouchpadWrite
}

internal data class ThemePreferenceSnapshot(
    val trackDynamicColors: Boolean = false,
    val hasDynamicColors: Boolean = false,
    val dynamicColors: Boolean = false,
    val trackPureBlack: Boolean = false,
    val hasPureBlack: Boolean = false,
    val pureBlack: Boolean = false,
    val trackVolumeKeyMapping: Boolean = false,
    val hasVolumeKeyMapping: Boolean = false,
    val volumeKeyMapping: Boolean = false,
    val trackHomeCardSubtitleMode: Boolean = false,
    val hasHomeCardSubtitleMode: Boolean = false,
    val homeCardSubtitleMode: String? = null
)

internal data class TouchpadPreferenceSnapshot(
    val existed: Boolean,
    val remoteIds: Set<String>
)

internal class AppliedPreferenceUndo {
    var themeNeedsRollback: Boolean = false
    var themeSnapshot: ThemePreferenceSnapshot? = null
    var touchpadNeedsRollback: Boolean = false
    var touchpadSnapshot: TouchpadPreferenceSnapshot? = null
    var rollbackAttempted: Boolean = false
}

/** Explicit allow-list. Never enumerate or copy Android or hardware preferences. */
@androidx.annotation.VisibleForTesting
object PortablePreferenceStore {
    private const val THEME_PREFS_NAME = "rimoat_theme_prefs"
    private const val TOUCHPAD_PREFS_NAME = "rimoat_touchpad_prefs"
    private const val KEY_DYNAMIC_COLOR = "use_dynamic_color"
    private const val KEY_PURE_BLACK = "pure_black_background"
    private const val KEY_VOLUME_KEY_MAPPING = "volume_key_mapping"
    private const val KEY_HOME_CARD_SUBTITLE = "home_card_subtitle_mode"
    private const val KEY_TOUCHPAD_ENABLED_IDS = "touchpad_enabled_remote_ids"

    private fun prefs(context: Context) = context.getSharedPreferences(THEME_PREFS_NAME, Context.MODE_PRIVATE)
    private fun touchpadPrefs(context: Context) = context.getSharedPreferences(TOUCHPAD_PREFS_NAME, Context.MODE_PRIVATE)

    fun read(context: Context): PortablePreferences {
        val dynamicColors: Boolean
        val pureBlack: Boolean
        val volumeKeyMapping: Boolean
        val homeCardSubtitleMode: HomeCardSubtitleMode
        synchronized(ThemePreferences.writeLock) {
            val theme = prefs(context)
            dynamicColors = theme.getBoolean(KEY_DYNAMIC_COLOR, false)
            pureBlack = theme.getBoolean(KEY_PURE_BLACK, false)
            volumeKeyMapping = theme.getBoolean(KEY_VOLUME_KEY_MAPPING, false)
            homeCardSubtitleMode = HomeCardSubtitleMode.fromPreference(theme.getString(KEY_HOME_CARD_SUBTITLE, null))
        }
        val touchpadIds = synchronized(RemoteTouchpadPreferences.writeLock) {
            runCatching {
                touchpadPrefs(context)
                    .getStringSet(KEY_TOUCHPAD_ENABLED_IDS, null)
                    ?.filterTo(linkedSetOf()) { it.isNotBlank() }
                    ?.toSet()
                    ?: emptySet()
            }.getOrDefault(emptySet())
        }
        return PortablePreferences(
            dynamicColors = dynamicColors,
            pureBlack = pureBlack,
            volumeKeyMapping = volumeKeyMapping,
            homeCardSubtitleMode = homeCardSubtitleMode,
            touchpadEnabledRemoteIds = touchpadIds
        )
    }

    /**
     * Writes portable preferences while treating an empty [PortablePreferences.touchpadEnabledRemoteIds]
     * as untouched so callers updating theme fields never wipe existing touchpad bindings.
     * Use [applyPatch] when an explicit clear or rollback to an empty set is required.
     */
    fun write(context: Context, values: PortablePreferences) {
        val patch = PortablePreferencePatch(
            dynamicColors = values.dynamicColors,
            pureBlack = values.pureBlack,
            volumeKeyMapping = values.volumeKeyMapping,
            homeCardSubtitleMode = values.homeCardSubtitleMode,
            touchpadEnabledRemoteIds = values.touchpadEnabledRemoteIds.takeIf { it.isNotEmpty() }
        )
        applyPatch(context, patch)
    }

    internal fun applyPatch(
        context: Context,
        patch: PortablePreferencePatch,
        undo: AppliedPreferenceUndo = AppliedPreferenceUndo()
    ) {
        if (!patch.hasAny()) return
        try {
            if (patch.hasThemeWrites) {
                synchronized(ThemePreferences.writeLock) {
                    val theme = prefs(context)
                    undo.themeSnapshot = snapshotTheme(theme, patch)
                    val editor = theme.edit()
                    patch.dynamicColors?.let { editor.putBoolean(KEY_DYNAMIC_COLOR, it) }
                    patch.pureBlack?.let { editor.putBoolean(KEY_PURE_BLACK, it) }
                    patch.volumeKeyMapping?.let { editor.putBoolean(KEY_VOLUME_KEY_MAPPING, it) }
                    patch.homeCardSubtitleMode?.let { editor.putString(KEY_HOME_CARD_SUBTITLE, it.name) }
                    // Android commit() updates memory before disk I/O, so failure still needs rollback.
                    undo.themeNeedsRollback = true
                    check(editor.commit()) { AppStrings.get(R.string.migration_preferences_failed) }
                }
            }
            if (patch.hasTouchpadWrite) {
                val cleaned = checkNotNull(patch.touchpadEnabledRemoteIds)
                    .filterTo(linkedSetOf()) { it.isNotBlank() }
                synchronized(RemoteTouchpadPreferences.writeLock) {
                    val touchpad = touchpadPrefs(context)
                    undo.touchpadSnapshot = snapshotTouchpad(touchpad)
                    val editor = touchpad.edit()
                    editor.putStringSet(KEY_TOUCHPAD_ENABLED_IDS, LinkedHashSet(cleaned))
                    // Register before commit() so a false return or throw still restores in-memory state.
                    undo.touchpadNeedsRollback = true
                    check(editor.commit()) { AppStrings.get(R.string.migration_preferences_failed) }
                    RemoteTouchpadPreferences.get(context).syncEnabledRemoteIds(cleaned)
                }
            }
        } catch (e: Exception) {
            rollbackBestEffort(context, undo, e)
            throw e
        }
    }

    /**
     * Best-effort rollback of every store whose commit was attempted under [undo], preserving
     * [primaryError] and attaching any rollback failure as a suppressed exception.
     */
    internal fun rollbackBestEffort(
        context: Context,
        undo: AppliedPreferenceUndo,
        primaryError: Throwable
    ) {
        if (undo.rollbackAttempted) return
        if (!undo.touchpadNeedsRollback && !undo.themeNeedsRollback) return
        undo.rollbackAttempted = true
        val rootCause = generateSequence(primaryError) { it.cause }.last()
        fun recordRollbackFailure(rollback: Exception) {
            if (rollback !== primaryError) primaryError.addSuppressed(rollback)
            if (rootCause !== primaryError && rollback !== rootCause) rootCause.addSuppressed(rollback)
        }
        if (undo.touchpadNeedsRollback) {
            val snapshot = undo.touchpadSnapshot
            if (snapshot != null) {
                try {
                    synchronized(RemoteTouchpadPreferences.writeLock) {
                        val touchpad = touchpadPrefs(context)
                        val editor = touchpad.edit()
                        if (snapshot.existed) {
                            editor.putStringSet(KEY_TOUCHPAD_ENABLED_IDS, LinkedHashSet(snapshot.remoteIds))
                        } else {
                            editor.remove(KEY_TOUCHPAD_ENABLED_IDS)
                        }
                        val committed = try {
                            editor.commit()
                        } catch (commitError: Exception) {
                            syncTouchpadStateBestEffort(context, touchpad, ::recordRollbackFailure)
                            throw commitError
                        }
                        if (!committed) {
                            syncTouchpadStateBestEffort(context, touchpad, ::recordRollbackFailure)
                            error(AppStrings.get(R.string.migration_preferences_failed))
                        }
                        undo.touchpadNeedsRollback = false
                        RemoteTouchpadPreferences.get(context).syncEnabledRemoteIds(snapshot.remoteIds)
                    }
                } catch (rollback: Exception) {
                    recordRollbackFailure(rollback)
                }
            }
        }
        if (undo.themeNeedsRollback) {
            val snapshot = undo.themeSnapshot
            if (snapshot != null) {
                try {
                    synchronized(ThemePreferences.writeLock) {
                        val editor = prefs(context).edit()
                        if (snapshot.trackDynamicColors) {
                            restoreThemeKey(editor, KEY_DYNAMIC_COLOR, snapshot.hasDynamicColors, snapshot.dynamicColors)
                        }
                        if (snapshot.trackPureBlack) {
                            restoreThemeKey(editor, KEY_PURE_BLACK, snapshot.hasPureBlack, snapshot.pureBlack)
                        }
                        if (snapshot.trackVolumeKeyMapping) {
                            restoreThemeKey(editor, KEY_VOLUME_KEY_MAPPING, snapshot.hasVolumeKeyMapping, snapshot.volumeKeyMapping)
                        }
                        if (snapshot.trackHomeCardSubtitleMode) {
                            if (snapshot.hasHomeCardSubtitleMode) {
                                editor.putString(KEY_HOME_CARD_SUBTITLE, snapshot.homeCardSubtitleMode)
                            } else {
                                editor.remove(KEY_HOME_CARD_SUBTITLE)
                            }
                        }
                        check(editor.commit()) { AppStrings.get(R.string.migration_preferences_failed) }
                        undo.themeNeedsRollback = false
                    }
                } catch (rollback: Exception) {
                    recordRollbackFailure(rollback)
                }
            }
        }
    }

    private fun syncTouchpadStateBestEffort(
        context: Context,
        touchpad: SharedPreferences,
        onError: (Exception) -> Unit
    ) {
        try {
            val observed = touchpad.getStringSet(KEY_TOUCHPAD_ENABLED_IDS, null)
                ?.filterTo(linkedSetOf()) { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()
            RemoteTouchpadPreferences.get(context).syncEnabledRemoteIds(observed)
        } catch (syncError: Exception) {
            onError(syncError)
        }
    }

    private fun snapshotTheme(theme: SharedPreferences, patch: PortablePreferencePatch): ThemePreferenceSnapshot {
        val trackDynamic = patch.dynamicColors != null
        val trackPureBlack = patch.pureBlack != null
        val trackVolume = patch.volumeKeyMapping != null
        val trackSubtitle = patch.homeCardSubtitleMode != null
        val subtitleExists = trackSubtitle && theme.contains(KEY_HOME_CARD_SUBTITLE)
        return ThemePreferenceSnapshot(
            trackDynamicColors = trackDynamic,
            hasDynamicColors = trackDynamic && theme.contains(KEY_DYNAMIC_COLOR),
            dynamicColors = if (trackDynamic) theme.getBoolean(KEY_DYNAMIC_COLOR, false) else false,
            trackPureBlack = trackPureBlack,
            hasPureBlack = trackPureBlack && theme.contains(KEY_PURE_BLACK),
            pureBlack = if (trackPureBlack) theme.getBoolean(KEY_PURE_BLACK, false) else false,
            trackVolumeKeyMapping = trackVolume,
            hasVolumeKeyMapping = trackVolume && theme.contains(KEY_VOLUME_KEY_MAPPING),
            volumeKeyMapping = if (trackVolume) theme.getBoolean(KEY_VOLUME_KEY_MAPPING, false) else false,
            trackHomeCardSubtitleMode = trackSubtitle,
            hasHomeCardSubtitleMode = subtitleExists,
            homeCardSubtitleMode = if (subtitleExists) theme.getString(KEY_HOME_CARD_SUBTITLE, null) else null
        )
    }

    private fun snapshotTouchpad(touchpad: SharedPreferences): TouchpadPreferenceSnapshot {
        val existed = touchpad.contains(KEY_TOUCHPAD_ENABLED_IDS)
        val ids = if (existed) {
            touchpad.getStringSet(KEY_TOUCHPAD_ENABLED_IDS, null)
                ?.filterTo(linkedSetOf()) { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()
        } else {
            emptySet()
        }
        return TouchpadPreferenceSnapshot(existed = existed, remoteIds = ids)
    }

    private fun restoreThemeKey(
        editor: SharedPreferences.Editor,
        key: String,
        existed: Boolean,
        previousValue: Boolean
    ) {
        if (existed) {
            editor.putBoolean(key, previousValue)
        } else {
            editor.remove(key)
        }
    }
}
