package org.qinyan.rimoat.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile

class TouchpadKeysTest {

    private fun key(
        id: String,
        buttonKey: ButtonKey,
        withSignal: Boolean = true
    ): RemoteButton = RemoteButton(
        id = id,
        label = id,
        key = buttonKey,
        rawPattern = if (withSignal) listOf(9000, 4500, 560, 560) else emptyList()
    )

    private fun dpadProfile(
        category: DeviceCategory,
        applianceType: ApplianceType,
        includeBack: Boolean = true,
        withSignal: Boolean = true,
        panelLayout: RemotePanelLayout = RemotePanelLayout()
    ): RemoteProfile = RemoteProfile(
        id = "remote_${category.name}_${applianceType.name}",
        name = applianceType.name,
        category = category,
        applianceType = applianceType,
        panelLayout = panelLayout,
        buttons = buildList {
            add(key("up", ButtonKey.UP, withSignal))
            add(key("down", ButtonKey.DOWN, withSignal))
            add(key("left", ButtonKey.LEFT, withSignal))
            add(key("right", ButtonKey.RIGHT, withSignal))
            add(key("ok", ButtonKey.OK, withSignal))
            if (includeBack) add(key("back", ButtonKey.BACK, withSignal))
            add(key("vol_up", ButtonKey.VOLUME_UP, withSignal))
            add(key("vol_down", ButtonKey.VOLUME_DOWN, withSignal))
        }
    )

    @Test
    fun supportsAnyApplianceCategoryWithAllFourCardinalDirections() {
        val eligible = listOf(
            DeviceCategory.TV to ApplianceType.TV,
            DeviceCategory.TV to ApplianceType.SET_TOP_BOX,
            DeviceCategory.TV to ApplianceType.IPTV,
            DeviceCategory.TV to ApplianceType.STREAMING_BOX,
            DeviceCategory.PROJECTOR to ApplianceType.PROJECTOR,
            DeviceCategory.AUDIO to ApplianceType.AUDIO,
            DeviceCategory.AUDIO to ApplianceType.DVD,
            DeviceCategory.CUSTOM to ApplianceType.ROBOT_VACUUM,
            DeviceCategory.CUSTOM to ApplianceType.CUSTOM,
            DeviceCategory.FAN to ApplianceType.FAN
        )
        eligible.forEach { (category, appliance) ->
            val profile = dpadProfile(category, appliance)
            assertTrue("$category / $appliance should support touchpad", profile.supportsTouchpad())
            val keys = touchpadKeys(profile)
            assertNotNull(keys)
            assertEquals("up", keys!!.actions[TouchpadAction.UP]?.id)
            assertEquals("down", keys.actions[TouchpadAction.DOWN]?.id)
            assertEquals("left", keys.actions[TouchpadAction.LEFT]?.id)
            assertEquals("right", keys.actions[TouchpadAction.RIGHT]?.id)
            assertEquals("ok", keys.actions[TouchpadAction.OK]?.id)
            assertEquals("back", keys.actions[TouchpadAction.BACK]?.id)
        }
    }

    @Test
    fun rejectsMissingCardinalDirectionOrAllUnlearnedDirections() {
        val missingRight = RemoteProfile(
            id = "amp_incomplete",
            name = "Amplifier",
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            buttons = listOf(
                key("up", ButtonKey.UP),
                key("down", ButtonKey.DOWN),
                key("left", ButtonKey.LEFT),
                key("ok", ButtonKey.OK)
            )
        )
        assertFalse(missingRight.supportsTouchpad())
        assertNull(touchpadKeys(missingRight))

        val noSignals = dpadProfile(
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            withSignal = false
        )
        assertFalse(noSignals.supportsTouchpad())
    }

    @Test
    fun keepsBackActionForCornerButtonEvenWhenBackHiddenInPanelPresentation() {
        val raw = dpadProfile(
            category = DeviceCategory.AUDIO,
            applianceType = ApplianceType.AUDIO,
            panelLayout = RemotePanelLayout(hidden = setOf(panelKey("back")))
        )
        val presented = raw.withPanelPresentation()
        val keys = requireNotNull(touchpadKeys(raw, presented))
        assertEquals("back", keys.actions[TouchpadAction.BACK]?.id)
        assertTrue(keys.navigation.none { it.id == "back" })
    }
}
