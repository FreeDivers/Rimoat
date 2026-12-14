package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.ui.components.*
import org.qinyan.rimoat.ui.motion.*

@Composable
fun ApplianceType.label(): String = stringResource(when (this) {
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
    ApplianceType.CUSTOM -> R.string.screen_category_custom
})
