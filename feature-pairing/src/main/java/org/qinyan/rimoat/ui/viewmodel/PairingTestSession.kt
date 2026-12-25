package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.AcTrialStepResult
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

@androidx.annotation.VisibleForTesting
class PairingTestSession(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AddRemoteUiState>,
    private val transmitterManager: IrTransmitterManager,
    private val irDbRepository: IrCatalog,
    private val progress: PairingProgressStore,
    private val onSessionFeedbackUpdated: ((pendingNoResponse: RemoteButton?) -> Unit)? = null,
    private val initialAcTrialSignalKey: (remoteId: String, buttonId: String) -> AcInitialTrialSignalKey? = { _, _ -> null },
    private val usesDefaultTransmitter: Boolean = false,
    private val transmitOnRoute: (suspend (List<IrSignal>, String, TransmitterType) -> Result<TransmissionReceipt>)? = null,
    private val transmitSignals: suspend (List<IrSignal>, String) -> Result<TransmissionReceipt>
) {
    private data class AcTrialKey(val remoteId: String, val simulated: Boolean)

    private data class AcTrialEntry(
        val settings: AcSettings,
        val status: AcTrialStatus,
        val lastAction: AcAction?,
        val lastBaseSettings: AcSettings,
        val lastTargetSettings: AcSettings,
        val lastCommittedSettings: AcSettings,
        val lastSentButtonId: String?,
        val lastSentSignalKey: AcInitialTrialSignalKey? = null,
        val lastConfirmedSequence: Long? = null,
        val hasRealTestedState: Boolean = false,
        val lastBaseHasRealTestedState: Boolean = false
    )

    private var testJob: Job? = null
    private var testEpoch = 0
    private var acTrialSessionId = 0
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

    fun resetSession() {
        testPressCounts.clear()
        acTrialEntries.clear()
        initialAcSettingsByRemote.clear()
        acTrialSessionId++
    }

    fun resetPressCounts() {
        resetSession()
    }

    private val testPressCounts = mutableMapOf<String, Int>()
    private val acTrialEntries = mutableMapOf<AcTrialKey, AcTrialEntry>()
    private val initialAcSettingsByRemote = mutableMapOf<String, AcSettings?>()

    fun activeChannelSimulatedSync(): Boolean =
        if (usesDefaultTransmitter) {
            transmitterManager.currentTransmitterType() == TransmitterType.MOCK || transmitterManager.forceMockMode.value
        } else {
            transmitterManager.forceMockMode.value
        }

    suspend fun prepareModelAcTrial(model: IrRemoteModel, buttons: List<RemoteButton>) {
        val sessionId = acTrialSessionId
        if (model.remoteId in initialAcSettingsByRemote) return
        val fromCatalog = irDbRepository.initialAcTrialSettings(model)
        currentCoroutineContext().ensureActive()
        if (sessionId != acTrialSessionId) return
        initialAcSettingsByRemote[model.remoteId] = fromCatalog ?: if (buttons.any { it.acAction != null }) {
            AcSettings()
        } else {
            null
        }
    }

    fun displayStateFor(
        model: IrRemoteModel?,
        buttons: List<RemoteButton>,
        simulatedOverride: Boolean? = null
    ): AcTrialDisplayState? {
        if (model == null) return null
        val hasAcButtons = buttons.any { it.acAction != null }
        val initial: AcSettings = (if (model.remoteId in initialAcSettingsByRemote) {
            initialAcSettingsByRemote[model.remoteId]
        } else if (hasAcButtons) {
            AcSettings()
        } else {
            null
        }) ?: return null
        val simulated = simulatedOverride ?: activeChannelSimulatedSync()
        val entry = acTrialEntries[AcTrialKey(model.remoteId, simulated)]
        return if (entry != null) {
            AcTrialDisplayState(
                settings = entry.settings,
                status = entry.status,
                simulated = simulated,
                lastAction = entry.lastAction,
                lastTargetSettings = entry.lastTargetSettings,
                hasRealTestedState = !simulated && entry.hasRealTestedState
            )
        } else {
            AcTrialDisplayState(
                settings = initial,
                status = AcTrialStatus.INITIAL,
                simulated = simulated,
                hasRealTestedState = false
            )
        }
    }

    fun syncAcTrialDisplayForCurrentModel(simulatedOverride: Boolean? = null) {
        uiState.update { state ->
            if (state.step != AddRemoteStep.WIZARD && state.step != AddRemoteStep.CONFIRM) {
                return@update if (state.acTrialState == null) state else state.copy(acTrialState = null)
            }
            val model = state.currentRemote ?: return@update state.copy(acTrialState = null)
            val allKeys = mergeModelPairingButtons(
                state.primaryTestKey,
                state.secondaryTestKey,
                state.allPreviewButtons
            )
            state.copy(acTrialState = displayStateFor(model, allKeys, simulatedOverride))
        }
    }

    fun onFeedbackUndone(remoteId: String, sequence: Long) {
        val key = AcTrialKey(remoteId, simulated = false)
        val existing = acTrialEntries[key]
        if (existing != null && existing.lastConfirmedSequence != null && existing.lastConfirmedSequence == sequence) {
            acTrialEntries[key] = existing.copy(
                settings = existing.lastCommittedSettings,
                status = AcTrialStatus.SENT_UNCONFIRMED,
                lastConfirmedSequence = null,
                hasRealTestedState = true
            )
        }
        syncAcTrialDisplayForCurrentModel()
    }

    private fun currentAcTrialBaseSync(modelId: String, simulated: Boolean): AcSettings =
        acTrialEntries[AcTrialKey(modelId, simulated)]?.settings
            ?: initialAcSettingsByRemote[modelId]
            ?: AcSettings()

    private suspend fun resolveAcTrialBase(
        model: IrRemoteModel,
        simulated: Boolean,
        sessionId: Int
    ): AcSettings {
        acTrialEntries[AcTrialKey(model.remoteId, simulated)]?.let { return it.settings }
        if (model.remoteId !in initialAcSettingsByRemote) {
            val fromCatalog = irDbRepository.initialAcTrialSettings(model)
            currentCoroutineContext().ensureActive()
            if (sessionId == acTrialSessionId) {
                initialAcSettingsByRemote[model.remoteId] = fromCatalog ?: AcSettings()
            }
            return fromCatalog ?: AcSettings()
        }
        return initialAcSettingsByRemote[model.remoteId] ?: AcSettings()
    }

    internal suspend fun previewSweepSignal(model: IrRemoteModel, button: RemoteButton): SweepSignal? {
        val route = transmitterManager.currentTransmitterTypeAfterCheck()
        currentCoroutineContext().ensureActive()
        if (button.acAction == null) return sweepSignal(button, testPressCounts["$route:${button.id}"] ?: 0)
        val simulated = if (usesDefaultTransmitter) route == TransmitterType.MOCK else transmitterManager.forceMockMode.value
        val base = resolveAcTrialBase(model, simulated, acTrialSessionId)
        val step = irDbRepository.prepareAcTrialStep(model, button, base) as? AcTrialStepResult.Ready ?: return null
        return sweepFrames(step.signals)
    }

    fun testSignal(button: RemoteButton) = sendTrial(button)

    internal fun sendTrial(
        button: RemoteButton,
        beforeSend: ((SweepSignal?) -> Boolean)? = null,
        onSent: ((SweepSignal?, Boolean) -> Unit)? = null
    ) {
        val snapshot = uiState.value
        if (snapshot.isSendingTest || snapshot.isLoading || snapshot.step != AddRemoteStep.WIZARD) return
        val currentModel = snapshot.currentRemote ?: return
        val modelId = currentModel.remoteId

        val acAction = button.acAction
        if (acAction != null) {
            val currentSimulated = activeChannelSimulatedSync()
            val syncBase = currentAcTrialBaseSync(modelId, currentSimulated)
            syncBase.temperatureBoundaryReason(acAction)?.let { reason ->
                val messageRes = if (reason == AcUnavailableReason.TEMPERATURE_MINIMUM) {
                    R.string.control_reason_temperature_minimum
                } else {
                    R.string.control_reason_temperature_maximum
                }
                uiState.update {
                    it.copy(
                        error = UiText.Resource(messageRes),
                        errorAction = null
                    )
                }
                return
            }
        }

        val epoch = ++testEpoch
        val sessionId = acTrialSessionId
        val logBefore = _feedback.value
        uiState.update {
            it.copy(
                isSendingTest = true,
                testedButton = button,
                canConfirmTest = false,
                pendingNoResponseButton = null,
                autoAdvanceNotice = null
            )
        }
        testJob = scope.launch {
            try {
                val selectedRoute = transmitterManager.currentTransmitterTypeAfterCheck()
                val sendSimulated = if (usesDefaultTransmitter) {
                    selectedRoute == TransmitterType.MOCK
                } else {
                    transmitterManager.forceMockMode.value
                }
                val countKey = "$selectedRoute:${button.id}"
                val index = testPressCounts[countKey] ?: 0
                val model = uiState.value.currentRemote ?: run {
                    if (epoch == testEpoch) {
                        uiState.update {
                            it.copy(
                                isSendingTest = false,
                                testedButton = null,
                                error = UiText.Resource(R.string.msg_code_set_closed),
                                errorAction = null
                            )
                        }
                    }
                    return@launch
                }
                if (epoch != testEpoch || sessionId != acTrialSessionId || model.remoteId != modelId) {
                    return@launch
                }

                val acStep: AcTrialStepResult.Ready?
                val signals: List<IrSignal>
                if (acAction != null) {
                    val baseSettings = resolveAcTrialBase(model, sendSimulated, sessionId)
                    when (val prepared = irDbRepository.prepareAcTrialStep(model, button, baseSettings)) {
                        is AcTrialStepResult.Blocked -> {
                            if (epoch == testEpoch && sessionId == acTrialSessionId && uiState.value.currentRemote?.remoteId == modelId) {
                                uiState.update {
                                    it.copy(
                                        testedButton = null,
                                        canConfirmTest = false,
                                        error = prepared.message,
                                        errorAction = null
                                    )
                                }
                            }
                            return@launch
                        }
                        is AcTrialStepResult.Ready -> {
                            acStep = prepared
                            signals = prepared.signals
                        }
                    }
                } else {
                    acStep = null
                    signals = listOf(button.toIrSignal(index))
                }

                if (epoch != testEpoch || sessionId != acTrialSessionId || uiState.value.currentRemote?.remoteId != modelId) {
                    return@launch
                }

                val sweepKey = if (beforeSend == null) null else if (acStep == null) {
                    sweepSignal(button, index)
                } else {
                    sweepFrames(signals)
                }
                if (beforeSend?.invoke(sweepKey) == false) {
                    uiState.update { it.copy(testedButton = null, canConfirmTest = false) }
                    return@launch
                }
                val receipt = (transmitOnRoute?.invoke(signals, feedbackOwner, selectedRoute)
                    ?: transmitSignals(signals, feedbackOwner)).getOrThrow()

                if (epoch == testEpoch && sessionId == acTrialSessionId && uiState.value.currentRemote?.remoteId == modelId) {
                    onSent?.invoke(sweepKey, receipt.simulated)
                    testPressCounts[countKey] = (index + 1) and 1
                    if (acStep != null) {
                        val entryKey = AcTrialKey(modelId, receipt.simulated)
                        val prevHasReal = !receipt.simulated && acTrialEntries[entryKey]?.hasRealTestedState == true
                        val committedSettings = acStep.committedSettings
                        acTrialEntries[entryKey] = AcTrialEntry(
                            settings = committedSettings,
                            status = if (receipt.simulated) AcTrialStatus.SIMULATED else AcTrialStatus.SENT_UNCONFIRMED,
                            lastAction = acStep.action,
                            lastBaseSettings = acStep.baseSettings,
                            lastTargetSettings = acStep.targetSettings,
                            lastCommittedSettings = committedSettings,
                            lastSentButtonId = button.id,
                            lastSentSignalKey = AcInitialTrialSignalKey.fromSignals(signals),
                            lastConfirmedSequence = null,
                            hasRealTestedState = !receipt.simulated,
                            lastBaseHasRealTestedState = prevHasReal
                        )
                    }
                    val prior = uiState.value.observations[button.id]?.takeIf { it.fingerprint == pairingFingerprint(button) }
                    val localObs = (prior ?: PairingObservation(pairingFingerprint(button), signalVersion = button.signalVersion())).copy(
                        sent = true,
                        simulated = receipt.simulated,
                        signalVersion = button.signalVersion()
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
                    uiState.update { state ->
                        val allKeys = mergeModelPairingButtons(
                            state.primaryTestKey,
                            state.secondaryTestKey,
                            state.allPreviewButtons
                        )
                        state.copy(
                            testedButton = if (receipt.simulated) null else button,
                            canConfirmTest = !receipt.simulated,
                            pendingNoResponseButton = null,
                            acTrialState = if (acStep != null) {
                                displayStateFor(state.currentRemote, allKeys, simulatedOverride = receipt.simulated)
                            } else {
                                state.acTrialState
                            }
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
        val modelId = state.currentRemote?.remoteId
        val result = if (responded) PairingResult.VALID else PairingResult.INVALID
        val existingAcEntry = if (button.acAction != null && modelId != null) {
            acTrialEntries[AcTrialKey(modelId, simulated = false)]
        } else {
            null
        }
        val matchesInitialAcGroup = if (button.acAction == null || modelId == null) {
            true
        } else {
            val expectedKey = initialAcTrialSignalKey(modelId, button.id)
            val sentKey = existingAcEntry?.lastSentSignalKey
            when {
                expectedKey != null && sentKey != null -> sentKey == expectedKey
                existingAcEntry != null && modelId in initialAcSettingsByRemote ->
                    existingAcEntry.lastBaseSettings == initialAcSettingsByRemote[modelId]
                else -> false
            }
        }
        val localObs = PairingObservation(
            fingerprint = pairingFingerprint(button),
            result = result,
            sent = true,
            signalVersion = button.signalVersion()
        )
        progress.recordConfirmedFeedback(state, button, result, matchesInitialAcGroup = matchesInitialAcGroup)
        val confirmedSeq = state.selectedCategory?.id?.let { catId ->
            state.selectedBrand?.brandIdx?.let { brandIdx ->
                val key = progress.sessionKey(catId, brandIdx, state.isCaptureMatchedSession)
                progress.progress.brands[key]?.feedbackHistory?.lastOrNull()?.sequence
            }
        }
        if (button.acAction != null && modelId != null) {
            val key = AcTrialKey(modelId, simulated = false)
            val existing = existingAcEntry
            if (existing != null && existing.lastSentButtonId == button.id) {
                acTrialEntries[key] = if (responded) {
                    existing.copy(
                        status = AcTrialStatus.CONFIRMED_EFFECTIVE,
                        lastConfirmedSequence = confirmedSeq,
                        hasRealTestedState = true
                    )
                } else {
                    existing.copy(
                        settings = existing.lastBaseSettings.copy(counter = existing.settings.counter),
                        status = AcTrialStatus.NO_RESPONSE,
                        lastConfirmedSequence = confirmedSeq,
                        hasRealTestedState = existing.lastBaseHasRealTestedState
                    )
                }
            }
        }
        val hasSessionHandler = onSessionFeedbackUpdated != null &&
            uiState.value.selectedCategory != null &&
            uiState.value.selectedBrand != null
        uiState.update { current ->
            val allKeys = mergeModelPairingButtons(
                current.primaryTestKey,
                current.secondaryTestKey,
                current.allPreviewButtons
            )
            current.copy(
                testedButton = null,
                canConfirmTest = false,
                observations = current.observations + (button.id to localObs),
                verifiedFunctions = if (responded) current.verifiedFunctions + button.id else current.verifiedFunctions - button.id,
                pendingNoResponseButton = if (responded || hasSessionHandler) null else button,
                autoAdvanceNotice = null,
                acTrialState = if (button.acAction != null) {
                    displayStateFor(current.currentRemote, allKeys)
                } else {
                    current.acTrialState
                }
            )
        }
        if (hasSessionHandler) {
            onSessionFeedbackUpdated.invoke(if (responded) null else button)
        }
    }

    fun cancelPendingConfirmation() {
        val state = uiState.value
        if (!state.canConfirmTest && state.testedButton == null) return
        val button = state.testedButton
        val modelId = state.currentRemote?.remoteId
        if (button?.acAction != null && modelId != null) {
            val key = AcTrialKey(modelId, simulated = false)
            val existing = acTrialEntries[key]
            if (existing != null &&
                existing.status == AcTrialStatus.SENT_UNCONFIRMED &&
                existing.lastSentButtonId == button.id
            ) {
                acTrialEntries[key] = existing.copy(
                    settings = existing.lastBaseSettings.copy(counter = existing.settings.counter),
                    status = if (existing.lastConfirmedSequence != null) {
                        AcTrialStatus.CONFIRMED_EFFECTIVE
                    } else {
                        AcTrialStatus.INITIAL
                    },
                    hasRealTestedState = existing.lastBaseHasRealTestedState
                )
            }
        }
        uiState.update { current ->
            val allKeys = mergeModelPairingButtons(
                current.primaryTestKey,
                current.secondaryTestKey,
                current.allPreviewButtons
            )
            current.copy(
                testedButton = null,
                canConfirmTest = false,
                pendingNoResponseButton = null,
                acTrialState = if (button?.acAction != null) {
                    displayStateFor(current.currentRemote, allKeys)
                } else {
                    current.acTrialState
                }
            )
        }
    }
}
