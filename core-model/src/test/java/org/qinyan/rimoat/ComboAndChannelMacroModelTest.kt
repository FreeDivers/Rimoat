package org.qinyan.rimoat

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ComboRemoteBindings
import org.qinyan.rimoat.data.ComboRemoteRole
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.supportsComboRemoteLinking
import org.qinyan.rimoat.data.supportsFavoriteChannelMacros

class ComboAndChannelMacroModelTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun legacyPanelLayoutWithoutComboOrMacrosDeserializesWithSafeDefaults() {
        val legacyJson = """{"order":["key:power"],"hidden":["key:mute"]}"""
        val decoded = json.decodeFromString(RemotePanelLayout.serializer(), legacyJson)
        assertEquals(listOf("key:power"), decoded.order)
        assertEquals(setOf("key:mute"), decoded.hidden)
        assertNull(decoded.comboBindings)
        assertTrue(decoded.favoriteChannels.isEmpty())
    }

    @Test
    fun comboBindingsSanitizeSelfReferenceAndDetectMissingTargets() {
        val raw = ComboRemoteBindings(
            powerAndSourceRemoteId = " tv_main ",
            navigationAndChannelRemoteId = "stb_primary",
            volumeRemoteId = "   "
        )
        val sanitized = raw.sanitizedFor(primaryRemoteId = "stb_primary")
        assertEquals("tv_main", sanitized.powerAndSourceRemoteId)
        assertNull(sanitized.navigationAndChannelRemoteId)
        assertNull(sanitized.volumeRemoteId)
        assertTrue(sanitized.hasAnyBinding)

        val tv = RemoteProfile(id = "tv_main", name = "Living Room TV", category = DeviceCategory.TV)
        val active = ComboRemoteBindings(
            powerAndSourceRemoteId = "tv_main",
            volumeRemoteId = "deleted_amp"
        ).resolveActiveTargets("stb_primary", mapOf(tv.id to tv))

        assertEquals(tv, active.powerAndSource)
        assertNull(active.volume)
        assertFalse(active.isMissing(ComboRemoteRole.POWER_AND_SOURCE))
        assertTrue(active.isMissing(ComboRemoteRole.VOLUME))
        assertEquals(1, active.activeCount)
    }

    @Test
    fun favoriteChannelMacroSanitizesAndValidatesDigitBounds() {
        assertTrue(FavoriteChannelMacro.isValidDigits("1"))
        assertTrue(FavoriteChannelMacro.isValidDigits("101"))
        assertTrue(FavoriteChannelMacro.isValidDigits("9999"))
        assertFalse(FavoriteChannelMacro.isValidDigits(""))
        assertFalse(FavoriteChannelMacro.isValidDigits("12345"))
        assertFalse(FavoriteChannelMacro.isValidDigits("10a"))

        val dirty = FavoriteChannelMacro(
            id = " ch_1 ",
            name = "  CCTV-1  ",
            digits = "1a0b199",
            stepDelayMs = 20
        ).sanitized()
        assertEquals("ch_1", dirty.id)
        assertEquals("CCTV-1", dirty.name)
        assertEquals("1019", dirty.digits)
        assertEquals(listOf(1, 0, 1, 9), dirty.digitValues)
        assertEquals(FavoriteChannelMacro.MIN_STEP_DELAY_MS, dirty.stepDelayMs)

        val tooSlow = FavoriteChannelMacro("ch_2", "Sports", "5", stepDelayMs = 5000).sanitized()
        assertEquals(FavoriteChannelMacro.MAX_STEP_DELAY_MS, tooSlow.stepDelayMs)
    }

    @Test
    fun profileSupportPredicatesMatchEntertainmentAppliances() {
        val tv = RemoteProfile("tv", "TV", category = DeviceCategory.TV, applianceType = ApplianceType.TV)
        val stb = RemoteProfile("stb", "STB", category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX)
        val iptv = RemoteProfile("iptv", "IPTV", category = DeviceCategory.TV, applianceType = ApplianceType.IPTV)
        val box = RemoteProfile("box", "Box", category = DeviceCategory.TV, applianceType = ApplianceType.STREAMING_BOX)
        val amp = RemoteProfile("amp", "Amp", category = DeviceCategory.AUDIO, applianceType = ApplianceType.AUDIO)
        val dvd = RemoteProfile("dvd", "DVD", category = DeviceCategory.AUDIO, applianceType = ApplianceType.DVD)
        val ac = RemoteProfile("ac", "AC", category = DeviceCategory.AC, applianceType = ApplianceType.AC)
        val fan = RemoteProfile("fan", "Fan", category = DeviceCategory.FAN, applianceType = ApplianceType.FAN)

        listOf(tv, stb, iptv, box, amp, dvd).forEach {
            assertTrue("${it.id} should support combo linking", it.supportsComboRemoteLinking())
        }
        listOf(ac, fan).forEach {
            assertFalse("${it.id} should not support combo linking", it.supportsComboRemoteLinking())
        }

        listOf(tv, stb, iptv).forEach {
            assertTrue("${it.id} should support channel macros", it.supportsFavoriteChannelMacros())
        }
        listOf(box, amp, dvd, ac, fan).forEach {
            assertFalse("${it.id} should not support channel macros", it.supportsFavoriteChannelMacros())
        }
    }
}
