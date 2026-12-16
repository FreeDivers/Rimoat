package org.qinyan.rimoat.ui.learning

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.i18n.R

val ApplianceType.labelRes: Int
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

fun ApplianceType.label(context: Context): String = context.getString(labelRes)

@Composable
fun ApplianceType.label(): String = stringResource(labelRes)
