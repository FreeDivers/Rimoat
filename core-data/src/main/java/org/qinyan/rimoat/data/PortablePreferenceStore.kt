package org.qinyan.rimoat.data

import android.content.Context

/** Explicit allow-list. Never enumerate or copy Android or hardware preferences. */
@androidx.annotation.VisibleForTesting
object PortablePreferenceStore {
    private const val THEME_PREFS_NAME = "rimoat_theme_prefs"
    private const val TOUCHPAD_PREFS_NAME = "rimoat_touchpad_prefs"
    private const val KEY_TOUCHPAD_ENABLED_IDS = "touchpad_enabled_remote_ids"

    private fun prefs(context: Context) = context.getSharedPreferences(THEME_PREFS_NAME, Context.MODE_PRIVATE)
    private fun touchpadPrefs(context: Context) = context.getSharedPreferences(TOUCHPAD_PREFS_NAME, Context.MODE_PRIVATE)

    fun read(context: Context): PortablePreferences {
        val theme = prefs(context)
        val touchpadIds = runCatching {
            touchpadPrefs(context)
                .getStringSet(KEY_TOUCHPAD_ENABLED_IDS, null)
                ?.filterTo(linkedSetOf()) { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()
        }.getOrDefault(emptySet())
        return PortablePreferences(
            dynamicColors = theme.getBoolean("use_dynamic_color", false),
            pureBlack = theme.getBoolean("pure_black_background", false),
            volumeKeyMapping = theme.getBoolean("volume_key_mapping", false),
            homeCardSubtitleMode = HomeCardSubtitleMode.fromPreference(theme.getString("home_card_subtitle_mode", null)),
            touchpadEnabledRemoteIds = touchpadIds
        )
    }

    fun write(context: Context, values: PortablePreferences) {
        val hasThemeWrites = values.dynamicColors != null ||
            values.pureBlack != null ||
            values.volumeKeyMapping != null ||
            values.homeCardSubtitleMode != null
        if (hasThemeWrites) {
            val editor = prefs(context).edit()
            values.dynamicColors?.let { editor.putBoolean("use_dynamic_color", it) }
            values.pureBlack?.let { editor.putBoolean("pure_black_background", it) }
            values.volumeKeyMapping?.let { editor.putBoolean("volume_key_mapping", it) }
            values.homeCardSubtitleMode?.let { editor.putString("home_card_subtitle_mode", it.name) }
            check(editor.commit()) { org.qinyan.rimoat.i18n.AppStrings.get(org.qinyan.rimoat.i18n.R.string.migration_preferences_failed) }
        }
        if (values.touchpadEnabledRemoteIds.isNotEmpty()) {
            val cleaned = values.touchpadEnabledRemoteIds.filterTo(linkedSetOf()) { it.isNotBlank() }
            val editor = touchpadPrefs(context).edit()
            editor.putStringSet(KEY_TOUCHPAD_ENABLED_IDS, cleaned)
            check(editor.commit()) { org.qinyan.rimoat.i18n.AppStrings.get(org.qinyan.rimoat.i18n.R.string.migration_preferences_failed) }
            runCatching { RemoteTouchpadPreferences.get(context).replaceAll(cleaned) }
        }
    }
}
