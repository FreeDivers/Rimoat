package org.qinyan.rimoat.ui.learning

import android.app.Application
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ErrorCollector
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrProtocolEncoder
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class LearningScenesRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )
    private val sampleSignal = IrSignal.Raw(
        frequencyHz = 38000,
        patternMicros = intArrayOf(9000, 4500, 560, 560, 560, 1690, 560, 560),
        captureSource = CaptureSource.HARDWARE
    )

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val root = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        screenshotDifferences.collectScreenshotDifference {
            root.captureRoboImage(
                "src/test/screenshots/learning_scenes_$name.webp",
                roborazziOptions = options
            )
        }
    }

    @Test
    fun acPresetStringsAreLocalizedAcrossAllFourLanguages() {
        val locales = listOf(
            Locale.forLanguageTag("en") to "Cool 26°C On",
            Locale.forLanguageTag("zh") to "制冷 26℃ 开机",
            Locale.forLanguageTag("zh-Hant") to "製冷 26℃ 開機",
            Locale.forLanguageTag("ja") to "冷房 26℃ オン"
        )
        locales.forEach { (locale, expectedCool26) ->
            val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
            val localized = app.createConfigurationContext(config)
            assertEquals(expectedCool26, localized.getString(R.string.learning_ac_scene_cool_26))
            assertTrue(localized.getString(R.string.learning_ac_scene_heat_24).isNotBlank())
            assertTrue(localized.getString(R.string.learning_ac_scene_dry).isNotBlank())
            assertTrue(localized.getString(R.string.learning_ac_scene_record_hint).isNotBlank())
            assertTrue(localized.getString(R.string.learning_continuous_capture).isNotBlank())
            assertTrue(localized.getString(R.string.learning_switch_to_catalog).isNotBlank())
        }
    }

    @Test
    fun acQuickMatchPromptAndMatchedDialogLight() {
        renderAcQuickMatchDialog(name = "light", dark = false, fontScale = 1f)
    }

    @Test
    fun acQuickMatchPromptAndMatchedDialogDark() {
        renderAcQuickMatchDialog(name = "dark", dark = true, fontScale = 1f)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun acQuickMatchMatchedDialogLargeText() {
        renderAcQuickMatchDialog(name = "large_text", dark = false, fontScale = 2f, capturePrompt = false)
    }

    private fun renderAcQuickMatchDialog(
        name: String,
        dark: Boolean,
        fontScale: Float,
        capturePrompt: Boolean = true
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        AppStrings.initialize(app)
        assertEquals(fontScale, app.resources.configuration.fontScale, 0f)
        val candidates = listOf(
            IrSignalMatchCandidate(
                model = IrRemoteModel(
                    remoteId = "R_AC_27",
                    categoryId = 2,
                    categoryName = "空调",
                    brandIdx = 10,
                    brandCn = "格力",
                    brandEn = "Gree",
                    modelId = 27,
                    modelName = "YB1F2",
                    keyCount = 12
                ),
                score = 0.96f,
                matchedKeyName = "电源",
                matchedKeyType = 800,
                acProtocolId = 27
            ),
            IrSignalMatchCandidate(
                model = IrRemoteModel(
                    remoteId = "R_AC_41",
                    categoryId = 2,
                    categoryName = "空调",
                    brandIdx = 12,
                    brandCn = "美的",
                    brandEn = "Midea",
                    modelId = 41,
                    modelName = "R51M",
                    keyCount = 12
                ),
                score = 0.88f,
                matchedKeyName = "电源",
                matchedKeyType = 800,
                acProtocolId = 41
            )
        )
        var dialogState by mutableStateOf(
            AcQuickMatchState(
                phase = if (capturePrompt) AcQuickMatchPhase.Prompt else AcQuickMatchPhase.Matched(
                    capturedSignal = sampleSignal,
                    candidates = candidates,
                    selectedIndex = 0
                )
            )
        )
        var adopted = 0
        var tested = 0
        var sounds = 0
        val sound = object : SoundEffect { override fun playClickSound() { sounds++ } }

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                    WizardAcQuickMatchDialog(
                        state = dialogState,
                        learnerState = { LearningState.Idle },
                        onStartCapture = {
                            dialogState = dialogState.copy(
                                phase = AcQuickMatchPhase.Matched(
                                    capturedSignal = sampleSignal,
                                    candidates = candidates,
                                    selectedIndex = 0
                                )
                            )
                        },
                        onCancelCapture = {},
                        onSelectCandidate = { idx ->
                            val phase = dialogState.phase as? AcQuickMatchPhase.Matched ?: return@WizardAcQuickMatchDialog
                            dialogState = dialogState.copy(phase = phase.copy(selectedIndex = idx))
                        },
                        onTestCandidate = { tested++ },
                        onAdoptCandidate = { adopted++ },
                        onProceedStaticLearning = {},
                        onDismiss = {}
                    )
                }
            }
        }

        if (capturePrompt) {
            compose.onNodeWithTag("ac_quick_match_capture_button").assertIsDisplayed()
            compose.onNodeWithTag("ac_quick_match_static_button").assertIsDisplayed()
            capture("ac_match_prompt_$name", dialog = true)
            compose.onNodeWithTag("ac_quick_match_capture_button").performTouchInput { click() }
        }

        compose.onNodeWithTag("ac_quick_match_adopt_button").performScrollTo().assertIsDisplayed().assertIsEnabled()
        capture("ac_match_matched_$name", dialog = true)
        compose.onNodeWithTag("ac_quick_match_test_button").performScrollTo().performTouchInput { click() }
        compose.onNodeWithTag("ac_quick_match_adopt_button").performScrollTo().performTouchInput { click() }
        assertEquals(1, tested)
        assertEquals(1, adopted)
        assertEquals(0, sounds)
    }

    @Test
    fun acStateSceneWorkspaceAndAddSceneDialogLight() {
        renderAcSceneWorkspace(name = "light", dark = false, fontScale = 1f, openAddSceneDialog = true)
    }

    @Test
    fun acStateSceneWorkspaceDark() {
        renderAcSceneWorkspace(name = "dark", dark = true, fontScale = 1f, openAddSceneDialog = false)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun acStateSceneWorkspaceLargeText() {
        renderAcSceneWorkspace(name = "large_text", dark = false, fontScale = 2f, openAddSceneDialog = false)
    }

    private fun renderAcSceneWorkspace(
        name: String,
        dark: Boolean,
        fontScale: Float,
        openAddSceneDialog: Boolean
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        AppStrings.initialize(app)
        assertEquals(fontScale, app.resources.configuration.fontScale, 0f)
        val acQueue = CustomRemoteWizardViewModel.generateDefaultQueue(ApplianceType.AC).mapIndexed { index, item ->
            if (index == 0) item.copy(status = KeyLearnStatus.LEARNED, capturedSignal = sampleSignal) else item
        }
        var page by mutableStateOf(
            CustomRemoteWizardUiState(
                step = WizardStep.LEARNING,
                remoteName = "卧室空调",
                category = DeviceCategory.AC,
                applianceType = ApplianceType.AC,
                templateApplianceType = ApplianceType.AC,
                keyQueue = acQueue,
                currentIndex = 1
            )
        )
        var showAddScene by mutableStateOf(false)
        var sceneName by mutableStateOf("")

        compose.setContent {
            IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                ProvideExpressiveCanvas {
                    Scaffold(
                        containerColor = ExpressiveSurface.canvas,
                        bottomBar = {
                            LearningKeyActions(
                                page = page,
                                available = true,
                                onRecord = {},
                                onCancel = {},
                                onSkip = {},
                                onConfirm = {},
                                onTest = {}
                            )
                        }
                    ) { padding ->
                        LearningKeyWorkspace(
                            page = page,
                            learner = { LearningState.Idle },
                            learnerType = LearnerType.USB_TIQIAA,
                            available = true,
                            receiveConfirmed = true,
                            mock = false,
                            onMock = {},
                            onSelect = { page = page.copy(currentIndex = it) },
                            onAdd = { showAddScene = true },
                            onRecord = {},
                            modifier = Modifier.fillMaxSize().padding(padding),
                            onContinuousCaptureChange = { page = page.copy(continuousCapture = it) },
                            onFinishEarly = {},
                            canOfferAcQuickMatch = true,
                            onOpenAcQuickMatch = {}
                        )
                    }
                    if (showAddScene) {
                        WizardAddKeyDialog(
                            keyName = sceneName,
                            onNameChange = { sceneName = it },
                            onAdd = { showAddScene = false },
                            onDismiss = { showAddScene = false },
                            isAcSceneMode = true
                        )
                    }
                }
            }
        }

        compose.onAllNodesWithTag("learning_ac_scene_hint").assertCountEquals(0)
        compose.onNodeWithTag("learning_ac_quick_match_entry").assertIsDisplayed()
        compose.onNodeWithTag("learning_finish_early_button").assertIsDisplayed()
        capture("ac_workspace_$name")

        if (openAddSceneDialog) {
            compose.onNodeWithTag("learning_ac_add_scene_button").performClick()
            compose.onNodeWithText(app.getString(R.string.learning_ac_scene_sleep_suggestion)).assertIsDisplayed().performClick()
            assertEquals(app.getString(R.string.learning_ac_scene_sleep_suggestion), sceneName)
            capture("ac_add_scene_dialog", dialog = true)
        }
    }

    @Test
    fun continuousCaptureAndDualToggleWorkspaceLight() {
        renderContinuousAndDualWorkspace(name = "light", dark = false)
    }

    @Test
    fun continuousCaptureAndDualToggleWorkspaceDark() {
        renderContinuousAndDualWorkspace(name = "dark", dark = true)
    }

    private fun renderContinuousAndDualWorkspace(name: String, dark: Boolean) {
        RuntimeEnvironment.setFontScale(1f)
        AppStrings.initialize(app)
        val rc6Pair = IrProtocolEncoder.encodeRc6(address = 0, command = 12)
        val dualPrimary = rc6Pair.primary.copy(captureSource = CaptureSource.HARDWARE)
        val dualAlt = rc6Pair.alternate.copy(captureSource = CaptureSource.HARDWARE)
        var page by mutableStateOf(
            CustomRemoteWizardUiState(
                step = WizardStep.LEARNING,
                remoteName = "飞利浦客厅电视",
                category = DeviceCategory.TV,
                applianceType = ApplianceType.TV,
                templateApplianceType = ApplianceType.TV,
                continuousCapture = true,
                keyQueue = listOf(
                    WizardKeyItem(
                        id = "power",
                        label = "电源",
                        key = ButtonKey.POWER,
                        builtinLabel = ButtonKey.POWER.name,
                        status = KeyLearnStatus.LEARNED,
                        capturedSignal = sampleSignal
                    ),
                    WizardKeyItem(
                        id = "mute",
                        label = "静音",
                        key = ButtonKey.MUTE,
                        builtinLabel = ButtonKey.MUTE.name,
                        status = KeyLearnStatus.CAPTURED,
                        capturedSignal = dualPrimary,
                        alternateSignal = dualAlt,
                        detectedToggleProtocol = "RC6"
                    ),
                    WizardKeyItem(
                        id = "vol_up",
                        label = "音量+",
                        key = ButtonKey.VOLUME_UP,
                        builtinLabel = ButtonKey.VOLUME_UP.name,
                        status = KeyLearnStatus.PENDING
                    )
                ),
                currentIndex = 1
            )
        )
        var finishedEarly = 0
        var confirmed = 0
        var sounds = 0
        val sound = object : SoundEffect { override fun playClickSound() { sounds++ } }

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                    ProvideExpressiveCanvas {
                        Scaffold(
                            containerColor = ExpressiveSurface.canvas,
                            bottomBar = {
                                LearningKeyActions(
                                    page = page,
                                    available = true,
                                    onRecord = {},
                                    onCancel = {},
                                    onSkip = {},
                                    onConfirm = { confirmed++ },
                                    onTest = {}
                                )
                            }
                        ) { padding ->
                            LearningKeyWorkspace(
                                page = page,
                                learner = { LearningState.Captured(dualPrimary) },
                                learnerType = LearnerType.USB_TIQIAA,
                                available = true,
                                receiveConfirmed = true,
                                mock = false,
                                onMock = {},
                                onSelect = { page = page.copy(currentIndex = it) },
                                onAdd = {},
                                onRecord = {},
                                modifier = Modifier.fillMaxSize().padding(padding),
                                onContinuousCaptureChange = { page = page.copy(continuousCapture = it) },
                                onFinishEarly = { finishedEarly++ }
                            )
                        }
                    }
                }
            }
        }

        compose.onNodeWithTag("learning_continuous_toggle").assertIsDisplayed().assertIsOn()
        compose.onNodeWithTag("learning_finish_early_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.learning_toggle_pair_badge, "RC6")).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.learning_confirm_and_record_next)).assertIsDisplayed()
        capture("continuous_dual_$name")

        compose.onNodeWithTag("learning_finish_early_button").performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.learning_confirm_and_record_next)).performTouchInput { click() }
        assertEquals(1, finishedEarly)
        assertEquals(1, confirmed)
        assertEquals(0, sounds)
    }

    @Test
    fun singleButtonLearningDialogCapturesRc5DualToggleAndPersistsAlternateWaveform() {
        RuntimeEnvironment.setFontScale(1f)
        AppStrings.initialize(app)
        val rc5Frame = IrProtocolEncoder.encodeRc5(address = 0, command = 12, extended = false)
            .alternate.copy(frequencyHz = 38000, captureSource = CaptureSource.HARDWARE)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(null, scope).apply { attachTestReceiver(rc5Frame) }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        var savedButton: RemoteButton? = null
        var savedDual: IrSignalSanitizer.DualCaptureResult? = null
        val targetButton = RemoteButton(id = "btn_power", label = "电源", key = ButtonKey.POWER)

        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(
                        button = targetButton,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, _ -> },
                        onSaveDualCapture = { btn, dual ->
                            savedButton = btn
                            savedDual = dual
                        }
                    )
                }
            }
            compose.onNodeWithText(app.getString(R.string.screen_start_record)).performTouchInput { click() }
            compose.waitUntil(5_000) {
                runCatching {
                    compose.onNodeWithText(app.getString(R.string.learning_toggle_pair_badge, "RC5")).assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            compose.onNodeWithText("36 kHz").assertIsDisplayed()
            capture("single_button_rc5_dual", dialog = true)

            compose.onNodeWithText(app.getString(R.string.screen_save_button)).performTouchInput { click() }
            compose.waitForIdle()

            assertNotNull(savedDual)
            assertTrue(savedDual!!.hasTogglePair)
            assertEquals(36000, savedDual!!.primarySignal.frequencyHz)
            assertEquals(36000, savedDual!!.alternateSignal?.frequencyHz)
            assertNotNull(savedButton)
            assertEquals(36000, savedButton!!.frequencyHz)
            assertEquals(36000, savedButton!!.alternateFrequencyHz)
            assertTrue(savedButton!!.alternateRawPattern.isNotEmpty())
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun disconnectRecoveryLight() {
        renderDisconnectRecovery(name = "light", dark = false, fontScale = 1f)
    }

    @Test
    fun disconnectRecoveryDark() {
        renderDisconnectRecovery(name = "dark", dark = true, fontScale = 1f)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun disconnectRecoveryLargeText() {
        renderDisconnectRecovery(name = "large_text", dark = false, fontScale = 2f)
    }

    private fun renderDisconnectRecovery(name: String, dark: Boolean, fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        AppStrings.initialize(app)
        assertEquals(fontScale, app.resources.configuration.fontScale, 0f)
        val page = CustomRemoteWizardUiState(
            step = WizardStep.LEARNING,
            remoteName = "客厅电视",
            category = DeviceCategory.TV,
            applianceType = ApplianceType.TV,
            templateApplianceType = ApplianceType.TV,
            keyQueue = listOf(
                WizardKeyItem(
                    id = "power",
                    label = "电源",
                    key = ButtonKey.POWER,
                    builtinLabel = ButtonKey.POWER.name,
                    status = KeyLearnStatus.LEARNED,
                    capturedSignal = sampleSignal
                ),
                WizardKeyItem(
                    id = "mute",
                    label = "静音",
                    key = ButtonKey.MUTE,
                    builtinLabel = ButtonKey.MUTE.name,
                    status = KeyLearnStatus.CAPTURED,
                    capturedSignal = sampleSignal
                ),
                WizardKeyItem(
                    id = "vol_up",
                    label = "音量+",
                    key = ButtonKey.VOLUME_UP,
                    builtinLabel = ButtonKey.VOLUME_UP.name,
                    status = KeyLearnStatus.PENDING
                )
            ),
            currentIndex = 2
        )
        var savedReal = 0
        var switchedCatalog = 0
        var sounds = 0
        val sound = object : SoundEffect { override fun playClickSound() { sounds++ } }

        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(darkTheme = dark, dynamicColor = false) {
                    ProvideExpressiveCanvas {
                        Scaffold(
                            containerColor = ExpressiveSurface.canvas,
                            bottomBar = {
                                LearningKeyActions(
                                    page = page,
                                    available = false,
                                    onRecord = {},
                                    onCancel = {},
                                    onSkip = {},
                                    onConfirm = {},
                                    onTest = {}
                                )
                            }
                        ) { padding ->
                            LearningKeyWorkspace(
                                page = page,
                                learner = { LearningState.Idle },
                                learnerType = LearnerType.NONE,
                                available = false,
                                receiveConfirmed = false,
                                mock = false,
                                onMock = {},
                                onSelect = {},
                                onAdd = {},
                                onRecord = {},
                                modifier = Modifier.fillMaxSize().padding(padding),
                                onSaveRealLearnedKeys = { savedReal++ },
                                onSwitchToCatalogMatch = { switchedCatalog++ }
                            )
                        }
                    }
                }
            }
        }

        compose.onNodeWithTag("learning_disconnect_recovery_card").assertIsDisplayed()
        compose.onNodeWithTag("learning_disconnect_save_button").performScrollTo().assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("learning_disconnect_catalog_button").performScrollTo().assertIsDisplayed().assertIsEnabled()
        // No demo-mode trap button or menu should appear when hardware is unavailable
        compose.onNode(hasText(app.getString(R.string.screen_demo_mode)) and hasClickAction()).assertDoesNotExist()
        compose.onNode(hasContentDescription(app.getString(R.string.screen_receive_settings))).assertDoesNotExist()
        capture("disconnect_$name")

        compose.onNodeWithTag("learning_disconnect_save_button").performScrollTo().performTouchInput { click() }
        compose.onNodeWithTag("learning_disconnect_catalog_button").performScrollTo().performTouchInput { click() }
        assertEquals(1, savedReal)
        assertEquals(1, switchedCatalog)
        assertEquals(0, sounds)
    }
}
