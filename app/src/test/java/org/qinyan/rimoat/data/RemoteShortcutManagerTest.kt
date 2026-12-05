package org.qinyan.rimoat.data

import org.junit.Assert.*
import org.junit.Test

class RemoteShortcutManagerTest {
    private fun remote(id: String, favorite: Boolean = false, used: Long = 0) =
        RemoteProfile(id, "Remote $id", isFavorite = favorite, lastUsedAt = used, updatedAt = 1)

    @Test fun favoritesThenRecent_fillCapacity_andStableTies() {
        val profiles = listOf(remote("a"), remote("b", used = 90), remote("c", favorite = true), remote("d"))
        assertEquals(listOf("c", "b", "a"), planRemoteShortcuts(profiles, emptyList(), 3).dynamic.map { it.id })
        assertEquals(listOf("c", "b", "a", "d"), planRemoteShortcuts(profiles, emptyList(), 8).dynamic.map { it.id })
        assertTrue(planRemoteShortcuts(profiles, emptyList(), -1).dynamic.isEmpty())
    }

    @Test fun deletion_invalidatesOnlyOwnedTargets_andKeepsOtherLauncherActions() {
        val states = listOf(RemoteShortcutState("remote:a", dynamic = true, pinned = true),
            RemoteShortcutState("remote:b", pinned = true), RemoteShortcutState("other", dynamic = true, pinned = true))
        val plan = planRemoteShortcuts(listOf(remote("b")), states, 4)
        assertEquals(listOf("remote:a"), plan.removeDynamic)
        assertEquals(listOf("remote:a"), plan.disable)
        assertEquals(listOf("b"), plan.pinned.map { it.id })
    }

    @Test fun restore_reenablesPinnedTarget_andRenameUsesCurrentName() {
        val states = listOf(RemoteShortcutState("remote:a", pinned = true, enabled = false))
        val plan = planRemoteShortcuts(listOf(remote("a").copy(name = "New name")), states, 1)
        assertEquals(listOf("remote:a"), plan.enable)
        assertEquals("New name", plan.dynamic.single().name)
        assertEquals("New name", plan.pinned.single().name)
        assertTrue(plan.disable.isEmpty())
    }

    @Test fun rankingChange_removesDynamicEntry_butKeepsItsPinEnabled() {
        val states = listOf(RemoteShortcutState("remote:a", dynamic = true, pinned = true))
        val plan = planRemoteShortcuts(listOf(remote("a"), remote("b", favorite = true)), states, 1)
        assertEquals(listOf("remote:a"), plan.removeDynamic)
        assertEquals(listOf("a"), plan.pinned.map { it.id })
        assertTrue(plan.disable.isEmpty())
    }

    @Test fun invalidAndDuplicateIds_doNotConsumeExtraSlots() {
        val profiles = listOf(remote(""), remote("a"), remote("a"), remote("b"))
        assertEquals(listOf("a", "b"), planRemoteShortcuts(profiles, emptyList(), 4).dynamic.map { it.id })
    }

    @Test fun manualSelection_filtersPreservesOrderAndRespectsCapacity() {
        val profiles = listOf(
            remote("a", used = 10),
            remote("b", used = 90),
            remote("c", favorite = true, used = 5),
            remote("d", used = 200)
        )
        val states = listOf(
            RemoteShortcutState("remote:a", dynamic = true, pinned = true),
            RemoteShortcutState("remote:d", dynamic = true)
        )
        val plan = planRemoteShortcuts(
            profiles = profiles,
            existing = states,
            capacity = 2,
            manualRemoteIds = setOf("b", "c", "d", "missing")
        )
        assertEquals(listOf("c", "d"), plan.dynamic.map { it.id })
        assertEquals(listOf("remote:a"), plan.removeDynamic)
        assertEquals(listOf("a"), plan.pinned.map { it.id })
        assertTrue(plan.disable.isEmpty())
    }

    @Test fun manualSelection_emptySet_clearsDynamicButKeepsPinsEnabled() {
        val profiles = listOf(remote("a", favorite = true), remote("b", used = 50))
        val states = listOf(
            RemoteShortcutState("remote:a", dynamic = true, pinned = true),
            RemoteShortcutState("remote:b", dynamic = true)
        )
        val plan = planRemoteShortcuts(profiles, states, 4, manualRemoteIds = emptySet())
        assertTrue(plan.dynamic.isEmpty())
        assertEquals(listOf("remote:a", "remote:b"), plan.removeDynamic)
        assertEquals(listOf("a"), plan.pinned.map { it.id })
        assertTrue(plan.disable.isEmpty())
    }

    @Test fun shortcutIconKey_mapsApplianceTypesAndFallsBackToCategoryOrCustom() {
        assertEquals("tv", shortcutIconKey(remote("1").copy(category = DeviceCategory.TV)))
        assertEquals("air", shortcutIconKey(remote("2").copy(category = DeviceCategory.AC)))
        assertEquals("fan", shortcutIconKey(remote("3").copy(category = DeviceCategory.FAN)))
        assertEquals("pjt", shortcutIconKey(remote("4").copy(category = DeviceCategory.PROJECTOR)))
        assertEquals("amp", shortcutIconKey(remote("5").copy(category = DeviceCategory.AUDIO)))
        assertEquals("custom", shortcutIconKey(remote("6").copy(category = DeviceCategory.CUSTOM)))

        assertEquals("stb", shortcutIconKey(remote("7").copy(category = DeviceCategory.TV, applianceType = ApplianceType.SET_TOP_BOX)))
        assertEquals("dvd", shortcutIconKey(remote("8").copy(category = DeviceCategory.AUDIO, applianceType = ApplianceType.DVD)))
        assertEquals("ipt", shortcutIconKey(remote("9").copy(category = DeviceCategory.TV, applianceType = ApplianceType.IPTV)))
        assertEquals("box", shortcutIconKey(remote("10").copy(category = DeviceCategory.TV, applianceType = ApplianceType.STREAMING_BOX)))
        assertEquals("light", shortcutIconKey(remote("11").copy(category = DeviceCategory.CUSTOM, applianceType = ApplianceType.LIGHT)))
        assertEquals("cam", shortcutIconKey(remote("12").copy(category = DeviceCategory.CUSTOM, applianceType = ApplianceType.CAMERA)))
        assertEquals("custom", shortcutIconKey(remote("13").copy(category = DeviceCategory.TV, applianceType = ApplianceType.CUSTOM)))
    }
}
