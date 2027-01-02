package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.lifecycle.ViewModelStore
import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ScreenRotationCondition
import org.qinyan.rimoat.data.ScreenRotationDirection
import org.qinyan.rimoat.data.ScreenRotationScope
import org.qinyan.rimoat.data.ThemePreferences
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.ui.components.ScreenRotationHost
import org.qinyan.rimoat.ui.components.ScreenRotationIconButton
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardScreen
import org.qinyan.rimoat.ui.learning.CustomRemoteWizardViewModel
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteStep
import org.qinyan.rimoat.ui.viewmodel.AddRemoteViewModel
import org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel
import org.qinyan.rimoat.PageViewModelFixture
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w411dp-h891dp-mdpi"
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ScreenRotationRoborazziTest {
    @get:Rule val screenshotErrors = org.junit.rules.ErrorCollector()

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val screenshotOptions = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(
            imageIoFormat = LosslessWebPImageIoFormat()
        )
    )

    private fun captureToolbar(name: String, popup: Boolean = false) {
        screenshotErrors.checkSucceeds {
            (if (popup) composeRule.onNode(isPopup()) else composeRule.onRoot()).captureRoboImage(
                "src/test/screenshots/$name.webp", roborazziOptions = screenshotOptions)
        }
    }

    @Test fun remoteToolbarPortraitLight() = exerciseToolbar("portrait_light")
    @Test fun remoteToolbarPortraitDark() = exerciseToolbar("portrait_dark", dark = true)
    @Test fun remoteToolbarPortraitAmoled() = exerciseToolbar("portrait_amoled", dark = true, black = true)
    @Test fun remoteToolbarPortraitDynamic() = exerciseToolbar("portrait_dynamic", dynamic = true)

    @Test
    @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-mdpi")
    fun remoteToolbarLandscape() = exerciseToolbar("landscape")

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
    fun remoteToolbarNarrowLargeText() = exerciseToolbar("narrow_large", fontScale = 2f)

    private fun exerciseToolbar(name: String, dark: Boolean = false, black: Boolean = false,
        dynamic: Boolean = false, fontScale: Float = 1f) {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        RuntimeEnvironment.setFontScale(fontScale)
        val store = ViewModelStore()
        val profile = RemoteProfile("toolbar", "客厅遥控器", room = "客厅", category = DeviceCategory.CUSTOM,
            buttons = listOf(RemoteButton("power", "电源", iconName = "power", rawPattern = listOf(9000, 4500, 560))))
        val vm = RemoteControlViewModel(profile.id, initialProfile = profile).also { store.put("toolbar", it) }
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = dark, dynamicColor = dynamic, pureBlackBackground = black) {
                    RemoteControlScreen(vm, onBack = {})
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_enter_learning)).assertIsOff()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(R.string.control_toggle_off)))
            captureToolbar("remote_toolbar_${name}_normal")
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.control_edit_panel)).assertIsEnabled()
            val rotation = app.getString(R.string.control_rotation_state, app.getString(R.string.control_auto))
            composeRule.onNodeWithText(rotation).assertIsDisplayed()
            captureToolbar("remote_toolbar_${name}_menu", popup = true)
            composeRule.onNodeWithText(rotation).performClick()
            composeRule.waitForIdle()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT, composeRule.activity.requestedOrientation)
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_enter_learning)).performClick()
            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_leave_learning)).assertIsOn()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, app.getString(R.string.control_toggle_on)))
            composeRule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).assertExists()
            composeRule.onNodeWithText(app.getString(R.string.screen_exit)).assertIsDisplayed()
            captureToolbar("remote_toolbar_${name}_learning")
            composeRule.onNodeWithText(app.getString(R.string.screen_exit)).performClick()
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_enter_learning)).assertIsOff()
            assertFalse(vm.isLearningMode.value)
        } finally { store.clear(); RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun configurationTeardownKeepsAppliedOrientation() {
        val app = RuntimeEnvironment.getApplication()
        val preferences = ThemePreferences(app).apply {
            setAutoRotateScreen(true); setSuppressRotationPrompt(true)
            setRotationCondition(ScreenRotationCondition.ALWAYS)
            setRotationDirection(ScreenRotationDirection.LANDSCAPE)
        }
        var visible by mutableStateOf(true)
        composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        composeRule.setContent {
            IrRemoteTheme(dynamicColor = false) {
                if (visible) ScreenRotationHost(preferences, true, "remote", false) { ScreenRotationIconButton() }
            }
        }
        composeRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, composeRule.activity.requestedOrientation)
        try {
            composeRule.runOnIdle {
                org.robolectric.util.ReflectionHelpers.setField(composeRule.activity, "mChangingConfigurations", true)
                assertTrue(composeRule.activity.isChangingConfigurations)
                visible = false
            }
            composeRule.waitForIdle()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, composeRule.activity.requestedOrientation)
        } finally {
            org.robolectric.util.ReflectionHelpers.setField(composeRule.activity, "mChangingConfigurations", false)
        }
    }

    @Test fun removingRotationHostRestoresOrientationAndDisabledToggleDoesNothing() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val preferences = ThemePreferences(app).apply {
            setAutoRotateScreen(false); setSuppressRotationPrompt(true)
            setRotationDirection(ScreenRotationDirection.LANDSCAPE)
        }
        var visible by mutableStateOf(true)
        var enabled by mutableStateOf(false)
        composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        composeRule.setContent {
            IrRemoteTheme(dynamicColor = false) {
                if (visible) ScreenRotationHost(preferences, true, "remote", false) {
                    ScreenRotationIconButton(enabled = enabled)
                }
            }
        }
        val toggle = composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rotate_screen))
        toggle.assertIsOff().assertIsNotEnabled().performTouchInput { click() }
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR, composeRule.activity.requestedOrientation)
        composeRule.runOnIdle { enabled = true }
        toggle.assertIsEnabled().performClick()
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_restore_orientation)).assertIsOn()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, composeRule.activity.requestedOrientation)
        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR, composeRule.activity.requestedOrientation)
    }

    @Test
    fun externalIrPromptAndTopBarRotationWorkAcrossRemoteLearningAndMatchingScreens() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitterManager = IrTransmitterManager(app, scope)
        val learnerManager = IrLearnerManager(app, scope)
        val themePreferences = ThemePreferences(app).apply {
            setAutoRotateScreen(false)
            setSuppressRotationPrompt(false)
            setRotationDirection(ScreenRotationDirection.REVERSE_PORTRAIT)
            setRotationCondition(ScreenRotationCondition.EXTERNAL_ONLY)
            setRotationScope(ScreenRotationScope.REMOTE_AND_MATCHING)
        }

        // Simulate external audio IR transmitter plugged in and active
        transmitterManager.setForceMockMode(false)
        val audioManager = app.getSystemService(android.media.AudioManager::class.java)
        val headset = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder()
            .setType(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES).build()
        org.robolectric.Shadows.shadowOf(requireNotNull(audioManager)).setOutputDevices(listOf(headset))
        runBlocking {
            transmitterManager.refreshHardware()
            check(transmitterManager.confirmAudioAccessory(requireNotNull(transmitterManager.audioTransmitter.output.value.connection)))
        }

        val sampleRemote = RemoteProfile(
            id = "rotation_tv",
            name = "客厅电视",
            category = DeviceCategory.TV,
            buttons = listOf(
                RemoteButton("power", "电源", iconName = "power", rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("vol_up", "音量+", iconName = "volume_up", rawPattern = listOf(9000, 4500, 560))
            )
        )
        runBlocking {
            repository.awaitLoaded()
            repository.saveRemote(sampleRemote)
        }

        val remoteVm = RemoteControlViewModel(
            remoteId = sampleRemote.id,
            initialProfile = sampleRemote,
            repository = repository,
            transmitterManager = transmitterManager,
            learnerManager = learnerManager
        )
        val wizardVm = CustomRemoteWizardViewModel(
            repository = repository,
            transmitterManager = transmitterManager,
            learnerManager = learnerManager,
            initialCategory = DeviceCategory.TV
        )
        val fakeCatalog = object : IrCatalog {
            val cat = IrCategory(1, "电视", "TV", "tv")
            val brand = IrBrand(1, "测试品牌", "TestBrand", "cs", 1)
            val model = IrRemoteModel("R_tv_1", 1, "电视", 1, "测试品牌", "TestBrand", 1, "方案1", 1)
            override suspend fun getCategories() = listOf(cat)
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) = listOf(brand)
            override suspend fun getRemotesForBrand(categoryId: Int, brandIdx: Int) = listOf(model)
            override suspend fun getTestKeysForRemote(remoteId: String) = null to null
            override suspend fun buildRemoteProfile(model: IrRemoteModel, customName: String?) = sampleRemote
            override suspend fun testSignalsFor(model: IrRemoteModel, button: RemoteButton) =
                listOf(IrSignal.Raw(38000, intArrayOf(9000, 4500, 560)))
        }
        val addVm = AddRemoteViewModel(
            irDbRepository = fakeCatalog,
            remoteRepository = repository,
            transmitterManager = transmitterManager
        )

        var currentPage by mutableStateOf("remote")

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    val isTarget = when (currentPage) {
                        "remote", "learning", "matching" -> true
                        else -> false
                    }
                    ScreenRotationHost(
                        themePreferences = themePreferences,
                        isTargetRotationScreen = isTarget,
                        targetScreenKey = currentPage,
                        isExternalIrConnected = true
                    ) {
                        when (currentPage) {
                            "remote" -> RemoteControlScreen(viewModel = remoteVm, onBack = {})
                            "learning" -> CustomRemoteWizardScreen(
                                viewModel = wizardVm,
                                onBack = {},
                                onRemoteCreated = {}
                            )
                            "matching" -> AddRemoteScreen(
                                viewModel = addVm,
                                onBack = {},
                                onRemoteCreated = {}
                            )
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            // 1. Entering RemoteControlScreen with external IR connected shows the prompt dialog
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertIsDisplayed()
            composeRule.onNodeWithText(
                app.getString(R.string.rotation_prompt_message, app.getString(R.string.rotation_direction_reverse_portrait))
            ).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_remember)).assertIsDisplayed()
            screenshotErrors.checkSucceeds {
                composeRule.onNode(isDialog()).captureRoboImage(
                    filePath = "src/test/screenshots/rotation_prompt_dialog.webp",
                    roborazziOptions = screenshotOptions
                )
            }

            // Confirm rotation, then restore the original orientation through the overflow menu.
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_confirm)).performClick()
            composeRule.waitForIdle()

            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
                composeRule.activity.requestedOrientation
            )
            captureToolbar("remote_rotation_active")
            composeRule.onNodeWithContentDescription(app.getString(R.string.control_more_options)).performClick()
            val reverseLabel = app.getString(R.string.control_rotation_state, app.getString(R.string.rotation_direction_reverse_portrait))
            composeRule.onNodeWithText(reverseLabel).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, composeRule.activity.requestedOrientation)

            // 2. Navigate to Learning Wizard screen -> prompt appears again because "Don't ask again" was not checked
            currentPage = "home"
            composeRule.waitForIdle()
            currentPage = "learning"
            composeRule.waitForIdle()

            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertIsDisplayed()
            // Check "Remember my choice" and dismiss
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_remember)).performClick()
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_cancel)).performClick()
            composeRule.waitForIdle()

            assertTrue(themePreferences.suppressRotationPrompt.value)
            assertFalse(themePreferences.autoRotateScreen.value)
            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rotate_screen)).assertDoesNotExist()

            // 3. Navigate to Code Matching Wizard screen -> prompt is suppressed, top bar rotate button is present
            composeRule.runOnIdle { addVm.selectCategory(fakeCatalog.cat) }
            composeRule.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                addVm.uiState.value.brands.isNotEmpty()
            }
            composeRule.runOnIdle { addVm.selectBrand(fakeCatalog.brand) }
            composeRule.waitUntil(5_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                addVm.uiState.value.step == AddRemoteStep.WIZARD
            }
            currentPage = "matching"
            composeRule.waitForIdle()

            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertDoesNotExist()
            composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rotate_screen))
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
                composeRule.activity.requestedOrientation
            )
        } finally {
            transmitterManager.release()
            learnerManager.unregisterReceiver()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun settingsScreenConfiguresRotationDirectionAutoRotateConditionAndScope() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = RemoteRepository(app, scope)
        val transmitterManager = IrTransmitterManager(app, scope)
        val themePreferences = ThemePreferences(app).apply {
            setRotationDirection(ScreenRotationDirection.REVERSE_PORTRAIT)
            setAutoRotateScreen(false)
            setRotationCondition(ScreenRotationCondition.EXTERNAL_ONLY)
            setRotationScope(ScreenRotationScope.REMOTE_AND_MATCHING)
        }
        val viewModel = PageViewModelFixture(
            repository = repository,
            transmitterManager = transmitterManager,
            themePreferences = themePreferences
        )

        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ScreenRotationHost(
                        themePreferences = themePreferences,
                        isTargetRotationScreen = false,
                        targetScreenKey = "settings",
                        isExternalIrConnected = false
                    ) {
                        SettingsScreen(viewModel = viewModel.settings, onBack = {}, backupViewModel = viewModel.backup)
                    }
                }
            }
            composeRule.waitForIdle()

            val rotationHeader = app.getString(R.string.settings_group_rotation)
            val autoRotateTitle = app.getString(R.string.settings_auto_rotate_screen)
            val externalPromptTitle = app.getString(R.string.settings_rotation_external_prompt)
            val conditionTitle = app.getString(R.string.settings_rotation_condition)
            val scopeTitle = app.getString(R.string.settings_rotation_scope)

            // Collapsed by default with Off summary.
            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(rotationHeader))
            composeRule.waitForIdle()
            composeRule.onNodeWithText(rotationHeader).assertIsDisplayed()
            composeRule.onNode(
                hasText(rotationHeader) and hasText(app.getString(R.string.control_toggle_off))
            ).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.settings_rotation_direction)).assertDoesNotExist()
            composeRule.onNodeWithText(autoRotateTitle).assertDoesNotExist()

            composeRule.onNodeWithText(rotationHeader).performClick()
            composeRule.waitForIdle()

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(externalPromptTitle))
            composeRule.waitForIdle()

            composeRule.onNodeWithText(rotationHeader).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.settings_rotation_direction)).assertIsDisplayed()
            composeRule.onNodeWithText(autoRotateTitle).assertIsDisplayed()
            composeRule.onNodeWithText(externalPromptTitle).assertIsDisplayed()
            composeRule.onNodeWithText(conditionTitle).assertDoesNotExist()
            composeRule.onNodeWithText(scopeTitle).assertDoesNotExist()

            // Toggle external IR prompt switch off and back on when auto-rotate is off
            composeRule.onNodeWithText(externalPromptTitle).performClick()
            composeRule.waitForIdle()
            assertTrue(themePreferences.suppressRotationPrompt.value)
            composeRule.onNodeWithText(externalPromptTitle).performClick()
            composeRule.waitForIdle()
            assertFalse(themePreferences.suppressRotationPrompt.value)

            // Toggle Auto-rotate screen ON -> sub-options expand inside the bordered sub-box
            composeRule.onNodeWithText(autoRotateTitle).performClick()
            composeRule.waitForIdle()
            assertTrue(themePreferences.autoRotateScreen.value)

            composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(scopeTitle))
            composeRule.waitForIdle()
            composeRule.onNodeWithText(externalPromptTitle).assertDoesNotExist()
            composeRule.onNodeWithText(conditionTitle).assertIsDisplayed()
            composeRule.onNodeWithText(scopeTitle).assertIsDisplayed()

            composeRule.onRoot().captureRoboImage(
                filePath = "src/test/screenshots/settings_screen_rotation.webp",
                roborazziOptions = screenshotOptions
            )

            // Set condition to ALWAYS and scope to ALL_SCREENS -> even Settings screen rotates automatically
            themePreferences.setRotationCondition(ScreenRotationCondition.ALWAYS)
            themePreferences.setRotationScope(ScreenRotationScope.ALL_SCREENS)
            composeRule.waitForIdle()

            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
                composeRule.activity.requestedOrientation
            )

            // Change direction to LANDSCAPE -> Activity updates orientation immediately
            themePreferences.setRotationDirection(ScreenRotationDirection.LANDSCAPE)
            composeRule.waitForIdle()
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                composeRule.activity.requestedOrientation
            )

            // Turn off Auto-rotate -> Activity restores original orientation (UNSPECIFIED)
            composeRule.onNodeWithText(app.getString(R.string.settings_auto_rotate_screen)).performClick()
            composeRule.waitForIdle()
            assertFalse(themePreferences.autoRotateScreen.value)
            assertEquals(
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
                composeRule.activity.requestedOrientation
            )
        } finally {
            transmitterManager.release()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    @Test
    fun restoringOrientationReturnsToPreRotationSettingAndResetsAppliedFlag() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val themePreferences = ThemePreferences(app).apply {
            setAutoRotateScreen(true)
            setSuppressRotationPrompt(true)
            setRotationDirection(ScreenRotationDirection.REVERSE_PORTRAIT)
            setRotationCondition(ScreenRotationCondition.ALWAYS)
            setRotationScope(ScreenRotationScope.REMOTE_AND_MATCHING)
        }
        composeRule.runOnIdle {
            composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }

        var isTargetScreen by mutableStateOf(false)
        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ScreenRotationHost(
                    themePreferences = themePreferences,
                    isTargetRotationScreen = isTargetScreen,
                    targetScreenKey = if (isTargetScreen) "remote" else "home",
                    isExternalIrConnected = false
                ) {}
            }
        }
        composeRule.waitForIdle()

        // Before any rotation is triggered, host should not alter the Activity's orientation.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            composeRule.activity.requestedOrientation
        )

        // Entering a target screen applies auto-rotation.
        isTargetScreen = true
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            composeRule.activity.requestedOrientation
        )

        // Leaving the target screen restores the pre-rotation orientation rather than locking portrait.
        isTargetScreen = false
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            composeRule.activity.requestedOrientation
        )

        // After restoration, orientationApplied is reset so external orientation changes are not overwritten.
        composeRule.runOnIdle {
            composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
        }
        themePreferences.setRotationDirection(ScreenRotationDirection.LANDSCAPE)
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER,
            composeRule.activity.requestedOrientation
        )

        // Re-entering rotation records the new pre-rotation orientation and restores it when leaving.
        isTargetScreen = true
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            composeRule.activity.requestedOrientation
        )

        isTargetScreen = false
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_USER,
            composeRule.activity.requestedOrientation
        )
    }

    @Test
    fun manualToggleRotationRestoresOriginalOrientationWithoutLockingPortrait() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val themePreferences = ThemePreferences(app).apply {
            setAutoRotateScreen(false)
            setSuppressRotationPrompt(true)
            setRotationDirection(ScreenRotationDirection.REVERSE_PORTRAIT)
            setRotationCondition(ScreenRotationCondition.EXTERNAL_ONLY)
            setRotationScope(ScreenRotationScope.REMOTE_AND_MATCHING)
        }
        composeRule.runOnIdle {
            composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ScreenRotationHost(
                    themePreferences = themePreferences,
                    isTargetRotationScreen = true,
                    targetScreenKey = "remote",
                    isExternalIrConnected = false
                ) {
                    ScreenRotationIconButton()
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR,
            composeRule.activity.requestedOrientation
        )

        // Manually rotate
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_rotate_screen))
            .performClick()
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            composeRule.activity.requestedOrientation
        )

        // Manually restore -> returns to pre-rotation SCREEN_ORIENTATION_SENSOR
        composeRule.onNodeWithContentDescription(app.getString(R.string.screen_restore_orientation))
            .performClick()
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR,
            composeRule.activity.requestedOrientation
        )

        // After restoration, orientationApplied is reset so external changes persist
        composeRule.runOnIdle {
            composeRule.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        themePreferences.setRotationDirection(ScreenRotationDirection.LANDSCAPE)
        composeRule.waitForIdle()
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            composeRule.activity.requestedOrientation
        )
    }

    @Test
    fun rememberChoiceConfirmEnablesAutoRotateAndReflectsConfiguredDirection() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val themePreferences = ThemePreferences(app).apply {
            setAutoRotateScreen(false)
            setSuppressRotationPrompt(false)
            setRotationDirection(ScreenRotationDirection.LANDSCAPE)
            setRotationCondition(ScreenRotationCondition.EXTERNAL_ONLY)
            setRotationScope(ScreenRotationScope.REMOTE_AND_MATCHING)
        }
        var currentPage by mutableStateOf("remote_1")

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ScreenRotationHost(
                    themePreferences = themePreferences,
                    isTargetRotationScreen = currentPage != "home",
                    targetScreenKey = currentPage,
                    isExternalIrConnected = true
                ) {}
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(
            app.getString(R.string.rotation_prompt_message, app.getString(R.string.rotation_direction_landscape))
        ).assertIsDisplayed()
        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_remember)).performClick()
        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_confirm)).performClick()
        composeRule.waitForIdle()

        assertTrue(themePreferences.autoRotateScreen.value)
        assertFalse(themePreferences.suppressRotationPrompt.value)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, composeRule.activity.requestedOrientation)

        // Leaving and re-entering a different remote screen auto-rotates without prompting again.
        currentPage = "home"
        composeRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, composeRule.activity.requestedOrientation)

        currentPage = "remote_2"
        composeRule.waitForIdle()
        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertDoesNotExist()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, composeRule.activity.requestedOrientation)
    }

    @Test
    fun dismissRequestDoesNotPersistRememberChoice() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        val themePreferences = ThemePreferences(app).apply {
            setAutoRotateScreen(false)
            setSuppressRotationPrompt(false)
            setRotationDirection(ScreenRotationDirection.REVERSE_PORTRAIT)
        }

        composeRule.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                ScreenRotationHost(
                    themePreferences = themePreferences,
                    isTargetRotationScreen = true,
                    targetScreenKey = "remote_back",
                    isExternalIrConnected = true
                ) {}
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_remember)).performClick()
        composeRule.waitForIdle()

        // Pressing Back triggers Dialog onDismissRequest without invoking confirm/cancel buttons.
        androidx.test.espresso.Espresso.pressBack()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertDoesNotExist()
        assertFalse(themePreferences.suppressRotationPrompt.value)
        assertFalse(themePreferences.autoRotateScreen.value)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h480dp-mdpi")
    fun rotationPromptLargeTextKeepsCheckboxAndButtonsReachable() {
        val app = RuntimeEnvironment.getApplication()
        AppStrings.initialize(app)
        RuntimeEnvironment.setFontScale(2f)
        val themePreferences = ThemePreferences(app).apply {
            setAutoRotateScreen(false)
            setSuppressRotationPrompt(false)
            setRotationDirection(ScreenRotationDirection.REVERSE_PORTRAIT)
        }
        try {
            composeRule.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    ScreenRotationHost(
                        themePreferences = themePreferences,
                        isTargetRotationScreen = true,
                        targetScreenKey = "remote_large",
                        isExternalIrConnected = true
                    ) {}
                }
            }
            composeRule.waitForIdle()
            assertEquals(2f, app.resources.configuration.fontScale, 0.01f)
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_title)).assertIsDisplayed()
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_remember)).performScrollTo().performClick()
            composeRule.onNodeWithText(app.getString(R.string.rotation_prompt_confirm)).assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertTrue(themePreferences.autoRotateScreen.value)
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }
}
