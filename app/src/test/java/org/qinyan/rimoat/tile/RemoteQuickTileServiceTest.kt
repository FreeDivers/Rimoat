package org.qinyan.rimoat.tile

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.WindowManager
import java.time.Duration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.AppScreen
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.applicationScope
import org.qinyan.rimoat.data.AppColorMode
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.i18n.AppLanguage
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.learnerManager
import org.qinyan.rimoat.repository
import org.qinyan.rimoat.themePreferences
import org.qinyan.rimoat.transmitterManager
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTileService

@Implements(TileService::class)
class RecordingTileServiceShadow : ShadowTileService() {
    var lastLegacyIntent: Intent? = null
        private set
    var lastPendingIntent: PendingIntent? = null
        private set
    var legacyDispatchCount: Int = 0
        private set
    var pendingIntentDispatchCount: Int = 0
        private set

    fun resetDispatches() {
        lastLegacyIntent = null
        lastPendingIntent = null
        legacyDispatchCount = 0
        pendingIntentDispatchCount = 0
    }

    @Implementation
    override fun startActivityAndCollapse(intent: Intent) {
        legacyDispatchCount += 1
        lastLegacyIntent = intent
        super.startActivityAndCollapse(intent)
    }

    @Implementation(minSdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    protected fun startActivityAndCollapse(pendingIntent: PendingIntent) {
        pendingIntentDispatchCount += 1
        lastPendingIntent = pendingIntent
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    qualifiers = "en-rUS-w411dp-h891dp-mdpi",
    application = IrRemoteApplication::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class RemoteQuickTileServiceTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private fun sampleRemote(
        id: String,
        name: String,
        lastUsedAt: Long = 0L,
        updatedAt: Long = 0L
    ): RemoteProfile = RemoteProfile(
        id = id,
        name = name,
        category = DeviceCategory.TV,
        lastUsedAt = lastUsedAt,
        updatedAt = updatedAt,
        buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
    )

    private fun shutdownApp(app: IrRemoteApplication) {
        app.transmitterManager.release()
        app.learnerManager.unregisterReceiver()
        runBlocking { app.applicationScope.coroutineContext[Job]?.cancelAndJoin() }
    }

    @Test
    fun selectQuickTileRemotePrefersMostRecentAndFallsBackToFirstSaved() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            assertNull(selectQuickTileRemote(emptyList()))

            val firstUnused = sampleRemote(id = "tv_first", name = "Study TV", lastUsedAt = 0L)
            val secondUnused = sampleRemote(id = "tv_second", name = "Bedroom TV", lastUsedAt = 0L)
            assertEquals(
                firstUnused,
                selectQuickTileRemote(listOf(firstUnused, secondUnused))
            )

            val olderUsed = sampleRemote(id = "tv_older", name = "Old TV", lastUsedAt = 100L)
            val recentUsed = sampleRemote(id = "ac_recent", name = "Living Room AC", lastUsedAt = 500L)
            assertEquals(
                recentUsed,
                selectQuickTileRemote(listOf(firstUnused, olderUsed, recentUsed))
            )

            assertNull(selectQuickTileRemote(listOf(recentUsed), hasLoadError = true))
        } finally {
            shutdownApp(app)
        }
    }

