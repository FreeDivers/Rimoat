package org.qinyan.rimoat.ui.learning

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitFailureReason
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

/** Owns the in-flight capture and test send for one wizard, including cancellation fences. */
internal class WizardSignalSession(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<CustomRemoteWizardUiState>,
    private val learnerManager: IrLearnerManager?,
    private val transmitterManager: IrTransmitterManager?
) {
    private var activeLearningJob: Job? = null
    @Volatile
    private var activeLearnerManager: IrLearnerManager? = null
    private var learningEpoch = 0
    private var keyBeforeLearning: WizardKeyItem? = null
    private var testJob: Job? = null
    private var testEpoch = 0
    private var lastTestedKeyId: String? = null
    private var testPressIndex = 0

    private val feedbackOwner = UUID.randomUUID().toString()
    private val _feedback = MutableStateFlow<TransmitLog?>(null)
    val lastTransmitLog: StateFlow<TransmitLog?> = _feedback.asStateFlow()

    init {
        transmitterManager?.let { tm ->
            scope.launch {
                tm.lastTransmitLog.collect { log ->
                    if (log?.ownerId == feedbackOwner) _feedback.value = log
                }
            }
        }
    }

    fun dismissFeedback(log: TransmitLog) {
        _feedback.compareAndSet(log, null)
    }

    fun startLearningCurrentKey() {
        if (state.value.step != WizardStep.LEARNING || state.value.isTestingTransmit) return
        if (state.value.currentKey?.status == KeyLearnStatus.LEARNING) return
        val currentKey = state.value.currentKey ?: return
        cancelCurrentKeyLearning()
        keyBeforeLearning = currentKey
        val epoch = ++learningEpoch
        state.update { current ->
            val updatedKey = currentKey.copy(status = KeyLearnStatus.LEARNING)
            current.copy(
                keyQueue = current.keyQueue.map { if (it.id == currentKey.id) updatedKey else it },
                errorMessage = null,
                learningNotice = null
            )
        }

        fun restoreAfterFailure(error: Throwable) {
            if (epoch != learningEpoch) return
            val timeout = isLearningTimeout(
                error,
                learnerManager?.state?.value ?: LearningState.Idle,
                learnerManager?.activeLearner?.value?.state?.value ?: LearningState.Idle
            )
            val retained = timeout && currentKey.capturedSignal != null
            val restored = if (retained) currentKey.copy(status = KeyLearnStatus.CAPTURED) else currentKey
            state.update { current ->
                if (current.step != WizardStep.LEARNING || current.currentKey?.id != currentKey.id) return@update current
                current.copy(
                    keyQueue = current.keyQueue.map { if (it.id == currentKey.id) restored else it },
                    learningNotice = if (retained) UiText.Resource(R.string.learning_rerecord_timeout_retained) else null,
                    errorMessage = when {
                        retained -> null
                        timeout -> UiText.Resource(R.string.screen_learn_timeout)
                        error is CancellationException -> null
                        else -> error.toAppError(R.string.screen_learn_failed).wrapped(R.string.screen_learning_error_e).message
                    }
                )
            }
        }

        activeLearningJob = scope.launch {
            try {
                val lm = learnerManager
                if (lm == null) {
                    if (epoch == learningEpoch) state.update { current ->
                        if (current.step != WizardStep.LEARNING || current.currentKey?.id != currentKey.id) return@update current
                        current.copy(
                            keyQueue = current.keyQueue.map { if (it.id == currentKey.id) currentKey else it },
                            errorMessage = UiText.resource(R.string.screen_learning_error_e, UiText.Resource(R.string.screen_receiver_unavailable))
                        )
                    }
                    return@launch
                }
                if (epoch != learningEpoch) return@launch
                activeLearnerManager = lm
                if (epoch != learningEpoch) {
                    if (activeLearnerManager === lm) activeLearnerManager = null
                    return@launch
                }
                val result = lm.startLearning(timeoutSeconds = 30)
                if (epoch != learningEpoch) return@launch
                result.fold(onSuccess = { rawSignal ->
                    val dual = resolveDualLearnedCapture(rawSignal)
                    val primary = dual.primarySignal
                    state.update { current ->
                        if (current.step != WizardStep.LEARNING || current.currentKey?.id != currentKey.id) return@update current
                        val item = currentKey.copy(
                            status = KeyLearnStatus.CAPTURED,
                            capturedSignal = primary,
                            alternateSignal = dual.alternateSignal,
                            detectedToggleProtocol = dual.detectedToggle?.protocol?.let(::toggleProtocolShortName),
                            pulseCount = primary.patternMicros.size,
                            durationMs = primary.patternMicros.sumOf { kotlin.math.abs(it.toLong()) } / 1000.0
                        )
                        current.copy(
                            keyQueue = current.keyQueue.map { if (it.id == item.id) item else it },
                            errorMessage = null,
                            learningNotice = null
                        )
                    }
                    lastTestedKeyId = currentKey.id
                    testPressIndex = 0
                }, onFailure = ::restoreAfterFailure)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                restoreAfterFailure(e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                restoreAfterFailure(e)
            } finally {
                if (epoch == learningEpoch) {
                    activeLearningJob = null
                    activeLearnerManager = null
                    keyBeforeLearning = null
                }
            }
        }
    }

    /** Captures a single IR frame outside the key queue (used by AC quick-match). */
    fun captureSingleFrame(
        timeoutSeconds: Int = 30,
        onResult: suspend (Result<IrSignal.Raw>) -> Unit
    ) {
        cancelCurrentKeyLearning()
        cancelTest()
        val epoch = ++learningEpoch
        activeLearningJob = scope.launch {
            try {
                val lm = learnerManager
                if (lm == null) {
                    if (epoch == learningEpoch) {
                        onResult(Result.failure(IllegalStateException("IR receiver unavailable")))
                    }
                    return@launch
                }
                if (epoch != learningEpoch) return@launch
                activeLearnerManager = lm
                if (epoch != learningEpoch) {
                    if (activeLearnerManager === lm) activeLearnerManager = null
                    return@launch
                }
                val result = lm.startLearning(timeoutSeconds = timeoutSeconds)
                if (epoch != learningEpoch) return@launch
                onResult(result.map { raw -> resolveDualLearnedCapture(raw).primarySignal })
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                if (epoch == learningEpoch) onResult(Result.failure(e))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == learningEpoch) onResult(Result.failure(e))
            } finally {
                if (epoch == learningEpoch) {
                    activeLearningJob = null
                    activeLearnerManager = null
                }
            }
        }
    }

    fun cancelOwnedLearning() {
        learningEpoch++
        activeLearningJob?.cancel()
        activeLearningJob = null
        val ownedLearner = activeLearnerManager
        activeLearnerManager = null
        ownedLearner?.cancel()
        keyBeforeLearning = null
    }

    fun cancelCurrentKeyLearning() {
        learningEpoch++
        activeLearningJob?.cancel()
        activeLearningJob = null
        val ownedLearner = activeLearnerManager
        activeLearnerManager = null
        ownedLearner?.cancel()
        state.update { current ->
            val key = current.currentKey ?: return@update current
            if (key.status != KeyLearnStatus.LEARNING) return@update current.copy(learningNotice = null)
            val updatedKey = keyBeforeLearning?.takeIf { it.id == key.id }
                ?: key.copy(status = if (key.capturedSignal == null) KeyLearnStatus.PENDING else KeyLearnStatus.CAPTURED)
            current.copy(
                keyQueue = current.keyQueue.map { if (it.id == key.id) updatedKey else it },
                errorMessage = null,
                learningNotice = null
            )
        }
        keyBeforeLearning = null
    }

    fun cancelTest() {
        testEpoch++
        testJob?.cancel()
        testJob = null
        state.update { it.copy(isTestingTransmit = false) }
    }

    fun testTransmitCurrentKey() {
        if (state.value.isTestingTransmit) return
        val key = state.value.currentKey ?: return
        val primary = key.capturedSignal ?: return
        val alternate = key.alternateSignal
        if (lastTestedKeyId != key.id) {
            lastTestedKeyId = key.id
            testPressIndex = 0
        }
        val signal = if (alternate != null && (testPressIndex and 1) == 1) alternate else primary
        testPressIndex++
        val epoch = ++testEpoch
        state.update { it.copy(isTestingTransmit = true) }
        testJob = scope.launch {
            try {
                val tm = transmitterManager
                if (tm == null) {
                    if (epoch == testEpoch) {
                        _feedback.value = TransmitLog(
                            transmitterType = TransmitterType.MOCK,
                            signal = signal,
                            isSuccess = false,
                            ownerId = feedbackOwner,
                            failureReason = TransmitFailureReason.HARDWARE_ERROR
                        )
                    }
                    return@launch
                }
                val previousLog = tm.lastTransmitLog.value
                val result = tm.transmitWithReceipt(listOf(signal), ownerId = feedbackOwner)
                if (epoch != testEpoch) return@launch
                val managerLog = tm.lastTransmitLog.value
                if (managerLog != null && managerLog !== previousLog && managerLog.ownerId == feedbackOwner) {
                    _feedback.value = managerLog
                } else {
                    val receipt = result.getOrNull()
                    if (receipt != null) {
                        _feedback.value = TransmitLog(
                            transmitterType = if (receipt.simulated) TransmitterType.MOCK else tm.transmitterType.value,
                            signal = signal,
                            isSuccess = true,
                            ownerId = feedbackOwner
                        )
                    } else {
                        val error = result.exceptionOrNull()
                        _feedback.value = TransmitLog(
                            transmitterType = tm.transmitterType.value,
                            signal = signal,
                            isSuccess = false,
                            errorMessage = error?.message,
                            ownerId = feedbackOwner,
                            failureReason = when (error) {
                                is SecurityException -> TransmitFailureReason.PERMISSION_DENIED
                                else -> TransmitFailureReason.HARDWARE_ERROR
                            }
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == testEpoch) {
                    _feedback.value = TransmitLog(
                        transmitterType = transmitterManager?.transmitterType?.value ?: TransmitterType.MOCK,
                        signal = signal,
                        isSuccess = false,
                        errorMessage = e.message,
                        ownerId = feedbackOwner,
                        failureReason = when (e) {
                            is SecurityException -> TransmitFailureReason.PERMISSION_DENIED
                            else -> TransmitFailureReason.HARDWARE_ERROR
                        }
                    )
                }
            } finally {
                if (epoch == testEpoch) state.update { it.copy(isTestingTransmit = false) }
            }
        }
    }

    /** Sends an arbitrary trial signal list (used by AC quick-match and catalog fallback). */
    suspend fun transmitTrialSignals(signals: List<IrSignal>): Result<Boolean> {
        val tm = transmitterManager
            ?: return Result.failure(IllegalStateException("IR transmitter unavailable"))
        return tm.transmitWithReceipt(signals, ownerId = feedbackOwner).map { it.simulated }
    }
}
