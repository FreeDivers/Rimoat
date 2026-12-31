package org.qinyan.rimoat.data

import android.app.Application
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.i18n.AppStrings
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteShortcutManagerSyncTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun remote(id: String, name: String, favorite: Boolean = false, used: Long = 0L) =
        RemoteProfile(id = id, name = name, category = DeviceCategory.TV, isFavorite = favorite, lastUsedAt = used, updatedAt = 1L)

    @Test
    @Config(sdk = [24])
    fun api24UsesDefaultCapacityAndSkipsShortcutPublication() {
        val manager = RemoteShortcutManager(app)
        manager.iconBuilder = { _, _ -> error("API 24 must skip shortcut icon rendering") }

        assertEquals(RemoteShortcutManager.DEFAULT_MAX_SHORTCUT_COUNT, manager.maxRemoteShortcutCount())
        assertTrue(manager.sync(listOf(remote("r1", "TV"))).isSuccess)
    }

    @Test
    fun syncFallsBackToDefaultCapacityWhenPlatformReportsZero() {
        AppStrings.initialize(app)
        val shortcutManager = requireNotNull(app.getSystemService(ShortcutManager::class.java))
        shadowOf(shortcutManager).setMaxShortcutCountPerActivity(0)

        val manager = RemoteShortcutManager(app)
        var iconRenderCount = 0
        manager.iconBuilder = { _, _ ->
            iconRenderCount++
            Icon.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        }

        val profiles = (1..6).map { remote("r$it", "Remote $it", used = (10 - it).toLong()) }
        assertTrue(manager.sync(profiles).isSuccess)
        assertEquals(RemoteShortcutManager.DEFAULT_MAX_SHORTCUT_COUNT, shortcutManager.dynamicShortcuts.size)
        assertEquals(RemoteShortcutManager.DEFAULT_MAX_SHORTCUT_COUNT, iconRenderCount)
    }

    @Test
    fun syncSkipsBitmapRenderingForUnchangedDynamicAndPinnedShortcuts() {
        AppStrings.initialize(app)
        val shortcutManager = requireNotNull(app.getSystemService(ShortcutManager::class.java))
        shadowOf(shortcutManager).setMaxShortcutCountPerActivity(2)

        val manager = RemoteShortcutManager(app)
        var iconRenderCount = 0
        manager.iconBuilder = { _, _ ->
            iconRenderCount++
            Icon.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        }

        val r1 = remote("r1", "TV 1", favorite = true, used = 30L)
        val r2 = remote("r2", "TV 2", used = 20L)
        val r3 = remote("r3", "TV 3", used = 10L)
        assertTrue(manager.sync(listOf(r1, r2, r3)).isSuccess)
        assertEquals(2, iconRenderCount)

        // Pin r3 so it is tracked as a pinned shortcut outside dynamic slots, then sync once to establish baseline.
        val r3Shortcut = ShortcutInfo.Builder(app, REMOTE_SHORTCUT_PREFIX + r3.id)
            .setShortLabel(r3.name)
            .setLongLabel(r3.name)
            .setIntent(RemoteShortcutManager.openRemoteIntent(app, r3.id))
            .build()
        shadowOf(shortcutManager).setIsRequestPinShortcutSupported(true)
        shortcutManager.requestPinShortcut(r3Shortcut, null)
        iconRenderCount = 0
        assertTrue(manager.sync(listOf(r1, r2, r3)).isSuccess)
        assertEquals(1, iconRenderCount) // Only pinned r3 needs initial icon/extras update.

        // Re-sync with identical dynamic + pinned profiles: zero icons should be rendered.
        iconRenderCount = 0
        assertTrue(manager.sync(listOf(r1, r2, r3)).isSuccess)
        assertEquals(0, iconRenderCount)

        // Rename only r2: only r2's icon should be rebuilt.
        iconRenderCount = 0
        assertTrue(manager.sync(listOf(r1, r2.copy(name = "Living Room TV"), r3)).isSuccess)
        assertEquals(1, iconRenderCount)
    }

    @Test
    @Config(sdk = [25])
    fun syncClampsNegativeCapacityWhenUnrelatedFillDefaultCap() {
        AppStrings.initialize(app)
        val shortcutManager = requireNotNull(app.getSystemService(ShortcutManager::class.java))
        shadowOf(shortcutManager).setMaxShortcutCountPerActivity(-1)
        val unrelated = (1..5).map { idx ->
            ShortcutInfo.Builder(app, "other_$idx")
                .setShortLabel("Other $idx")
                .setLongLabel("Other $idx")
                .setIntent(RemoteShortcutManager.openRemoteIntent(app, "other_$idx"))
                .build()
        }
        shortcutManager.addDynamicShortcuts(unrelated)

        val manager = RemoteShortcutManager(app)
        var iconRenderCount = 0
        manager.iconBuilder = { _, _ ->
            iconRenderCount++
            Icon.createWithBitmap(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        }

        assertTrue(manager.sync(listOf(remote("r1", "TV"))).isSuccess)
        assertEquals(0, iconRenderCount)
        assertTrue(shortcutManager.dynamicShortcuts.none { it.id.startsWith(REMOTE_SHORTCUT_PREFIX) })
    }
}
