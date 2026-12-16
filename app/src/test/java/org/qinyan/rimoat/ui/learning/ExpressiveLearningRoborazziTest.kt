package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoundEffect
import androidx.compose.ui.platform.SoundEffect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.material3.Surface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.i18n.UiText
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import org.qinyan.rimoat.BugFixInteractionRoborazziTest.CountingSystemVibrator
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.testing.collectScreenshotDifference
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class ExpressiveLearningRoborazziTest {
    @get:Rule val screenshotDifferences = ErrorCollector()
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val signal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560))
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )

    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val root = if (dialog) compose.onNode(isDialog()) else compose.onRoot()
        screenshotDifferences.collectScreenshotDifference {
            root.captureRoboImage("src/test/screenshots/expressive_learning_$name.webp", roborazziOptions = options)
        }
    }

    @Test fun recordingReplacesCountdownAndActionsWithoutOverlappingOldContent() {
        var item by mutableStateOf(WizardKeyItem("power", "Power"))
        var backend by mutableStateOf<LearningState>(LearningState.Idle)
        compose.setContent {
            IrRemoteTheme(dynamicColor = false) {
                val page = CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "TV", keyQueue = listOf(item))
                val record = {
                    backend = LearningState.Listening(20, 30)
                    item = item.copy(status = KeyLearnStatus.LEARNING)
                }
                Scaffold(bottomBar = { LearningKeyActions(page, true, record, {}, {}, {}, {}) }) { padding ->
                    LearningKeyWorkspace(page, { backend }, LearnerType.MOCK, true, false, true,
                        {}, {}, {}, record, Modifier.fillMaxSize().padding(padding))
                }
            }
        }
        capture("record_transition_ready")
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).performClick()
        val countdown = compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 20))
        countdown.assertIsDisplayed()
        capture("record_transition_listening")
        val waveform = compose.onNodeWithContentDescription(app.getString(R.string.screen_received_waveform))
        compose.mainClock.autoAdvance = false
        try {
            Snapshot.withMutableSnapshot {
                backend = LearningState.Captured(signal)
                item = item.copy(status = KeyLearnStatus.CAPTURED, capturedSignal = signal)
            }
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
            compose.waitForIdle()
            waveform.assertExists()
            countdown.assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_cancel_receive)).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        waveform.assertIsDisplayed()
        countdown.assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_cancel_receive)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).assertIsDisplayed()
        capture("record_transition_captured")

        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithContentDescription(app.getString(R.string.screen_rerecord)).performClick()
            repeat(3) { compose.mainClock.advanceTimeByFrame() }
            compose.waitForIdle()
            waveform.assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).assertDoesNotExist()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        countdown.assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_cancel_receive)).assertIsDisplayed()
        capture("record_transition_listening")
    }

    @Test fun queueSelectionKeepsCapturedSignalAndSendAndConfirmStaySilent() {
        AppStrings.initialize(app)
        var page by mutableStateOf(CustomRemoteWizardUiState(
            step = WizardStep.LEARNING,
            remoteName = "Living room",
            keyQueue = listOf(
                WizardKeyItem("power", "Power", status = KeyLearnStatus.CAPTURED, capturedSignal = signal),
                WizardKeyItem("volume", "Volume up")
            )
        ))
        var sends = 0
        var confirms = 0
        var sounds = 0
        val sound = object : SoundEffect { override fun playClickSound() { sounds++ } }
        compose.setContent {
            CompositionLocalProvider(LocalSoundEffect provides sound) {
                IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                    Scaffold(bottomBar = {
                        LearningKeyActions(page, true, {}, {}, {}, { confirms++ }, {
                            sends++
                            page = page.copy(isTestingTransmit = true)
                        })
                    }) { padding ->
                        LearningKeyWorkspace(page, { LearningState.Captured(signal) }, LearnerType.MOCK,
                            available = true, receiveConfirmed = false, mock = true,
                            onMock = {}, onSelect = { page = page.copy(currentIndex = it) }, onAdd = {}, onRecord = {},
                            modifier = Modifier.fillMaxSize().padding(padding))
                    }
                }
            }
        }
        compose.onNode(hasText("Power") and hasClickAction()).assertIsSelected()
        capture("captured_before")
        compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_sending)).assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).assertIsNotEnabled()
        assertEquals(1, sends)
        assertEquals(0, sounds)
        compose.runOnIdle { page = page.copy(isTestingTransmit = false) }
        compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).performTouchInput { click() }
        assertEquals(1, confirms)
        assertEquals(0, sounds)
        compose.onNode(hasText("Volume up") and hasClickAction()).performClick().assertIsSelected()
        compose.onNode(hasText("Power") and hasClickAction()).assertIsNotSelected()
        assertSame(signal, page.keyQueue.first().capturedSignal)
        capture("queue_selected")
    }

    @Test fun countdownAnnouncesActualRemainingTimeAndDisplaysCapturedWaveform() {
        AppStrings.initialize(app)
        var seconds by mutableStateOf(7)
        var captured by mutableStateOf(false)
        compose.setContent {
            IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                Column {
                    if (captured) IrWaveformPreview(signal)
                    else IrListeningRipple(remainingSeconds = seconds, totalSeconds = 30)
                }
            }
        }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 7)).assertIsDisplayed()
        capture("listening")
        compose.runOnIdle { seconds = 6 }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 7))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.runOnIdle { seconds = 5 }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 5)).assertIsDisplayed()
        capture("listening_five")
        compose.runOnIdle { seconds = 0 }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 0)).assertIsDisplayed()
        compose.runOnIdle { captured = true }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_received_waveform)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_pulse_count, signal.patternMicros.size)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_frequency_khz, "38")).assertIsDisplayed()
        capture("waveform")
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-port-mdpi")
    fun narrowLargeTextDialogKeepsTestAndSaveReachable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        var testing by mutableStateOf(false)
        var tests = 0
        var saves = 0
        var closes = 0
        compose.setContent {
            IrRemoteTheme(dynamicColor = false, darkTheme = true, pureBlackBackground = true) {
                SingleButtonLearningDialogContent(
                    RemoteButton("power", "Power"), LearningState.Captured(signal), testing,
                    learnerType = LearnerType.MOCK, isHardwareAvailable = true,
                    onStartLearning = {}, onCancelLearning = {}, onTestEmit = {
                        assertSame(signal, it)
                        tests++
                        testing = true
                    }, onSave = { assertSame(signal, it); saves++ }, onDismiss = { closes++ }
                )
            }
        }
        compose.onNodeWithText(app.getString(R.string.screen_close)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.screen_test_transmit))
            .assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        capture("dialog_large_before", dialog = true)
        compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_save_button))
            .assertIsDisplayed().assertIsNotEnabled().assertHeightIsAtLeast(48.dp)
        assertEquals(1, tests)
        compose.runOnIdle { testing = false }
        compose.onNodeWithText(app.getString(R.string.screen_save_button))
            .assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        assertEquals(1, saves)
        capture("dialog_large_saved", dialog = true)
        compose.onNodeWithText(app.getString(R.string.screen_close)).assertIsDisplayed().performTouchInput { click() }
        assertEquals(1, closes)
    }

    @Test fun singleDialogActionsCoverLightDarkAmoledAndDynamicColors() {
        AppStrings.initialize(app)
        var dark by mutableStateOf(false)
        var amoled by mutableStateOf(false)
        var dynamic by mutableStateOf(false)
        var testing by mutableStateOf(false)
        var saves = 0
        var tests = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = dark, pureBlackBackground = amoled, dynamicColor = dynamic) {
                SingleButtonLearningDialogContent(RemoteButton("power", "Power"), LearningState.Captured(signal), testing,
                    learnerType = LearnerType.MOCK, isHardwareAvailable = true,
                    onStartLearning = {}, onCancelLearning = {}, onTestEmit = { tests++; testing = true },
                    onSave = { saves++ }, onDismiss = {})
            }
        }
        listOf("light", "dark", "amoled", "dynamic_light", "dynamic_dark").forEach { theme ->
            compose.runOnIdle {
                dark = theme in listOf("dark", "amoled", "dynamic_dark")
                amoled = theme == "amoled"
                dynamic = theme.startsWith("dynamic")
                testing = false
            }
            capture("single_${theme}_ready", dialog = true)
            compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).performTouchInput { click() }
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsNotEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).assertIsNotEnabled()
            capture("single_${theme}_testing", dialog = true)
            compose.runOnIdle { testing = false }
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).performTouchInput { click() }
        }
        assertEquals(5, tests)
        assertEquals(5, saves)
    }

    @Test
    @Config(qualifiers = "en-w320dp-h891dp-port-mdpi")
    fun singleDialogStartAndRetryAreDisabledDuringSavingAndTesting() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var state by mutableStateOf<LearningState>(LearningState.Idle)
        var saving by mutableStateOf(false)
        var testing by mutableStateOf(false)
        var starts = 0
        compose.setContent {
            IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                SingleButtonLearningDialogContent(RemoteButton("power", "Power"), state, testing,
                    isSaving = saving, learnerType = LearnerType.MOCK, isHardwareAvailable = true,
                    onStartLearning = { starts++ }, onCancelLearning = {}, onTestEmit = {}, onSave = {}, onDismiss = {})
            }
        }
        listOf("start" to LearningState.Idle, "retry" to LearningState.Timeout).forEach { (name, value) ->
            compose.runOnIdle { state = value; saving = false; testing = false }
            val label = app.getString(if (value is LearningState.Idle) R.string.screen_start_record else R.string.screen_retry)
            compose.onNodeWithText(label).assertIsEnabled().assertIsDisplayed()
            capture("single_${name}_ready", dialog = true)
            compose.runOnIdle { saving = true }
            compose.onNodeWithText(label).assertIsNotEnabled().performTouchInput { click() }
            capture("single_${name}_saving", dialog = true)
            compose.runOnIdle { saving = false; testing = true }
            compose.onNodeWithText(label).assertIsNotEnabled().performTouchInput { click() }
            capture("single_${name}_testing", dialog = true)
            assertEquals(if (name == "start") 0 else 1, starts)
            compose.runOnIdle { testing = false }
            compose.onNodeWithText(label).assertIsEnabled().performTouchInput { click() }
        }
        assertEquals(2, starts)
    }

    @org.robolectric.annotation.Implements(android.view.View::class)
    class ClickSoundView : org.robolectric.shadows.ShadowView() {
        companion object { var clicks = 0 }
        @org.robolectric.annotation.Implementation
        protected fun playSoundEffect(effect: Int) { clicks++ }
    }

    @Test
    @Config(shadows = [ClickSoundView::class])
    fun singleDialogAndReceiverPopupRemainSilentForRealTouches() {
        AppStrings.initialize(app)
        ClickSoundView.clicks = 0
        android.view.View(app).playSoundEffect(android.view.SoundEffectConstants.CLICK)
        assertEquals(1, ClickSoundView.clicks)
        ClickSoundView.clicks = 0
        var shown by mutableStateOf(false)
        var sounds = 0
        var tests = 0
        var saves = 0
        var records = 0
        var closes = 0
        var exits = 0
        val sound = object : SoundEffect { override fun playClickSound() { sounds++ } }
        compose.setContent {
            IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                // Keep a live sound backend immediately outside the new Dialog host.
                CompositionLocalProvider(LocalSoundEffect provides sound) {
                    androidx.compose.material3.Button(onClick = { shown = true },
                        modifier = Modifier.then(Modifier.padding(24.dp))) {
                        androidx.compose.material3.Text(app.getString(R.string.screen_start_record))
                    }
                    if (shown) SingleButtonLearningDialogContent(RemoteButton("power", "Power"), LearningState.Captured(signal), false,
                        learnerType = LearnerType.MOCK, isHardwareAvailable = true, onDisableMockMode = { exits++ },
                        onStartLearning = { records++ }, onCancelLearning = {}, onTestEmit = { tests++ },
                        onSave = { saves++ }, onDismiss = { closes++ })
                }
            }
        }
        compose.onNodeWithText(app.getString(R.string.screen_start_record)).performTouchInput { click() }
        assertEquals("The sound probe must observe an enabled click before opening the dialog", 1, sounds)
        sounds = 0
        capture("single_silent_before", dialog = true)
        compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_save_button)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performTouchInput { click() }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_settings)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_exit_demo)).assertIsDisplayed()
        screenshotDifferences.collectScreenshotDifference {
            compose.onNode(isPopup()).captureRoboImage("src/test/screenshots/expressive_learning_single_silent_menu.webp",
                roborazziOptions = options)
        }
        compose.onNodeWithText(app.getString(R.string.screen_exit_demo)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_close)).performTouchInput { click() }
        assertEquals(listOf(1, 1, 1, 1, 1), listOf(tests, saves, records, closes, exits))
        assertEquals(0, sounds)
        assertEquals("Dialog and Popup hosts must not call the platform click sound", 0, ClickSoundView.clicks)
        capture("single_silent_after", dialog = true)
    }

    @Test
    @Config(qualifiers = "ja-w320dp-h891dp-port-mdpi")
    fun singleDialogJapaneseLargeTextKeepsEveryActionReachable() = localizedLargeDialog("ja")

    @Test
    @Config(qualifiers = "b+zh+Hant-w320dp-h891dp-port-mdpi")
    fun singleDialogTraditionalChineseLargeTextKeepsEveryActionReachable() = localizedLargeDialog("hant")

    private fun localizedLargeDialog(locale: String) {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var saving by mutableStateOf(false)
        var saves = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = false) {
                SingleButtonLearningDialogContent(RemoteButton("power", app.getString(R.string.control_power)),
                    LearningState.Captured(signal), false, isSaving = saving,
                    learnerType = LearnerType.MOCK, isHardwareAvailable = true,
                    onStartLearning = {}, onCancelLearning = {}, onTestEmit = {},
                    onSave = { saves++; saving = true }, onDismiss = {})
            }
        }
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithText(app.getString(R.string.screen_rerecord))
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2f, layouts.single().layoutInput.density.fontScale, 0f)
        listOf(R.string.screen_rerecord, R.string.screen_test_transmit, R.string.screen_save_button, R.string.screen_close).forEach {
            compose.onNodeWithText(app.getString(it)).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        capture("single_${locale}_large_ready", dialog = true)
        compose.onNodeWithText(app.getString(R.string.screen_save_button)).performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.screen_saving_progress)).assertIsNotEnabled().assertIsDisplayed()
        assertEquals(1, saves)
        capture("single_${locale}_large_saving", dialog = true)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun mixedReviewKeepsHardwareKeyAndTargetsDemoKeyForRerecord() {
        AppStrings.initialize(app)
        org.qinyan.rimoat.data.ThemePreferences(app).setSuppressRotationPrompt(true)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, scope).apply {
            attachTestReceiver(signal)
            setForceMockMode(true)
            mockLearner.triggerManualSignal(signal)
        }
        val demo = runBlocking { learner.startLearning().getOrThrow() }
        learner.setForceMockMode(false)
        val hardware = runBlocking { learner.startLearning().getOrThrow() }
        val original = WizardKeyItem("power", "电源", status = KeyLearnStatus.LEARNED, capturedSignal = hardware)
        val page = CustomRemoteWizardUiState(step = WizardStep.REVIEW, remoteName = "客厅电视",
            category = org.qinyan.rimoat.data.DeviceCategory.TV,
            keyQueue = listOf(original,
                WizardKeyItem("mute", "静音", status = KeyLearnStatus.LEARNED, capturedSignal = demo)))
        val vm = CustomRemoteWizardViewModel(learnerManager = learner,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf(
                "wizard_state" to kotlinx.serialization.json.Json.encodeToString(page))))
        val store = androidx.lifecycle.ViewModelStore().apply { put("review", vm) }
        val save = app.getString(R.string.screen_save)
        var saves = 0
        try {
            compose.setContent { IrRemoteTheme(dynamicColor = false, darkTheme = true) {
                CustomRemoteWizardScreen(vm, {}, { saves++ })
            } }
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.learning_demo_review)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.learning_demo_rerecord)).assertIsDisplayed()
            compose.onNodeWithText(save).assertIsNotEnabled().performTouchInput { click() }
            capture("mixed_review_blocked")
            assertEquals(0, saves)
            compose.onNodeWithText(app.getString(R.string.screen_continue_learning)).performTouchInput { click() }
            compose.waitForIdle()
            assertEquals("mute", vm.uiState.value.currentKey?.id)
            compose.onNodeWithText(app.getString(R.string.learning_demo_preview)).assertIsDisplayed()
            capture("mixed_demo_selected")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_rerecord)).performTouchInput { click() }
            compose.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.currentKey?.status == KeyLearnStatus.CAPTURED
            }
            assertEquals(CaptureSource.HARDWARE, vm.uiState.value.currentKey?.capturedSignal?.captureSource)
            compose.onNodeWithText(app.getString(R.string.learning_demo_preview)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).performTouchInput { click() }
            compose.waitForIdle()
            assertEquals(original, vm.uiState.value.keyQueue.first())
            compose.onNodeWithText(app.getString(R.string.learning_demo_review)).assertDoesNotExist()
            compose.onNodeWithText(save).assertIsEnabled()
            capture("mixed_review_ready")
            compose.onNodeWithText(save).performTouchInput { click() }
            compose.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                saves == 1
            }
            assertEquals(listOf("power", "mute"), vm.savedRemote.value!!.buttons.map { it.id })
        } finally {
            compose.runOnIdle { store.clear() }
            learner.cancel()
            scope.cancel()
        }
    }

    @Test
    @Config(qualifiers = "ja-w320dp-h740dp-port-mdpi")
    fun demoDialogLargeTextKeepsExplanationAndRerecordReachable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val demo = signal.copy(captureSource = CaptureSource.DEMO)
        var retries = 0
        compose.setContent {
            IrRemoteTheme(darkTheme = true, dynamicColor = true) {
                SingleButtonLearningDialogContent(
                    RemoteButton("power", app.getString(R.string.control_power)),
                    LearningState.Captured(demo), false,
                    learnerType = LearnerType.USB_TIQIAA, isHardwareAvailable = true,
                    onStartLearning = { retries++ }, onCancelLearning = {}, onTestEmit = {},
                    onSave = { error("Unexpected save") }, onDismiss = {})
            }
        }
        val status = compose.onNodeWithText(app.getString(R.string.learning_demo_rerecord))
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        val retry = compose.onNodeWithText(app.getString(R.string.screen_rerecord))
        retry.assertIsDisplayed().assertIsEnabled()
        capture("demo_ja_large_rerecord", dialog = true)
        status.performScrollTo().assertIsDisplayed()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2f, layouts.single().layoutInput.density.fontScale, 0f)
        assertFalse(layouts.single().hasVisualOverflow)
        compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsDisplayed().assertIsNotEnabled()
        capture("demo_ja_large_notice", dialog = true)
        retry.performScrollTo().assertIsDisplayed().assertIsEnabled()
        retry.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun wizardRerecordTimeoutKeepsWaveformAndShowsNeutralNotice() {
        AppStrings.initialize(app)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulationMode(org.qinyan.rimoat.hardware.learning.MockIrLearner.SimulationMode.TIMEOUT)
            mockLearner.setSimulatedDelayMs(0)
        }
        val initial = CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "Remote",
            keyQueue = listOf(WizardKeyItem("power", "Power", status = KeyLearnStatus.CAPTURED, capturedSignal = signal)))
        val vm = CustomRemoteWizardViewModel(learnerManager = learner,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("wizard_state" to kotlinx.serialization.json.Json.encodeToString(initial))))
        val store = androidx.lifecycle.ViewModelStore().apply { put("timeout", vm) }
        var noticeColor = androidx.compose.ui.graphics.Color.Unspecified
        try {
            compose.setContent {
                val page by vm.uiState.collectAsStateWithLifecycle()
                IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                    noticeColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                    Scaffold(bottomBar = { LearningKeyActions(page, true, {}, {}, {}, vm::confirmCurrentKey, {}) }) { padding ->
                        LearningKeyWorkspace(page, { learner.state.value }, LearnerType.MOCK, true, false, true,
                            {}, {}, {}, vm::startLearningCurrentKey, modifier = Modifier.fillMaxSize().padding(padding))
                    }
                }
            }
            capture("wizard_rerecord_before")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_rerecord)).performTouchInput { click() }
            compose.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.learningNotice != null
            }
            assertEquals(KeyLearnStatus.CAPTURED, vm.uiState.value.currentKey?.status)
            assertEquals(signal, vm.uiState.value.currentKey?.capturedSignal)
            assertEquals(null, vm.uiState.value.errorMessage)
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText(app.getString(R.string.learning_rerecord_timeout_retained))
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(noticeColor, layouts.single().layoutInput.style.color)
            capture("wizard_rerecord_retained")
        } finally {
            compose.runOnIdle { store.clear() }
            learner.cancel()
            scope.cancel()
        }
    }

    @Test fun leaveLearningDialogCoversLightDarkAmoledAndDynamicColors() {
        AppStrings.initialize(app)
        var dark by mutableStateOf(false)
        var pureBlack by mutableStateOf(false)
        var dynamic by mutableStateOf(false)
        var confirms = 0
        var dismisses = 0
        compose.setContent {
            IrRemoteTheme(dynamicColor = dynamic, darkTheme = dark, pureBlackBackground = pureBlack) {
                LeaveLearningDraftDialog(
                    onConfirmDiscard = { confirms++ },
                    onDismiss = { dismisses++ }
                )
            }
        }
        compose.onNodeWithText(app.getString(R.string.screen_leave_learning_title)).assertIsDisplayed()
        capture("leave_dialog_light", dialog = true)

        compose.runOnIdle { dark = true; pureBlack = false; dynamic = false }
        capture("leave_dialog_dark", dialog = true)

        compose.runOnIdle { dark = true; pureBlack = true; dynamic = false }
        capture("leave_dialog_amoled", dialog = true)

        compose.runOnIdle { dark = false; pureBlack = false; dynamic = true }
        capture("leave_dialog_dynamic", dialog = true)

        compose.onNodeWithText(app.getString(R.string.screen_continue_learning)).performTouchInput { click() }
        assertEquals(1, dismisses)
        assertEquals(0, confirms)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w320dp-h891dp-port-mdpi")
    fun leaveLearningDialogNarrowLargeTextKeepsBothActionsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        var show by mutableStateOf(true)
        var confirms = 0
        var dismisses = 0
        compose.setContent {
            IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                if (show) {
                    LeaveLearningDraftDialog(
                        onConfirmDiscard = { confirms++; show = false },
                        onDismiss = { dismisses++; show = false }
                    )
                }
            }
        }
        compose.onNodeWithText(app.getString(R.string.screen_leave_learning_title)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_continue_learning))
            .assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(app.getString(R.string.screen_discard_and_switch))
            .assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(48.dp)
        capture("leave_dialog_large_before", dialog = true)

        compose.onNodeWithText(app.getString(R.string.screen_continue_learning)).performTouchInput { click() }
        assertEquals(1, dismisses)
        assertEquals(0, confirms)

        compose.runOnIdle { show = true }
        compose.onNodeWithText(app.getString(R.string.screen_discard_and_switch))
            .assertIsDisplayed().performTouchInput { click() }
        assertEquals(1, confirms)
        assertEquals(1, dismisses)
    }

    @org.junit.After fun resetFontScale() { RuntimeEnvironment.setFontScale(1f) }

    @Test fun capturedFeedbackSurvivesRestorationAndRevisitingKeys() {
        var item by mutableStateOf(WizardKeyItem("power", "Power"))
        var captures = 0
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            IrRemoteTheme(dynamicColor = false) {
                CapturedSignalFeedback(item) { captures++ }
                LearningKeyWorkspace(CustomRemoteWizardUiState(step = WizardStep.LEARNING, keyQueue = listOf(item)),
                    { LearningState.Idle }, LearnerType.MOCK, true, false, true, {}, {}, {}, {})
            }
        }
        compose.runOnIdle { item = item.copy(status = KeyLearnStatus.CAPTURED, capturedSignal = signal) }
        compose.waitForIdle()
        assertEquals(1, captures)
        compose.onNodeWithContentDescription(app.getString(R.string.screen_received_waveform)).assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(1, captures)
        compose.runOnIdle { item = item.copy(id = "volume", capturedSignal = signal.copy(frequencyHz = 40000)) }
        compose.waitForIdle()
        assertEquals(2, captures)
        compose.runOnIdle { item = item.copy(id = "power", capturedSignal = signal) }
        compose.waitForIdle()
        assertEquals(2, captures)
        compose.runOnIdle { item = item.copy(capturedSignal = signal.copy(patternMicros = intArrayOf(9000, 2250, 560))) }
        compose.waitForIdle()
        assertEquals(3, captures)
    }

    @Test fun largeQueueComposesVisibleKeysAndKeepsSelectionWhileCountdownChanges() {
        var seconds by mutableStateOf(20)
        var page by mutableStateOf(CustomRemoteWizardUiState(step = WizardStep.LEARNING,
            keyQueue = List(256) { WizardKeyItem("key_$it", "Key $it", status = if (it == 0) KeyLearnStatus.LEARNING else KeyLearnStatus.PENDING) }))
        compose.setContent {
            IrRemoteTheme(dynamicColor = false) {
                LearningKeyWorkspace(page, { LearningState.Listening(seconds, 30) }, LearnerType.MOCK,
                    true, false, true, {}, { page = page.copy(currentIndex = it) }, {}, {}, Modifier.fillMaxSize())
            }
        }
        compose.onNode(hasText("Key 255") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 20)).assertIsDisplayed()
        compose.runOnIdle { seconds = 10 }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 10)).assertIsDisplayed()
        compose.onNodeWithTag("learning_key_grid").performScrollToNode(hasText("Key 255"))
        compose.onNode(hasText("Key 255") and hasClickAction()).performClick().assertIsSelected()
        assertEquals(255, page.currentIndex)
        assertEquals(256, page.keyQueue.size)
    }

    @Test @Config(qualifiers = "en-w320dp-h891dp-port-mdpi")
    fun workspaceLightLargeText() = workspaceStates("light", false, false, false)
    @Test @Config(qualifiers = "en-w320dp-h891dp-port-mdpi")
    fun workspaceDarkLargeText() = workspaceStates("dark", true, false, false)
    @Test @Config(qualifiers = "en-w320dp-h891dp-port-mdpi")
    fun workspaceAmoledLargeText() = workspaceStates("amoled", true, true, false)
    @Test @Config(qualifiers = "en-w320dp-h891dp-port-mdpi")
    fun workspaceDynamicLargeText() = workspaceStates("dynamic", false, false, true)

    private fun workspaceStates(name: String, dark: Boolean, black: Boolean, dynamic: Boolean) {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        var available by mutableStateOf(false)
        var permission by mutableStateOf(false)
        var backend by mutableStateOf<LearningState>(LearningState.Idle)
        var selected = 0
        var demos = 0
        var sends = 0
        var cancels = 0
        var page by mutableStateOf(CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "Remote",
            keyQueue = listOf(WizardKeyItem("power", "Power"), WizardKeyItem("volume", "Volume"))))
        compose.setContent {
            IrRemoteTheme(darkTheme = dark, pureBlackBackground = black, dynamicColor = dynamic) {
                ProvideExpressiveCanvas {
                    Scaffold(containerColor = ExpressiveSurface.canvas, bottomBar = {
                        LearningKeyActions(page, available,
                            onRecord = { page = page.copy(keyQueue = page.keyQueue.mapIndexed { i, k -> if (i == 0) k.copy(status = KeyLearnStatus.LEARNING) else k }) },
                            onCancel = { cancels++ }, onSkip = {}, onConfirm = {},
                            onTest = { sends++; page = page.copy(isTestingTransmit = true) })
                    }) { padding ->
                        LearningKeyWorkspace(page, { backend }, if (available) LearnerType.MOCK else LearnerType.NONE,
                            available, false, available, { enable -> if (enable) demos++; available = enable },
                            { page = page.copy(currentIndex = it) }, {}, {},
                            Modifier.fillMaxSize().padding(padding),
                            receiverNeedsPermission = permission,
                            onSelectReceiver = { selected++ })
                    }
                }
            }
        }
        assertEquals(2f, app.resources.configuration.fontScale, 0f)
        compose.onNodeWithText(app.getString(R.string.screen_no_receiver)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertDoesNotExist()
        capture("workspace_${name}_unavailable")
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_settings)).performClick()
        compose.onNodeWithText(app.getString(R.string.learning_select_receiver)).performClick()
        assertEquals(1, selected)
        compose.runOnIdle { permission = true }
        compose.onNodeWithText(app.getString(R.string.learning_receiver_permission_required)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertDoesNotExist()
        // Unavailable receiver banner must never offer the demo-mode capture trap.
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_settings)).performClick()
        compose.onNodeWithText(app.getString(R.string.screen_demo_mode)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.learning_select_receiver)).performClick()
        capture("workspace_${name}_permission")
        compose.runOnIdle { available = true }
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertIsDisplayed().performClick()
        compose.onNodeWithTag("learning_receiver_preparing").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_seconds, 30), useUnmergedTree = true).assertDoesNotExist()
        capture("workspace_${name}_preparing")
        compose.runOnIdle { backend = LearningState.Listening(20, 30) }
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_remaining, 20)).performScrollTo().assertIsDisplayed()
        capture("workspace_${name}_listening")
        compose.onNodeWithText(app.getString(R.string.screen_cancel_receive)).performClick()
        assertEquals(1, cancels)
        compose.runOnIdle {
            page = page.copy(keyQueue = page.keyQueue.mapIndexed { i, k ->
                if (i == 0) k.copy(status = KeyLearnStatus.CAPTURED,
                    capturedSignal = signal.copy(patternMicros = intArrayOf(9000, -4500, 560, -560, 560))) else k })
        }
        compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.screen_sending)).assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).assertIsNotEnabled()
        assertEquals(1, sends)
        capture("workspace_${name}_sending")
        compose.runOnIdle { page = page.copy(isTestingTransmit = false) }
        compose.onNodeWithText(app.getString(R.string.screen_duration_ms, "15.2")).performScrollTo().assertIsDisplayed()
        capture("workspace_${name}_captured")
    }

    @Test fun brandLoadFailureCanRetryWithoutLosingQuery() {
        AppStrings.initialize(app)
        var attempts = 0
        val library = object : org.qinyan.rimoat.data.db.IrCatalog by org.qinyan.rimoat.data.db.IrDatabaseRepository(app) {
            override suspend fun getCategories(): List<org.qinyan.rimoat.data.db.IrCategory> {
                attempts++
                if (attempts == 1) error("Unavailable")
                return listOf(org.qinyan.rimoat.data.db.IrCategory(1, "TV", "TV", "tv"))
            }
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) =
                listOf(org.qinyan.rimoat.data.db.IrBrand(1, "Example", "Example", "example", 1))
        }
        val vm = CustomRemoteWizardViewModel(brandLibrary = library)
        val store = androidx.lifecycle.ViewModelStore().apply { put("brand", vm) }
        try {
            compose.setContent { IrRemoteTheme(dynamicColor = false) {
                WizardBrandPicker(vm, CustomRemoteWizardUiState(applianceType = org.qinyan.rimoat.data.ApplianceType.TV), false, {})
            } }
            compose.onNodeWithText(app.getString(R.string.screen_brand_load_failed)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.add_brand_empty_category)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_retry)).performClick()
            compose.waitForIdle()
            assertEquals(2, attempts)
            compose.onNodeWithText(app.getString(R.string.screen_brand_load_failed)).assertDoesNotExist()
            compose.onNode(hasSetTextAction()).performTextInput("Example")
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).assertTextContains("Example")
            compose.onNode(hasText("Example") and hasClickAction() and !hasSetTextAction()).assertIsDisplayed()
        } finally { compose.runOnIdle { store.clear() } }
    }

    @Test fun bottomBarHidesWithoutReceiverAndAppearsForConnectedReceiverOrDemo() {
        AppStrings.initialize(app)
        var learnerType by mutableStateOf(LearnerType.NONE)
        var available by mutableStateOf(false)
        var mock by mutableStateOf(false)
        val page = CustomRemoteWizardUiState(
            step = WizardStep.LEARNING,
            remoteName = "Remote",
            keyQueue = listOf(WizardKeyItem("power", "Power"))
        )
        var switchToCatalogClicks = 0
        compose.setContent {
            IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                ProvideExpressiveCanvas {
                    Scaffold(containerColor = ExpressiveSurface.canvas, bottomBar = {
                        LearningKeyActions(page, available, {}, {}, {}, {}, {})
                    }) { padding ->
                        LearningKeyWorkspace(
                            page, { LearningState.Idle }, learnerType, available, false, mock,
                            onMock = { enable ->
                                mock = enable
                                available = enable
                                learnerType = if (enable) LearnerType.MOCK else LearnerType.NONE
                            },
                            onSelect = {}, onAdd = {}, onRecord = {},
                            onSwitchToCatalogMatch = { switchToCatalogClicks++ },
                            modifier = Modifier.fillMaxSize().padding(padding)
                        )
                    }
                }
            }
        }
        compose.onNodeWithText(app.getString(R.string.screen_no_receiver)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertDoesNotExist()
        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_settings)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.learning_switch_to_catalog)).assertIsDisplayed().performClick()
        assertEquals(1, switchToCatalogClicks)

        compose.runOnIdle {
            learnerType = LearnerType.USB_ELKSMART
            available = true
        }
        compose.onNodeWithText(app.getString(R.string.control_elksmart)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertIsDisplayed()

        compose.runOnIdle {
            learnerType = LearnerType.NONE
            available = false
        }
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.learning_switch_to_catalog)).assertIsDisplayed()

        compose.runOnIdle {
            mock = true
            available = true
            learnerType = LearnerType.MOCK
        }
        compose.onNodeWithText(app.getString(R.string.screen_demo_mode)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertIsDisplayed()

        compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_settings)).performClick()
        compose.onNodeWithText(app.getString(R.string.screen_exit_demo)).performClick()
        compose.onNodeWithText(app.getString(R.string.screen_record_signal)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.screen_skip)).assertDoesNotExist()
    }

    @Test fun receiverPickerRequestsPermissionAndUsesAuthorizedReceiver() {
        var permission: String? = null
        var used = 0
        var devices by mutableStateOf(listOf(org.qinyan.rimoat.hardware.UsbAccessState(
            "receiver", "USB receiver", false, transmitterType = org.qinyan.rimoat.hardware.TransmitterType.USB_ELKSMART)))
        compose.setContent { IrRemoteTheme(dynamicColor = false) {
            LearningReceiverDialog(devices, { permission = it }, { used++ }, {})
        } }
        compose.onNodeWithText("USB receiver").performClick()
        assertEquals("receiver", permission)
        assertEquals(0, used)
        compose.runOnIdle { devices = devices.map { it.copy(pending = true) } }
        compose.onNodeWithText("USB receiver").assertIsNotEnabled()
        compose.runOnIdle { devices = devices.map { it.copy(granted = true, pending = false) } }
        compose.onNodeWithText("USB receiver").performClick()
        assertEquals(1, used)
    }

    @Test
    @Config(shadows = [CountingSystemVibrator::class])
    fun wizardSaveFailureHasNoSuccessHapticAndRetryCompletesOnce() {
        AppStrings.initialize(app)
        val vibration = app.getSystemService(android.os.VibratorManager::class.java).defaultVibrator
        val haptics = org.robolectric.shadow.api.Shadow.extract<CountingSystemVibrator>(vibration)
        haptics.setHasVibrator(true)
        val folder = java.nio.file.Files.createTempDirectory("learning-save").toFile()
        val context = object : android.content.ContextWrapper(app) { override fun getFilesDir() = folder }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val repository = org.qinyan.rimoat.data.RemoteRepository(context, scope)
        runBlocking { repository.awaitLoaded() }
        repository.beforeWriteForTest = { throw java.io.IOException("Simulated storage error") }
        val page = CustomRemoteWizardUiState(step = WizardStep.REVIEW, remoteName = "Saved remote",
            keyQueue = listOf(WizardKeyItem("power", "Power", status = KeyLearnStatus.LEARNED, capturedSignal = signal)))
        val vm = CustomRemoteWizardViewModel(repository = repository,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("wizard_state" to kotlinx.serialization.json.Json.encodeToString(page))),
            draftFile = java.io.File(folder, "draft.json"))
        val store = androidx.lifecycle.ViewModelStore().apply { put("save", vm) }
        var saved = 0
        try {
            compose.setContent { IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                CustomRemoteWizardScreen(vm, {}, { saved++ })
            } }
            capture("save_before")
            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            compose.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); vm.uiState.value.errorMessage != null && !vm.uiState.value.isSaving }
            assertEquals(0, saved)
            assertFalse(haptics.effects.any { it == android.os.VibrationEffect.createOneShot(12L, 100) })
            assertEquals(1, vm.uiState.value.learnedCount)
            capture("save_failed")
            repository.beforeWriteForTest = null
            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            compose.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); vm.savedRemote.value != null }
            compose.waitForIdle()
            assertEquals(1, saved)
            assertEquals(1, haptics.effects.count { it == android.os.VibrationEffect.createOneShot(12L, 100) })
        } finally {
            repository.beforeWriteForTest = null
            compose.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin() }
            repository.close()
            folder.deleteRecursively()
        }
    }

    @Test
    @Config(shadows = [CountingSystemVibrator::class])
    fun singleButtonSaveFailureKeepsCaptureAndWaitsForSuccessfulCallback() {
        AppStrings.initialize(app)
        val vibration = app.getSystemService(android.os.VibratorManager::class.java).defaultVibrator
        val haptics = org.robolectric.shadow.api.Shadow.extract<CountingSystemVibrator>(vibration)
        haptics.setHasVibrator(true)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val repository = org.qinyan.rimoat.data.RemoteRepository(app, scope)
        runBlocking { repository.awaitLoaded() }
        val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, scope)
        val transmitter = org.qinyan.rimoat.hardware.IrTransmitterManager(app, scope)
        val button = RemoteButton("power", "Power")
        val profile = org.qinyan.rimoat.data.RemoteProfile("save_test", "Remote", buttons = listOf(button))
        val vm = org.qinyan.rimoat.ui.viewmodel.RemoteControlViewModel(profile.id, repository = repository,
            initialProfile = profile, learnerManager = learner, transmitterManager = transmitter)
        val store = androidx.lifecycle.ViewModelStore().apply { put("single_save", vm) }
        var saved = 0
        vm.startLearningButton(button)
        try {
            compose.setContent {
                val saving by vm.isSavingButton.collectAsStateWithLifecycle()
                val error by vm.learningError.collectAsStateWithLifecycle()
                IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                    SingleButtonLearningDialog(button, learner, transmitter, {}, { btn, raw ->
                        vm.saveLearnedButton(btn, raw) { saved++; org.qinyan.rimoat.ui.HapticHelper.performSaveSuccess(context = app) }
                    }, isSaving = saving, saveError = error, initialCapturedSignal = signal)
                }
            }
            capture("single_save_before", dialog = true)
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).performClick()
            compose.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); vm.learningError.value != null && !vm.isSavingButton.value }
            assertEquals(0, saved)
            assertFalse(haptics.effects.any { it == android.os.VibrationEffect.createOneShot(12L, 100) })
            compose.onNodeWithContentDescription(app.getString(R.string.screen_received_waveform)).assertExists()
            capture("single_save_failed", dialog = true)
            runBlocking { repository.saveRemote(profile) }
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).performClick()
            compose.waitUntil(5000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); saved == 1 }
            assertEquals(1, haptics.effects.count { it == android.os.VibrationEffect.createOneShot(12L, 100) })
        } finally {
            compose.runOnIdle { store.clear() }
            learner.cancel()
            scope.cancel()
        }
    }

    @Test fun skipRemainingIsProminentInWorkspaceInsteadOfOverflowAndReviewKeepsSavedKeys() {
        AppStrings.initialize(app)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, scope).apply {
            attachTestReceiver(signal)
        }
        val page = CustomRemoteWizardUiState(step = WizardStep.LEARNING, remoteName = "Remote",
            keyQueue = listOf(
                WizardKeyItem("power", "Power", status = KeyLearnStatus.LEARNED, capturedSignal = signal.copy(captureSource = CaptureSource.HARDWARE)),
                WizardKeyItem("mute", "Mute")))
        val folder = java.nio.file.Files.createTempDirectory("learning-draft").toFile()
        val vm = CustomRemoteWizardViewModel(
            learnerManager = learner,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("wizard_state" to kotlinx.serialization.json.Json.encodeToString(page))),
            draftFile = java.io.File(folder, "draft.json"))
        val store = androidx.lifecycle.ViewModelStore().apply { put("skip", vm) }
        try {
            compose.setContent { IrRemoteTheme(dynamicColor = false, darkTheme = false) { CustomRemoteWizardScreen(vm, {}, {}) } }
            val finishEarlyLabel = app.getString(R.string.learning_finish_early_preview, 1)
            compose.onNodeWithText(finishEarlyLabel).assertIsDisplayed()
            val moreOptions = app.getString(R.string.control_more_options)
            compose.onNodeWithContentDescription(moreOptions).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.learning_skip_remaining)).assertDoesNotExist()
            compose.onNodeWithText(
                app.getString(R.string.control_rotation_state, app.getString(R.string.control_auto))
            ).assertIsDisplayed()
            capture("skip_remaining_before")
            compose.onNodeWithContentDescription(moreOptions).performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("learning_finish_early_button").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(WizardStep.REVIEW, vm.uiState.value.step)
            assertEquals(1, vm.uiState.value.learnedCount)
        } finally {
            compose.runOnIdle { store.clear() }
            learner.cancel()
            scope.cancel()
            folder.deleteRecursively()
        }
    }

    @Test fun testTransmissionLocksButtonBoundsAndShowsMockOrFailureSnackbar() {
        AppStrings.initialize(app)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val transmitter = org.qinyan.rimoat.hardware.IrTransmitterManager(app, scope)
        transmitter.mockTransmitter.simulateDelayMs = 250L
        val learner = org.qinyan.rimoat.hardware.learning.IrLearnerManager(null, scope)
        val page = CustomRemoteWizardUiState(
            step = WizardStep.LEARNING,
            category = org.qinyan.rimoat.data.DeviceCategory.TV,
            applianceType = org.qinyan.rimoat.data.ApplianceType.TV,
            keyQueue = listOf(
                WizardKeyItem("power", "Power", status = KeyLearnStatus.CAPTURED, capturedSignal = signal),
                WizardKeyItem("mute", "Mute")
            )
        )
        val vm = CustomRemoteWizardViewModel(
            transmitterManager = transmitter,
            learnerManager = learner,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(
                mapOf("wizard_state" to kotlinx.serialization.json.Json.encodeToString(page))
            )
        )
        val store = androidx.lifecycle.ViewModelStore().apply { put("test_bounds", vm) }
        try {
            compose.setContent { IrRemoteTheme(dynamicColor = false, darkTheme = false) { CustomRemoteWizardScreen(vm, {}, {}) } }
            compose.waitForIdle()
            // Top progress card falls back to appliance type when unnamed
            compose.onNodeWithText(app.getString(R.string.screen_category_tv)).assertIsDisplayed()
            compose.onNodeWithContentDescription(app.getString(R.string.control_channel_settings)).assertIsDisplayed()

            val testBtnBefore = compose.onNodeWithTag("learning_test_transmit_button").fetchSemanticsNode().boundsInRoot
            val confirmBtnBefore = compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).fetchSemanticsNode().boundsInRoot

            compose.onNodeWithTag("learning_test_transmit_button").performClick()
            compose.waitUntil(3000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                vm.uiState.value.isTestingTransmit
            }
            compose.waitForIdle()
            val testBtnSending = compose.onNodeWithTag("learning_test_transmit_button").fetchSemanticsNode().boundsInRoot
            val confirmBtnSending = compose.onNodeWithText(app.getString(R.string.screen_confirm_continue)).fetchSemanticsNode().boundsInRoot
            assertEquals(testBtnBefore.left, testBtnSending.left, 1f)
            assertEquals(testBtnBefore.right, testBtnSending.right, 1f)
            assertEquals(testBtnBefore.top, testBtnSending.top, 1f)
            assertEquals(testBtnBefore.bottom, testBtnSending.bottom, 1f)
            assertEquals(confirmBtnBefore.left, confirmBtnSending.left, 1f)
            assertEquals(confirmBtnBefore.right, confirmBtnSending.right, 1f)

            compose.waitUntil(3000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.uiState.value.isTestingTransmit && vm.lastTransmitLog.value != null
            }
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.control_simulated_send)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_test_sent)).assertDoesNotExist()

            // Hardware failure shows error snackbar
            transmitter.mockTransmitter.simulateDelayMs = 0L
            transmitter.mockTransmitter.shouldFail = true
            compose.onNodeWithTag("learning_test_transmit_button").performClick()
            compose.waitUntil(3000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                !vm.uiState.value.isTestingTransmit && vm.lastTransmitLog.value?.isSuccess == false
            }
            compose.waitForIdle()
            compose.onNodeWithText(
                app.getString(R.string.control_send_failed, app.getString(R.string.screen_hardware_error))
            ).assertIsDisplayed()
        } finally {
            compose.runOnIdle { store.clear() }
            learner.cancel()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    @Config(qualifiers = "en-w320dp-h740dp-port-mdpi")
    fun reviewValidatesBlankNameAndPlacesLearnedCountAboveButtonListAtDoubleFontScale() {
        RuntimeEnvironment.setFontScale(2f)
        AppStrings.initialize(app)
        val page = CustomRemoteWizardUiState(
            step = WizardStep.REVIEW,
            remoteName = "",
            category = org.qinyan.rimoat.data.DeviceCategory.TV,
            applianceType = org.qinyan.rimoat.data.ApplianceType.TV,
            keyQueue = listOf(
                WizardKeyItem("power", "Power", status = KeyLearnStatus.LEARNED, capturedSignal = signal)
            )
        )
        val vm = CustomRemoteWizardViewModel(
            savedStateHandle = androidx.lifecycle.SavedStateHandle(
                mapOf("wizard_state" to kotlinx.serialization.json.Json.encodeToString(page))
            )
        )
        val store = androidx.lifecycle.ViewModelStore().apply { put("review_large", vm) }
        try {
            compose.setContent { IrRemoteTheme(dynamicColor = false, darkTheme = false) { CustomRemoteWizardScreen(vm, {}, {}) } }
            compose.waitForIdle()
            // Default name from appliance type is shown immediately and Save is enabled.
            compose.onNodeWithText(app.getString(R.string.screen_category_tv)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_save)).assertIsEnabled()

            // Inline editing a blank name disables Confirm and Save until non-blank.
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).assertIsNotEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_save)).assertIsNotEnabled()
            compose.onNode(hasSetTextAction()).performTextInput("Study TV")
            compose.waitForIdle()
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).assertIsEnabled().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Study TV").assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_save)).assertIsEnabled()

            // Verify learned count header appears above the learned button item
            val learnedCountText = app.getString(R.string.screen_learned_count, 1)
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Power"))
            compose.waitForIdle()
            val headerNode = compose.onNodeWithText(learnedCountText)
                .assertIsDisplayed().fetchSemanticsNode()
            val keyNode = compose.onNodeWithText("Power")
                .assertIsDisplayed().fetchSemanticsNode()
            assertTrue(headerNode.boundsInRoot.bottom <= keyNode.boundsInRoot.top + 4f)
            capture("review_narrow_large")
        } finally {
            compose.runOnIdle { store.clear() }
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
    fun reviewAlignsWithConfirmCardSupportsCustomBrandInlineNameAndSideBySideActions() {
        AppStrings.initialize(app)
        val folder = java.nio.file.Files.createTempDirectory("learning-review-flow").toFile()
        val context = object : android.content.ContextWrapper(app) { override fun getFilesDir() = folder }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val repository = org.qinyan.rimoat.data.RemoteRepository(context, scope)
        runBlocking { repository.awaitLoaded(); repository.editRoom(null, "客厅") }
        val library = object : org.qinyan.rimoat.data.db.IrCatalog by org.qinyan.rimoat.data.db.IrDatabaseRepository(app) {
            override suspend fun getCategories() = listOf(org.qinyan.rimoat.data.db.IrCategory(1, "风扇", "Fan", "fan"))
            override suspend fun getBrandsForCategory(categoryId: Int, searchQuery: String) =
                listOf(org.qinyan.rimoat.data.db.IrBrand(1, "格力", "Gree", "geli", 1))
        }
        val page = CustomRemoteWizardUiState(
            step = WizardStep.REVIEW,
            category = org.qinyan.rimoat.data.DeviceCategory.FAN,
            applianceType = org.qinyan.rimoat.data.ApplianceType.FAN,
            keyQueue = listOf(
                WizardKeyItem("power", "Power", builtinLabel = "POWER", key = org.qinyan.rimoat.data.ButtonKey.POWER,
                    status = KeyLearnStatus.LEARNED, capturedSignal = signal)
            )
        )
        val vm = CustomRemoteWizardViewModel(
            repository = repository,
            brandLibrary = library,
            savedStateHandle = androidx.lifecycle.SavedStateHandle(
                mapOf("wizard_state" to kotlinx.serialization.json.Json.encodeToString(page))
            ),
            draftFile = java.io.File(folder, "draft.json")
        )
        val store = androidx.lifecycle.ViewModelStore().apply { put("review_flow", vm) }
        var created: org.qinyan.rimoat.data.RemoteProfile? = null
        try {
            compose.setContent {
                IrRemoteTheme(dynamicColor = false, darkTheme = false) {
                    CustomRemoteWizardScreen(vm, {}, { created = it })
                }
            }
            compose.waitForIdle()

            // Default name from appliance type and adaptive side-by-side bottom bar.
            compose.onNodeWithText(app.getString(R.string.screen_category_fan)).assertIsDisplayed()
            val continueBounds = compose.onNodeWithText(app.getString(R.string.screen_continue_learning))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val saveBounds = compose.onNodeWithText(app.getString(R.string.screen_save))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Expected side-by-side bottom actions", kotlin.math.abs(continueBounds.top - saveBounds.top) <= 4f)
            assertTrue("Expected Continue on left of Save", continueBounds.right <= saveBounds.left)
            capture("review_portrait_light_before")

            // Choose custom brand directly from brand picker search.
            compose.onNodeWithText(app.getString(R.string.screen_edit_brand_optional)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_custom_brand)).assertIsDisplayed()
            compose.onNode(hasSetTextAction()).performTextInput("戴森")
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_use_custom_brand, "戴森")).assertIsDisplayed().performClick()
            compose.waitForIdle()

            // Unedited default name updates automatically to "<brand> <appliance>".
            compose.onNodeWithText(
                app.getString(R.string.screen_default_remote_name, "戴森", app.getString(R.string.screen_category_fan))
            ).assertIsDisplayed()
            compose.onNodeWithContentDescription("戴森").assertIsDisplayed()

            // Inline name edit inside preview card.
            compose.onNodeWithText(app.getString(R.string.screen_edit_name)).performClick()
            compose.waitForIdle()
            capture("review_portrait_light_inline_edit")
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput("卧室风扇")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_confirm_name)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText("卧室风扇").assertIsDisplayed()

            // Pick room via dialog (matches ConfirmRemoteView).
            compose.onNodeWithText(app.getString(R.string.screen_edit_room_optional)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText("客厅").performClick()
            compose.onNodeWithText(app.getString(R.string.screen_confirm)).performClick()
            compose.waitForIdle()
            compose.onNodeWithContentDescription(
                app.getString(R.string.screen_remote_room_brand, "客厅", "戴森")
            ).assertIsDisplayed()
            capture("review_portrait_light_after")

            // Clear brand via brand picker keeps custom name untouched.
            compose.onNodeWithText(app.getString(R.string.screen_edit_brand_optional)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(app.getString(R.string.screen_clear_brand)).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText("卧室风扇").assertIsDisplayed()
            assertEquals("", vm.uiState.value.brand)

            // Save remote and verify persisted fields.
            compose.onNodeWithText(app.getString(R.string.screen_save)).performClick()
            compose.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                created != null
            }
            assertEquals("卧室风扇", created?.name)
            assertEquals("客厅", created?.room)
            assertEquals("", created?.brand)
        } finally {
            compose.runOnIdle { store.clear() }
            runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin() }
            repository.close()
            folder.deleteRecursively()
        }
    }
}
