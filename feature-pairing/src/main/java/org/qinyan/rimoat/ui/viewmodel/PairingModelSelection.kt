package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

/** Serializes brand selection and model changes; superseded results must never reach the UI. */
@androidx.annotation.VisibleForTesting
class PairingModelSelection(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AddRemoteUiState>,
    private val irDbRepository: IrCatalog,
    private val progressStore: PairingProgressStore,
    private val onRetry: (() -> Unit) -> Unit,
    private val checkpoint: () -> Unit,
    private val clearFeedback: () -> Unit,
    private val prepareAcTrial: suspend (IrRemoteModel, List<RemoteButton>) -> Unit = { _, _ -> },
    private val currentAcTrialState: (IrRemoteModel, List<RemoteButton>) -> AcTrialDisplayState? = { _, _ -> null },
    private val onFeedbackUndone: (remoteId: String, sequence: Long) -> Unit = { _, _ -> }
) {
    private val modelCache = PairingModelCache(irDbRepository)
    private var pendingModelId: String? = null
    private var pendingBrandKey: String? = null
    private var loadingIndicatorJob: Job? = null
    private var allNoResponsePrompted = false

    private var loadJob: Job? = null
    private var loadEpoch = 0
    private var backgroundIndexJob: Job? = null
    private var backgroundIndexGeneration = 0
    private val isSwitchingModel: Boolean get() = pendingModelId != null
    private val isSelectingBrand: Boolean get() = pendingBrandKey != null
    val busy: Boolean get() = isSwitchingModel || isSelectingBrand

    fun initialAcTrialSignalKey(remoteId: String, buttonId: String): AcInitialTrialSignalKey? =
        modelCache.initialAcTrialSignalKey(remoteId, buttonId)

    fun isPending(brandKey: String) = pendingBrandKey == brandKey

    fun reset() {
        cancelLoad()
        modelCache.clear()
        allNoResponsePrompted = false
    }

    fun dismissAllNoResponseDialog() {
        uiState.update {
            if (it.showAllNoResponseDialog) it.copy(showAllNoResponseDialog = false) else it
        }
    }

    fun cancelLoad() {
        cancelBackgroundIndex()
        cancelForegroundLoad()
    }

    private fun cancelForegroundLoad() {
        loadEpoch++
        loadJob?.cancel()
        loadJob = null
        finishLoading()
    }

    private fun cancelBackgroundIndex() {
        backgroundIndexGeneration++
        backgroundIndexJob?.cancel()
        backgroundIndexJob = null
    }

    private fun finishLoading() {
        loadingIndicatorJob?.cancel()
        loadingIndicatorJob = null
        pendingModelId = null
        pendingBrandKey = null
    }

    private fun beginLoading(cancelBackground: Boolean = true): Int {
        if (cancelBackground) {
            cancelLoad()
        } else {
            cancelForegroundLoad()
        }
        val epoch = loadEpoch
        if (uiState.value.error != null || uiState.value.errorAction != null) {
            uiState.update { it.copy(error = null, errorAction = null) }
        }
        if (!uiState.value.isLoading) {
            loadingIndicatorJob = scope.launch {
                kotlinx.coroutines.delay(LOADING_INDICATOR_DELAY_MS)
                if (epoch == loadEpoch && busy) uiState.update { it.copy(isLoading = true) }
            }
        }
        return epoch
    }

    private fun startProgressiveIndexing(
        categoryId: Int,
        brandIdx: Int,
        remotes: List<IrRemoteModel>
    ) {
        if (!modelCache.hasUnindexedCandidates(remotes)) return
        cancelBackgroundIndex()
        val indexGen = backgroundIndexGeneration
        backgroundIndexJob = scope.launch {
            try {
                modelCache.indexRemaining(remotes) {
                    if (indexGen != backgroundIndexGeneration) return@indexRemaining
                    refreshSessionAfterProgressiveIndex(categoryId, brandIdx)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Progressive indexing is best-effort; never interrupt active pairing.
            }
        }
    }

    private fun AddRemoteUiState.evaluate(model: IrRemoteModel, buttons: List<RemoteButton>) =
        progressStore.evaluateSession(
            categoryId = selectedCategory?.id,
            brandIdx = selectedBrand?.brandIdx,
            captured = isCaptureMatchedSession,
            remotes = remotes,
            currentRemoteId = model.remoteId,
            currentButtons = buttons,
            loadedButtonsByRemote = modelCache.loadedButtons,
            signalGroupsByRemote = modelCache.allSignalGroups
        )

    private fun refreshSessionAfterProgressiveIndex(categoryId: Int, brandIdx: Int) {
        uiState.update { state ->
            if (state.selectedCategory?.id != categoryId ||
                state.selectedBrand?.brandIdx != brandIdx ||
                (state.step != AddRemoteStep.WIZARD && state.step != AddRemoteStep.CONFIRM)
            ) {
                return@update state
            }
            val currentModel = state.currentRemote ?: return@update state
            val allKeys = mergeModelPairingButtons(
                state.primaryTestKey,
                state.secondaryTestKey,
                state.allPreviewButtons
            )
            val eval = state.evaluate(currentModel, allKeys)
            // Keep the button currently on stage steady while the user hasn't interacted yet.
            val stabilizedFocus = state.focusedKeyId ?: if (
                !state.isSendingTest && !state.canConfirmTest && state.observations.isEmpty()
            ) {
                activePairingStageButton(state)?.id
            } else {
                null
            }
            state.withEvaluation(eval).copy(focusedKeyId = stabilizedFocus)
        }
    }

    private fun loadFailed(error: Exception, retry: () -> Unit) {
        finishLoading()
        val failedEpoch = loadEpoch
        onRetry { if (failedEpoch == loadEpoch) retry() }
        val mapped = error.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
            .wrapped(R.string.msg_codes_load_failed, ErrorAction.Retry)
        uiState.update { it.copy(isLoading = false, error = mapped.message, errorAction = mapped.action) }
    }

    private fun findBestActiveCandidateIndex(
        remotes: List<IrRemoteModel>,
        currentIndex: Int,
        activeIds: Set<String>,
        matchCounts: Map<String, Int>
    ): Int? {
        val activeIndices = remotes.indices.filter { remotes[it].remoteId in activeIds }
        if (activeIndices.isEmpty()) return null
        val bestMatch = activeIndices.maxOf { matchCounts[remotes[it].remoteId] ?: 0 }
        val preferred = activeIndices.filter { (matchCounts[remotes[it].remoteId] ?: 0) == bestMatch }
        return preferred.firstOrNull { it > currentIndex } ?: preferred.first()
    }

    fun applySessionFeedback(
        pendingNoResponseButton: RemoteButton? = uiState.value.pendingNoResponseButton,
        autoAdvanceIfExcluded: Boolean = false
    ) {
        val previousActiveIds = uiState.value.activeCandidateIds
        var autoAdvanceTarget: Pair<Int, PairingAutoAdvanceNotice>? = null
        var promptAllNoResponse = false
        uiState.update { state ->
            val currentModel = state.currentRemote ?: return@update state.copy(
                pendingNoResponseButton = null,
                autoAdvanceNotice = null,
                focusedKeyId = null
            )
            val allKeys = mergeModelPairingButtons(
                state.primaryTestKey,
                state.secondaryTestKey,
                state.allPreviewButtons
            )
            val eval = state.evaluate(currentModel, allKeys)
            val shouldPromptExhausted = if (
                autoAdvanceIfExcluded &&
                pendingNoResponseButton != null &&
                !allNoResponsePrompted &&
                eval.candidateStatus == PairingCandidateStatus.ALL_NO_RESPONSE
            ) {
                if (state.remotes.size > 1) {
                    true
                } else {
                    val availableCount = allKeys.count { it.isAvailableForPairing() }
                    val invalidCount = eval.observations.values.count { it.result == PairingResult.INVALID }
                    invalidCount >= minOf(2, availableCount.coerceAtLeast(1))
                }
            } else {
                false
            }
            if (shouldPromptExhausted) {
                allNoResponsePrompted = true
                promptAllNoResponse = true
            }
            val shouldAutoAdvance = autoAdvanceIfExcluded &&
                pendingNoResponseButton != null &&
                state.remotes.size > 1 &&
                currentModel.remoteId !in eval.activeCandidateIds &&
                eval.activeCandidateIds.isNotEmpty()
            val targetIndex = if (shouldAutoAdvance) {
                findBestActiveCandidateIndex(
                    remotes = state.remotes,
                    currentIndex = state.currentRemoteIndex,
                    activeIds = eval.activeCandidateIds,
                    matchCounts = eval.candidateMatchCounts
                )
            } else {
                null
            }
            val targetAndNotice = if (targetIndex != null && targetIndex != state.currentRemoteIndex) {
                val previousPool = if (previousActiveIds.isEmpty()) {
                    state.remotes.map { it.remoteId }.toSet()
                } else {
                    previousActiveIds
                }
                val eliminatedCount = (previousPool - eval.activeCandidateIds).size.coerceAtLeast(1)
                targetIndex to PairingAutoAdvanceNotice(
                    fromSchemeNumber = state.currentRemoteIndex + 1,
                    eliminatedCount = eliminatedCount
                )
            } else {
                null
            }
            autoAdvanceTarget = targetAndNotice
            val validPending = if (targetAndNotice != null) {
                null
            } else {
                pendingNoResponseButton?.takeIf { btn ->
                    eval.observations[btn.id]?.result == PairingResult.INVALID
                }
            }
            state.withEvaluation(eval).copy(
                pendingNoResponseButton = validPending,
                autoAdvanceNotice = targetAndNotice?.second,
                focusedKeyId = null,
                showAllNoResponseDialog = state.showAllNoResponseDialog || shouldPromptExhausted
            )
        }
        autoAdvanceTarget?.let { (targetIndex, notice) ->
            updateModelIndex(
                targetIndex,
                preserveAutoAdvanceNotice = notice,
                preserveAllNoResponseDialog = promptAllNoResponse
            )
        }
    }

    private suspend fun prepareCandidate(
        model: IrRemoteModel,
        remotes: List<IrRemoteModel>,
        captured: Boolean
    ): PreparedModelData {
        val prepared = modelCache.prepare(model, remotes, eagerIndex = !captured)
        kotlin.coroutines.coroutineContext.ensureActive()
        prepareAcTrial(model, prepared.pairingButtons)
        kotlin.coroutines.coroutineContext.ensureActive()
        return prepared
    }

    fun selectBrand(
        category: IrCategory,
        brand: IrBrand,
        restoredStep: AddRemoteStep,
        preferredRemoteId: String? = null,
        retry: () -> Unit
    ) {
        val targetKey = progressStore.brandKey(category.id, brand.brandIdx)
        val epoch = beginLoading()
        modelCache.clear()
        allNoResponsePrompted = false
        val saved = progressStore.progress.brands[targetKey]
        pendingBrandKey = targetKey
        loadJob = scope.launch {
            try {
                val remotes = irDbRepository.getRemotesForBrand(category.id, brand.brandIdx)
                if (epoch != loadEpoch) return@launch
                if (remotes.isEmpty()) {
                    finishLoading()
                    uiState.update {
                        it.copy(
                            isLoading = false,
                            error = UiText.resource(R.string.msg_brand_no_codes, brand.displayText),
                            errorAction = null
                        )
                    }
                    return@launch
                }

                val firstRemote = remotes.firstOrNull { it.remoteId == preferredRemoteId }
                    ?: remotes.firstOrNull { it.remoteId == saved?.remoteId }
                    ?: remotes.first()
                val prepared = prepareCandidate(firstRemote, remotes, captured = false)
                if (epoch != loadEpoch) return@launch
                finishLoading()
                uiState.update { state ->
                    state.copy(
                        step = restoredStep,
                        selectedCategory = category,
                        selectedBrand = brand,
                        remotes = remotes,
                        captureSession = null,
                        customRemoteName = saved?.name.orEmpty()
                    ).selectPrepared(firstRemote, prepared)
                }
                startProgressiveIndexing(category.id, brand.brandIdx, remotes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) loadFailed(e, retry)
            }
        }
    }

    fun selectCapturedCandidates(
        session: CaptureSession,
        restoreStep: AddRemoteStep? = null,
        preferredRemoteId: String? = null,
        retry: () -> Unit
    ) {
        val remotes = session.models
        if (remotes.isEmpty()) return
        val targetKey = PairingProgressStore.CAPTURE_KEY
        val epoch = beginLoading()
        modelCache.clear()
        allNoResponsePrompted = false
        val saved = progressStore.progress.brands[targetKey].takeIf { restoreStep != null }
        pendingBrandKey = targetKey
        loadJob = scope.launch {
            try {
                val restored = remotes.firstOrNull { it.remoteId == (preferredRemoteId ?: saved?.remoteId) }
                val firstRemote = restored ?: remotes.first()
                val prepared = prepareCandidate(firstRemote, remotes, captured = true)
                if (epoch != loadEpoch) return@launch
                if (restoreStep == null) {
                    progressStore.clearSession(targetKey)
                    progressStore.progress = progressStore.progress.copy(brands = progressStore.progress.brands - targetKey)
                }
                finishLoading()
                uiState.update { state ->
                    state.copy(
                        step = restoreStep?.takeIf { restored != null } ?: AddRemoteStep.WIZARD,
                        remotes = session.models,
                        captureSession = session,
                        customRemoteName = saved?.name.orEmpty()
                    ).selectPrepared(firstRemote, prepared)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) loadFailed(e, retry)
            }
        }
    }

    private fun AddRemoteUiState.navigationIndex(): Int {
        val pending = pendingModelId ?: return currentRemoteIndex
        return remotes.indexOfFirst { it.remoteId == pending }.takeIf { it >= 0 } ?: currentRemoteIndex
    }

    fun nextModel() {
        val state = uiState.value
        val targetIndex = state.nextActiveCandidateIndex(state.navigationIndex()) ?: return
        updateModelIndex(targetIndex)
    }

    fun prevModel() {
        val state = uiState.value
        val targetIndex = state.prevActiveCandidateIndex(state.navigationIndex()) ?: return
        updateModelIndex(targetIndex)
    }

    fun selectModel(index: Int) {
        val state = uiState.value
        if (index in state.remotes.indices) {
            updateModelIndex(index)
        }
    }

    /** Prepare in the sweep coroutine so pausing also cancels any pending model change. */
    internal suspend fun selectSweepCandidate(remoteId: String) {
        val state = uiState.value
        if (state.currentRemoteId == remoteId) return
        val model = state.remotes.firstOrNull { it.remoteId == remoteId } ?: return
        val epoch = loadEpoch
        val data = prepareCandidate(model, state.remotes, state.isCaptureMatchedSession)
        if (epoch != loadEpoch) return
        checkpoint()
        clearFeedback()
        uiState.update { it.selectPrepared(model, data) }
    }

    fun skipNoResponse() {
        val state = uiState.value
        if (state.isSendingTest || state.isSaving || busy || state.isLoading) return
        val remotes = state.remotes
        val current = state.currentRemote ?: return
        val activeIds = state.activeCandidateIds
        if (current.remoteId !in activeIds && activeIds.isNotEmpty()) {
            val targetIndex = findBestActiveCandidateIndex(
                remotes = remotes,
                currentIndex = state.currentRemoteIndex,
                activeIds = activeIds,
                matchCounts = state.candidateMatchCounts
            )
            if (targetIndex != null) {
                updateModelIndex(targetIndex)
                return
            }
        }
        if (state.recommendedKeyId == null && remotes.size > 1) {
            val targetIndex = state.nextActiveCandidateIndex(state.currentRemoteIndex)
                ?: ((state.currentRemoteIndex + 1) % remotes.size)
            updateModelIndex(targetIndex)
            return
        }
        applySessionFeedback(pendingNoResponseButton = null)
    }

    fun undoLastFeedback(): Boolean {
        val state = uiState.value
        if (state.isSendingTest || state.isSaving || busy || state.isLoading) return false
        val undone = progressStore.undoLastFeedback(state, modelCache.loadedButtons) ?: return false
        allNoResponsePrompted = false
        clearFeedback()
        onFeedbackUndone(undone.remoteId, undone.sequence)
        uiState.update {
            it.copy(
                testedButton = null,
                canConfirmTest = false,
                pendingNoResponseButton = null,
                autoAdvanceNotice = null,
                focusedKeyId = null,
                showAllNoResponseDialog = false
            )
        }
        applySessionFeedback(pendingNoResponseButton = null, autoAdvanceIfExcluded = false)
        val undoneIndex = state.remotes.indexOfFirst { it.remoteId == undone.remoteId }
        if (undoneIndex >= 0 && undoneIndex != uiState.value.currentRemoteIndex) {
            updateModelIndex(undoneIndex)
        }
        return undone.sequence > 0L
    }

    fun restoreAllCandidates(): Boolean {
        val state = uiState.value
        if (state.isSendingTest || state.isSaving || busy || state.isLoading) return false
        val restored = progressStore.restoreAllCandidates(state, modelCache.loadedButtons)
        if (!restored) return false
        allNoResponsePrompted = false
        uiState.update {
            it.copy(
                testedButton = null,
                canConfirmTest = false,
                pendingNoResponseButton = null,
                autoAdvanceNotice = null,
                focusedKeyId = null,
                showAllNoResponseDialog = false
            )
        }
        applySessionFeedback(pendingNoResponseButton = null)
        return true
    }

    /** All entry points publish the selected model, its feedback and trial keys atomically. */
    private fun AddRemoteUiState.selectPrepared(
        model: IrRemoteModel,
        data: PreparedModelData,
        notice: PairingAutoAdvanceNotice? = null,
        showDialog: Boolean = false
    ): AddRemoteUiState {
        val category = captureSession?.categoryFor(model, categories) ?: selectedCategory
        val brand = captureSession?.brandFor(model) ?: selectedBrand
        val buttons = data.pairingButtons
        val selected = copy(
            currentRemoteId = model.remoteId,
            selectedCategory = category,
            selectedBrand = brand,
            primaryTestKey = data.primaryTestKey,
            secondaryTestKey = data.secondaryTestKey,
            allPreviewButtons = data.allPreviewButtons,
            acTrialState = currentAcTrialState(model, buttons),
            pendingNoResponseButton = null,
            autoAdvanceNotice = notice,
            focusedKeyId = null,
            showAllNoResponseDialog = showDialog,
            testedButton = null,
            canConfirmTest = false,
            isLoading = false,
            error = null,
            errorAction = null
        )
        return selected.withEvaluation(selected.evaluate(model, buttons))
    }

    private fun updateModelIndex(
        newIndex: Int,
        preserveAutoAdvanceNotice: PairingAutoAdvanceNotice? = null,
        preserveAllNoResponseDialog: Boolean = false
    ) {
        val state = uiState.value
        if (state.isSendingTest || state.isSaving || isSelectingBrand || (state.isLoading && !isSwitchingModel)) return
        val remotes = state.remotes
        val model = remotes.getOrNull(newIndex) ?: return
        if (newIndex == state.currentRemoteIndex && !isSwitchingModel) {
            if (state.pendingNoResponseButton != null ||
                state.autoAdvanceNotice != preserveAutoAdvanceNotice ||
                state.showAllNoResponseDialog != preserveAllNoResponseDialog
            ) {
                uiState.update {
                    it.copy(
                        pendingNoResponseButton = null,
                        autoAdvanceNotice = preserveAutoAdvanceNotice,
                        showAllNoResponseDialog = preserveAllNoResponseDialog
                    )
                }
            }
            return
        }

        checkpoint()
        clearFeedback()
        modelCache[model.remoteId]?.let { cached ->
            cancelForegroundLoad()
            uiState.update { it.selectPrepared(model, cached, preserveAutoAdvanceNotice, preserveAllNoResponseDialog) }
            return
        }

        val epoch = beginLoading(cancelBackground = false)
        pendingModelId = model.remoteId
        loadJob = scope.launch {
            try {
                val prepared = prepareCandidate(model, remotes, state.isCaptureMatchedSession)
                if (epoch != loadEpoch) return@launch
                finishLoading()
                uiState.update {
                    it.selectPrepared(model, prepared, preserveAutoAdvanceNotice, preserveAllNoResponseDialog)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) {
                    loadFailed(e) {
                        val index = uiState.value.remotes.indexOfFirst { it.remoteId == model.remoteId }
                        updateModelIndex(index, preserveAutoAdvanceNotice, preserveAllNoResponseDialog)
                    }
                }
            }
        }
    }

    companion object {
        private const val LOADING_INDICATOR_DELAY_MS = 180L
    }
}
