package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.PageViewModelFixture
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.PortablePreferenceStore
import org.qinyan.rimoat.data.PortablePreferences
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
class SettingsVolumeKeyMappingRoborazziTest {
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
    fun volumeKeyMappingSwitchTogglesPersistsAndSyncsWithSharedPreferences() {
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
            assertFalse(themePreferences.volumeKeyMapping.value)
            assertFalse(viewModel.settings.volumeKeyMapping.value)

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

            val title = app.getString(R.string.settings_volume_key_mapping)

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            composeRule.waitForIdle()

            val switchRow = composeRule.onNodeWithText(title)
            switchRow.assertIsDisplayed().assertIsOff()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_volume_key_mapping_off.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            switchRow.performClick()
            composeRule.waitForIdle()

            switchRow.assertIsOn()
            assertTrue(themePreferences.volumeKeyMapping.value)
            assertTrue(viewModel.settings.volumeKeyMapping.value)
            val stored = app.getSharedPreferences("rimoat_theme_prefs", Context.MODE_PRIVATE)
            assertTrue(stored.getBoolean("volume_key_mapping", false))
            assertEquals(true, PortablePreferenceStore.read(app).volumeKeyMapping)

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_volume_key_mapping_on.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // External SharedPreferences write (e.g., backup restore) propagates via preferenceListener.
            PortablePreferenceStore.write(app, PortablePreferences(volumeKeyMapping = false))
            composeRule.waitForIdle()

            switchRow.assertIsOff()
            assertFalse(themePreferences.volumeKeyMapping.value)
            assertFalse(viewModel.settings.volumeKeyMapping.value)
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-mdpi")
    fun volumeKeyMappingSwitchRendersCleanlyInDarkNarrowLargeFont() {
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
            assertFalse(themePreferences.volumeKeyMapping.value)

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

            val title = app.getString(R.string.settings_volume_key_mapping)

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            composeRule.waitForIdle()

            val switchRow = composeRule.onNodeWithText(title)
            switchRow.assertIsDisplayed().assertIsOff()

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_volume_key_mapping_dark_320_200_off.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            switchRow.performClick()
            composeRule.waitForIdle()

            switchRow.assertIsOn()
            assertTrue(themePreferences.volumeKeyMapping.value)

            screenshotDifferences.collectScreenshotDifference {
                composeRule.onRoot().captureRoboImage(
                    filePath = "src/test/screenshots/settings_volume_key_mapping_dark_320_200_on.webp",
                    roborazziOptions = screenshotOptions
                )
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }
}
