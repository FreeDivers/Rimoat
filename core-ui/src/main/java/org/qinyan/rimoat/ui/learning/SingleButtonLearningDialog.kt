package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.asString
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped



import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.window.DialogProperties
import org.qinyan.rimoat.ui.components.ExpressiveButtonLoadingIndicator
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.isWideLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.InlineNotice
import org.qinyan.rimoat.ui.motion.MotionBasicAlertDialog
import org.qinyan.rimoat.ui.motion.StateFade
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.motion.animateLayoutChange
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningErrorReason
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.LearningTimeoutException
import org.qinyan.rimoat.i18n.toUiText
import org.qinyan.rimoat.ui.HapticHelper
import kotlinx.coroutines.launch

/** Resolves RC5/RC5X/RC6 toggle-bit dual waveforms when present, falling back to [signal] as-is. */
fun resolveDualLearnedCapture(signal: IrSignal.Raw): IrSignalSanitizer.DualCaptureResult {
    val sanitized = IrSignalSanitizer.sanitizeDual(signal).getOrNull()
    return if (sanitized != null && sanitized.hasTogglePair) {
        sanitized
    } else {
        IrSignalSanitizer.DualCaptureResult(primarySignal = signal)
    }
}

/** Applies a learned [signal] to [button], persisting both toggle waveforms and standard carrier frequency when detected. */
fun applySanitizedLearnedSignal(button: RemoteButton, signal: IrSignal.Raw): RemoteButton {
    val dual = resolveDualLearnedCapture(signal)
    return if (dual.hasTogglePair) {
        dual.applyTo(button).copy(matchConclusion = null)
    } else {
        button.withLearnedSignal(signal)
    }
}

fun toggleProtocolShortName(protocol: IrSignalSanitizer.DetectedToggleProtocol): String = when (protocol) {
    IrSignalSanitizer.DetectedToggleProtocol.RC5 -> "RC5"
    IrSignalSanitizer.DetectedToggleProtocol.RC5X -> "RC5X"
    IrSignalSanitizer.DetectedToggleProtocol.RC6_MODE_0 -> "RC6"
}

/**
 * Expressive single-button learning dialog with full lifecycle support:
 * Ready -> Listening (with IrListeningRipple) -> Captured (with IrWaveformPreview + Test-Before-Save)
 * -> Timeout / Error handling.
 *
 * Ensures safe defensive cancellation on dismiss or back press.
 */
