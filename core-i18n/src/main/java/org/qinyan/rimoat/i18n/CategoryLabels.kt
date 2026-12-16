package org.qinyan.rimoat.i18n

import android.content.Context
import androidx.annotation.StringRes
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.db.IrCategory

val DeviceCategory.labelRes: Int
    @StringRes get() = when (this) {
        DeviceCategory.TV -> R.string.control_category_tv
        DeviceCategory.AC -> R.string.control_category_ac
        DeviceCategory.FAN -> R.string.control_category_fan
        DeviceCategory.AUDIO -> R.string.control_category_audio
        DeviceCategory.PROJECTOR -> R.string.control_category_projector
        DeviceCategory.CUSTOM -> R.string.control_custom
    }

val DeviceCategory.homeLabelRes: Int
    @StringRes get() = when (this) {
        DeviceCategory.TV -> R.string.screen_category_tv
        DeviceCategory.AC -> R.string.screen_category_ac
        DeviceCategory.FAN -> R.string.screen_category_fan
        DeviceCategory.AUDIO -> R.string.screen_category_audio
        DeviceCategory.PROJECTOR -> R.string.screen_category_projector
        DeviceCategory.CUSTOM -> R.string.screen_category_custom
    }

fun localizedLabel(value: DeviceCategory, context: Context? = null): String =
    context?.getString(value.labelRes) ?: AppStrings.get(value.labelRes)

private val ApplianceType.labelResId: Int
    @StringRes get() = when (this) {
        ApplianceType.TV -> R.string.screen_category_tv
        ApplianceType.AC -> R.string.screen_category_ac
        ApplianceType.FAN -> R.string.screen_category_fan
        ApplianceType.AUDIO -> R.string.screen_category_audio
        ApplianceType.PROJECTOR -> R.string.screen_category_projector
        ApplianceType.SET_TOP_BOX -> R.string.screen_category_set_top_box
        ApplianceType.DVD -> R.string.screen_category_dvd
        ApplianceType.CAMERA -> R.string.screen_category_camera
        ApplianceType.LIGHT -> R.string.screen_category_light
        ApplianceType.STREAMING_BOX -> R.string.screen_category_streaming_box
        ApplianceType.IPTV -> R.string.screen_category_iptv
        ApplianceType.AIR_PURIFIER -> R.string.screen_category_air_purifier
        ApplianceType.WATER_HEATER -> R.string.screen_category_water_heater
        ApplianceType.ROBOT_VACUUM -> R.string.screen_category_robot_vacuum
        ApplianceType.CUSTOM -> R.string.screen_category_custom
    }

val ApplianceType.displayText: UiText
    get() = UiText.Resource(labelResId)

fun localizedLabel(value: ApplianceType, context: Context? = null): String =
    context?.getString(value.labelResId) ?: AppStrings.get(value.labelResId)

val IrCategory.displayText: UiText
    get() = when (code) {
        "tv" -> UiText.Resource(R.string.screen_category_tv)
        "air" -> UiText.Resource(R.string.screen_category_ac)
        "fan" -> UiText.Resource(R.string.screen_category_fan)
        "pjt" -> UiText.Resource(R.string.screen_category_projector)
        "amp" -> UiText.Resource(R.string.screen_category_audio)
        "stb" -> UiText.Resource(R.string.screen_category_set_top_box)
        "dvd" -> UiText.Resource(R.string.screen_category_dvd)
        "cam" -> UiText.Resource(R.string.screen_category_camera)
        "light" -> UiText.Resource(R.string.screen_category_light)
        "box" -> UiText.Resource(R.string.screen_category_streaming_box)
        "ipt" -> UiText.Resource(R.string.screen_category_iptv)
        "purifier" -> UiText.Resource(R.string.screen_category_air_purifier)
        "heater" -> UiText.Resource(R.string.screen_category_water_heater)
        "vacuum" -> UiText.Resource(R.string.screen_category_robot_vacuum)
        else -> UiText.Dynamic(nameCn)
    }
