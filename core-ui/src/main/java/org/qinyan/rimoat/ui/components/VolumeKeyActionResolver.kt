package org.qinyan.rimoat.ui.components

import android.view.KeyEvent
import android.view.Surface
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile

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
}
