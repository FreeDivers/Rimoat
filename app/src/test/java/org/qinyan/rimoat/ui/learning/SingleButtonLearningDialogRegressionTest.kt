package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.rules.ErrorCollector
import org.qinyan.rimoat.testing.collectScreenshotDifference
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.testing.attachTestReceiver
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.MockIrLearner
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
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
class SingleButtonLearningDialogRegressionTest {

    @get:Rule val screenshotDifferences = ErrorCollector()

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )
    private val button = RemoteButton("power", "电源")
    private val originalSignal = IrSignal.Raw(38000, intArrayOf(9000, 4500, 560, 560, 560, 1690))

    private fun capture(name: String) {
        compose.waitForIdle()
        screenshotDifferences.collectScreenshotDifference {
            compose.onNode(isDialog()).captureRoboImage(
                "src/test/screenshots/single_button_learning_$name.webp", roborazziOptions = options)
        }
    }

    @Test
    fun demoRemainsPreviewOnlyAfterExitAndRecreationUntilHardwareRerecord() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(null, scope).apply {
            setForceMockMode(true)
            attachTestReceiver(originalSignal)
            mockLearner.triggerManualSignal(originalSignal)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        val generation = mutableIntStateOf(0)
        var captured: IrSignal.Raw? = null
        val saves = mutableListOf<IrSignal.Raw>()
        val existing = button.copy(rawPattern = listOf(8000, 4000, 500, 500))
        val save = app.getString(R.string.screen_save_button)
        val previewStatus = app.getString(R.string.learning_demo_rerecord)
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    key(generation.intValue) {
                        SingleButtonLearningDialog(existing, learner, transmitter, {}, { _, signal -> saves += signal },
                            initialCapturedSignal = captured, onCaptureChanged = { captured = it })
                    }
                }
            }
            compose.onNodeWithText(app.getString(R.string.screen_start_record)).assertIsEnabled()
            capture("demo_before")
            compose.onNodeWithText(app.getString(R.string.screen_start_record)).performTouchInput { click() }
            compose.waitUntil(5_000) { captured?.captureSource == CaptureSource.DEMO }
            compose.onNodeWithText(previewStatus).assertIsDisplayed()
            compose.onNodeWithText(save).assertIsNotEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_test_transmit)).assertIsEnabled()
            capture("demo_captured")
            compose.onNodeWithContentDescription(app.getString(R.string.screen_receive_settings)).performClick()
            compose.onNodeWithText(app.getString(R.string.screen_exit_demo)).performClick()
            compose.waitUntil(5_000) { learner.learnerType.value == LearnerType.USB_TIQIAA }
            compose.runOnIdle { generation.intValue++ }
            compose.onNodeWithText(previewStatus).assertIsDisplayed()
            compose.onNodeWithText(save).assertIsNotEnabled().performTouchInput { click() }
            compose.runOnIdle { assertTrue(saves.isEmpty()) }
            capture("demo_restored")
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performTouchInput { click() }
            compose.waitUntil(5_000) { captured?.captureSource == CaptureSource.HARDWARE }
            compose.onNodeWithText(previewStatus).assertDoesNotExist()
            compose.onNodeWithText(save).assertIsEnabled()
            capture("hardware_rerecorded")
            compose.onNodeWithText(save).performTouchInput { click() }
            compose.runOnIdle {
                assertEquals(listOf(originalSignal.copy(captureSource = CaptureSource.HARDWARE)), saves)
            }
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun rerecordCancelRestoresPreviousCapturedSignal() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulatedDelayMs(5_000)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        var capturedInHost: IrSignal.Raw? = originalSignal
        var savedSignal: IrSignal.Raw? = null
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(
                        button = button,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, signal -> savedSignal = signal },
                        initialCapturedSignal = originalSignal,
                        onCaptureChanged = { capturedInHost = it }
                    )
                }
            }
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performClick()
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_cancel_receive)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.screen_cancel_receive)).performClick()
            compose.waitForIdle()

            assertEquals(originalSignal, capturedInHost)
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsDisplayed().assertIsEnabled().performClick()
            assertEquals(originalSignal, savedSignal)
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun rerecordStopRestoresPreviousCapturedSignal() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulatedDelayMs(5_000)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        var capturedInHost: IrSignal.Raw? = originalSignal
        try {
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        SingleButtonLearningDialog(
                            button = button,
                            learnerManager = learner,
                            transmitterManager = transmitter,
                            onDismissRequest = {},
                            onSaveLearnedButton = { _, _ -> },
                            initialCapturedSignal = originalSignal,
                            onCaptureChanged = { capturedInHost = it }
                        )
                    }
                }
            }
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performClick()
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_cancel_receive)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnUiThread {
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            compose.waitForIdle()

            assertEquals(originalSignal, capturedInHost)
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsDisplayed().assertIsEnabled()
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun rerecordTimeoutRestoresPreviousCapturedSignalAndShowsTimeoutNotice() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulationMode(MockIrLearner.SimulationMode.TIMEOUT)
            mockLearner.setSimulatedDelayMs(0)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        var capturedInHost: IrSignal.Raw? = originalSignal
        var savedSignal: IrSignal.Raw? = null
        var noticeColor = androidx.compose.ui.graphics.Color.Unspecified
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    noticeColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                    SingleButtonLearningDialog(
                        button = button,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, signal -> savedSignal = signal },
                        initialCapturedSignal = originalSignal,
                        onCaptureChanged = { capturedInHost = it }
                    )
                }
            }
            capture("rerecord_timeout_before")
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performTouchInput { click() }
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(app.getString(R.string.learning_rerecord_timeout_retained)).fetchSemanticsNodes().isNotEmpty()
            }

            assertEquals(originalSignal, capturedInHost)
            compose.onNodeWithText(app.getString(R.string.learning_rerecord_timeout_retained)).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_no_valid_ir)).assertDoesNotExist()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(app.getString(R.string.learning_rerecord_timeout_retained))
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(noticeColor, layouts.single().layoutInput.style.color)
            capture("rerecord_timeout_restored")
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).performClick()
            assertEquals(originalSignal, savedSignal)
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun rerecordFailureRestoresPreviousCapturedSignalAndFormatsLocalizedError() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulationMode(MockIrLearner.SimulationMode.ERROR)
            mockLearner.setSimulatedDelayMs(0)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        var capturedInHost: IrSignal.Raw? = originalSignal
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(
                        button = button,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, _ -> },
                        initialCapturedSignal = originalSignal,
                        onCaptureChanged = { capturedInHost = it }
                    )
                }
            }
            val expectedError = app.getString(
                R.string.screen_learning_error_e,
                app.getString(R.string.msg_mock_failure)
            )
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).performClick()
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
            }

            assertEquals(originalSignal, capturedInHost)
            compose.onNodeWithText(expectedError).assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsDisplayed().assertIsEnabled()
            capture("rerecord_error_restored")
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun initialFailureDisplaysLocalizedErrorWrapperInsteadOfRawMessage() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulationMode(MockIrLearner.SimulationMode.ERROR)
            mockLearner.setSimulatedDelayMs(0)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(
                        button = button,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, _ -> },
                        autoStart = true
                    )
                }
            }
            val expectedError = app.getString(
                R.string.screen_learning_error_e,
                app.getString(R.string.msg_mock_failure)
            )
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(expectedError).assertIsDisplayed()
            capture("initial_error")
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun firstTimeoutShowsErrorAndRetryWithoutRetainedSignal() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply {
            setForceMockMode(true)
            mockLearner.setSimulationMode(MockIrLearner.SimulationMode.TIMEOUT)
            mockLearner.setSimulatedDelayMs(0)
        }
        val transmitter = IrTransmitterManager(app, scope).apply { setForceMockMode(true) }
        var captures = 0
        var errorColor = androidx.compose.ui.graphics.Color.Unspecified
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    errorColor = androidx.compose.material3.MaterialTheme.colorScheme.error
                    SingleButtonLearningDialog(button, learner, transmitter, {}, { _, _ -> },
                        onCaptureChanged = { captures++ })
                }
            }
            capture("first_timeout_before")
            compose.onNodeWithText(app.getString(R.string.screen_start_record)).performTouchInput { click() }
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(app.getString(R.string.screen_no_valid_ir)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(app.getString(R.string.screen_retry)).assertIsEnabled().assertIsDisplayed()
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.learning_rerecord_timeout_retained)).assertDoesNotExist()
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(app.getString(R.string.screen_no_valid_ir))
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(errorColor, layouts.single().layoutInput.style.color)
            assertEquals(0, captures)
            capture("first_timeout_failed")
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun timeoutDetectionDoesNotDependOnMessageText() {
        assertTrue(isLearningTimeout(java.util.concurrent.TimeoutException("custom reason"), LearningState.Idle))
        assertTrue(isLearningTimeout(org.qinyan.rimoat.hardware.learning.LearningTimeoutException("timed out"), LearningState.Idle))
        assertTrue(isLearningTimeout(Exception("custom localized text"), LearningState.Timeout))
        assertFalse(
            isLearningTimeout(
                IllegalStateException("Device timed out during handshake"),
                LearningState.Error("Device timed out during handshake")
            )
        )
    }

    @Test
    fun errorFormattingUsesResourceInsteadOfDynamicExceptionText() {
        AppStrings.initialize(app)
        val blankError = formatSingleButtonLearningError(IllegalStateException("   "))
        assertEquals(UiText.Resource(R.string.screen_learn_failed), blankError)
        assertEquals(app.getString(R.string.screen_learn_failed), blankError.resolve(app))

        val detailedError = formatSingleButtonLearningError(IllegalStateException("Device disconnected"))
        assertEquals(UiText.Resource(R.string.screen_learn_failed), detailedError)
        assertFalse(detailedError.resolve(app).contains("Device disconnected"))

        val typedError = formatSingleButtonLearningError(SecurityException("Permission missing"))
        assertEquals(
            UiText.resource(R.string.screen_learning_error_e, UiText.Resource(R.string.error_permission_denied)),
            typedError
        )
    }

    @Test
    fun saveErrorAcceptsUiTextResourceAndRendersWithoutLeakingRawText() {
        AppStrings.initialize(app)
        val saveError = org.qinyan.rimoat.i18n.UiText.resource(
            R.string.msg_captured_save_failed,
            org.qinyan.rimoat.i18n.UiText.Resource(R.string.error_storage_full)
        )
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                SingleButtonLearningDialogContent(
                    button = button,
                    state = LearningState.Captured(originalSignal),
                    isTesting = false,
                    learnerType = org.qinyan.rimoat.hardware.learning.LearnerType.MOCK,
                    isHardwareAvailable = true,
                    onStartLearning = {},
                    onCancelLearning = {},
                    onTestEmit = {},
                    onSave = {},
                    onDismiss = {},
                    saveError = saveError
                )
            }
        }
        compose.onNodeWithText(saveError.resolve(app)).assertIsDisplayed()
        capture("save_error")
    }

    @Test
    fun rapidTestEmitClicksOnlyTransmitOnceAndRejectReentry() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply { setForceMockMode(true) }
        val transmitter = IrTransmitterManager(app, scope).apply {
            setForceMockMode(true)
            mockTransmitter.simulateDelayMs = 250
        }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(
                        button = button,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, _ -> },
                        initialCapturedSignal = originalSignal
                    )
                }
            }
            val testButtonText = app.getString(R.string.screen_test_transmit)
            val testingText = app.getString(R.string.screen_testing_transmit)
            val simulatedText = app.getString(R.string.screen_simulated_send)
            compose.onNodeWithText(testButtonText).assertIsDisplayed().assertIsEnabled()
            capture("test_emit_before")

            // Invoke twice before recomposition disables the button or the launched coroutine starts.
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText(testButtonText).performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText(testButtonText).performSemanticsAction(SemanticsActions.OnClick)
            compose.mainClock.autoAdvance = true

            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(testingText).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(testingText).assertIsDisplayed().assertIsNotEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_save_button)).assertIsNotEnabled()
            compose.onNodeWithText(app.getString(R.string.screen_rerecord)).assertIsNotEnabled()
            capture("test_emit_testing")

            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(simulatedText).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(testButtonText).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(simulatedText).assertIsDisplayed()
            compose.onNodeWithText(testButtonText).assertIsEnabled()
            assertEquals(1, transmitter.mockTransmitter.transmitCount.value)
            capture("test_emit_completed")
        } finally {
            compose.mainClock.autoAdvance = true
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun testEmitIsDisabledAndIgnoredWhileSaving() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply { setForceMockMode(true) }
        val transmitter = IrTransmitterManager(app, scope).apply {
            setForceMockMode(true)
            mockTransmitter.simulateDelayMs = 20
        }
        try {
            compose.setContent {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    SingleButtonLearningDialog(
                        button = button,
                        learnerManager = learner,
                        transmitterManager = transmitter,
                        onDismissRequest = {},
                        onSaveLearnedButton = { _, _ -> },
                        isSaving = true,
                        initialCapturedSignal = originalSignal
                    )
                }
            }
            val testButtonText = app.getString(R.string.screen_test_transmit)
            compose.onNodeWithText(testButtonText).assertIsDisplayed().assertIsNotEnabled()
            compose.onNodeWithText(testButtonText).performTouchInput { click() }
            compose.waitForIdle()

            assertEquals(0, transmitter.mockTransmitter.transmitCount.value)
            compose.onNodeWithText(app.getString(R.string.screen_testing_transmit)).assertDoesNotExist()
            compose.onNodeWithText(app.getString(R.string.screen_simulated_send)).assertDoesNotExist()
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }

    @Test
    fun stopDuringTestEmitCancelsInFlightEpochAndAllowsCleanRetry() {
        AppStrings.initialize(app)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learner = IrLearnerManager(app, scope).apply { setForceMockMode(true) }
        val transmitter = IrTransmitterManager(app, scope).apply {
            setForceMockMode(true)
            mockTransmitter.simulateDelayMs = 5_000
        }
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        try {
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                        SingleButtonLearningDialog(
                            button = button,
                            learnerManager = learner,
                            transmitterManager = transmitter,
                            onDismissRequest = {},
                            onSaveLearnedButton = { _, _ -> },
                            initialCapturedSignal = originalSignal
                        )
                    }
                }
            }
            val testButtonText = app.getString(R.string.screen_test_transmit)
            val testingText = app.getString(R.string.screen_testing_transmit)
            val simulatedText = app.getString(R.string.screen_simulated_send)

            compose.onNodeWithText(testButtonText).performClick()
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText(testingText).fetchSemanticsNodes().isNotEmpty()
            }

            compose.runOnUiThread {
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            compose.waitForIdle()

            compose.onNodeWithText(testingText).assertDoesNotExist()
            compose.onNodeWithText(simulatedText).assertDoesNotExist()
            compose.onNodeWithText(testButtonText).assertIsDisplayed().assertIsEnabled()
            assertEquals(0, transmitter.mockTransmitter.transmitCount.value)

            compose.runOnUiThread {
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
                owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            transmitter.mockTransmitter.simulateDelayMs = 20
            compose.onNodeWithText(testButtonText).performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(simulatedText).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(testButtonText).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(simulatedText).assertIsDisplayed()
            compose.onNodeWithText(testButtonText).assertIsEnabled()
            assertEquals(1, transmitter.mockTransmitter.transmitCount.value)
        } finally {
            learner.cancel()
            learner.unregisterReceiver()
            transmitter.release()
            scope.cancel()
        }
    }
}