    @Test
    fun intentParsingRoutesQuickTileToRemoteOrHomeAndSkipsColdStartAutoOpen() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        try {
            val remoteIntent = buildQuickTileLaunchIntent(app, "ac_recent")
            assertTrue(isQuickTileIntent(remoteIntent))
            assertFalse(MainActivity.isNormalColdLaunchIntent(remoteIntent))
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteControl("ac_recent")),
                MainActivity.parseWidgetNavigationTarget(remoteIntent)
            )

            val homeIntent = buildQuickTileLaunchIntent(app, null)
            assertTrue(isQuickTileIntent(homeIntent))
            assertFalse(MainActivity.isNormalColdLaunchIntent(homeIntent))
            assertEquals(
                MainActivity.WidgetNavigationTarget(AppScreen.RemoteList),
                MainActivity.parseWidgetNavigationTarget(homeIntent)
            )

            val launcherIntent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            assertFalse(isQuickTileIntent(launcherIntent))
            assertTrue(MainActivity.isNormalColdLaunchIntent(launcherIntent))
        } finally {
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [26], shadows = [RecordingTileServiceShadow::class])
    fun api26TileUpdatesStateWithoutSubtitleAndDispatchesLegacyIntent() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val controller = Robolectric.buildService(RemoteQuickTileService::class.java).create()
        val service = controller.get()
        val shadow = Shadow.extract<RecordingTileServiceShadow>(service)
        try {
            runBlocking { app.repository.awaitLoaded() }

            service.onStartListening()
            shadowOf(Looper.getMainLooper()).idle()
            val tile = requireNotNull(service.qsTile)
            assertEquals(Tile.STATE_INACTIVE, tile.state)
            assertEquals(app.getString(R.string.quick_tile_remote_label), tile.label.toString())
            assertEquals(app.getString(R.string.quick_tile_remote_empty_cd), tile.contentDescription.toString())

            service.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, shadow.legacyDispatchCount)
            assertEquals(0, shadow.pendingIntentDispatchCount)
            val emptyIntent = requireNotNull(shadow.lastLegacyIntent)
            assertEquals(ACTION_OPEN_QUICK_TILE_HOME, emptyIntent.action)
            assertTrue(isQuickTileIntent(emptyIntent))

            val older = sampleRemote(id = "tv_old", name = "Guest TV", lastUsedAt = 100L)
            val recent = sampleRemote(id = "tv_recent", name = "Living Room TV", lastUsedAt = 900L)
            runBlocking {
                app.repository.saveRemote(older)
                app.repository.saveRemote(recent)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Tile.STATE_ACTIVE, tile.state)
            assertEquals(
                app.getString(R.string.quick_tile_remote_open_cd, "Living Room TV"),
                tile.contentDescription.toString()
            )

            shadow.resetDispatches()
            service.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, shadow.legacyDispatchCount)
            assertEquals(0, shadow.pendingIntentDispatchCount)
            val remoteIntent = requireNotNull(shadow.lastLegacyIntent)
            assertEquals("tv_recent", RemoteShortcutManager.remoteIdFromIntent(remoteIntent))
            assertTrue(isQuickTileIntent(remoteIntent))
        } finally {
            service.onStopListening()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [29], shadows = [RecordingTileServiceShadow::class])
    fun api29TileUpdatesSubtitleAndRespectsLockScreenOnClick() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val controller = Robolectric.buildService(RemoteQuickTileService::class.java).create()
        val service = controller.get()
        val shadow = Shadow.extract<RecordingTileServiceShadow>(service)
        try {
            runBlocking { app.repository.awaitLoaded() }

            service.onStartListening()
            shadowOf(Looper.getMainLooper()).idle()
            val tile = requireNotNull(service.qsTile)
            assertEquals(Tile.STATE_INACTIVE, tile.state)
            assertEquals(app.getString(R.string.quick_tile_remote_label), tile.label.toString())
            assertEquals(app.getString(R.string.quick_tile_add_remote_subtitle), tile.subtitle?.toString())

            shadow.setLocked(true)
            service.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Empty tile tap while locked should call unlockAndRun before opening Home", service.isLocked)
            assertEquals(1, shadow.legacyDispatchCount)
            assertEquals(0, shadow.pendingIntentDispatchCount)
            assertEquals(ACTION_OPEN_QUICK_TILE_HOME, shadow.lastLegacyIntent?.action)

            val unused = sampleRemote(id = "fan_1", name = "Desk Fan", lastUsedAt = 0L)
            val recent = sampleRemote(id = "ac_main", name = "Living Room AC", lastUsedAt = 1234L)
            runBlocking {
                app.repository.saveRemote(unused)
                app.repository.saveRemote(recent)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Tile.STATE_ACTIVE, tile.state)
            assertEquals("Living Room AC", tile.subtitle?.toString())

            shadow.resetDispatches()
            shadow.setLocked(true)
            service.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "Tile tap with a resolved remote must launch over lock screen without forcing unlockAndRun",
                service.isLocked
            )
            assertEquals(1, shadow.legacyDispatchCount)
            assertEquals(0, shadow.pendingIntentDispatchCount)
            val launched = requireNotNull(shadow.lastLegacyIntent)
            assertEquals("ac_main", RemoteShortcutManager.remoteIdFromIntent(launched))
            assertTrue(isQuickTileIntent(launched))
        } finally {
            service.onStopListening()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [29], qualifiers = "en-rUS-w411dp-h891dp-mdpi")
    fun api29TileUsesAppLanguageWrapForLocalizedStrings() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        app.getSharedPreferences("rimoat_language", Context.MODE_PRIVATE)
            .edit()
            .putString("language_tag", "zh-CN")
            .commit()
        AppLanguage.invalidate()
        val controller = Robolectric.buildService(RemoteQuickTileService::class.java).create()
        val service = controller.get()
        try {
            runBlocking { app.repository.awaitLoaded() }
            service.onStartListening()
            shadowOf(Looper.getMainLooper()).idle()
            val tile = requireNotNull(service.qsTile)
            val zhContext = AppLanguage.wrap(app)
            assertEquals(zhContext.getString(R.string.quick_tile_remote_label), tile.label.toString())
            assertEquals(zhContext.getString(R.string.quick_tile_add_remote_subtitle), tile.subtitle?.toString())
        } finally {
            service.onStopListening()
            app.getSharedPreferences("rimoat_language", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
            AppLanguage.invalidate()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [34], shadows = [RecordingTileServiceShadow::class])
    fun api34TileDispatchesImmutablePendingIntentForRecentRemoteAndEmptyRepo() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val controller = Robolectric.buildService(RemoteQuickTileService::class.java).create()
        val service = controller.get()
        val shadow = Shadow.extract<RecordingTileServiceShadow>(service)
        try {
            runBlocking { app.repository.awaitLoaded() }

            service.onStartListening()
            shadowOf(Looper.getMainLooper()).idle()
            val tile = requireNotNull(service.qsTile)
            assertEquals(Tile.STATE_INACTIVE, tile.state)
            assertEquals(app.getString(R.string.quick_tile_add_remote_subtitle), tile.subtitle?.toString())

            service.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, shadow.legacyDispatchCount)
            assertEquals(1, shadow.pendingIntentDispatchCount)
            val emptyPending = requireNotNull(shadow.lastPendingIntent)
            val emptyPendingShadow = shadowOf(emptyPending)
            assertTrue(emptyPendingShadow.isActivityIntent)
            assertTrue(emptyPendingShadow.isImmutable)
            assertEquals(ACTION_OPEN_QUICK_TILE_HOME, emptyPendingShadow.savedIntent.action)
            assertTrue(isQuickTileIntent(emptyPendingShadow.savedIntent))

            val first = sampleRemote(id = "tv_1", name = "Living Room TV", lastUsedAt = 200L)
            val recent = sampleRemote(id = "ac_2", name = "Bedroom AC", lastUsedAt = 800L)
            runBlocking {
                app.repository.saveRemote(first)
                app.repository.saveRemote(recent)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Tile.STATE_ACTIVE, tile.state)
            assertEquals("Bedroom AC", tile.subtitle?.toString())

            shadow.resetDispatches()
            shadow.setLocked(true)
            service.onClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Resolved remote should launch without forcing unlockAndRun", service.isLocked)
            assertEquals(0, shadow.legacyDispatchCount)
            assertEquals(1, shadow.pendingIntentDispatchCount)
            val remotePending = requireNotNull(shadow.lastPendingIntent)
            val remotePendingShadow = shadowOf(remotePending)
            assertTrue(remotePendingShadow.isActivityIntent)
            assertTrue(remotePendingShadow.isImmutable)
            assertEquals(
                "ac_2",
                RemoteShortcutManager.remoteIdFromIntent(remotePendingShadow.savedIntent)
            )
            assertTrue(isQuickTileIntent(remotePendingShadow.savedIntent))
        } finally {
            service.onStopListening()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [26])
    @Suppress("DEPRECATION")
    fun mainActivityApi26UsesWindowFlagsForQuickTileAndClearsOnUnlockAndNormalIntent() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val keyguardManager = requireNotNull(app.getSystemService(KeyguardManager::class.java))
        val keyguardShadow = shadowOf(keyguardManager)
        val lockFlags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON

        keyguardShadow.setKeyguardLocked(true)
        val tileIntent = buildQuickTileLaunchIntent(app, "tv_tile_26")
        val tileController = Robolectric.buildActivity(MainActivity::class.java, tileIntent).setup()
        try {
            val activity = tileController.get()
            assertEquals(lockFlags, activity.window.attributes.flags and lockFlags)
            assertTrue(activity.isLockScreenQuickTileGuarded())

            keyguardShadow.setKeyguardLocked(false)
            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, activity.window.attributes.flags and lockFlags)
            assertFalse(activity.isLockScreenQuickTileGuarded())

            keyguardShadow.setKeyguardLocked(true)
            tileController.pause().resume()
            assertEquals(0, activity.window.attributes.flags and lockFlags)
            assertFalse(activity.isLockScreenQuickTileGuarded())

            val relockedTileIntent = buildQuickTileLaunchIntent(app, "tv_tile_26_relock")
            tileController.newIntent(relockedTileIntent)
            assertEquals(lockFlags, activity.window.attributes.flags and lockFlags)

            val normalIntent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            tileController.newIntent(normalIntent)
            assertEquals(0, activity.window.attributes.flags and lockFlags)
        } finally {
            keyguardShadow.setKeyguardLocked(false)
            tileController.pause().stop().destroy()
        }

        val unlockedTileController = Robolectric.buildActivity(
            MainActivity::class.java,
            buildQuickTileLaunchIntent(app, "tv_tile_26_unlocked")
        ).setup()
        try {
            assertEquals(0, unlockedTileController.get().window.attributes.flags and lockFlags)
        } finally {
            unlockedTileController.pause().stop().destroy()
        }

        val normalController = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        ).setup()
        try {
            assertEquals(0, normalController.get().window.attributes.flags and lockFlags)
        } finally {
            normalController.pause().stop().destroy()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [29])
    fun mainActivityApi29ActivatesShowWhenLockedForTileAndClearsOnUnlockAndNormalLaunch() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val keyguardManager = requireNotNull(app.getSystemService(KeyguardManager::class.java))
        val keyguardShadow = shadowOf(keyguardManager)

        keyguardShadow.setKeyguardLocked(true)
        val tileIntent = buildQuickTileLaunchIntent(app, "ac_tile_29")
        val tileController = Robolectric.buildActivity(MainActivity::class.java, tileIntent).setup()
        try {
            val activity = tileController.get()
            assertTrue(shadowOf(activity).showWhenLocked)
            assertTrue(shadowOf(activity).turnScreenOn)
            assertTrue(activity.isLockScreenQuickTileGuarded())

            keyguardShadow.setKeyguardLocked(false)
            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(shadowOf(activity).showWhenLocked)
            assertFalse(shadowOf(activity).turnScreenOn)
            assertFalse(activity.isLockScreenQuickTileGuarded())

            keyguardShadow.setKeyguardLocked(true)
            tileController.pause().resume()
            assertFalse(shadowOf(activity).showWhenLocked)
            assertFalse(shadowOf(activity).turnScreenOn)
            assertFalse(activity.isLockScreenQuickTileGuarded())

            tileController.newIntent(buildQuickTileLaunchIntent(app, "ac_tile_29_relock"))
            assertTrue(shadowOf(activity).showWhenLocked)
            assertTrue(shadowOf(activity).turnScreenOn)

            val normalIntent = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            tileController.newIntent(normalIntent)
            assertFalse(shadowOf(activity).showWhenLocked)
            assertFalse(shadowOf(activity).turnScreenOn)
        } finally {
            keyguardShadow.setKeyguardLocked(false)
            tileController.pause().stop().destroy()
        }

        val unlockedTileController = Robolectric.buildActivity(
            MainActivity::class.java,
            buildQuickTileLaunchIntent(app, "ac_tile_29_unlocked")
        ).setup()
        try {
            assertFalse(shadowOf(unlockedTileController.get()).showWhenLocked)
            assertFalse(shadowOf(unlockedTileController.get()).turnScreenOn)
        } finally {
            unlockedTileController.pause().stop().destroy()
        }

        val normalController = Robolectric.buildActivity(
            MainActivity::class.java,
            Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
        ).setup()
        try {
            assertFalse(shadowOf(normalController.get()).showWhenLocked)
            assertFalse(shadowOf(normalController.get()).turnScreenOn)
        } finally {
            normalController.pause().stop().destroy()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [34])
    fun mainActivityApi34GuardsSafLaunchesAndClearsSessionOnUnlock() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val keyguardManager = requireNotNull(app.getSystemService(KeyguardManager::class.java))
        val keyguardShadow = shadowOf(keyguardManager)
        keyguardShadow.setKeyguardLocked(true)

        val remote = sampleRemote(id = "ac_lock_34", name = "Bedroom AC", lastUsedAt = 1000L)
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(remote)
        }

        val tileIntent = buildQuickTileLaunchIntent(app, remote.id)
        val controller = Robolectric.buildActivity(MainActivity::class.java, tileIntent).setup().visible()
        try {
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(remote.name).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(remote.name).assertIsDisplayed()
            val activity = controller.get()

            assertTrue(shadowOf(activity).showWhenLocked)
            assertTrue(shadowOf(activity).turnScreenOn)
            assertTrue(activity.isLockScreenQuickTileGuarded())

            // SAF import launch while locked must request keyguard dismissal and stay blocked if cancelled.
            val importIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(importIntent, 41)
            assertNull(
                "SAF import must not start while keyguard is locked",
                shadowOf(activity).nextStartedActivityForResult
            )
            keyguardShadow.setKeyguardLocked(true)
            assertNull(shadowOf(activity).nextStartedActivityForResult)

            // SAF export launch while locked proceeds only after keyguard dismissal succeeds.
            val exportIntent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(exportIntent, 42)
            assertNull(shadowOf(activity).nextStartedActivityForResult)

            keyguardShadow.setKeyguardLocked(false)
            val started = shadowOf(activity).nextStartedActivityForResult
            assertNotNull("SAF export should proceed after keyguard dismissal succeeds", started)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
            assertEquals(42, started.requestCode)

            // Confirmed unlock must clear session state and lock-screen window flags.
            assertFalse(shadowOf(activity).showWhenLocked)
            assertFalse(shadowOf(activity).turnScreenOn)
            assertFalse(activity.isLockScreenQuickTileGuarded())
            @Suppress("DEPRECATION")
            val lockFlags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            assertEquals(0, activity.window.attributes.flags and lockFlags)

            // Re-locking after unlock must not resurrect the cleared Quick Tile lock-screen session.
            keyguardShadow.setKeyguardLocked(true)
            controller.pause().resume()
            composeRule.waitForIdle()
            assertFalse(shadowOf(activity).showWhenLocked)
            assertFalse(shadowOf(activity).turnScreenOn)
            assertFalse(activity.isLockScreenQuickTileGuarded())

            // A fresh Quick Tile launch while locked restores the lock-screen boundary.
            controller.newIntent(buildQuickTileLaunchIntent(app, remote.id))
            composeRule.waitForIdle()
            assertTrue(shadowOf(activity).showWhenLocked)
            assertTrue(shadowOf(activity).turnScreenOn)
            assertTrue(activity.isLockScreenQuickTileGuarded())
            assertFalse(activity.isFinishing)

            composeRule.runOnUiThread {
                activity.onBackPressedDispatcher.onBackPressed()
            }
            composeRule.waitForIdle()
            assertTrue("System Back on locked quick-tile remote control must finish cleanly", activity.isFinishing)
        } finally {
            keyguardShadow.setKeyguardLocked(false)
            controller.pause().stop().destroy()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [34])
    fun mainActivityApi34RejectsSpoofedReplayedExpiredAndTamperedQuickTileIntents() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val keyguardManager = requireNotNull(app.getSystemService(KeyguardManager::class.java))
        val keyguardShadow = shadowOf(keyguardManager)
        keyguardShadow.setKeyguardLocked(true)
        @Suppress("DEPRECATION")
        val lockFlags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON

        try {
            // Legacy boolean extra without an in-process token must be ignored on both home and remote intents.
            val spoofedHome = Intent(app, MainActivity::class.java)
                .setAction(ACTION_OPEN_QUICK_TILE_HOME)
                .putExtra(EXTRA_FROM_QUICK_TILE, true)
            val spoofedRemote = RemoteShortcutManager.openRemoteIntent(app, "ac_spoof")
                .putExtra(EXTRA_FROM_QUICK_TILE, true)
            val spoofedToken = RemoteShortcutManager.openRemoteIntent(app, "ac_spoof")
                .putExtra("org.qinyan.rimoat.extra.QUICK_TILE_TOKEN", "deadbeef")
            val launchedFromHistory = buildQuickTileLaunchIntent(app, "ac_hist")
                .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

            assertFalse(isQuickTileIntent(spoofedHome))
            assertFalse(isQuickTileIntent(spoofedRemote))
            assertFalse(isQuickTileIntent(spoofedToken))
            assertFalse(isQuickTileIntent(launchedFromHistory))

            listOf(spoofedHome, spoofedRemote, spoofedToken, launchedFromHistory).forEach { forged ->
                val controller = Robolectric.buildActivity(MainActivity::class.java, forged).setup()
                try {
                    val activity = controller.get()
                    assertFalse(shadowOf(activity).showWhenLocked)
                    assertFalse(shadowOf(activity).turnScreenOn)
                    assertEquals(0, activity.window.attributes.flags and lockFlags)
                    assertFalse(activity.isLockScreenQuickTileGuarded())
                } finally {
                    controller.pause().stop().destroy()
                }
            }

            // Valid token is bound to its target remoteId.
            val validForA = buildQuickTileLaunchIntent(app, "remote_a")
            val tamperedTarget = Intent(validForA)
                .setData(android.net.Uri.parse("rimoat://remote/remote_b"))
                .putExtra(RemoteShortcutManager.EXTRA_REMOTE_ID, "remote_b")
            assertTrue(isQuickTileIntent(validForA))
            assertFalse(isQuickTileIntent(tamperedTarget))

            // Valid token is single-use: replaying the same token via newIntent is rejected.
            val replayedCopy = Intent(validForA)
            val legitController = Robolectric.buildActivity(MainActivity::class.java, validForA).setup()
            try {
                val activity = legitController.get()
                assertTrue(shadowOf(activity).showWhenLocked)
                assertTrue(shadowOf(activity).turnScreenOn)
                assertTrue(activity.isLockScreenQuickTileGuarded())
                assertFalse(isQuickTileIntent(validForA))
                assertFalse(isQuickTileIntent(replayedCopy))

                legitController.newIntent(replayedCopy)
                assertFalse(shadowOf(activity).showWhenLocked)
                assertFalse(shadowOf(activity).turnScreenOn)
                assertFalse(activity.isLockScreenQuickTileGuarded())
            } finally {
                legitController.pause().stop().destroy()
            }

            // Expired token is rejected.
            val expiringIntent = buildQuickTileLaunchIntent(app, "remote_exp")
            assertTrue(isQuickTileIntent(expiringIntent))
            ShadowSystemClock.advanceBy(Duration.ofSeconds(31))
            assertFalse(isQuickTileIntent(expiringIntent))
            val expiredController = Robolectric.buildActivity(MainActivity::class.java, expiringIntent).setup()
            try {
                val activity = expiredController.get()
                assertFalse(shadowOf(activity).showWhenLocked)
                assertFalse(shadowOf(activity).turnScreenOn)
                assertFalse(activity.isLockScreenQuickTileGuarded())
            } finally {
                expiredController.pause().stop().destroy()
            }

            // Token store is bounded to 8 pending entries (eldest evicted first).
            val issued = (1..9).map { idx -> buildQuickTileLaunchIntent(app, "remote_$idx") }
            assertFalse(isQuickTileIntent(issued.first()))
            assertTrue(isQuickTileIntent(issued.last()))
        } finally {
            keyguardShadow.setKeyguardLocked(false)
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [34])
    fun mainActivityApi34RecreationPreservesLockedSessionAndClearsWhenUnlocked() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val keyguardManager = requireNotNull(app.getSystemService(KeyguardManager::class.java))
        val keyguardShadow = shadowOf(keyguardManager)
        keyguardShadow.setKeyguardLocked(true)

        val remote = sampleRemote(id = "ac_recreate", name = "Office AC", lastUsedAt = 3000L)
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(remote)
        }

        val initialIntent = buildQuickTileLaunchIntent(app, remote.id)
        val initialController = Robolectric.buildActivity(MainActivity::class.java, initialIntent).setup()
        val savedState = Bundle()
        try {
            assertTrue(shadowOf(initialController.get()).showWhenLocked)
            assertTrue(initialController.get().isLockScreenQuickTileGuarded())
            initialController.saveInstanceState(savedState)
        } finally {
            initialController.pause().stop().destroy()
        }

        // Recreating while still locked restores the Quick Tile session without re-consuming a token.
        val lockedRecreateController = Robolectric.buildActivity(MainActivity::class.java, Intent(initialIntent))
            .create(savedState).start().resume()
        try {
            val recreated = lockedRecreateController.get()
            assertTrue(shadowOf(recreated).showWhenLocked)
            assertTrue(shadowOf(recreated).turnScreenOn)
            assertTrue(recreated.isLockScreenQuickTileGuarded())
        } finally {
            lockedRecreateController.pause().stop().destroy()
        }

        // Recreating after unlock clears stale saved Quick Tile state and lock-screen flags.
        keyguardShadow.setKeyguardLocked(false)
        val unlockedRecreateController = Robolectric.buildActivity(MainActivity::class.java, Intent(initialIntent))
            .create(savedState).start().resume()
        try {
            val recreated = unlockedRecreateController.get()
            assertFalse(shadowOf(recreated).showWhenLocked)
            assertFalse(shadowOf(recreated).turnScreenOn)
            assertFalse(recreated.isLockScreenQuickTileGuarded())
        } finally {
            unlockedRecreateController.pause().stop().destroy()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [34])
    fun mainActivityApi34LockedTopBarBackFinishesInsteadOfExposingHome() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        app.themePreferences.setColorMode(AppColorMode.LIGHT)
        val keyguardManager = requireNotNull(app.getSystemService(KeyguardManager::class.java))
        val keyguardShadow = shadowOf(keyguardManager)
        keyguardShadow.setKeyguardLocked(true)

        val remote = sampleRemote(id = "tv_lock_topbar", name = "Living Room TV", lastUsedAt = 2000L)
        runBlocking {
            app.repository.awaitLoaded()
            app.repository.saveRemote(remote)
        }

        val controller = Robolectric.buildActivity(
            MainActivity::class.java,
            buildQuickTileLaunchIntent(app, remote.id)
        ).setup().visible()
        try {
            composeRule.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.onAllNodesWithText(remote.name).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(remote.name).assertIsDisplayed()
            val activity = controller.get()
            assertFalse(activity.isFinishing)

            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            composeRule.waitForIdle()
            assertTrue("TopAppBar Back on locked quick-tile remote control must finish cleanly", activity.isFinishing)
        } finally {
            keyguardShadow.setKeyguardLocked(false)
            controller.pause().stop().destroy()
            shutdownApp(app)
        }
    }

    @Test
    @Config(sdk = [34])
    fun api34TileReactsToLoadErrorChangesWithoutRemotesEmission() {
        val app = RuntimeEnvironment.getApplication() as IrRemoteApplication
        val controller = Robolectric.buildService(RemoteQuickTileService::class.java).create()
        val service = controller.get()
        try {
            val remote = sampleRemote(id = "tv_err", name = "Living Room TV", lastUsedAt = 500L)
            runBlocking {
                app.repository.awaitLoaded()
                app.repository.saveRemote(remote)
            }
            service.onStartListening()
            shadowOf(Looper.getMainLooper()).idle()
            val tile = requireNotNull(service.qsTile)
            assertEquals(Tile.STATE_ACTIVE, tile.state)
            assertEquals("Living Room TV", tile.subtitle?.toString())

            val loadErrorField = app.repository.javaClass.getDeclaredField("_loadError").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val loadErrorFlow = loadErrorField.get(app.repository) as kotlinx.coroutines.flow.MutableStateFlow<org.qinyan.rimoat.i18n.AppError?>

            // Flip loadError -> non-null without emitting on remotes.
            loadErrorFlow.value = org.qinyan.rimoat.i18n.AppError.Resource(
                org.qinyan.rimoat.i18n.UiText.Resource(R.string.msg_storage_unavailable)
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Tile.STATE_INACTIVE, tile.state)
            assertEquals(app.getString(R.string.quick_tile_add_remote_subtitle), tile.subtitle?.toString())

            // Clear loadError -> null without emitting on remotes.
            loadErrorFlow.value = null
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Tile.STATE_ACTIVE, tile.state)
            assertEquals("Living Room TV", tile.subtitle?.toString())
        } finally {
            service.onStopListening()
            shutdownApp(app)
        }
    }
}
