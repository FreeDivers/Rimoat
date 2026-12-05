package org.qinyan.rimoat.ui.components

import android.view.KeyEvent
import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcMode
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile

class VolumeKeyActionResolverTest {

    private fun signalButton(
        id: String,
        label: String = id,
        key: ButtonKey? = null,
        acAction: AcAction? = null,
        sourceKeyType: Int? = null,
        isLearned: Boolean = false,
        withSignal: Boolean = true
    ): RemoteButton = RemoteButton(
        id = id,
        label = label,
        key = key,
        acAction = acAction,
        sourceKeyType = sourceKeyType,
        isLearned = isLearned,
        rawPattern = if (withSignal) listOf(9000, 4500, 560, 560) else emptyList()
    )

    @Test
    fun tvCategoryResolvesVolumeButtonsByButtonKey() {
        val volUp = signalButton(id = "btn_1", key = ButtonKey.VOLUME_UP)
        val volDown = signalButton(id = "btn_2", key = ButtonKey.VOLUME_DOWN)
        val profile = RemoteProfile(
            id = "tv_1",
            name = "Living Room TV",
            category = DeviceCategory.TV,
            buttons = listOf(volUp, volDown)
        )

        assertEquals(
            VolumeKeyAction.Button(volUp, isTemperature = false),
            VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.UP)
        )
        assertEquals(
            VolumeKeyAction.Button(volDown, isTemperature = false),
            VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.DOWN)
        )
    }

    @Test
    fun tvCategoryFallsBackToLegacyVolIdOnlyWhenKeyIsNull() {
        val wrongKeyWithVolId = signalButton(id = "vol_up_alias", key = ButtonKey.MUTE)
        val legacyVolUp = signalButton(id = "tv_vol_up", key = null)
        val legacyVolDown = signalButton(id = "tv_vol_down", key = null)
        val profile = RemoteProfile(
            id = "tv_legacy",
            name = "Legacy TV",
            category = DeviceCategory.TV,
            buttons = listOf(wrongKeyWithVolId, legacyVolUp, legacyVolDown)
        )

        assertEquals(
            VolumeKeyAction.Button(legacyVolUp, isTemperature = false),
            VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.UP)
        )
        assertEquals(
            VolumeKeyAction.Button(legacyVolDown, isTemperature = false),
            VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.DOWN)
        )
    }

    @Test
    fun nonAcCategoriesResolveVolumeButtons() {
        val categories = listOf(
            DeviceCategory.TV to ApplianceType.SET_TOP_BOX,
            DeviceCategory.AUDIO to ApplianceType.AUDIO,
            DeviceCategory.PROJECTOR to ApplianceType.PROJECTOR,
            DeviceCategory.FAN to ApplianceType.FAN,
            DeviceCategory.CUSTOM to ApplianceType.CUSTOM
        )
        categories.forEach { (category, appliance) ->
            val volUp = signalButton(id = "v_up", key = ButtonKey.VOLUME_UP)
            val volDown = signalButton(id = "v_down", key = ButtonKey.VOLUME_DOWN)
            val profile = RemoteProfile(
                id = "remote_${category.name}",
                name = category.name,
                category = category,
                applianceType = appliance,
                buttons = listOf(volUp, volDown)
            )
            assertEquals(
                VolumeKeyAction.Button(volUp, isTemperature = false),
                VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.UP)
            )
            assertEquals(
                VolumeKeyAction.Button(volDown, isTemperature = false),
                VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.DOWN)
            )
        }
    }

    @Test
    fun missingOrNoSignalVolumeButtonsReturnNull() {
        val noSignalVolUp = signalButton(id = "v_up", key = ButtonKey.VOLUME_UP, withSignal = false)
        val noSignalVolDown = signalButton(id = "v_down", key = ButtonKey.VOLUME_DOWN, withSignal = false)
        val profile = RemoteProfile(
            id = "tv_no_sig",
            name = "Unlearned TV",
            category = DeviceCategory.TV,
            buttons = listOf(noSignalVolUp, noSignalVolDown)
        )

        assertNull(VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.UP))
        assertNull(VolumeKeyActionResolver.resolve(profile, VolumeKeyDirection.DOWN))

        val emptyFan = RemoteProfile(id = "fan_1", name = "Fan", category = DeviceCategory.FAN)
        assertNull(VolumeKeyActionResolver.resolve(emptyFan, VolumeKeyDirection.UP))
        assertNull(VolumeKeyActionResolver.resolve(emptyFan, VolumeKeyDirection.DOWN))
    }

    @Test
    fun customCategoryPrefersVolumeAndFallsBackToTemperature() {
        val volUp = signalButton(id = "vol_up", key = ButtonKey.VOLUME_UP)
        val tempUp = signalButton(id = "temp_up", key = ButtonKey.TEMPERATURE_UP)
        val tempDown = signalButton(id = "temp_down", key = ButtonKey.TEMPERATURE_DOWN)

        val withBoth = RemoteProfile(
            id = "custom_both",
            name = "Custom Both",
            category = DeviceCategory.CUSTOM,
            buttons = listOf(tempUp, volUp, tempDown)
        )
        assertEquals(
            VolumeKeyAction.Button(volUp, isTemperature = false),
            VolumeKeyActionResolver.resolve(withBoth, VolumeKeyDirection.UP)
        )
        assertEquals(
            VolumeKeyAction.Button(tempDown, isTemperature = true),
            VolumeKeyActionResolver.resolve(withBoth, VolumeKeyDirection.DOWN)
        )

        val tempOnly = RemoteProfile(
            id = "custom_temp",
            name = "Custom Heater",
            category = DeviceCategory.CUSTOM,
            buttons = listOf(
                signalButton(id = "vol_up_empty", key = ButtonKey.VOLUME_UP, withSignal = false),
                tempUp,
                tempDown
            )
        )
        assertEquals(
            VolumeKeyAction.Button(tempUp, isTemperature = true),
            VolumeKeyActionResolver.resolve(tempOnly, VolumeKeyDirection.UP)
        )
        assertEquals(
            VolumeKeyAction.Button(tempDown, isTemperature = true),
            VolumeKeyActionResolver.resolve(tempOnly, VolumeKeyDirection.DOWN)
        )

        val tvWithTempOnly = RemoteProfile(
            id = "tv_temp_only",
            name = "TV Without Volume",
            category = DeviceCategory.TV,
            buttons = listOf(tempUp, tempDown)
        )
        assertNull(VolumeKeyActionResolver.resolve(tvWithTempOnly, VolumeKeyDirection.UP))
        assertNull(VolumeKeyActionResolver.resolve(tvWithTempOnly, VolumeKeyDirection.DOWN))
    }

    @Test
    fun protocolStateMachineAcAlwaysReturnsAcTempEvenWhenOffOrAtBoundary() {
        val protocolAc = RemoteProfile(
            id = "ac_proto",
            name = "Bedroom AC",
            category = DeviceCategory.AC,
            acProtocolId = 42,
            useStaticAcButtons = false,
            acSettings = AcSettings(powerOn = false, mode = AcMode.FAN, temperature = 30),
            buttons = emptyList()
        )

        assertEquals(
            VolumeKeyAction.AcTemp(AcAction.TEMP_UP),
            VolumeKeyActionResolver.resolve(protocolAc, VolumeKeyDirection.UP)
        )
        assertEquals(
            VolumeKeyAction.AcTemp(AcAction.TEMP_DOWN),
            VolumeKeyActionResolver.resolve(protocolAc, VolumeKeyDirection.DOWN)
        )
    }

    @Test
    fun staticButtonAcUsesAcButtonForActionAndRequiresSignal() {
        val tempUp = signalButton(id = "ac_up", acAction = AcAction.TEMP_UP, withSignal = true)
        val tempDownNoSignal = signalButton(id = "ac_down", acAction = AcAction.TEMP_DOWN, withSignal = false)
        val learnedTempUp = signalButton(
            id = "ac_up_learned",
            acAction = AcAction.TEMP_UP,
            isLearned = true,
            withSignal = true
        )
        val staticAc = RemoteProfile(
            id = "ac_static",
            name = "Static AC",
            category = DeviceCategory.AC,
            useStaticAcButtons = true,
            buttons = listOf(tempUp, learnedTempUp, tempDownNoSignal)
        )

        assertEquals(
            VolumeKeyAction.Button(learnedTempUp, isTemperature = true),
            VolumeKeyActionResolver.resolve(staticAc, VolumeKeyDirection.UP)
        )
        assertNull(VolumeKeyActionResolver.resolve(staticAc, VolumeKeyDirection.DOWN))
    }

    @Test
    fun regularButtonAcUsesTemperatureButtonKeyAndRequiresSignal() {
        val tempUp = signalButton(id = "btn_t_up", key = ButtonKey.TEMPERATURE_UP, withSignal = true)
        val tempDownEmpty = signalButton(id = "btn_t_down", key = ButtonKey.TEMPERATURE_DOWN, withSignal = false)
        val regularAc = RemoteProfile(
            id = "ac_regular",
            name = "Regular AC",
            category = DeviceCategory.AC,
            useStaticAcButtons = false,
            acProtocolId = null,
            buttons = listOf(tempUp, tempDownEmpty)
        )

        assertFalse(regularAc.hasAcControlPanel())
        assertEquals(
            VolumeKeyAction.Button(tempUp, isTemperature = true),
            VolumeKeyActionResolver.resolve(regularAc, VolumeKeyDirection.UP)
        )
        assertNull(VolumeKeyActionResolver.resolve(regularAc, VolumeKeyDirection.DOWN))
    }

    @Test
    fun rotation180InvertsVolumeDirectionWhileOtherRotationsKeepNormal() {
        assertFalse(VolumeKeyActionResolver.isInverted180(Surface.ROTATION_0))
        assertFalse(VolumeKeyActionResolver.isInverted180(Surface.ROTATION_90))
        assertTrue(VolumeKeyActionResolver.isInverted180(Surface.ROTATION_180))
        assertFalse(VolumeKeyActionResolver.isInverted180(Surface.ROTATION_270))

        listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_270).forEach { rotation ->
            assertEquals(
                VolumeKeyDirection.UP,
                VolumeKeyActionResolver.directionForKeyCode(KeyEvent.KEYCODE_VOLUME_UP, rotation)
            )
            assertEquals(
                VolumeKeyDirection.DOWN,
                VolumeKeyActionResolver.directionForKeyCode(KeyEvent.KEYCODE_VOLUME_DOWN, rotation)
            )
        }

        assertEquals(
            VolumeKeyDirection.DOWN,
            VolumeKeyActionResolver.directionForKeyCode(KeyEvent.KEYCODE_VOLUME_UP, Surface.ROTATION_180)
        )
        assertEquals(
            VolumeKeyDirection.UP,
            VolumeKeyActionResolver.directionForKeyCode(KeyEvent.KEYCODE_VOLUME_DOWN, Surface.ROTATION_180)
        )
        assertNull(VolumeKeyActionResolver.directionForKeyCode(KeyEvent.KEYCODE_BACK, Surface.ROTATION_0))

        val volUp = signalButton(id = "v_up", key = ButtonKey.VOLUME_UP)
        val volDown = signalButton(id = "v_down", key = ButtonKey.VOLUME_DOWN)
        val tv = RemoteProfile(
            id = "tv_rot",
            name = "TV",
            category = DeviceCategory.TV,
            buttons = listOf(volUp, volDown)
        )
        assertEquals(
            VolumeKeyAction.Button(volDown, isTemperature = false),
            VolumeKeyActionResolver.resolve(tv, KeyEvent.KEYCODE_VOLUME_UP, Surface.ROTATION_180)
        )
        assertEquals(
            VolumeKeyAction.Button(volUp, isTemperature = false),
            VolumeKeyActionResolver.resolve(tv, KeyEvent.KEYCODE_VOLUME_DOWN, Surface.ROTATION_180)
        )
    }
}
