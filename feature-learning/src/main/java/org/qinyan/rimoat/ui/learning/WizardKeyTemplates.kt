package org.qinyan.rimoat.ui.learning

import androidx.annotation.StringRes
import kotlinx.serialization.Serializable
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.i18n.R

/** Built-in localized learning template presets that do not map to a single legacy [ButtonKey]. */
@Serializable
enum class WizardKeyPreset {
    AC_SCENE_COOL_26,
    AC_SCENE_HEAT_24,
    AC_SCENE_DRY,
    LIGHT_BRIGHTNESS_UP,
    LIGHT_BRIGHTNESS_DOWN,
    LIGHT_COLOR_TEMP,
    VACUUM_CLEAN_PAUSE,
    VACUUM_DOCK,
    VACUUM_SPOT_CLEAN,
    VACUUM_SUCTION;

    val isAcScene: Boolean
        get() = this == AC_SCENE_COOL_26 || this == AC_SCENE_HEAT_24 || this == AC_SCENE_DRY
}

val WizardKeyPreset.labelRes: Int
    @StringRes get() = when (this) {
        WizardKeyPreset.AC_SCENE_COOL_26 -> R.string.learning_ac_scene_cool_26
        WizardKeyPreset.AC_SCENE_HEAT_24 -> R.string.learning_ac_scene_heat_24
        WizardKeyPreset.AC_SCENE_DRY -> R.string.learning_ac_scene_dry
        WizardKeyPreset.LIGHT_BRIGHTNESS_UP -> R.string.learning_key_brightness_up
        WizardKeyPreset.LIGHT_BRIGHTNESS_DOWN -> R.string.learning_key_brightness_down
        WizardKeyPreset.LIGHT_COLOR_TEMP -> R.string.learning_key_color_temp
        WizardKeyPreset.VACUUM_CLEAN_PAUSE -> R.string.learning_key_vacuum_clean_pause
        WizardKeyPreset.VACUUM_DOCK -> R.string.learning_key_vacuum_dock
        WizardKeyPreset.VACUUM_SPOT_CLEAN -> R.string.learning_key_vacuum_spot
        WizardKeyPreset.VACUUM_SUCTION -> R.string.learning_key_vacuum_suction
    }

internal object WizardKeyTemplates {
    private fun defaultKey(
        key: ButtonKey,
        iconName: String? = null,
        acAction: AcAction? = null
    ) = WizardKeyItem(
        label = key.name,
        builtinLabel = key.name,
        key = key,
        iconName = iconName,
        acAction = acAction
    )

    private fun presetKey(
        preset: WizardKeyPreset,
        iconName: String? = null
    ) = WizardKeyItem(
        label = preset.name,
        iconName = iconName,
        preset = preset
    )

