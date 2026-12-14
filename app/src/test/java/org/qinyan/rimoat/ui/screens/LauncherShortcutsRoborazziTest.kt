package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import android.content.pm.ShortcutManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.EXTRA_SHORTCUT_ICON_KEY
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.RemoteShortcutManager
import org.qinyan.rimoat.data.ShortcutSelectionMode
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.renderShortcutIconBitmap
import org.qinyan.rimoat.data.shortcutIconKey
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.LauncherShortcutsViewModel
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
class LauncherShortcutsRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val screenshotDifferences = ErrorCollector()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    private fun sampleRemotes(): List<RemoteProfile> = listOf(
        RemoteProfile(
            id = "r_ac",
            name = "客厅空调",
            category = DeviceCategory.AC,
            room = "客厅",
            isFavorite = true,
            lastUsedAt = 100L,
            updatedAt = 100L
        ),
        RemoteProfile(
            id = "r_tv",
            name = "客厅电视",
            category = DeviceCategory.TV,
            room = "客厅",
            isFavorite = false,
            lastUsedAt = 500L,
            updatedAt = 500L
        ),
        RemoteProfile(
            id = "r_fan",
            name = "卧室风扇",
            category = DeviceCategory.FAN,
            room = "卧室",
            isFavorite = false,
            lastUsedAt = 300L,
            updatedAt = 300L
        ),
        RemoteProfile(
            id = "r_box",
            name = "书房音响",
            category = DeviceCategory.AUDIO,
            room = "书房",
            isFavorite = false,
            lastUsedAt = 200L,
            updatedAt = 200L
        ),
        RemoteProfile(
            id = "r_proj",
            name = "投影仪",
            category = DeviceCategory.PROJECTOR,
            room = "",
            isFavorite = false,
            lastUsedAt = 50L,
            updatedAt = 50L
        )
    )

    @Test
    fun settingsEntry_displaysCurrentModeAndNavigatesOnClick() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            sampleRemotes().forEach { repository.saveRemote(it) }
        }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val fixture = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )
        var openedShortcuts = false

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SettingsScreen(
                        viewModel = fixture.settings,
                        onBack = {},
                        onLauncherShortcutsClick = { openedShortcuts = true },
                        backupViewModel = fixture.backup
                    )
                }
            }
            composeRule.waitForIdle()

            val entryTitle = app.getString(R.string.settings_launcher_shortcuts)
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(entryTitle))
            composeRule.waitForIdle()

            composeRule.onNodeWithText(entryTitle).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.settings_launcher_shortcuts_mode_auto)).assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/launcher_shortcuts_settings_entry.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            composeRule.onNodeWithText(entryTitle).performClick()
            composeRule.waitForIdle()
            assertTrue(openedShortcuts)
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun autoMode_switchesToManualPrefillsEnforcesLimitAndRemembersSelection() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            sampleRemotes().forEach { repository.saveRemote(it) }
        }
        val themePreferences = ThemePreferences(app)
        val viewModel = LauncherShortcutsViewModel(repository, themePreferences, maxShortcutCount = 3)

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    LauncherShortcutsScreen(viewModel = viewModel, onBack = {})
                }
            }
            composeRule.waitForIdle()

            val autoTitle = app.getString(R.string.settings_launcher_shortcuts_mode_auto)
            val manualTitle = app.getString(R.string.settings_launcher_shortcuts_mode_manual)

            composeRule.onNodeWithText(autoTitle).assertIsSelected()
            composeRule.onNodeWithText("客厅空调").assertIsDisplayed()
            composeRule.onNodeWithText("客厅电视").assertIsDisplayed()
            composeRule.onNodeWithText("卧室风扇").assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/launcher_shortcuts_auto.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // First switch to Manual auto-prefills the current 3 auto-selected remotes.
            composeRule.onNodeWithText(manualTitle).performClick()
            composeRule.waitForIdle()

            assertEquals(ShortcutSelectionMode.MANUAL, themePreferences.shortcutMode.value)
            assertEquals(setOf("r_ac", "r_tv", "r_fan"), themePreferences.manualShortcutIds.value)
            composeRule.onNodeWithText(manualTitle).assertIsSelected()
            composeRule.onNodeWithText(app.getString(R.string.settings_launcher_shortcuts_count_ratio, 3, 3))
                .assertIsDisplayed()
            composeRule.onNodeWithText("客厅空调").assertIsOn().assertIsEnabled()
            composeRule.onNodeWithText("客厅电视").assertIsOn().assertIsEnabled()
            composeRule.onNodeWithText("卧室风扇").assertIsOn().assertIsEnabled()

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("投影仪"))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("书房音响").assertIsOff().assertIsNotEnabled()
            composeRule.onNodeWithText("投影仪").assertIsOff().assertIsNotEnabled()

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(autoTitle))
            composeRule.waitForIdle()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/launcher_shortcuts_manual_limit.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // Uncheck one item -> remaining items become enabled and selectable.
            composeRule.onNodeWithText("卧室风扇").performClick()
            composeRule.waitForIdle()
            assertEquals(setOf("r_ac", "r_tv"), themePreferences.manualShortcutIds.value)
            composeRule.onNodeWithText(app.getString(R.string.settings_launcher_shortcuts_count_ratio, 2, 3))
                .assertIsDisplayed()

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("书房音响"))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("书房音响").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            assertEquals(setOf("r_ac", "r_tv", "r_box"), themePreferences.manualShortcutIds.value)

            val stored = app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)
            assertEquals("MANUAL", stored.getString("launcher_shortcut_mode", null))
            assertEquals(setOf("r_ac", "r_tv", "r_box"), stored.getStringSet("launcher_shortcut_manual_ids", null))

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/launcher_shortcuts_manual_updated.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // Unchecking all is allowed and remembered across Auto -> Manual switches.
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("客厅空调"))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("客厅空调").performClick()
            composeRule.onNodeWithText("客厅电视").performClick()
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("书房音响"))
            composeRule.waitForIdle()
            composeRule.onNodeWithText("书房音响").performClick()
            composeRule.waitForIdle()
            assertTrue(themePreferences.manualShortcutIds.value.isEmpty())

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(autoTitle))
            composeRule.waitForIdle()
            composeRule.onNodeWithText(autoTitle).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(manualTitle).performClick()
            composeRule.waitForIdle()
            assertTrue(themePreferences.manualShortcutIds.value.isEmpty())
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun manualMode_rendersCleanlyInDarkNarrowLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            sampleRemotes().take(3).forEach { repository.saveRemote(it) }
        }
        val themePreferences = ThemePreferences(app)
        themePreferences.enableManualShortcuts(setOf("r_ac", "r_tv"))
        val viewModel = LauncherShortcutsViewModel(repository, themePreferences, maxShortcutCount = 4)

        try {
            assertEquals(2f, app.resources.configuration.fontScale, 0f)
            composeRule.setContent {
                IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                    LauncherShortcutsScreen(viewModel = viewModel, onBack = {})
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText(app.getString(R.string.settings_launcher_shortcuts_mode_manual))
                .assertIsSelected()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/launcher_shortcuts_dark_320_200.webp",
                    roborazziOptions = screenshotOptions
                )
            }
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun emptyRemotes_rendersEmptyState() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val themePreferences = ThemePreferences(app)
        val viewModel = LauncherShortcutsViewModel(repository, themePreferences, maxShortcutCount = 4)

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    LauncherShortcutsScreen(viewModel = viewModel, onBack = {})
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText(app.getString(R.string.settings_launcher_shortcuts_empty))
                .assertIsDisplayed()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/launcher_shortcuts_empty.webp",
                    roborazziOptions = screenshotOptions
                )
            }
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun shortcutIcons_renderAllApplianceTypesAndCustomRemoteAndUpdateOnTypeChange() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val bgColor = ContextCompat.getColor(app, org.qinyan.rimoat.R.color.ic_launcher_bg)

        val entries = listOf(
            "TV" to ApplianceType.TV,
            "AC" to ApplianceType.AC,
            "Fan" to ApplianceType.FAN,
            "Projector" to ApplianceType.PROJECTOR,
            "STB" to ApplianceType.SET_TOP_BOX,
            "DVD" to ApplianceType.DVD,
            "Audio" to ApplianceType.AUDIO,
            "IPTV" to ApplianceType.IPTV,
            "Box" to ApplianceType.STREAMING_BOX,
            "Light" to ApplianceType.LIGHT,
            "Camera" to ApplianceType.CAMERA,
            "Custom" to ApplianceType.CUSTOM
        )

        val rendered = entries.map { (label, type) ->
            val profile = RemoteProfile(id = label, name = label, category = type.category, applianceType = type)
            val key = shortcutIconKey(profile)
            val bitmap = renderShortcutIconBitmap(app, key)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            assertTrue("Expected foreground pixels for $label ($key)", pixels.any { it != bgColor })
            // Adaptive icon launchers display the central 72/108 region inside a circular mask.
            val inset = bitmap.width / 6
            val cropped = android.graphics.Bitmap.createBitmap(
                bitmap,
                inset,
                inset,
                bitmap.width - inset * 2,
                bitmap.height - inset * 2
            )
            label to cropped
        }

        // Verify ShortcutManager sync publishes icon key extras and updates when appliance type changes.
        val manager = RemoteShortcutManager(app)
        val platform = app.getSystemService(ShortcutManager::class.java)!!
        val tvRemote = RemoteProfile(id = "r1", name = "Living Room", category = DeviceCategory.TV, applianceType = ApplianceType.TV)
        val customRemote = RemoteProfile(id = "r2", name = "My Remote", category = DeviceCategory.CUSTOM, applianceType = ApplianceType.CUSTOM)
        assertTrue(manager.sync(listOf(tvRemote, customRemote)).isSuccess)
        assertEquals("v1:tv", platform.dynamicShortcuts.first { it.id == "remote:r1" }.extras?.getString(EXTRA_SHORTCUT_ICON_KEY))
        assertEquals("v1:custom", platform.dynamicShortcuts.first { it.id == "remote:r2" }.extras?.getString(EXTRA_SHORTCUT_ICON_KEY))

        val changedToAc = tvRemote.copy(category = DeviceCategory.AC, applianceType = ApplianceType.AC)
        assertTrue(manager.sync(listOf(changedToAc, customRemote)).isSuccess)
        assertEquals("v1:air", platform.dynamicShortcuts.first { it.id == "remote:r1" }.extras?.getString(EXTRA_SHORTCUT_ICON_KEY))

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    rendered.chunked(4).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            row.forEach { (label, bmp) ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .clip(CircleShape)
                                    ) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = label,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(56.dp)
                                        )
                                    }
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage(
                filePath = "src/test/screenshots/launcher_shortcut_icons_grid.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }
}
