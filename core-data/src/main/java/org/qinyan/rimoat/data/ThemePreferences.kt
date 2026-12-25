package org.qinyan.rimoat.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ExternalUsbPermissionMode {
    ASK_EVERY_TIME,
    AUTO_REQUEST,
    NEVER_ASK
}

enum class ShortcutSelectionMode {
    AUTO,
    MANUAL;

    companion object {
        fun fromPreference(value: String?): ShortcutSelectionMode =
            entries.firstOrNull { it.name == value } ?: AUTO
    }
}

/**
 * Manages theme preferences: choosing between the app's custom built-in
 * green palette or Android's system dynamic colors (Material You).
 */
class ThemePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)

    private val _useDynamicColor = MutableStateFlow(prefs.getBoolean(KEY_USE_DYNAMIC_COLOR, false))
    val useDynamicColor: StateFlow<Boolean> = _useDynamicColor.asStateFlow()

    private val _colorMode = MutableStateFlow(AppColorMode.fromPreference(prefs.getString(KEY_COLOR_MODE, null)))
    val colorMode: StateFlow<AppColorMode> = _colorMode.asStateFlow()

    private val _pureBlackBackground = MutableStateFlow(prefs.getBoolean(KEY_PURE_BLACK_BACKGROUND, false))
    val pureBlackBackground: StateFlow<Boolean> = _pureBlackBackground.asStateFlow()

    private val _homeCardSubtitleMode = MutableStateFlow(
        HomeCardSubtitleMode.fromPreference(prefs.getString(KEY_HOME_CARD_SUBTITLE_MODE, null))
    )
    val homeCardSubtitleMode: StateFlow<HomeCardSubtitleMode> = _homeCardSubtitleMode.asStateFlow()

    private val _rotationDirection = MutableStateFlow(
        ScreenRotationDirection.fromPreference(prefs.getString(KEY_ROTATION_DIRECTION, null))
    )
    val rotationDirection: StateFlow<ScreenRotationDirection> = _rotationDirection.asStateFlow()

    private val _autoRotateScreen = MutableStateFlow(prefs.getBoolean(KEY_AUTO_ROTATE_SCREEN, false))
    val autoRotateScreen: StateFlow<Boolean> = _autoRotateScreen.asStateFlow()

    private val _rotationCondition = MutableStateFlow(
        ScreenRotationCondition.fromPreference(prefs.getString(KEY_ROTATION_CONDITION, null))
    )
    val rotationCondition: StateFlow<ScreenRotationCondition> = _rotationCondition.asStateFlow()

    private val _rotationScope = MutableStateFlow(
        ScreenRotationScope.fromPreference(prefs.getString(KEY_ROTATION_SCOPE, null))
    )
    val rotationScope: StateFlow<ScreenRotationScope> = _rotationScope.asStateFlow()

    private val _suppressRotationPrompt = MutableStateFlow(prefs.getBoolean(KEY_SUPPRESS_ROTATION_PROMPT, false))
    val suppressRotationPrompt: StateFlow<Boolean> = _suppressRotationPrompt.asStateFlow()

    private val _externalUsbPermissionMode = MutableStateFlow(readExternalUsbPermissionMode())
    val externalUsbPermissionMode: StateFlow<ExternalUsbPermissionMode> =
        _externalUsbPermissionMode.asStateFlow()

    private val _volumeKeyMapping = MutableStateFlow(prefs.getBoolean(KEY_VOLUME_KEY_MAPPING, false))
    val volumeKeyMapping: StateFlow<Boolean> = _volumeKeyMapping.asStateFlow()

    private val _shortcutMode = MutableStateFlow(
        ShortcutSelectionMode.fromPreference(prefs.getString(KEY_SHORTCUT_MODE, null))
    )
    val shortcutMode: StateFlow<ShortcutSelectionMode> = _shortcutMode.asStateFlow()

    private val _hasManualShortcutSelection = MutableStateFlow(
        prefs.getBoolean(KEY_SHORTCUT_MANUAL_CONFIGURED, false)
    )
    val hasManualShortcutSelection: StateFlow<Boolean> = _hasManualShortcutSelection.asStateFlow()

    private val _manualShortcutIds = MutableStateFlow(readManualShortcutIds())
    val manualShortcutIds: StateFlow<Set<String>> = _manualShortcutIds.asStateFlow()

    private val preferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        synchronized(writeLock) {
            when (key) {
                null -> reloadAllFromPrefs()
                KEY_USE_DYNAMIC_COLOR -> _useDynamicColor.value = prefs.getBoolean(KEY_USE_DYNAMIC_COLOR, false)
                KEY_COLOR_MODE -> _colorMode.value = AppColorMode.fromPreference(prefs.getString(KEY_COLOR_MODE, null))
                KEY_PURE_BLACK_BACKGROUND -> _pureBlackBackground.value = prefs.getBoolean(KEY_PURE_BLACK_BACKGROUND, false)
                KEY_HOME_CARD_SUBTITLE_MODE -> _homeCardSubtitleMode.value =
                    HomeCardSubtitleMode.fromPreference(prefs.getString(KEY_HOME_CARD_SUBTITLE_MODE, null))
                KEY_ROTATION_DIRECTION -> _rotationDirection.value =
                    ScreenRotationDirection.fromPreference(prefs.getString(KEY_ROTATION_DIRECTION, null))
                KEY_AUTO_ROTATE_SCREEN -> _autoRotateScreen.value = prefs.getBoolean(KEY_AUTO_ROTATE_SCREEN, false)
                KEY_ROTATION_CONDITION -> _rotationCondition.value =
                    ScreenRotationCondition.fromPreference(prefs.getString(KEY_ROTATION_CONDITION, null))
                KEY_ROTATION_SCOPE -> _rotationScope.value =
                    ScreenRotationScope.fromPreference(prefs.getString(KEY_ROTATION_SCOPE, null))
                KEY_SUPPRESS_ROTATION_PROMPT -> _suppressRotationPrompt.value =
                    prefs.getBoolean(KEY_SUPPRESS_ROTATION_PROMPT, false)
                KEY_AUTO_REQUEST_USB_PERMISSION, KEY_SUPPRESS_USB_PERMISSION_PROMPT ->
                    _externalUsbPermissionMode.value = readExternalUsbPermissionMode()
                KEY_VOLUME_KEY_MAPPING -> _volumeKeyMapping.value = prefs.getBoolean(KEY_VOLUME_KEY_MAPPING, false)
                KEY_SHORTCUT_MODE -> _shortcutMode.value =
                    ShortcutSelectionMode.fromPreference(prefs.getString(KEY_SHORTCUT_MODE, null))
                KEY_SHORTCUT_MANUAL_CONFIGURED -> _hasManualShortcutSelection.value =
                    prefs.getBoolean(KEY_SHORTCUT_MANUAL_CONFIGURED, false)
                KEY_SHORTCUT_MANUAL_IDS -> _manualShortcutIds.value = readManualShortcutIds()
            }
        }
    }

    private fun reloadAllFromPrefs() {
        _useDynamicColor.value = prefs.getBoolean(KEY_USE_DYNAMIC_COLOR, false)
        _colorMode.value = AppColorMode.fromPreference(prefs.getString(KEY_COLOR_MODE, null))
        _pureBlackBackground.value = prefs.getBoolean(KEY_PURE_BLACK_BACKGROUND, false)
        _homeCardSubtitleMode.value = HomeCardSubtitleMode.fromPreference(prefs.getString(KEY_HOME_CARD_SUBTITLE_MODE, null))
        _rotationDirection.value = ScreenRotationDirection.fromPreference(prefs.getString(KEY_ROTATION_DIRECTION, null))
        _autoRotateScreen.value = prefs.getBoolean(KEY_AUTO_ROTATE_SCREEN, false)
        _rotationCondition.value = ScreenRotationCondition.fromPreference(prefs.getString(KEY_ROTATION_CONDITION, null))
        _rotationScope.value = ScreenRotationScope.fromPreference(prefs.getString(KEY_ROTATION_SCOPE, null))
        _suppressRotationPrompt.value = prefs.getBoolean(KEY_SUPPRESS_ROTATION_PROMPT, false)
        _externalUsbPermissionMode.value = readExternalUsbPermissionMode()
        _volumeKeyMapping.value = prefs.getBoolean(KEY_VOLUME_KEY_MAPPING, false)
        _shortcutMode.value = ShortcutSelectionMode.fromPreference(prefs.getString(KEY_SHORTCUT_MODE, null))
        _hasManualShortcutSelection.value = prefs.getBoolean(KEY_SHORTCUT_MANUAL_CONFIGURED, false)
        _manualShortcutIds.value = readManualShortcutIds()
    }
    init { prefs.registerOnSharedPreferenceChangeListener(preferenceListener) }

    val isDynamicColorSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun setUseDynamicColor(useDynamic: Boolean) {
        synchronized(writeLock) {
            prefs.edit().putBoolean(KEY_USE_DYNAMIC_COLOR, useDynamic).apply()
            _useDynamicColor.value = useDynamic
        }
    }

    fun setColorMode(mode: AppColorMode) {
        synchronized(writeLock) {
            prefs.edit().putString(KEY_COLOR_MODE, mode.name).apply()
            _colorMode.value = mode
        }
    }

    companion object {
        internal val writeLock = Any()
        private const val KEY_USE_DYNAMIC_COLOR = "use_dynamic_color"
        private const val KEY_COLOR_MODE = "app_color_mode"
        private const val KEY_PURE_BLACK_BACKGROUND = "pure_black_background"
        private const val KEY_HOME_CARD_SUBTITLE_MODE = "home_card_subtitle_mode"
        private const val KEY_ROTATION_DIRECTION = "screen_rotation_direction"
        private const val KEY_AUTO_ROTATE_SCREEN = "auto_rotate_screen"
        private const val KEY_ROTATION_CONDITION = "screen_rotation_condition"
        private const val KEY_ROTATION_SCOPE = "screen_rotation_scope"
        private const val KEY_SUPPRESS_ROTATION_PROMPT = "suppress_rotation_prompt"
        private const val KEY_AUTO_REQUEST_USB_PERMISSION = "auto_request_usb_permission"
        private const val KEY_SUPPRESS_USB_PERMISSION_PROMPT = "suppress_usb_permission_prompt"
        private const val KEY_VOLUME_KEY_MAPPING = "volume_key_mapping"
        private const val KEY_SHORTCUT_MODE = "launcher_shortcut_mode"
        private const val KEY_SHORTCUT_MANUAL_CONFIGURED = "launcher_shortcut_manual_configured"
        private const val KEY_SHORTCUT_MANUAL_IDS = "launcher_shortcut_manual_ids"
    }

    fun setPureBlackBackground(enabled: Boolean) {
        synchronized(writeLock) {
            prefs.edit().putBoolean(KEY_PURE_BLACK_BACKGROUND, enabled).apply()
            _pureBlackBackground.value = enabled
        }
    }

    fun setHomeCardSubtitleMode(mode: HomeCardSubtitleMode) {
        synchronized(writeLock) {
            prefs.edit().putString(KEY_HOME_CARD_SUBTITLE_MODE, mode.name).apply()
            _homeCardSubtitleMode.value = mode
        }
    }

    fun setRotationDirection(direction: ScreenRotationDirection) {
        synchronized(writeLock) {
            prefs.edit().putString(KEY_ROTATION_DIRECTION, direction.name).apply()
            _rotationDirection.value = direction
        }
    }

    fun setAutoRotateScreen(enabled: Boolean) {
        synchronized(writeLock) {
            prefs.edit().putBoolean(KEY_AUTO_ROTATE_SCREEN, enabled).apply()
            _autoRotateScreen.value = enabled
        }
    }

    fun setRotationCondition(condition: ScreenRotationCondition) {
        synchronized(writeLock) {
            prefs.edit().putString(KEY_ROTATION_CONDITION, condition.name).apply()
            _rotationCondition.value = condition
        }
    }

    fun setRotationScope(scope: ScreenRotationScope) {
        synchronized(writeLock) {
            prefs.edit().putString(KEY_ROTATION_SCOPE, scope.name).apply()
            _rotationScope.value = scope
        }
    }

    fun setSuppressRotationPrompt(suppressed: Boolean) {
        synchronized(writeLock) {
            prefs.edit().putBoolean(KEY_SUPPRESS_ROTATION_PROMPT, suppressed).apply()
            _suppressRotationPrompt.value = suppressed
        }
    }

    fun setExternalUsbPermissionMode(mode: ExternalUsbPermissionMode) {
        synchronized(writeLock) {
            prefs.edit()
                .putBoolean(KEY_AUTO_REQUEST_USB_PERMISSION, mode == ExternalUsbPermissionMode.AUTO_REQUEST)
                .putBoolean(KEY_SUPPRESS_USB_PERMISSION_PROMPT, mode == ExternalUsbPermissionMode.NEVER_ASK)
                .apply()
            _externalUsbPermissionMode.value = readExternalUsbPermissionMode()
        }
    }

    fun setVolumeKeyMapping(enabled: Boolean) {
        synchronized(writeLock) {
            prefs.edit().putBoolean(KEY_VOLUME_KEY_MAPPING, enabled).apply()
            _volumeKeyMapping.value = enabled
        }
    }

    fun setShortcutMode(mode: ShortcutSelectionMode) {
        synchronized(writeLock) {
            prefs.edit().putString(KEY_SHORTCUT_MODE, mode.name).apply()
            _shortcutMode.value = mode
        }
    }

    fun setManualShortcutIds(ids: Set<String>) {
        val cleaned = ids.filterTo(linkedSetOf()) { it.isNotBlank() }.toSet()
        synchronized(writeLock) {
            prefs.edit()
                .putBoolean(KEY_SHORTCUT_MANUAL_CONFIGURED, true)
                .putStringSet(KEY_SHORTCUT_MANUAL_IDS, LinkedHashSet(cleaned))
                .apply()
            _hasManualShortcutSelection.value = true
            _manualShortcutIds.value = cleaned
        }
    }

    fun removeManualShortcutIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        synchronized(writeLock) {
            val current = _manualShortcutIds.value
            val remaining = current - ids
            if (remaining == current) return
            prefs.edit()
                .putBoolean(KEY_SHORTCUT_MANUAL_CONFIGURED, true)
                .putStringSet(KEY_SHORTCUT_MANUAL_IDS, LinkedHashSet(remaining))
                .apply()
            _hasManualShortcutSelection.value = true
            _manualShortcutIds.value = remaining
        }
    }

    fun enableManualShortcuts(initialIds: Set<String>) {
        val cleaned = initialIds.filterTo(linkedSetOf()) { it.isNotBlank() }.toSet()
        synchronized(writeLock) {
            prefs.edit()
                .putString(KEY_SHORTCUT_MODE, ShortcutSelectionMode.MANUAL.name)
                .putBoolean(KEY_SHORTCUT_MANUAL_CONFIGURED, true)
                .putStringSet(KEY_SHORTCUT_MANUAL_IDS, LinkedHashSet(cleaned))
                .apply()
            _hasManualShortcutSelection.value = true
            _manualShortcutIds.value = cleaned
            _shortcutMode.value = ShortcutSelectionMode.MANUAL
        }
    }

    private fun readManualShortcutIds(): Set<String> =
        prefs.getStringSet(KEY_SHORTCUT_MANUAL_IDS, null)
            ?.filterTo(linkedSetOf()) { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()

    private fun readExternalUsbPermissionMode(): ExternalUsbPermissionMode {
        val stored = prefs.all
        // Automatic requests take precedence when both legacy flags are set.
        return when {
            stored[KEY_AUTO_REQUEST_USB_PERMISSION] == true -> ExternalUsbPermissionMode.AUTO_REQUEST
            stored[KEY_SUPPRESS_USB_PERMISSION_PROMPT] == true -> ExternalUsbPermissionMode.NEVER_ASK
            else -> ExternalUsbPermissionMode.ASK_EVERY_TIME
        }
    }
}

