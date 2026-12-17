package org.qinyan.rimoat.ui.components

import android.view.KeyEvent
import android.view.Surface
import java.util.Locale
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.effectiveApplianceType

enum class VolumeKeyDirection {
    UP,
    DOWN;

    fun inverted(): VolumeKeyDirection = when (this) {
        UP -> DOWN
        DOWN -> UP
    }
}

sealed interface VolumeKeyAction {
    /** Temperature steps use a slower repeat cadence than volume keys. */
    val isTemperature: Boolean

    data class AcTemp(val action: AcAction) : VolumeKeyAction {
        override val isTemperature: Boolean get() = true
    }

    data class Button(
        val button: RemoteButton,
        override val isTemperature: Boolean = false
    ) : VolumeKeyAction
}

/**
 * Resolves a physical volume key press into a remote action based on the profile's capabilities.
 * Returns null when no transmittable target exists so the event passes through to system volume.
 */
object VolumeKeyActionResolver {

    fun isInverted180(rotation: Int): Boolean = rotation == Surface.ROTATION_180

    fun directionForKeyCode(keyCode: Int, rotation: Int = Surface.ROTATION_0): VolumeKeyDirection? =
        directionForKeyCode(keyCode, isInverted180 = isInverted180(rotation))

    fun directionForKeyCode(keyCode: Int, isInverted180: Boolean): VolumeKeyDirection? {
        val raw = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> VolumeKeyDirection.UP
            KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeKeyDirection.DOWN
            else -> return null
        }
        return if (isInverted180) raw.inverted() else raw
    }

    fun resolve(profile: RemoteProfile, direction: VolumeKeyDirection): VolumeKeyAction? {
        if (profile.category == DeviceCategory.AC) {
            return resolveAc(profile, direction)
        }
        val volumeButton = findVolumeButton(profile, direction)
        if (volumeButton != null) {
            return VolumeKeyAction.Button(volumeButton, isTemperature = false)
        }
        if (profile.category == DeviceCategory.CUSTOM) {
            val tempButton = findTemperatureButton(profile, direction)
            if (tempButton != null) {
                return VolumeKeyAction.Button(tempButton, isTemperature = true)
            }
            if (hasAnyTemperatureButton(profile)) {
                return null
            }
        }
        if (hasAnyVolumeButton(profile)) {
            return null
        }
        val channelButton = findChannelButton(profile, direction)
        if (channelButton != null) {
            return VolumeKeyAction.Button(channelButton, isTemperature = false)
        }
        val fanSpeedButton = findFanSpeedButton(profile, direction)
        if (fanSpeedButton != null) {
            return VolumeKeyAction.Button(fanSpeedButton, isTemperature = false)
        }
        return null
    }

    fun resolve(
        profile: RemoteProfile,
        keyCode: Int,
        rotation: Int = Surface.ROTATION_0
    ): VolumeKeyAction? {
        val direction = directionForKeyCode(keyCode, rotation) ?: return null
        return resolve(profile, direction)
    }

    private fun resolveAc(profile: RemoteProfile, direction: VolumeKeyDirection): VolumeKeyAction? {
        val acAction = if (direction == VolumeKeyDirection.UP) AcAction.TEMP_UP else AcAction.TEMP_DOWN
        return when {
            profile.hasAcControlPanel() && !profile.useStaticAcButtons && profile.acProtocolId != null ->
                VolumeKeyAction.AcTemp(acAction)
            profile.hasAcControlPanel() && profile.useStaticAcButtons ->
                acButtonForAction(profile, acAction)
                    ?.takeIf { it.hasSignal }
                    ?.let { VolumeKeyAction.Button(it, isTemperature = true) }
            else ->
                findTemperatureButton(profile, direction)
                    ?.let { VolumeKeyAction.Button(it, isTemperature = true) }
        }
    }

    private fun findVolumeButton(profile: RemoteProfile, direction: VolumeKeyDirection): RemoteButton? {
        val key = when (direction) {
            VolumeKeyDirection.UP -> ButtonKey.VOLUME_UP
            VolumeKeyDirection.DOWN -> ButtonKey.VOLUME_DOWN
        }
        val legacyToken = when (direction) {
            VolumeKeyDirection.UP -> "vol_up"
            VolumeKeyDirection.DOWN -> "vol_down"
        }
        return profile.buttons.firstOrNull { it.key == key && it.hasSignal }
            ?: profile.buttons.firstOrNull {
                it.key == null && it.id.contains(legacyToken, ignoreCase = true) && it.hasSignal
            }
    }

    private fun findTemperatureButton(profile: RemoteProfile, direction: VolumeKeyDirection): RemoteButton? {
        val key = when (direction) {
            VolumeKeyDirection.UP -> ButtonKey.TEMPERATURE_UP
            VolumeKeyDirection.DOWN -> ButtonKey.TEMPERATURE_DOWN
        }
        return profile.buttons.firstOrNull { it.key == key && it.hasSignal }
    }

    private fun hasAnyVolumeButton(profile: RemoteProfile): Boolean =
        findVolumeButton(profile, VolumeKeyDirection.UP) != null ||
            findVolumeButton(profile, VolumeKeyDirection.DOWN) != null

    private fun hasAnyTemperatureButton(profile: RemoteProfile): Boolean =
        findTemperatureButton(profile, VolumeKeyDirection.UP) != null ||
            findTemperatureButton(profile, VolumeKeyDirection.DOWN) != null

    private fun findChannelButton(profile: RemoteProfile, direction: VolumeKeyDirection): RemoteButton? {
        val key = when (direction) {
            VolumeKeyDirection.UP -> ButtonKey.CHANNEL_UP
            VolumeKeyDirection.DOWN -> ButtonKey.CHANNEL_DOWN
        }
        val legacyTokens = when (direction) {
            VolumeKeyDirection.UP -> listOf("ch_up", "channel_up")
            VolumeKeyDirection.DOWN -> listOf("ch_down", "channel_down")
        }
        return profile.buttons.firstOrNull { it.key == key && it.hasSignal }
            ?: profile.buttons.firstOrNull { button ->
                button.key == null &&
                    button.hasSignal &&
                    legacyTokens.any { token -> button.id.contains(token, ignoreCase = true) }
            }
    }

    private fun findFanSpeedButton(profile: RemoteProfile, direction: VolumeKeyDirection): RemoteButton? {
        val allowedExplicitKeys = setOf(
            ButtonKey.FAN_SPEED,
            ButtonKey.AIRFLOW,
            ButtonKey.CONTINUOUS_UP,
            ButtonKey.CONTINUOUS_DOWN
        )
        val explicitTokens = when (direction) {
            VolumeKeyDirection.UP -> FAN_SPEED_UP_TOKENS
            VolumeKeyDirection.DOWN -> FAN_SPEED_DOWN_TOKENS
        }
        val explicit = profile.buttons.firstOrNull { button ->
            button.hasSignal &&
                (button.key == null || button.key in allowedExplicitKeys) &&
                matchesDirectionalId(button.id, explicitTokens)
        }
        if (explicit != null) return explicit

        val appliance = profile.effectiveApplianceType()
        if (profile.category == DeviceCategory.FAN ||
            appliance == ApplianceType.FAN ||
            appliance == ApplianceType.AIR_PURIFIER
        ) {
            val continuousKey = when (direction) {
                VolumeKeyDirection.UP -> ButtonKey.CONTINUOUS_UP
                VolumeKeyDirection.DOWN -> ButtonKey.CONTINUOUS_DOWN
            }
            return profile.buttons.firstOrNull { it.key == continuousKey && it.hasSignal }
        }
        return null
    }

    private fun matchesDirectionalId(id: String, tokens: List<String>): Boolean {
        val normalized = id
            .trim()
            .replace(Regex("(?<=[A-Za-z0-9])-(?=[A-Za-z0-9])"), "_")
            .replace("+", "_plus")
            .replace("-", "_minus")
            .replace(Regex("[\\s]+"), "_")
            .lowercase(Locale.ROOT)
        return tokens.any { token -> normalized.contains(token) }
    }

    private val FAN_SPEED_UP_TOKENS = listOf(
        "fan_speed_up",
        "fan_speed_plus",
        "speed_up",
        "speed_plus",
        "fan_up",
        "fan_plus",
        "fanpower_plus",
        "wind_up",
        "wind_plus",
        "airflow_up",
        "airflow_plus"
    )

    private val FAN_SPEED_DOWN_TOKENS = listOf(
        "fan_speed_down",
        "fan_speed_minus",
        "speed_down",
        "speed_minus",
        "fan_down",
        "fan_minus",
        "fanpower_minus",
        "wind_down",
        "wind_minus",
        "airflow_down",
        "airflow_minus"
    )
}