    fun generateDefaultQueue(type: ApplianceType): List<WizardKeyItem> {
        return when (type) {
            ApplianceType.SET_TOP_BOX, ApplianceType.IPTV -> generateDefaultQueue(DeviceCategory.TV) + listOf(
                defaultKey(ButtonKey.CHANNEL_UP, iconName = "arrow_drop_up"),
                defaultKey(ButtonKey.CHANNEL_DOWN, iconName = "arrow_drop_down")
            )
            ApplianceType.DVD -> generateDefaultQueue(DeviceCategory.AUDIO) + listOf(
                defaultKey(ButtonKey.PLAY_PAUSE),
                defaultKey(ButtonKey.STOP),
                defaultKey(ButtonKey.PREVIOUS),
                defaultKey(ButtonKey.NEXT),
                defaultKey(ButtonKey.EJECT)
            )
            ApplianceType.CAMERA -> listOf(
                defaultKey(ButtonKey.SHUTTER),
                defaultKey(ButtonKey.SUB_SHUTTER)
            )
            ApplianceType.LIGHT -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                presetKey(WizardKeyPreset.LIGHT_BRIGHTNESS_UP, iconName = "brightness"),
                presetKey(WizardKeyPreset.LIGHT_BRIGHTNESS_DOWN, iconName = "brightness"),
                presetKey(WizardKeyPreset.LIGHT_COLOR_TEMP, iconName = "wb_sunny"),
                defaultKey(ButtonKey.TIMER, iconName = "timer")
            )
            ApplianceType.AIR_PURIFIER -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                defaultKey(ButtonKey.FAN_SPEED, iconName = "speed"),
                defaultKey(ButtonKey.AUTO, iconName = "mode"),
                defaultKey(ButtonKey.SLEEP, iconName = "sleep"),
                defaultKey(ButtonKey.ION, iconName = "ion"),
                defaultKey(ButtonKey.TIMER, iconName = "timer"),
                defaultKey(ButtonKey.MODE, iconName = "tune")
            )
            ApplianceType.WATER_HEATER -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                defaultKey(ButtonKey.TEMPERATURE_UP, iconName = "keyboard_arrow_up"),
                defaultKey(ButtonKey.TEMPERATURE_DOWN, iconName = "keyboard_arrow_down"),
                defaultKey(ButtonKey.KEEP_WARM, iconName = "mode"),
                defaultKey(ButtonKey.BATH_TIMER, iconName = "timer"),
                defaultKey(ButtonKey.MODE, iconName = "tune")
            )
            ApplianceType.ROBOT_VACUUM -> listOf(
                presetKey(WizardKeyPreset.VACUUM_CLEAN_PAUSE, iconName = "play"),
                presetKey(WizardKeyPreset.VACUUM_DOCK, iconName = "home"),
                presetKey(WizardKeyPreset.VACUUM_SPOT_CLEAN, iconName = "center_focus_strong"),
                defaultKey(ButtonKey.UP, iconName = "keyboard_arrow_up"),
                defaultKey(ButtonKey.DOWN, iconName = "keyboard_arrow_down"),
                defaultKey(ButtonKey.LEFT, iconName = "keyboard_arrow_left"),
                defaultKey(ButtonKey.RIGHT, iconName = "keyboard_arrow_right"),
                defaultKey(ButtonKey.OK, iconName = null),
                presetKey(WizardKeyPreset.VACUUM_SUCTION, iconName = "speed")
            )
            else -> generateDefaultQueue(type.category)
        }
    }

    fun generateDefaultQueue(category: DeviceCategory): List<WizardKeyItem> {
        return when (category) {
            DeviceCategory.TV -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                defaultKey(ButtonKey.VOLUME_UP, iconName = "volume_up"),
                defaultKey(ButtonKey.VOLUME_DOWN, iconName = "volume_down"),
                defaultKey(ButtonKey.MUTE, iconName = "volume_off"),
                defaultKey(ButtonKey.UP, iconName = "keyboard_arrow_up"),
                defaultKey(ButtonKey.DOWN, iconName = "keyboard_arrow_down"),
                defaultKey(ButtonKey.LEFT, iconName = "keyboard_arrow_left"),
                defaultKey(ButtonKey.RIGHT, iconName = "keyboard_arrow_right"),
                defaultKey(ButtonKey.OK, iconName = null),
                defaultKey(ButtonKey.BACK, iconName = "arrow_back"),
                defaultKey(ButtonKey.HOME, iconName = "home"),
                defaultKey(ButtonKey.MENU, iconName = "menu")
            )
            // AC remotes transmit complete state frames per press; static learning captures named
            // power-on state snapshots plus a dedicated power-off command.
            DeviceCategory.AC -> listOf(
                presetKey(WizardKeyPreset.AC_SCENE_COOL_26, iconName = "ac_unit"),
                presetKey(WizardKeyPreset.AC_SCENE_HEAT_24, iconName = "wb_sunny"),
                presetKey(WizardKeyPreset.AC_SCENE_DRY, iconName = "dry"),
                defaultKey(ButtonKey.POWER_OFF, iconName = "power", acAction = AcAction.POWER_OFF)
            )
            DeviceCategory.FAN -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                defaultKey(ButtonKey.FAN_SPEED, iconName = "speed"),
                defaultKey(ButtonKey.OSCILLATION, iconName = "sync_alt"),
                defaultKey(ButtonKey.TIMER, iconName = "timer"),
                defaultKey(ButtonKey.MODE, iconName = "tune")
            )
            DeviceCategory.PROJECTOR -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                defaultKey(ButtonKey.UP, iconName = "keyboard_arrow_up"),
                defaultKey(ButtonKey.DOWN, iconName = "keyboard_arrow_down"),
                defaultKey(ButtonKey.LEFT, iconName = "keyboard_arrow_left"),
                defaultKey(ButtonKey.RIGHT, iconName = "keyboard_arrow_right"),
                defaultKey(ButtonKey.OK, iconName = null),
                defaultKey(ButtonKey.BACK, iconName = "arrow_back"),
                defaultKey(ButtonKey.MENU, iconName = "menu"),
                defaultKey(ButtonKey.FOCUS_PLUS, iconName = "center_focus_strong"),
                defaultKey(ButtonKey.FOCUS_MINUS, iconName = "filter_center_focus")
            )
            DeviceCategory.CUSTOM,
            DeviceCategory.AUDIO -> listOf(
                defaultKey(ButtonKey.POWER, iconName = "power"),
                defaultKey(ButtonKey.VOLUME_UP, iconName = "volume_up"),
                defaultKey(ButtonKey.VOLUME_DOWN, iconName = "volume_down"),
                defaultKey(ButtonKey.UP, iconName = "keyboard_arrow_up"),
                defaultKey(ButtonKey.DOWN, iconName = "keyboard_arrow_down"),
                defaultKey(ButtonKey.LEFT, iconName = "keyboard_arrow_left"),
                defaultKey(ButtonKey.RIGHT, iconName = "keyboard_arrow_right"),
                defaultKey(ButtonKey.OK, iconName = null)
            )
        }
    }
}
