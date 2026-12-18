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
    private var pendingModelIndex: Int? = null
    private var pendingBrandKey: String? = null
    private var loadingIndicatorJob: Job? = null
    private var allNoResponsePrompted = false

    private var loadJob: Job? = null
    private var loadEpoch = 0
    private var backgroundIndexJob: Job? = null
    private var backgroundIndexGeneration = 0
    private val isSwitchingModel: Boolean get() = pendingModelIndex != null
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
        pendingModelIndex = null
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
            val eval = progressStore.evaluateSession(
                categoryId = categoryId,
                brandIdx = brandIdx,
                remotes = state.remotes,
                currentRemoteId = currentModel.remoteId,
                currentButtons = allKeys,
                loadedButtonsByRemote = modelCache.loadedButtons,
                signalGroupsByRemote = modelCache.allSignalGroups
            )
            // Keep the button currently on stage steady while the user hasn't interacted yet.
            val stabilizedFocus = state.focusedKeyId ?: if (
                !state.isSendingTest && !state.canConfirmTest && state.observations.isEmpty()
            ) {
                activePairingStageButton(state)?.id
            } else {
                null
            }
            state.copy(
                verifiedFunctions = eval.verifiedFunctions,
                observations = eval.observations,
                distinguishingKeys = eval.distinguishingKeys.toSet(),
                recommendedKeyId = eval.recommendedKeyId,
                activeCandidateIds = eval.activeCandidateIds,
                candidateMatchCounts = eval.candidateMatchCounts,
                candidateMismatchCounts = eval.candidateMismatchCounts,
                candidateStatus = eval.candidateStatus,
                canUndoFeedback = eval.canUndoFeedback,
                canRestoreCandidates = eval.canRestoreCandidates,
                focusedKeyId = stabilizedFocus
            )
        }
    }

    private fun loadFailed(error: Exception, retry: () -> Unit) {
        finishLoading()
        onRetry(retry)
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
            val eval = progressStore.evaluateSession(
                categoryId = state.selectedCategory?.id,
                brandIdx = state.selectedBrand?.brandIdx,
                captured = state.isCaptureMatchedSession,
                remotes = state.remotes,
                currentRemoteId = currentModel.remoteId,
                currentButtons = allKeys,
                loadedButtonsByRemote = modelCache.loadedButtons,
                signalGroupsByRemote = modelCache.allSignalGroups
            )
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
            state.copy(
                verifiedFunctions = eval.verifiedFunctions,
                observations = eval.observations,
                distinguishingKeys = eval.distinguishingKeys.toSet(),
                recommendedKeyId = eval.recommendedKeyId,
                activeCandidateIds = eval.activeCandidateIds,
                candidateMatchCounts = eval.candidateMatchCounts,
                candidateMismatchCounts = eval.candidateMismatchCounts,
                candidateStatus = eval.candidateStatus,
                pendingNoResponseButton = validPending,
                autoAdvanceNotice = targetAndNotice?.second,
                canUndoFeedback = eval.canUndoFeedback,
                canRestoreCandidates = eval.canRestoreCandidates,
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

    private fun defaultRemoteNameFor(
        brand: IrBrand,
        category: IrCategory,
        model: IrRemoteModel
    ): UiText {
        val suffix = model.realModelName?.let { UiText.Dynamic(it) } ?: category.displayText
        return UiText.resource(R.string.screen_default_remote_name, brand.displayText, suffix)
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

                val preferredIdx = preferredRemoteId?.let { targetId ->
                    remotes.indexOfFirst { it.remoteId == targetId }
                } ?: -1
                val savedIdx = saved?.remoteId?.let { targetId ->
                    remotes.indexOfFirst { it.remoteId == targetId }
                } ?: -1
                val restoredIndex = when {
                    preferredIdx >= 0 -> preferredIdx
                    savedIdx >= 0 -> savedIdx
                    else -> 0
                }
                val firstRemote = remotes[restoredIndex]
                val prepared = modelCache.prepare(firstRemote, remotes)
                val (primaryKey, secondaryKey, previewKeys) = prepared

                val defaultName = defaultRemoteNameFor(brand, category, firstRemote)
                val allKeys = mergeModelPairingButtons(primaryKey, secondaryKey, previewKeys)
                prepareAcTrial(firstRemote, allKeys)
                if (epoch != loadEpoch) return@launch
                val eval = progressStore.evaluateSession(
                    categoryId = category.id,
                    brandIdx = brand.brandIdx,
                    remotes = remotes,
                    currentRemoteId = firstRemote.remoteId,
                    currentButtons = allKeys,
                    loadedButtonsByRemote = modelCache.loadedButtons,
                    signalGroupsByRemote = modelCache.allSignalGroups
                )
                val acTrial = currentAcTrialState(firstRemote, allKeys)
                finishLoading()
                uiState.update {
                    it.copy(
                        step = restoredStep,
                        selectedBrand = brand,
                        remotes = remotes,
                        currentRemoteIndex = restoredIndex,
                        primaryTestKey = primaryKey,
                        secondaryTestKey = secondaryKey,
                        allPreviewButtons = previewKeys,
                        customRemoteName = saved?.name.orEmpty(),
                        defaultRemoteName = defaultName.takeIf { saved?.name.isNullOrBlank() },
                        verifiedFunctions = eval.verifiedFunctions,
                        observations = eval.observations,
                        distinguishingKeys = eval.distinguishingKeys.toSet(),
                        recommendedKeyId = eval.recommendedKeyId,
                        activeCandidateIds = eval.activeCandidateIds,
                        candidateMatchCounts = eval.candidateMatchCounts,
                        candidateMismatchCounts = eval.candidateMismatchCounts,
                        candidateStatus = eval.candidateStatus,
                        pendingNoResponseButton = null,
                        autoAdvanceNotice = null,
                        canUndoFeedback = eval.canUndoFeedback,
                        canRestoreCandidates = eval.canRestoreCandidates,
                        acTrialState = acTrial,
                        captureSession = null,
                        focusedKeyId = null,
                        showAllNoResponseDialog = false,
                        testedButton = null,
                        canConfirmTest = false,
                        isLoading = false,
                        error = null,
                        errorAction = null
                    )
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
                val savedIndex = remotes.indexOfFirst { it.remoteId == (preferredRemoteId ?: saved?.remoteId) }
                val selectedIndex = savedIndex.coerceAtLeast(0)
                val firstRemote = remotes[selectedIndex]
                val brand = session.brandFor(firstRemote)
                val category = session.categoryFor(firstRemote, uiState.value.categories)
                // One power signal can match thousands of remotes. Load their profiles on selection.
                val prepared = modelCache.prepare(firstRemote, remotes, eagerIndex = false)
                val (primaryKey, secondaryKey, previewKeys) = prepared
                val defaultName = defaultRemoteNameFor(brand, category, firstRemote)
                val allKeys = mergeModelPairingButtons(primaryKey, secondaryKey, previewKeys)
                prepareAcTrial(firstRemote, allKeys)
                if (epoch != loadEpoch) return@launch
                if (restoreStep == null) {
                    progressStore.clearSession(targetKey)
                    progressStore.progress = progressStore.progress.copy(brands = progressStore.progress.brands - targetKey)
                }
                val eval = progressStore.evaluateSession(
                    categoryId = category.id,
                    brandIdx = brand.brandIdx,
                    captured = true,
                    remotes = remotes,
                    currentRemoteId = firstRemote.remoteId,
                    currentButtons = allKeys,
                    loadedButtonsByRemote = modelCache.loadedButtons,
                    signalGroupsByRemote = modelCache.allSignalGroups
                )
                val acTrial = currentAcTrialState(firstRemote, allKeys)
                finishLoading()
                uiState.update {
                    it.copy(
                        step = restoreStep?.takeIf { savedIndex >= 0 } ?: AddRemoteStep.WIZARD,
                        selectedCategory = category,
                        selectedBrand = brand,
                        remotes = remotes,
                        currentRemoteIndex = selectedIndex,
                        primaryTestKey = primaryKey,
                        secondaryTestKey = secondaryKey,
                        allPreviewButtons = previewKeys,
                        customRemoteName = saved?.name.orEmpty(),
                        defaultRemoteName = defaultName.takeIf { saved?.name.isNullOrBlank() },
                        verifiedFunctions = eval.verifiedFunctions,
                        observations = eval.observations,
                        distinguishingKeys = eval.distinguishingKeys.toSet(),
                        recommendedKeyId = eval.recommendedKeyId,
                        activeCandidateIds = eval.activeCandidateIds,
                        candidateMatchCounts = eval.candidateMatchCounts,
                        candidateMismatchCounts = eval.candidateMismatchCounts,
                        candidateStatus = eval.candidateStatus,
                        pendingNoResponseButton = null,
                        autoAdvanceNotice = null,
                        canUndoFeedback = eval.canUndoFeedback,
                        canRestoreCandidates = eval.canRestoreCandidates,
                        acTrialState = acTrial,
                        captureSession = session,
                        focusedKeyId = null,
                        showAllNoResponseDialog = false,
                        testedButton = null,
                        canConfirmTest = false,
                        isLoading = false,
                        error = null,
                        errorAction = null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) loadFailed(e, retry)
            }
        }
    }

    fun nextModel() {
        val state = uiState.value
        val baseIndex = pendingModelIndex ?: state.currentRemoteIndex
        val targetIndex = state.nextActiveCandidateIndex(baseIndex) ?: return
        updateModelIndex(targetIndex)
    }

    fun prevModel() {
        val state = uiState.value
        val baseIndex = pendingModelIndex ?: state.currentRemoteIndex
        val targetIndex = state.prevActiveCandidateIndex(baseIndex) ?: return
        updateModelIndex(targetIndex)
    }

    fun selectModel(index: Int) {
        val state = uiState.value
        if (index in state.remotes.indices) {
            updateModelIndex(index)
        }
    }

    /** Prepare in the sweep coroutine so pausing also cancels any pending model change. */
    internal suspend fun selectSweepCandidate(index: Int) {
        val state = uiState.value
        if (state.currentRemoteIndex == index) return
        val model = state.remotes[index]
        val data = modelCache.prepare(model, state.remotes, eagerIndex = !state.isCaptureMatchedSession)
        prepareAcTrial(model, mergeModelPairingButtons(data.primaryTestKey, data.secondaryTestKey, data.allPreviewButtons))
        kotlin.coroutines.coroutineContext.ensureActive()
        checkpoint()
        clearFeedback()
        applyPreparedModel(index, model, data)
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

    private fun applyPreparedModel(
        newIndex: Int,
        model: IrRemoteModel,
        data: PreparedModelData,
        autoAdvanceNotice: PairingAutoAdvanceNotice? = null,
        showAllNoResponseDialog: Boolean = false
    ) {
        val allKeys = mergeModelPairingButtons(
            data.primaryTestKey,
            data.secondaryTestKey,
            data.allPreviewButtons
        )
        val acTrial = currentAcTrialState(model, allKeys)
        uiState.update { state ->
            val eval = progressStore.evaluateSession(
                categoryId = state.selectedCategory?.id,
                brandIdx = state.selectedBrand?.brandIdx,
                captured = state.isCaptureMatchedSession,
                remotes = state.remotes,
                currentRemoteId = model.remoteId,
                currentButtons = allKeys,
                loadedButtonsByRemote = modelCache.loadedButtons,
                signalGroupsByRemote = modelCache.allSignalGroups
            )
            val brand = state.captureSession?.brandFor(model) ?: state.selectedBrand
            val category = state.captureSession?.categoryFor(model, state.categories) ?: state.selectedCategory
            val updatedDefaultName = if (state.defaultRemoteName != null && brand != null && category != null) {
                defaultRemoteNameFor(brand, category, model)
            } else {
                state.defaultRemoteName
            }
            state.copy(
                selectedBrand = brand,
                selectedCategory = category,
                currentRemoteIndex = newIndex,
                defaultRemoteName = updatedDefaultName,
                verifiedFunctions = eval.verifiedFunctions,
                observations = eval.observations,
                distinguishingKeys = eval.distinguishingKeys.toSet(),
                recommendedKeyId = eval.recommendedKeyId,
                activeCandidateIds = eval.activeCandidateIds,
                candidateMatchCounts = eval.candidateMatchCounts,
                candidateMismatchCounts = eval.candidateMismatchCounts,
                candidateStatus = eval.candidateStatus,
                pendingNoResponseButton = null,
                autoAdvanceNotice = autoAdvanceNotice,
                canUndoFeedback = eval.canUndoFeedback,
                canRestoreCandidates = eval.canRestoreCandidates,
                acTrialState = acTrial,
                focusedKeyId = null,
                showAllNoResponseDialog = showAllNoResponseDialog,
                testedButton = null,
                canConfirmTest = false,
                primaryTestKey = data.primaryTestKey,
                secondaryTestKey = data.secondaryTestKey,
                allPreviewButtons = data.allPreviewButtons,
                isLoading = false,
                error = null,
                errorAction = null
            )
        }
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
            applyPreparedModel(
                newIndex,
                model,
                cached,
                autoAdvanceNotice = preserveAutoAdvanceNotice,
                showAllNoResponseDialog = preserveAllNoResponseDialog
            )
            return
        }

        val epoch = beginLoading(cancelBackground = false)
        pendingModelIndex = newIndex
        loadJob = scope.launch {
            try {
                val prepared = modelCache.prepare(model, remotes, eagerIndex = !state.isCaptureMatchedSession)
                val allKeys = mergeModelPairingButtons(
                    prepared.primaryTestKey,
                    prepared.secondaryTestKey,
                    prepared.allPreviewButtons
                )
                prepareAcTrial(model, allKeys)
                if (epoch != loadEpoch) return@launch
                finishLoading()
                applyPreparedModel(
                    newIndex,
                    model,
                    prepared,
                    autoAdvanceNotice = preserveAutoAdvanceNotice,
                    showAllNoResponseDialog = preserveAllNoResponseDialog
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) {
                    loadFailed(e) {
                        updateModelIndex(newIndex, preserveAutoAdvanceNotice, preserveAllNoResponseDialog)
                    }
                }
            }
        }
    }

    companion object {
        private const val LOADING_INDICATOR_DELAY_MS = 180L
    }
}
