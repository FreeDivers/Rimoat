package org.qinyan.rimoat.ui.screens

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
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
import org.qinyan.rimoat.R
import org.qinyan.rimoat.data.BackupFileStore
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.components.SettingsAction
import org.qinyan.rimoat.ui.motion.LocalMotionActive
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.viewmodel.LauncherShortcutsViewModel
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi",
    application = Application::class
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class SettingsTransitionVisualRoborazziTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val screenshotDifferences = ErrorCollector()

    private val app get() = RuntimeEnvironment.getApplication()
    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    private fun capture(name: String) {
        composeRule.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            composeRule.onRoot().captureRoboImage(
                filePath = "src/test/screenshots/$name.webp",
                roborazziOptions = screenshotOptions
            )
        }
    }

    private fun rootBitmap(): Bitmap {
        composeRule.waitForIdle()
        return composeRule.onRoot().captureToImage().asAndroidBitmap()
    }

    private fun samePixels(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val pixelsA = IntArray(a.width * a.height)
        val pixelsB = IntArray(b.width * b.height)
        a.getPixels(pixelsA, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pixelsB, 0, b.width, 0, 0, b.width, b.height)
        return pixelsA.contentEquals(pixelsB)
    }

    @Test
    fun settingsScreen_preservesActiveAppearanceDuringEnterAndExitTransitions() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app)
        val fixture = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences,
            backupFiles = BackupFileStore(app)
        )
        val active = mutableStateOf(false)
        var roomsClicks = 0

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalMotionActive provides active.value) {
                        SettingsScreen(
                            viewModel = fixture.settings,
                            onBack = {},
                            onRoomsClick = { roomsClicks++ },
                            backupViewModel = fixture.backup
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val pureBlackLabel = app.getString(R.string.settings_switch_pure_black)
            val volumeKeyLabel = app.getString(R.string.settings_volume_key_mapping)
            val roomsLabel = app.getString(R.string.settings_rooms)

            // Entering transition (LocalMotionActive = false): controls reject clicks but stay full ink.
            composeRule.onNodeWithText(pureBlackLabel).assertIsNotEnabled().performTouchInput { click() }
            composeRule.onNodeWithText(volumeKeyLabel).assertIsNotEnabled().performTouchInput { click() }
            assertFalse(themePreferences.pureBlackBackground.value)
            assertFalse(themePreferences.volumeKeyMapping.value)
            val enteringTopBitmap = rootBitmap()
            capture("settings_transition_entering")

            // Settled active state: pixels must be identical to the entering state (no gray flash).
            composeRule.runOnIdle { active.value = true }
            val activeTopBitmap = rootBitmap()
            capture("settings_transition_active")
            assertTrue(
                "Settings entering transition must not gray out options compared to settled active state",
                samePixels(enteringTopBitmap, activeTopBitmap)
            )

            // Scroll to reveal Rooms / Trash actions and verify active -> exiting transition.
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(roomsLabel))
            composeRule.waitForIdle()
            composeRule.onNodeWithText(roomsLabel).assertIsEnabled()
            val activeScrolledBitmap = rootBitmap()

            composeRule.runOnIdle { active.value = false }
            composeRule.onNodeWithText(roomsLabel).assertIsNotEnabled().performTouchInput { click() }
            assertEquals(0, roomsClicks)
            val exitingScrolledBitmap = rootBitmap()
            capture("settings_transition_exiting")
            assertTrue(
                "Settings exiting transition must not gray out options compared to settled active state",
                samePixels(activeScrolledBitmap, exitingScrolledBitmap)
            )

            // Verify clicking works normally once active again.
            composeRule.runOnIdle { active.value = true }
            composeRule.onNodeWithText(roomsLabel).assertIsEnabled().performClick()
            composeRule.waitForIdle()
            assertEquals(1, roomsClicks)
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun launcherShortcutsScreen_preservesSelectedModeAndEnabledRowsDuringTransition() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        runBlocking {
            repository.awaitLoaded()
            listOf(
                RemoteProfile(id = "r_ac", name = "客厅空调", category = DeviceCategory.AC, room = "客厅", isFavorite = true),
                RemoteProfile(id = "r_tv", name = "客厅电视", category = DeviceCategory.TV, room = "客厅"),
                RemoteProfile(id = "r_fan", name = "卧室风扇", category = DeviceCategory.FAN, room = "卧室")
            ).forEach { repository.saveRemote(it) }
        }
        val themePreferences = ThemePreferences(app)
        themePreferences.enableManualShortcuts(setOf("r_ac", "r_tv"))
        val viewModel = LauncherShortcutsViewModel(repository, themePreferences, maxShortcutCount = 2)
        val active = mutableStateOf(false)

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    CompositionLocalProvider(LocalMotionActive provides active.value) {
                        LauncherShortcutsScreen(viewModel = viewModel, onBack = {})
                    }
                }
            }
            composeRule.waitForIdle()

            val autoTitle = app.getString(R.string.settings_launcher_shortcuts_mode_auto)
            val manualTitle = app.getString(R.string.settings_launcher_shortcuts_mode_manual)

            // Transition inactive: mode and checkbox rows reject clicks, while keeping active/selected styling.
            composeRule.onNodeWithText(manualTitle).assertIsSelected().assertIsNotEnabled()
            composeRule.onNodeWithText(autoTitle).assertIsNotEnabled().performTouchInput { click() }
            composeRule.onNodeWithText("客厅空调").assertIsNotEnabled().performTouchInput { click() }
            composeRule.onNodeWithText("卧室风扇").assertIsNotEnabled()
            assertEquals(setOf("r_ac", "r_tv"), themePreferences.manualShortcutIds.value)
            val inactiveBitmap = rootBitmap()
            capture("launcher_shortcuts_transition_inactive")

            composeRule.runOnIdle { active.value = true }
            composeRule.onNodeWithText(manualTitle).assertIsSelected().assertIsEnabled()
            composeRule.onNodeWithText("客厅空调").assertIsEnabled()
            composeRule.onNodeWithText("卧室风扇").assertIsNotEnabled()
            val activeBitmap = rootBitmap()
            capture("launcher_shortcuts_transition_active")
            assertTrue(
                "LauncherShortcuts transition must preserve selected highlight and enabled row colors",
                samePixels(inactiveBitmap, activeBitmap)
            )
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun openSourceLicensesScreen_preservesBackButtonAndRowsDuringTransition() {
        AppStrings.initialize(app)
        val active = mutableStateOf(true)
        var backClicks = 0
        var selectedLibrary: String? = null

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                CompositionLocalProvider(LocalMotionActive provides active.value) {
                    OpenSourceLicensesScreen(
                        onBack = { backClicks++ },
                        onLibraryClick = { selectedLibrary = it }
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
        }
        val backDesc = app.getString(R.string.common_back)
        composeRule.onNodeWithContentDescription(backDesc).assertIsEnabled()
        composeRule.onNodeWithText("Activity").assertIsDisplayed().assertIsEnabled()
        val activeBitmap = rootBitmap()
        capture("licenses_transition_active")

        composeRule.runOnIdle { active.value = false }
        // Inner MotionContent clears merged semantics when inactive; inspect the unmerged nodes directly.
        composeRule.onNodeWithContentDescription(backDesc, useUnmergedTree = true)
            .assertIsNotEnabled()
            .performTouchInput { click() }
        composeRule.onNode(hasClickAction() and hasAnyDescendant(hasText("Activity")), useUnmergedTree = true)
            .assertIsNotEnabled()
            .performTouchInput { click() }
        assertEquals(0, backClicks)
        assertEquals(null, selectedLibrary)
        val inactiveBitmap = rootBitmap()
        capture("licenses_transition_inactive")
        assertTrue(
            "OpenSourceLicenses transition must preserve back button and library row colors",
            samePixels(activeBitmap, inactiveBitmap)
        )
    }

    @Test
    fun settingsAction_genuinelyDisabledRemainsDimmedWhileTransitionInactiveStaysFullInk() {
        AppStrings.initialize(app)
        val active = mutableStateOf(true)
        var enabledClicks = 0
        var disabledClicks = 0

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    CompositionLocalProvider(LocalMotionActive provides active.value) {
                        Surface(color = ExpressiveSurface.canvas) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                SettingsAction("可用操作", Icons.Rounded.Info, enabled = true, index = 0, count = 2) {
                                    enabledClicks++
                                }
                                SettingsAction("忙碌禁用", Icons.Rounded.Info, enabled = false, index = 1, count = 2) {
                                    disabledClicks++
                                }
                            }
                        }
                    }
                }
            }
        }

        val enabledRow = composeRule.onNodeWithText("可用操作")
        val disabledRow = composeRule.onNodeWithText("忙碌禁用")
        enabledRow.assertIsEnabled()
        disabledRow.assertIsNotEnabled()
        val enabledActivePixels = enabledRow.captureToImage().asAndroidBitmap()
        val disabledActivePixels = disabledRow.captureToImage().asAndroidBitmap()
        assertFalse(
            "Logically disabled SettingsAction must visually dim compared to enabled row",
            samePixels(enabledActivePixels, disabledActivePixels)
        )
        val activeWhole = rootBitmap()
        capture("settings_action_enabled_vs_disabled_active")

        composeRule.runOnIdle { active.value = false }
        enabledRow.assertIsNotEnabled().performTouchInput { click() }
        disabledRow.assertIsNotEnabled().performTouchInput { click() }
        assertEquals(0, enabledClicks)
        assertEquals(0, disabledClicks)
        val inactiveWhole = rootBitmap()
        capture("settings_action_enabled_vs_disabled_inactive")
        assertTrue(
            "Transition-inactive state must preserve both enabled full ink and logically disabled dimming",
            samePixels(activeWhole, inactiveWhole)
        )
    }
}