@Composable
fun SingleButtonLearningDialog(
    button: RemoteButton,
    learnerManager: IrLearnerManager,
    transmitterManager: IrTransmitterManager,
    onDismissRequest: () -> Unit,
    onSaveLearnedButton: (button: RemoteButton, signal: IrSignal.Raw) -> Unit,
    autoStart: Boolean = false,
    isSaving: Boolean = false,
    saveError: UiText? = null,
    initialCapturedSignal: IrSignal.Raw? = null,
    onCaptureChanged: (IrSignal.Raw?) -> Unit = {},
    @androidx.annotation.StringRes confirmButtonLabelRes: Int = R.string.screen_save_button,
    onSaveDualCapture: ((button: RemoteButton, capture: IrSignalSanitizer.DualCaptureResult) -> Unit)? = null
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val backendState by learnerManager.state.collectAsStateWithLifecycle()
    val initialDualCapture = remember(button.id, initialCapturedSignal) {
        initialCapturedSignal?.let(::resolveDualLearnedCapture)
    }
    var learningState by remember(button.id) {
        mutableStateOf<LearningState>(
            initialDualCapture?.primarySignal?.let { LearningState.Captured(it) } ?: LearningState.Idle
        )
    }
    var capturedDual by remember(button.id) { mutableStateOf(initialDualCapture) }
    var capturedBeforeLearning by remember(button.id) { mutableStateOf<IrSignalSanitizer.DualCaptureResult?>(null) }
    var learningErrorMessage by remember(button.id) { mutableStateOf<UiText?>(null) }
    var learningNotice by remember(button.id) { mutableStateOf<UiText?>(null) }
    var learningJob by remember(button.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var learningEpoch by remember(button.id) { mutableStateOf(0) }
    val learnerType by learnerManager.learnerType.collectAsStateWithLifecycle()
    val forceMockMode by learnerManager.forceMockMode.collectAsStateWithLifecycle()
    val receiveConfirmed by learnerManager.receiveConfirmed.collectAsStateWithLifecycle()
    val isHardwareAvailable by learnerManager.isAvailable.collectAsStateWithLifecycle()

    var isTestingEmit by remember(button.id) { mutableStateOf(false) }
    var testPressIndex by remember(button.id) { mutableStateOf(0) }
    var testFeedbackMessage by remember(button.id) { mutableStateOf<UiText?>(null) }
    var testFeedbackError by remember(button.id) { mutableStateOf(false) }
    var testJob by remember(button.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var testEpoch by remember(button.id) { mutableStateOf(0) }

    fun cancelTest() {
        testEpoch++
        testJob?.cancel()
        testJob = null
        isTestingEmit = false
        testFeedbackMessage = null
        testFeedbackError = false
    }

    fun testEmit(signal: IrSignal.Raw) {
        if (isTestingEmit || isSaving) return
        val epoch = ++testEpoch
        val dual = capturedDual?.takeIf { it.primarySignal == signal } ?: resolveDualLearnedCapture(signal)
        val signalToSend = if (dual.hasTogglePair && (testPressIndex and 1) == 1) {
            dual.alternateSignal ?: dual.primarySignal
        } else {
            dual.primarySignal
        }
        testPressIndex++
        isTestingEmit = true
        learningErrorMessage = null
        testFeedbackError = false
        HapticHelper.performTestEmit(haptic, context)
        testJob = scope.launch {
            try {
                val receipt = transmitterManager.transmitWithReceipt(listOf(signalToSend)).getOrThrow()
                if (epoch == testEpoch) {
                    testFeedbackMessage = if (receipt.simulated) {
                        UiText.Resource(R.string.screen_simulated_send)
                    } else {
                        UiText.Resource(R.string.screen_test_sent)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Exception) {
                if (epoch == testEpoch) {
                    testFeedbackError = true
                    testFeedbackMessage = t.toAppError(R.string.screen_hardware_error)
                        .wrapped(R.string.screen_send_error_t).message
                }
            } finally {
                if (epoch == testEpoch) {
                    isTestingEmit = false
                    testJob = null
                }
            }
        }
    }

    fun restoreCapturedOr(
        fallbackState: LearningState,
        previous: IrSignalSanitizer.DualCaptureResult?,
        errorMessage: UiText?
    ) {
        learningErrorMessage = errorMessage
        if (previous != null) {
            capturedDual = previous
            onCaptureChanged(previous.primarySignal)
            learningState = LearningState.Captured(previous.primarySignal)
        } else {
            capturedDual = null
            learningState = fallbackState
        }
    }

    fun handleLearningFailure(error: Throwable, previous: IrSignalSanitizer.DualCaptureResult?) {
        val observed = arrayOf(learnerManager.state.value, learnerManager.activeLearner.value.state.value)
        when {
            isLearningTimeout(error, *observed) -> {
                restoreCapturedOr(fallbackState = LearningState.Timeout, previous = previous, errorMessage = null)
                learningNotice = if (previous != null) UiText.Resource(R.string.learning_rerecord_timeout_retained) else null
            }
            error is kotlinx.coroutines.CancellationException -> restoreCapturedOr(
                fallbackState = LearningState.Idle,
                previous = previous,
                errorMessage = null
            )
            else -> restoreCapturedOr(
                fallbackState = LearningState.Error(reason = LearningErrorReason.UNKNOWN, cause = error),
                previous = previous,
                errorMessage = formatSingleButtonLearningError(error)
            )
        }
    }

    fun cancelLearning() {
        learningEpoch++
        learningJob?.cancel()
        learningJob = null
        learnerManager.cancel()
        val previous = capturedBeforeLearning
        capturedBeforeLearning = null
        learningErrorMessage = null
        learningNotice = null
        if (previous != null) {
            capturedDual = previous
            onCaptureChanged(previous.primarySignal)
            learningState = LearningState.Captured(previous.primarySignal)
        } else if (learningState is LearningState.Listening) {
            learningState = LearningState.Idle
        }
    }

    fun startLearning() {
        if (isSaving || isTestingEmit || learningJob?.isActive == true) return
        val previous = (learningState as? LearningState.Captured)?.signal?.let { currentSignal ->
            capturedDual?.takeIf { it.primarySignal == currentSignal } ?: resolveDualLearnedCapture(currentSignal)
        } ?: capturedBeforeLearning
        cancelLearning()
        capturedBeforeLearning = previous
        val epoch = ++learningEpoch
        learningErrorMessage = null
        testFeedbackMessage = null
        testFeedbackError = false
        learningState = LearningState.Listening(30, 30)
        HapticHelper.performStartListening(haptic, context)
        learningJob = scope.launch {
            try {
                val result = learnerManager.startLearning(timeoutSeconds = 30)
                if (epoch == learningEpoch) {
                    val savedPrevious = capturedBeforeLearning
                    capturedBeforeLearning = null
                    result.fold(
                        onSuccess = { signal ->
                            val dual = resolveDualLearnedCapture(signal)
                            capturedDual = dual
                            testPressIndex = 0
                            learningErrorMessage = null
                            onCaptureChanged(dual.primarySignal)
                            learningState = LearningState.Captured(dual.primarySignal)
                        },
                        onFailure = { error -> handleLearningFailure(error, savedPrevious) }
                    )
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                if (epoch == learningEpoch) {
                    val savedPrevious = capturedBeforeLearning
                    capturedBeforeLearning = null
                    handleLearningFailure(e, savedPrevious)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == learningEpoch) {
                    val savedPrevious = capturedBeforeLearning
                    capturedBeforeLearning = null
                    handleLearningFailure(e, savedPrevious)
                }
            }
        }
    }

    LaunchedEffect(backendState) {
        if (learningJob?.isActive == true && backendState is LearningState.Listening) learningState = backendState
    }

    DisposableEffect(button.id) {
        if (autoStart) startLearning()
        onDispose { cancelTest(); cancelLearning() }
    }
    org.qinyan.rimoat.ui.CancelOperationsOnStop {
        if (learningJob?.isActive == true) cancelLearning()
        cancelTest()
    }

    // Trigger haptics only when a fresh signal is captured in this dialog session.
    var lastHapticSignal by remember(button.id) { mutableStateOf(initialDualCapture?.primarySignal) }
    LaunchedEffect(learningState) {
        val captured = (learningState as? LearningState.Captured)?.signal
        if (captured != null && captured !== lastHapticSignal) {
            lastHapticSignal = captured
            HapticHelper.performCaptured(haptic, context)
        }
    }

    SingleButtonLearningDialogContent(
        button = button,
        state = learningState,
        isTesting = isTestingEmit,
        testFeedbackMessage = testFeedbackMessage,
        testFeedbackError = testFeedbackError,
        learningErrorMessage = learningErrorMessage,
        learningNotice = learningNotice,
        isSaving = isSaving,
        saveError = saveError,
        learnerType = learnerType,
        receiveConfirmed = receiveConfirmed,
        isHardwareAvailable = isHardwareAvailable,
        onDisableMockMode = if (forceMockMode) ({ cancelLearning(); learnerManager.setForceMockMode(false) }) else null,
        onEnableMockMode = {
            learnerManager.setForceMockMode(true)
            startLearning()
        },
        onStartLearning = { startLearning() },
        onCancelLearning = {
            HapticHelper.performSelection(haptic, context)
            cancelLearning()
        },
        onTestEmit = { testEmit(it) },
        onSave = { signal ->
            HapticHelper.performSelection(haptic, context)
            val dual = capturedDual?.takeIf { it.primarySignal == signal } ?: resolveDualLearnedCapture(signal)
            val updatedButton = if (dual.hasTogglePair) dual.applyTo(button) else button
            if (onSaveDualCapture != null) {
                onSaveDualCapture(updatedButton, dual)
            } else {
                onSaveLearnedButton(updatedButton, dual.primarySignal)
            }
        },
        onDismiss = {
            if (!isSaving) { cancelTest(); cancelLearning(); onDismissRequest() }
        },
        confirmButtonLabelRes = confirmButtonLabelRes
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun SingleButtonLearningDialogContent(
    button: RemoteButton,
    state: LearningState,
    isTesting: Boolean,
    testFeedbackMessage: UiText? = null,
    learnerType: LearnerType = LearnerType.NONE,
    isHardwareAvailable: Boolean = false,
    onEnableMockMode: () -> Unit = {},
    onDisableMockMode: (() -> Unit)? = null,
    onStartLearning: () -> Unit,
    onCancelLearning: () -> Unit,
    onTestEmit: (IrSignal.Raw) -> Unit,
    onSave: (IrSignal.Raw) -> Unit,
    onDismiss: () -> Unit,
    isSaving: Boolean = false,
    saveError: UiText? = null,
    receiveConfirmed: Boolean = false,
    testFeedbackError: Boolean = false,
    learningErrorMessage: UiText? = null,
    learningNotice: UiText? = null,
    @androidx.annotation.StringRes confirmButtonLabelRes: Int = R.string.screen_save_button
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val window = LocalWindowInfo.current.containerSize
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val availableWidth = with(density) {
        (window.width - safeInsets.getLeft(this, direction) - safeInsets.getRight(this, direction))
            .coerceAtLeast(0).toDp()
    }
    val availableHeight = with(density) {
        (window.height - safeInsets.getTop(this) - safeInsets.getBottom(this)).coerceAtLeast(0).toDp()
    }
    val splitDialog = isWideLayout(availableWidth, availableHeight)
    val buttonLabel = localizedButtonLabel(button, LocalContext.current)
    val actionsEnabled = !isSaving && !isTesting
    val fastFadeSpec = AppMotion.current.fastEffectsSpec<Float>()
    MotionBasicAlertDialog(
        onDismissRequest = onDismiss,
        modifier = (if (splitDialog) Modifier.widthIn(max = 960.dp).fillMaxWidth(.96f) else Modifier)
            .heightIn(max = availableHeight),
        properties = DialogProperties(usePlatformDefaultWidth = !splitDialog),
        animateSize = false
    ) {
        Surface(shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
            org.qinyan.rimoat.ui.theme.SilenceWindowClickSounds()
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    stringResource(R.string.screen_learn_button_title, buttonLabel),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() }
                )
                val hardware: @Composable () -> Unit = {
                    HardwareStatusBanner(learnerType, isHardwareAvailable, onEnableMockMode,
                        receiveConfirmed = receiveConfirmed, onDisableMockMode = onDisableMockMode,
                        enabled = actionsEnabled)
                }
                val captureDetails: @Composable () -> Unit = {
                    InlineNotice(saveError?.takeUnless { (state as? LearningState.Captured)?.signal?.isDemo == true }) {
                        LearningDialogMessage(it, error = true)
                    }
                    StateSwap(
                        target = state,
                        contentKey = { it::class },
                        enterSpec = fastFadeSpec,
                        crossfade = false
                    ) { visibleState ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when (visibleState) {
                                is LearningState.Idle -> if (isHardwareAvailable) {
                                    Text(
                                        text = stringResource(R.string.screen_awaiting_record),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    )
                                }
                                is LearningState.Listening -> Row(
                                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        if (learnerType == LearnerType.MOCK) stringResource(R.string.screen_simulated_receive)
                                        else stringResource(R.string.screen_press_original_button, buttonLabel),
                                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    IrListeningRipple(remainingSeconds = visibleState.remainingSeconds,
                                        totalSeconds = visibleState.totalSeconds)
                                }
                                is LearningState.Captured -> {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            stringResource(if (visibleState.signal.isDemo) R.string.learning_demo_rerecord
                                                else R.string.screen_signal_received),
                                            style = MaterialTheme.typography.bodyLarge,
                                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                        )
                                        TextButton(
                                            onClick = onStartLearning,
                                            shapes = ButtonDefaults.shapes(),
                                            enabled = isHardwareAvailable && actionsEnabled,
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.screen_rerecord))
                                        }
                                    }
                                    val detectedToggle = remember(visibleState.signal) {
                                        IrSignalSanitizer.detectToggleProtocol(visibleState.signal.patternMicros)
                                    }
                                    val toggleBadge = detectedToggle?.let {
                                        stringResource(R.string.learning_toggle_pair_badge, toggleProtocolShortName(it.protocol))
                                    }
                                    IrWaveformPreview(
                                        signal = visibleState.signal,
                                        toggleProtocolBadge = toggleBadge
                                    )
                                    InlineNotice(learningNotice) { LearningDialogMessage(it) }
                                    InlineNotice(testFeedbackMessage?.let { it to testFeedbackError }) { (msg, isError) ->
                                        LearningDialogMessage(msg, error = isError)
                                    }
                                    InlineNotice(learningErrorMessage) { LearningDialogMessage(it, error = true) }
                                }
                                is LearningState.Timeout -> LearningDialogMessage(
                                    UiText.Resource(R.string.screen_no_valid_ir), error = true)
                                is LearningState.Error -> LearningDialogMessage(
                                    learningErrorMessage
                                        ?: visibleState.takeIf {
                                            it.reason != LearningErrorReason.UNKNOWN || !it.customMessage.isNullOrBlank()
                                        }?.toUiText()
                                        ?: visibleState.cause?.let(::formatSingleButtonLearningError)
                                        ?: UiText.Resource(R.string.screen_learn_failed),
                                    error = true
                                )
                            }
                        }
                    }
                }
                if (splitDialog) {
                    TwoPaneLayout(Modifier.weight(1f), primaryFraction = .4f,
                        contentPadding = PaddingValues(0.dp), primary = {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { hardware() }
                        }, secondary = {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .testTag("single_learning_details"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                captureDetails()
                            }
                        })
                } else {
                    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                        .testTag("single_learning_details"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        hardware()
                        captureDetails()
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth().animateLayoutChange().testTag("single_learning_actions"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(onDismiss, shapes = ButtonDefaults.shapes(), enabled = !isSaving,
                        modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_close)) }
                    when (state) {
                        is LearningState.Captured -> {
                            val testLabel = stringResource(R.string.screen_test_transmit)
                            val testingLabel = stringResource(R.string.screen_testing_transmit)
                            FilledTonalButton(onClick = { onTestEmit(state.signal) }, shapes = ButtonDefaults.shapes(),
                                enabled = actionsEnabled, modifier = Modifier.heightIn(min = 48.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    // Reserve the widest label + icon slot so testing toggles never shift sibling buttons.
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.alpha(0f).clearAndSetSemantics {}
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(testLabel)
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.alpha(0f).clearAndSetSemantics {}
                                    ) {
                                        ExpressiveButtonLoadingIndicator()
                                        Spacer(Modifier.width(8.dp))
                                        Text(testingLabel)
                                    }
                                    StateFade(isTesting) { testing ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (testing) ExpressiveButtonLoadingIndicator()
                                            else Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text(if (testing) testingLabel else testLabel)
                                        }
                                    }
                                }
                            }
                            Button(onClick = { onSave(state.signal) }, shapes = ButtonDefaults.shapes(),
                                enabled = actionsEnabled && !state.signal.isDemo, modifier = Modifier.heightIn(min = 48.dp)) {
                                if (isSaving) {
                                    ExpressiveButtonLoadingIndicator()
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(stringResource(if (isSaving) R.string.screen_saving_progress else confirmButtonLabelRes))
                            }
                        }
                        is LearningState.Listening -> TextButton(onCancelLearning, shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.screen_cancel_receive)) }
                        else -> Button(onStartLearning, shapes = ButtonDefaults.shapes(),
                            enabled = isHardwareAvailable && actionsEnabled, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(if (state is LearningState.Idle) R.string.screen_start_record else R.string.screen_retry))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LearningDialogMessage(message: UiText, error: Boolean = false) {
    Text(message.asString(), style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

fun isLearningTimeout(
    error: Throwable,
    vararg observedStates: LearningState
): Boolean =
    error is LearningTimeoutException ||
        error is java.util.concurrent.TimeoutException ||
        error is kotlinx.coroutines.TimeoutCancellationException ||
        observedStates.any { it is LearningState.Timeout }

@androidx.annotation.VisibleForTesting
fun formatSingleButtonLearningError(error: Throwable): UiText {
    val mapped = error.toAppError(R.string.screen_learn_failed)
    return if (mapped.message == UiText.Resource(R.string.screen_learn_failed)) {
        mapped.message
    } else {
        mapped.wrapped(R.string.screen_learning_error_e).message
    }
}
