package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.HomeCardSubtitleMode
import org.qinyan.rimoat.data.PortablePreferenceStore
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi",
    application = Application::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class HomeCardSubtitleRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val screenshotDifferences = ErrorCollector()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    @Test
    fun settingsDropdownChangesModePersistsAndSyncsExternalWrites() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            assertEquals(HomeCardSubtitleMode.ROOM_AND_BRAND, themePreferences.homeCardSubtitleMode.value)
            assertEquals(HomeCardSubtitleMode.ROOM_AND_BRAND, viewModel.settings.homeCardSubtitleMode.value)

            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(
                        viewModel = viewModel.settings,
                        onBack = {},
                        backupViewModel = viewModel.backup
                    )
                }
            }
            composeRule.waitForIdle()

            val title = app.getString(R.string.settings_home_card_subtitle)
            val roomAndBrand = app.getString(R.string.home_card_subtitle_room_and_brand)
            val roomOnly = app.getString(R.string.home_card_subtitle_room_only)
            val brandOnly = app.getString(R.string.home_card_subtitle_brand_only)
            val none = app.getString(R.string.home_card_subtitle_none)

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            composeRule.waitForIdle()

            composeRule.onNodeWithText(title).assertIsDisplayed()
            composeRule.onNodeWithText(roomAndBrand).assertIsDisplayed()

            composeRule.onNodeWithText(title).performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText(roomOnly).assertIsDisplayed()
            composeRule.onNodeWithText(brandOnly).assertIsDisplayed()
            composeRule.onNodeWithText(none).assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_home_card_subtitle_menu.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            composeRule.onNodeWithText(roomOnly).performClick()
            composeRule.waitForIdle()

            assertEquals(HomeCardSubtitleMode.ROOM_ONLY, themePreferences.homeCardSubtitleMode.value)
            assertEquals(HomeCardSubtitleMode.ROOM_ONLY, viewModel.settings.homeCardSubtitleMode.value)
            val stored = app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)
            assertEquals(HomeCardSubtitleMode.ROOM_ONLY.name, stored.getString("home_card_subtitle_mode", null))
            assertEquals(HomeCardSubtitleMode.ROOM_ONLY, PortablePreferenceStore.read(app).homeCardSubtitleMode)
            composeRule.onNodeWithText(roomOnly).assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_home_card_subtitle_room_only.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // External SharedPreferences write (e.g., backup restore) propagates via preferenceListener.
            PortablePreferenceStore.write(
                app,
                PortablePreferences(homeCardSubtitleMode = HomeCardSubtitleMode.NONE)
            )
            composeRule.waitForIdle()

            assertEquals(HomeCardSubtitleMode.NONE, themePreferences.homeCardSubtitleMode.value)
            composeRule.onNodeWithText(none).assertIsDisplayed()
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun settingsDropdownRendersCleanlyInDarkNarrowLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            assertEquals(2f, app.resources.configuration.fontScale, 0f)
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    SettingsScreen(
                        viewModel = viewModel.settings,
                        onBack = {},
                        backupViewModel = viewModel.backup
                    )
                }
            }
            composeRule.waitForIdle()

            val title = app.getString(R.string.settings_home_card_subtitle)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            composeRule.waitForIdle()

            composeRule.onNodeWithText(title).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.home_card_subtitle_room_and_brand)).assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_home_card_subtitle_dark_320_200.webp",
                    roborazziOptions = screenshotOptions
                )
            }
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun homeGridCardsRespectAllSubtitleModesWhileSearchKeepsRoomAndBrand() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(
                RemoteProfile(
                    id = "ac_living",
                    name = "空调",
                    brand = "格力",
                    room = "客厅",
                    category = DeviceCategory.AC,
                    isFavorite = true
                )
            )
            repository.saveRemote(
                RemoteProfile(
                    id = "tv_bedroom",
                    name = "电视",
                    brand = "索尼",
                    room = "主卧",
                    category = DeviceCategory.TV
                )
            )
            repository.saveRemote(
                RemoteProfile(
                    id = "fan_study",
                    name = "落地扇",
                    brand = "",
                    room = "书房",
                    category = DeviceCategory.FAN
                )
            )
            repository.saveRemote(
                RemoteProfile(
                    id = "box_brand_only",
                    name = "投影仪",
                    brand = "小米",
                    room = "",
                    category = DeviceCategory.PROJECTOR
                )
            )
        }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteListScreen(
                        viewModel = viewModel.home,
                        backupViewModel = viewModel.homeBackup,
                        onRemoteClick = {},
                        onAddRemoteClick = {}
                    )
                }
            }
            composeRule.waitForIdle()

            // 1. Default: ROOM_AND_BRAND
            val acBoth = app.getString(R.string.screen_remote_room_brand, "客厅", "格力")
            val tvBoth = app.getString(R.string.screen_remote_room_brand, "主卧", "索尼")
            composeRule.onNodeWithContentDescription(acBoth).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(tvBoth).assertIsDisplayed()
            composeRule.onNodeWithContentDescription("书房").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("小米").assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/home_card_subtitle_room_and_brand.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // 2. ROOM_ONLY
            composeRule.runOnIdle { themePreferences.setHomeCardSubtitleMode(HomeCardSubtitleMode.ROOM_ONLY) }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription("客厅").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("主卧").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("书房").assertIsDisplayed()
            assertEquals(0, composeRule.onAllNodesWithText("格力").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("小米").fetchSemanticsNodes().size)
            composeRule.onNodeWithTag("home_remote_card_box_brand_only").assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/home_card_subtitle_room_only.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // 3. BRAND_ONLY
            composeRule.runOnIdle { themePreferences.setHomeCardSubtitleMode(HomeCardSubtitleMode.BRAND_ONLY) }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription("格力").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("索尼").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("小米").assertIsDisplayed()
            assertEquals(0, composeRule.onAllNodesWithText("客厅").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("书房").fetchSemanticsNodes().size)
            composeRule.onNodeWithTag("home_remote_card_fan_study").assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/home_card_subtitle_brand_only.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // 4. NONE
            composeRule.runOnIdle { themePreferences.setHomeCardSubtitleMode(HomeCardSubtitleMode.NONE) }
            composeRule.waitForIdle()
            assertEquals(0, composeRule.onAllNodesWithText("客厅").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("格力").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("书房").fetchSemanticsNodes().size)
            assertEquals(0, composeRule.onAllNodesWithText("小米").fetchSemanticsNodes().size)
            composeRule.onNodeWithTag("home_remote_card_ac_living").assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/home_card_subtitle_none.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // 5. Home search results keep both room and brand even when home cards are set to NONE.
            composeRule.onNodeWithText(app.getString(R.string.screen_search_short)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("home_search_results").assertIsDisplayed()
            composeRule.onNodeWithContentDescription(acBoth).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(tvBoth).assertIsDisplayed()
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }
}
