package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

internal class PairingTestSession(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AddRemoteUiState>,
    private val transmitterManager: IrTransmitterManager,
    private val irDbRepository: IrCatalog,
    private val progress: PairingProgressStore,
    private val onSessionFeedbackUpdated: ((pendingNoResponse: RemoteButton?) -> Unit)? = null,
    private val transmitSignals: suspend (List<IrSignal>, String) -> Result<TransmissionReceipt>
) {
    private var testJob: Job? = null
    private var testEpoch = 0
    private val feedbackOwner = java.util.UUID.randomUUID().toString()
    private val _feedback = MutableStateFlow<org.qinyan.rimoat.hardware.TransmitLog?>(null)
    val lastTransmitLog = _feedback.asStateFlow()
    fun dismissFeedback(log: org.qinyan.rimoat.hardware.TransmitLog) { _feedback.compareAndSet(log, null) }
    fun clearFeedback() { _feedback.value = null }

    init {
        scope.launch {
            transmitterManager.lastTransmitLog.collect { log -> if (log?.ownerId == feedbackOwner) _feedback.value = log }
        }
    }

    fun cancel() {
        testEpoch++
        testJob?.cancel()
        testJob = null
    }

    fun resetPressCounts() { testPressCounts.clear() }

    private val testPressCounts = mutableMapOf<String, Int>()

    fun testSignal(button: RemoteButton) {
        if (uiState.value.isSendingTest || uiState.value.isLoading || uiState.value.step != AddRemoteStep.WIZARD) return
        val modelId = uiState.value.currentRemote?.remoteId ?: return
        val epoch = ++testEpoch
        val logBefore = _feedback.value
        uiState.update {
            it.copy(
                isSendingTest = true,
                testedButton = button,
                canConfirmTest = false,
                pendingNoResponseButton = null
            )
        }
        testJob = scope.launch {
            try {
                val countKey = "${transmitterManager.currentTransmitterTypeAfterCheck()}:${button.id}"
                val index = testPressCounts[countKey] ?: 0
                val model = uiState.value.currentRemote ?: run {
                    uiState.update {
                        it.copy(
                            isSendingTest = false,
                            testedButton = null,
                            error = UiText.Resource(R.string.msg_code_set_closed),
                            errorAction = null
                        )
                    }
                    return@launch
                }
                val signals = if (button.acAction != null) irDbRepository.testSignalsFor(model, button)
                else listOf(button.toIrSignal(index))
                val receipt = transmitSignals(signals, feedbackOwner).getOrThrow()
                testPressCounts[countKey] = (index + 1) and 1
                if (epoch == testEpoch && uiState.value.currentRemote?.remoteId == modelId) {
                    val prior = uiState.value.observations[button.id]?.takeIf { it.fingerprint == pairingFingerprint(button) }
                    val localObs = (prior ?: PairingObservation(pairingFingerprint(button))).copy(
                        sent = true,
                        simulated = receipt.simulated
                    )
                    progress.recordTransmission(uiState.value, button, simulated = receipt.simulated)
                    if (onSessionFeedbackUpdated != null &&
                        uiState.value.selectedCategory != null &&
                        uiState.value.selectedBrand != null
                    ) {
                        onSessionFeedbackUpdated.invoke(null)
                    } else {
                        uiState.update { it.copy(observations = it.observations + (button.id to localObs)) }
                    }
                    uiState.update {
                        it.copy(
                            testedButton = if (receipt.simulated) null else button,
                            canConfirmTest = !receipt.simulated,
                            pendingNoResponseButton = null
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == testEpoch) {
                    val emittedFailureLog = _feedback.value !== logBefore && _feedback.value?.isSuccess == false
                    uiState.update {
                        it.copy(
                            testedButton = null,
                            canConfirmTest = false,
                            error = if (emittedFailureLog) it.error else e.toAppError(R.string.control_unknown_error)
                                .wrapped(R.string.msg_test_failed)
                                .message,
                            errorAction = if (emittedFailureLog) it.errorAction else null
                        )
                    }
                }
            } finally {
                if (epoch == testEpoch) uiState.update { it.copy(isSendingTest = false) }
            }
        }
    }

    fun confirmTest(responded: Boolean) {
        val state = uiState.value
        val button = state.testedButton ?: return
        if (!state.canConfirmTest) return
        val result = if (responded) PairingResult.VALID else PairingResult.INVALID
        val localObs = PairingObservation(pairingFingerprint(button), result, sent = true)
        progress.recordConfirmedFeedback(state, button, result)
        uiState.update {
            it.copy(
                testedButton = null,
                canConfirmTest = false,
                observations = it.observations + (button.id to localObs),
                verifiedFunctions = if (responded) it.verifiedFunctions + button.id else it.verifiedFunctions - button.id,
                pendingNoResponseButton = if (responded) null else button
            )
        }
        if (onSessionFeedbackUpdated != null &&
            uiState.value.selectedCategory != null &&
            uiState.value.selectedBrand != null
        ) {
            onSessionFeedbackUpdated.invoke(if (responded) null else button)
        }
    }
}
