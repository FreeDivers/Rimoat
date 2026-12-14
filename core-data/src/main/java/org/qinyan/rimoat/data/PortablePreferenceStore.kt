package org.qinyan.rimoat.data

import android.content.Context

/** Explicit allow-list. Never enumerate or copy Android or hardware preferences. */
internal object PortablePreferenceStore {
    private fun prefs(context: Context) = context.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)
    fun read(context: Context) = PortablePreferences(
        dynamicColors = prefs(context).getBoolean("use_dynamic_color", false),
        pureBlack = prefs(context).getBoolean("pure_black_background", false),
        volumeKeyMapping = prefs(context).getBoolean("volume_key_mapping", false),
        homeCardSubtitleMode = HomeCardSubtitleMode.fromPreference(prefs(context).getString("home_card_subtitle_mode", null))
    )
    fun write(context: Context, values: PortablePreferences) {
        val editor = prefs(context).edit()
        values.dynamicColors?.let { editor.putBoolean("use_dynamic_color", it) }
        values.pureBlack?.let { editor.putBoolean("pure_black_background", it) }
        values.volumeKeyMapping?.let { editor.putBoolean("volume_key_mapping", it) }
        values.homeCardSubtitleMode?.let { editor.putString("home_card_subtitle_mode", it.name) }
        check(editor.commit()) { org.qinyan.rimoat.i18n.AppStrings.get(org.qinyan.rimoat.i18n.R.string.migration_preferences_failed) }
    }
}
