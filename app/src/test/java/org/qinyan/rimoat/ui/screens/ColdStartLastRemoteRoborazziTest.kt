package org.qinyan.rimoat.ui.screens

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.hardware.ConsumerIrManager
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.result.ResultEventBus
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.AppNavigator
import org.qinyan.rimoat.AppScreen
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.MainActivity
import org.qinyan.rimoat.MainEntryPoint
import org.qinyan.rimoat.NavigationLeaveCoordinator
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LaunchPreferences
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.selectColdStartRemote
import org.qinyan.rimoat.hardware.FakeConsumerIrManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.repository
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.themePreferences
import org.qinyan.rimoat.transmitterManager
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi",
    application = IrRemoteApplication::class,
    shadows = [FakeConsumerIrManager::class]
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ColdStartLastRemoteRoborazziTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val screenshotDifferences = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication() as IrRemoteApplication
    private val launchPreferences get() = app.graph.get<LaunchPreferences>()
    private lateinit var shadowIr: FakeConsumerIrManager

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    @Before
    fun setUp() {
        AppStrings.initialize(app)
        val consumerIr = app.getSystemService(Context.CONSUMER_IR_SERVICE) as ConsumerIrManager
        shadowIr = Shadow.extract(consumerIr)
        shadowIr.hasEmitter = true
        shadowIr.resetTransmissions()
        app.getSharedPreferences(LaunchPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        runBlocking {
            app.repository.awaitLoaded()
            app.transmitterManager.refreshHardware()
        }
    }

    @After
    fun tearDown() {
        app.repository.clockForTest = null
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun sampleRemote(
        id: String,
        name: String,
        room: String = "客厅",
        brand: String = "索尼",
        category: DeviceCategory = DeviceCategory.TV,
        isFavorite: Boolean = false,
        lastUsedAt: Long = 0L
    ): RemoteProfile = RemoteProfile(
        id = id,
        name = name,
        brand = brand,
        room = room,
        category = category,
        isFavorite = isFavorite,
        lastUsedAt = lastUsedAt,
        buttons = listOf(
            RemoteButton(
                id = "power",
                label = "电源",
                key = ButtonKey.POWER,
                rawPattern = listOf(9000, 4500, 560, 560, 560, 1690, 560)
            ),
            RemoteButton(
                id = "mute",
                label = "静音",
                key = ButtonKey.MUTE,
                rawPattern = listOf(9000, 4500, 560, 1690, 560, 560, 560)
            )
        )
    )

    private fun normalLauncherIntent(): Intent =
        Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClass(app, MainActivity::class.java)
        }

    private fun widgetIntent(destination: String, remoteId: String? = null): Intent =
        Intent(app, MainActivity::class.java).apply {
            action = "org.qinyan.rimoat.OPEN_WIDGET"
            putExtra("widget_destination", destination)
            if (remoteId != null) putExtra("widget_remote_id", remoteId)
        }

    private fun deepLinkIntent(remoteId: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("rimoat://remote/$remoteId"), app, MainActivity::class.java)

    private fun settle() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitText(text: String) {
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        settle()
    }

    private fun awaitTag(tag: String) {
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        settle()
    }

    private fun awaitPowerButton() {
        val powerLabel = app.getString(R.string.control_power)
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(
                androidx.compose.ui.test.hasContentDescription(powerLabel)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        settle()
    }

    private fun awaitTransmitCount(expected: Int) {
        compose.waitUntil(10_000) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            shadowIr.transmitCount == expected
        }
        settle()
    }

    private fun capture(name: String) {
        screenshotDifferences.collectScreenshotDifference {
            compose.onRoot().captureRoboImage(
                filePath = "src/test/screenshots/$name.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }

    @Test
    fun singleRemoteColdStartClickCountDropsFromTwoToOneWithCleanBackAndSettingsToggle() {
        val mainEntry = app.graph.get<MainEntryPoint>()
        assertSame(launchPreferences, mainEntry.launchPreferences)
        assertFalse(launchPreferences.openLastUsedRemoteOnLaunch.value)

        val soleTv = sampleRemote(id = "sole_tv", name = "客厅电视", lastUsedAt = 0L)
        runBlocking { app.repository.saveRemote(soleTv) }

        // Baseline (setting OFF): cold start lands on Home; first IR command takes 2 clicks.
        var clicksBefore = 0
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use { scenario ->
            awaitTag("home_remote_card_${soleTv.id}")
            compose.onNodeWithText(soleTv.name).assertIsDisplayed()
            assertEquals("Default cold start must emit zero IR signals", 0, shadowIr.transmitCount)
            capture("cold_start_single_default_home")

            // Click 1: open the remote from Home.
            compose.onNodeWithTag("home_remote_card_${soleTv.id}").performClick()
            clicksBefore++
            awaitPowerButton()
            assertEquals("Opening remote panel must emit zero IR signals", 0, shadowIr.transmitCount)

            // Click 2: tap Power to transmit IR.
            compose.onNodeWithContentDescription(app.getString(R.string.control_power)).performClick()
            clicksBefore++
            awaitTransmitCount(1)

            // Return to Home, open Settings, enable the cold-start toggle, and return to Home.
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            awaitTag("home_remote_card_${soleTv.id}")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
            awaitText(app.getString(R.string.settings_title))

            val switchTitle = app.getString(R.string.settings_open_last_remote_on_launch)
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(switchTitle))
            settle()
            val switchRow = compose.onNodeWithText(switchTitle)
            switchRow.assertIsDisplayed().assertIsOff()
            capture("cold_start_settings_toggle_off")

            switchRow.performClick()
            settle()
            switchRow.assertIsOn()
            assertTrue(launchPreferences.openLastUsedRemoteOnLaunch.value)
            assertTrue(
                app.getSharedPreferences(LaunchPreferences.PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(LaunchPreferences.KEY_OPEN_LAST_USED_REMOTE_ON_LAUNCH, false)
            )
            capture("cold_start_settings_toggle_on")

            // Returning from Settings must stay on Home and never auto-jump mid-session.
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitTag("home_remote_card_${soleTv.id}")
            assertEquals(1, shadowIr.transmitCount)
        }
        assertEquals(2, clicksBefore)

        // Reset transmit counter and perform a fresh normal cold start with the setting ON.
        shadowIr.resetTransmissions()
        var clicksAfter = 0
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use { scenario ->
            awaitPowerButton()
            compose.onNodeWithText(soleTv.name).assertIsDisplayed()
            assertEquals("Auto-opening on cold start must emit zero IR signals", 0, shadowIr.transmitCount)
            capture("cold_start_single_auto_opened")

            // Click 1: tap Power directly on the auto-opened control screen.
            compose.onNodeWithContentDescription(app.getString(R.string.control_power)).performClick()
            clicksAfter++
            awaitTransmitCount(1)

            // One back press returns cleanly to Home and never loops back into the remote.
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitTag("home_remote_card_${soleTv.id}")
            compose.onNodeWithTag("home_top_bar").assertIsDisplayed()
            assertEquals(1, shadowIr.transmitCount)
            capture("cold_start_back_to_home")
        }
        assertEquals(1, clicksAfter)
        assertTrue(clicksAfter < clicksBefore)
    }

    @Test
    fun multiRemoteColdStartClickCountPicksMostRecentlyUsedSwitchesWithoutLoopAndZeroEmissionOnPreview() {
        val favTv = sampleRemote(
            id = "fav_tv",
            name = "客厅电视",
            room = "客厅",
            isFavorite = true,
            lastUsedAt = 1_000L
        )
        val recentAc = sampleRemote(
            id = "recent_ac",
            name = "卧室遥控",
            room = "卧室",
            isFavorite = false,
            lastUsedAt = 5_000L
        )
        val unusedFan = sampleRemote(
            id = "unused_fan",
            name = "书房风扇",
            room = "书房",
            category = DeviceCategory.FAN,
            isFavorite = false,
            lastUsedAt = 0L
        )
        runBlocking {
            app.repository.saveRemote(favTv)
            app.repository.saveRemote(recentAc)
            app.repository.saveRemote(unusedFan)
        }

        val clock = AtomicLong(100_000L)
        app.repository.clockForTest = { clock.getAndAdd(1_000L) }
        // Baseline (setting OFF): 2 clicks to operate the recently used remote.
        var clicksBefore = 0
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use {
            awaitTag("home_remote_card_${recentAc.id}")
            assertEquals(0, shadowIr.transmitCount)

            compose.onNodeWithTag("home_remote_card_${recentAc.id}").performClick()
            clicksBefore++
            awaitPowerButton()
            assertEquals(0, shadowIr.transmitCount)

            compose.onNodeWithContentDescription(app.getString(R.string.control_power)).performClick()
            clicksBefore++
            awaitTransmitCount(1)
        }
        assertEquals(2, clicksBefore)

        // Enable cold-start auto-open: cold start opens recentAc (most recent, not favorite favTv).
        launchPreferences.setOpenLastUsedRemoteOnLaunch(true)
        shadowIr.resetTransmissions()
        var clicksAfter = 0
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use { scenario ->
            awaitPowerButton()
            compose.onNodeWithText(recentAc.name).assertIsDisplayed()
            assertEquals("Auto-open must not emit IR commands", 0, shadowIr.transmitCount)
            capture("cold_start_multi_auto_opened")

            // Open panel editor preview and return without emitting IR commands.
            compose.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            settle()
            compose.onNodeWithText(app.getString(R.string.control_edit_panel)).performClick()
            awaitText(app.getString(R.string.panel_edit_title))
            assertEquals("Opening panel editor preview must not emit IR commands", 0, shadowIr.transmitCount)
            compose.onNodeWithContentDescription(app.getString(R.string.screen_back)).performClick()
            awaitPowerButton()
            assertEquals("Returning from panel preview must not emit IR commands", 0, shadowIr.transmitCount)

            // Click 1: tap Power directly.
            compose.onNodeWithContentDescription(app.getString(R.string.control_power)).performClick()
            clicksAfter++
            awaitTransmitCount(1)

            // Back returns to Home without looping; switch to favTv to update lastUsedAt.
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitTag("home_remote_card_${favTv.id}")
            compose.onNodeWithTag("home_remote_card_${favTv.id}").performClick()
            awaitPowerButton()
            compose.onNodeWithText(favTv.name).assertIsDisplayed()
            compose.waitUntil(5_000) {
                val favTs = app.repository.remotes.value.firstOrNull { it.id == favTv.id }?.lastUsedAt ?: 0L
                val recentTs = app.repository.remotes.value.firstOrNull { it.id == recentAc.id }?.lastUsedAt ?: 0L
                favTs > recentTs
            }
            assertEquals("Switching to another remote must not emit IR commands", 1, shadowIr.transmitCount)

            // Back returns to Home cleanly without re-opening favTv.
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitTag("home_remote_card_${favTv.id}")
        }
        assertEquals(1, clicksAfter)
        assertTrue(clicksAfter < clicksBefore)

        // Next cold start now opens favTv (the newly last-used remote).
        shadowIr.resetTransmissions()
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use {
            awaitPowerButton()
            compose.onNodeWithText(favTv.name).assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)
        }
    }

    @Test
    fun widgetDeepLinkAndShortcutIntentsOverrideColdStartAutoOpen() {
        assertTrue(MainActivity.isNormalColdLaunchIntent(null))
        assertTrue(MainActivity.isNormalColdLaunchIntent(normalLauncherIntent()))
        assertFalse(MainActivity.isNormalColdLaunchIntent(widgetIntent("list")))
        assertFalse(MainActivity.isNormalColdLaunchIntent(widgetIntent("remote", "older_tv")))
        assertFalse(MainActivity.isNormalColdLaunchIntent(deepLinkIntent("older_tv")))
        assertFalse(
            MainActivity.isNormalColdLaunchIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse("rimoat://remote/"), app, MainActivity::class.java)
            )
        )
        assertEquals("older_tv", MainActivity.deepLinkRemoteIdFromIntent(deepLinkIntent("older_tv")))
        assertNull(
            MainActivity.deepLinkRemoteIdFromIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse("rimoat://remote/"), app, MainActivity::class.java)
            )
        )
        assertNull(
            MainActivity.deepLinkRemoteIdFromIntent(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/remote/1"), app, MainActivity::class.java)
            )
        )

        val olderTv = sampleRemote(id = "older_tv", name = "客厅电视", lastUsedAt = 1_000L)
        val newerTv = sampleRemote(id = "newer_tv", name = "卧室电视", lastUsedAt = 5_000L)
        runBlocking {
            app.repository.saveRemote(olderTv)
            app.repository.saveRemote(newerTv)
        }
        launchPreferences.setOpenLastUsedRemoteOnLaunch(true)

        // Explicit widget remote target wins over last-used remote.
        ActivityScenario.launch<MainActivity>(widgetIntent("remote", olderTv.id)).use { scenario ->
            awaitPowerButton()
            compose.onNodeWithText(olderTv.name).assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitTag("home_remote_card_${newerTv.id}")
        }

        // Explicit widget Home destination stays on Home and never auto-opens last-used remote.
        ActivityScenario.launch<MainActivity>(widgetIntent("list")).use {
            awaitTag("home_remote_card_${newerTv.id}")
            compose.onNodeWithTag("home_top_bar").assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)
        }

        // Deep link URI targets olderTv instead of last-used newerTv.
        ActivityScenario.launch<MainActivity>(deepLinkIntent(olderTv.id)).use {
            awaitPowerButton()
            compose.onNodeWithText(olderTv.name).assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)
        }

        // Shortcut for a missing/deleted remote falls back to Home and is not hijacked by auto-open.
        ActivityScenario.launch<MainActivity>(RemoteShortcutManager.openRemoteIntent(app, "deleted_missing")).use {
            awaitTag("home_remote_card_${newerTv.id}")
            awaitText(app.getString(R.string.shortcut_unavailable))
            assertEquals(0, shadowIr.transmitCount)
        }
    }

    @Test
    fun deletedRestoredAndInvalidTargetsFallbackSafelyAndRecoverAfterRestore() {
        // Pure selection policy checks for empty, invalid, load error, multi-unused, and tie-break.
        assertNull(selectColdStartRemote(emptyList()))
        assertNull(selectColdStartRemote(listOf(sampleRemote(id = "  ", name = "空白", lastUsedAt = 9_999L))))
        assertNull(selectColdStartRemote(listOf(sampleRemote(id = "ok", name = "电视", lastUsedAt = 5_000L)), hasLoadError = true))
        assertNull(
            selectColdStartRemote(
                listOf(
                    sampleRemote(id = "a", name = "A", lastUsedAt = 0L),
                    sampleRemote(id = "b", name = "B", lastUsedAt = 0L)
                )
            )
        )
        assertEquals(
            "sole",
            selectColdStartRemote(listOf(sampleRemote(id = "sole", name = "唯一", lastUsedAt = 0L)))?.id
        )

        val tvA = sampleRemote(id = "tv_a", name = "客厅电视", lastUsedAt = 0L)
        val tvB = sampleRemote(id = "tv_b", name = "卧室电视", lastUsedAt = 8_000L)
        val tvC = sampleRemote(id = "tv_c", name = "书房电视", lastUsedAt = 0L)
        runBlocking {
            app.repository.saveRemote(tvA)
            app.repository.saveRemote(tvB)
            app.repository.saveRemote(tvC)
            // Move the only recently used remote to Trash.
            assertTrue(app.repository.deleteRemote(tvB.id))
        }
        launchPreferences.setOpenLastUsedRemoteOnLaunch(true)

        // Deleted target: remaining remotes have no recent usage, so cold start stays on Home.
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use {
            awaitTag("home_remote_card_${tvA.id}")
            compose.onNodeWithText(tvA.name).assertIsDisplayed()
            assertEquals(0, compose.onAllNodesWithText(tvB.name).fetchSemanticsNodes().size)
            assertEquals(0, shadowIr.transmitCount)
        }

        // Restoring tvB brings back its preserved lastUsedAt; next cold start opens tvB cleanly.
        runBlocking { app.repository.restoreDeleted(tvB.id) }
        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use {
            awaitPowerButton()
            compose.onNodeWithText(tvB.name).assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)
        }
    }

    @Test
    fun loadFailureStaysOnHomeErrorStateWithoutAutoOpen() {
        val broken = sampleRemote(id = "broken_remote", name = "损坏电视", lastUsedAt = 9_000L)
        runBlocking {
            app.repository.saveRemote(broken)
            val db = app.repository.openDatabaseForTest().openHelper.writableDatabase
            db.execSQL("UPDATE remotes SET panelLayoutJson = '{' WHERE id = 'broken_remote'")
            assertTrue(app.repository.loadAllRemotes().isEmpty())
        }
        assertNotNull(app.repository.loadError.value)
        launchPreferences.setOpenLastUsedRemoteOnLaunch(true)

        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use {
            awaitTag("home_load_error_state")
            compose.onNodeWithText(app.getString(R.string.home_load_failed_title)).assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)
            capture("cold_start_load_error_home")
        }
    }

    @Test
    fun activityRecreationPreservesDestinationAndNeverLoopsAfterBack() {
        val firstTv = sampleRemote(id = "first_tv", name = "客厅电视", lastUsedAt = 1_000L)
        val secondTv = sampleRemote(id = "second_tv", name = "卧室电视", lastUsedAt = 6_000L)
        runBlocking {
            app.repository.saveRemote(firstTv)
            app.repository.saveRemote(secondTv)
        }
        launchPreferences.setOpenLastUsedRemoteOnLaunch(true)

        ActivityScenario.launch<MainActivity>(normalLauncherIntent()).use { scenario ->
            awaitPowerButton()
            compose.onNodeWithText(secondTv.name).assertIsDisplayed()
            assertEquals(0, shadowIr.transmitCount)

            // Recreate while on the remote control screen: restores secondTv with zero IR emission.
            scenario.recreate()
            awaitPowerButton()
            compose.onNodeWithText(secondTv.name).assertIsDisplayed()
            assertEquals("Recreation on control screen must emit zero IR signals", 0, shadowIr.transmitCount)

            // Press Back to Home, then recreate again: must stay on Home and never loop back.
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            awaitTag("home_remote_card_${firstTv.id}")
            scenario.recreate()
            awaitTag("home_remote_card_${firstTv.id}")
            compose.onNodeWithTag("home_top_bar").assertIsDisplayed()
            assertEquals("Recreation on Home must emit zero IR signals", 0, shadowIr.transmitCount)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun asyncLoadAutoOpenWaitsForRepositoryAndYieldsToEarlyUserOrExternalNavigation() = runBlocking {
        val tempDir = Files.createTempDirectory("cold-start-async-").toFile()
        val isolatedContext = object : ContextWrapper(app) {
            override fun getFilesDir() = tempDir
        }
        val seedDispatcher = StandardTestDispatcher()
        val seedScope = CoroutineScope(SupervisorJob() + seedDispatcher)
        val seedRepo = RemoteRepository(isolatedContext, seedScope)
        try {
            // Seed a valid remote onto disk, then close and open a fresh repository on a paused dispatcher.
            val seedJob = async(start = CoroutineStart.UNDISPATCHED) { seedRepo.awaitLoaded() }
            withTimeout(5_000) {
                while (!seedJob.isCompleted) {
                    seedDispatcher.scheduler.advanceUntilIdle()
                    yield()
                    delay(5)
                }
            }
            seedJob.await()
            seedRepo.saveRemote(sampleRemote(id = "async_tv", name = "异步电视", lastUsedAt = 7_000L))
            seedRepo.close()
            seedScope.cancel()

            // Case 1: waits for repository load, then pushes RemoteControl underneath Home.
            val dispatcher1 = StandardTestDispatcher()
            val scope1 = CoroutineScope(SupervisorJob() + dispatcher1)
            val repo1 = RemoteRepository(isolatedContext, scope1)
            try {
                assertFalse(repo1.isLoaded.value)
                val stack1 = mutableListOf<NavKey>(AppScreen.RemoteList)
                val nav1 = AppNavigator(
                    stack1, repo1, ResultEventBus(), NavigationLeaveCoordinator()
                )
                val openJob1 = async(start = CoroutineStart.UNDISPATCHED) { nav1.openColdStartLastUsedRemote() }
                assertFalse(openJob1.isCompleted)
                withTimeout(5_000) {
                    while (!openJob1.isCompleted) {
                        dispatcher1.scheduler.advanceUntilIdle()
                        yield()
                        delay(5)
                    }
                }
                assertTrue(openJob1.await())
                assertEquals(listOf(AppScreen.RemoteList, AppScreen.RemoteControl("async_tv")), stack1)
            } finally {
                repo1.close()
                scope1.cancel()
            }

            // Case 2: user navigates to Settings before load completes -> auto-open yields.
            val dispatcher2 = StandardTestDispatcher()
            val scope2 = CoroutineScope(SupervisorJob() + dispatcher2)
            val repo2 = RemoteRepository(isolatedContext, scope2)
            try {
                val stack2 = mutableListOf<NavKey>(AppScreen.RemoteList)
                val nav2 = AppNavigator(
                    stack2, repo2, ResultEventBus(), NavigationLeaveCoordinator()
                )
                val openJob2 = async(start = CoroutineStart.UNDISPATCHED) { nav2.openColdStartLastUsedRemote() }
                nav2.pushScreen(AppScreen.Settings)
                withTimeout(5_000) {
                    while (!openJob2.isCompleted) {
                        dispatcher2.scheduler.advanceUntilIdle()
                        yield()
                        delay(5)
                    }
                }
                assertFalse(openJob2.await())
                assertEquals(listOf(AppScreen.RemoteList, AppScreen.Settings), stack2)
            } finally {
                repo2.close()
                scope2.cancel()
            }

            // Case 3: external intent arrives before load completes -> shouldProceed returns false and yields.
            val dispatcher3 = StandardTestDispatcher()
            val scope3 = CoroutineScope(SupervisorJob() + dispatcher3)
            val repo3 = RemoteRepository(isolatedContext, scope3)
            try {
                val stack3 = mutableListOf<NavKey>(AppScreen.RemoteList)
                val nav3 = AppNavigator(
                    stack3, repo3, ResultEventBus(), NavigationLeaveCoordinator()
                )
                var stillEligible = true
                val openJob3 = async(start = CoroutineStart.UNDISPATCHED) {
                    nav3.openColdStartLastUsedRemote(shouldProceed = { stillEligible })
                }
                stillEligible = false
                withTimeout(5_000) {
                    while (!openJob3.isCompleted) {
                        dispatcher3.scheduler.advanceUntilIdle()
                        yield()
                        delay(5)
                    }
                }
                assertFalse(openJob3.await())
                assertEquals(listOf(AppScreen.RemoteList), stack3)
            } finally {
                repo3.close()
                scope3.cancel()
            }
        } finally {
            seedRepo.close()
            seedScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun settingsSwitchRendersCleanlyInDarkNarrowLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        app.themePreferences.setColorMode(org.qinyan.rimoat.data.AppColorMode.DARK)
        assertEquals(2f, app.resources.configuration.fontScale, 0f)

        ActivityScenario.launch<MainActivity>(widgetIntent("list")).use {
            awaitTag("home_first_use_empty")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_settings)).performClick()
            awaitText(app.getString(R.string.settings_title))

            val switchTitle = app.getString(R.string.settings_open_last_remote_on_launch)
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(switchTitle))
            settle()

            val switchRow = compose.onNodeWithText(switchTitle)
            switchRow.assertIsDisplayed().assertIsOff()
            switchRow.performClick()
            settle()
            switchRow.assertIsOn()
            assertTrue(launchPreferences.openLastUsedRemoteOnLaunch.value)
            capture("cold_start_settings_dark_320_200")
        }
    }
}
