package org.qinyan.rimoat.ui.components

import org.qinyan.rimoat.i18n.R
import android.content.Context
import androidx.annotation.StringRes
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.localizedAcTimerSummary
import org.qinyan.rimoat.i18n.localizedLabel
import androidx.compose.ui.graphics.vector.ImageVector
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.evaluateTimerRecord

/** Presentation of the existing committed/demo setting, never an appliance acknowledgement. */
data class AcControlAppearance(
    val label: String,
    val icon: ImageVector,
    val state: String?,
    val active: Boolean? = null
)

fun AcSettings.controlAppearance(
    action: AcAction,
    context: Context? = null,
    nowEpochMs: Long? = null
): AcControlAppearance {
    fun text(@StringRes id: Int, vararg args: Any): String =
        context?.getString(id, *args) ?: AppStrings.get(id, *args)
    val timerNow = if (action == AcAction.TIMER) nowEpochMs ?: defaultTimerNowMillis() else 0L
    val timerRecord = if (action == AcAction.TIMER) evaluateTimerRecord(timerNow) else null
    val timerSummary = timerRecord?.let { localizedAcTimerSummary(it, timerNow, context) }
    val active = when (action) {
        AcAction.SWING -> isSwingOn
        AcAction.HORIZONTAL_SWING -> horizontalSwingOn
        AcAction.LIGHT -> lightOn
        AcAction.TURBO -> turboOn
        AcAction.SLEEP -> sleepOn
        AcAction.VENTILATION -> ventilationOn
        AcAction.AUXILIARY_HEAT -> auxiliaryHeatOn
        AcAction.TIMER -> timerRecord?.hasKnownActiveTimer == true
        AcAction.DRY -> dryOn
        AcAction.ION -> ionOn
        AcAction.ECO -> ecoOn
        AcAction.COMFORT -> comfortOn
        AcAction.QUIET -> quietOn
        else -> null
    }
    val icon = controlIcon(action)
    val label = when (action) {
        AcAction.MODE -> localizedLabel(mode, context)
        AcAction.FAN -> localizedLabel(fanSpeed, context)
        AcAction.WIND_DIRECTION -> localizedLabel(windDirection, context)
        AcAction.TIMER -> timerSummary?.compactLabel ?: localizedLabel(action, context)
        AcAction.TEMPERATURE_DISPLAY -> localizedLabel(temperatureDisplay, context)
        else -> localizedLabel(action, context)
    }
    val state = when (action) {
        AcAction.MODE -> localizedLabel(mode, context)
        AcAction.FAN -> localizedLabel(fanSpeed, context)
        AcAction.WIND_DIRECTION -> localizedLabel(windDirection, context)
        AcAction.TEMPERATURE_DISPLAY -> localizedLabel(temperatureDisplay, context)
        AcAction.TIMER -> timerSummary?.accessibleState ?: text(R.string.control_disabled)
        else -> active?.let { if (it) text(R.string.control_enabled) else text(R.string.control_disabled) }
    }
    return AcControlAppearance(label, icon, state, active)
}
