package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

/** Serializes brand selection and model changes; superseded results must never reach the UI. */
internal class PairingModelSelection(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<AddRemoteUiState>,
    private val irDbRepository: IrCatalog,
    private val progressStore: PairingProgressStore,
    private val onRetry: (() -> Unit) -> Unit,
    private val checkpoint: () -> Unit,
    private val clearFeedback: () -> Unit
) {
    private val modelCache = PairingModelCache(irDbRepository)
    private var pendingModelIndex: Int? = null
    private var pendingBrandKey: String? = null
    private var loadingIndicatorJob: Job? = null

    private var loadJob: Job? = null
    private var loadEpoch = 0
    private val isSwitchingModel: Boolean get() = pendingModelIndex != null
    private val isSelectingBrand: Boolean get() = pendingBrandKey != null
    val busy: Boolean get() = isSwitchingModel || isSelectingBrand

    fun isPending(brandKey: String) = pendingBrandKey == brandKey

    fun reset() {
        cancelLoad()
        modelCache.clear()
    }

    fun cancelLoad() {
        loadEpoch++
        loadJob?.cancel()
        loadJob = null
        finishLoading()
    }

    private fun finishLoading() {
        loadingIndicatorJob?.cancel()
        loadingIndicatorJob = null
        pendingModelIndex = null
        pendingBrandKey = null
    }

    private fun beginLoading(): Int {
        cancelLoad()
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

    private fun loadFailed(error: Exception, retry: () -> Unit) {
        finishLoading()
        onRetry(retry)
        val mapped = error.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
            .wrapped(R.string.msg_codes_load_failed, ErrorAction.Retry)
        uiState.update { it.copy(isLoading = false, error = mapped.message, errorAction = mapped.action) }
    }

    fun selectBrand(category: IrCategory, brand: IrBrand, restoredStep: AddRemoteStep, retry: () -> Unit) {
        val targetKey = progressStore.brandKey(category.id, brand.brandIdx)
        val epoch = beginLoading()
        modelCache.clear()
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

                val restoredIndex = remotes.indexOfFirst { it.remoteId == saved?.remoteId }.coerceAtLeast(0)
                val firstRemote = remotes[restoredIndex]
                val prepared = modelCache.prepare(firstRemote, remotes)
                val (primaryKey, secondaryKey, previewKeys, distinctions) = prepared

                val defaultName = UiText.resource(R.string.screen_default_remote_name, brand.displayText, category.displayText)
                if (epoch != loadEpoch) return@launch
                modelCache[firstRemote.remoteId] = prepared
                val allKeys = previewKeys + listOfNotNull(primaryKey, secondaryKey)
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
                        verifiedFunctions = progressStore.verifiedFor(it, firstRemote.remoteId, allKeys, brand.brandIdx),
                        observations = progressStore.observationsFor(it, firstRemote.remoteId, allKeys, brand.brandIdx),
                        distinguishingKeys = distinctions,
                        testedButton = null,
                        canConfirmTest = false,
                        isLoading = false,
                        error = null,
                        errorAction = null
                    )
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == loadEpoch) loadFailed(e, retry)
            }
        }
    }

    fun nextModel() {
        val state = uiState.value
        val baseIndex = pendingModelIndex ?: state.currentRemoteIndex
        if (baseIndex < state.remotes.size - 1) {
            updateModelIndex(baseIndex + 1)
        }
    }

    fun prevModel() {
        val state = uiState.value
        val baseIndex = pendingModelIndex ?: state.currentRemoteIndex
        if (baseIndex > 0) {
            updateModelIndex(baseIndex - 1)
        }
    }

    private fun applyPreparedModel(newIndex: Int, remoteId: String, data: PreparedModelData) {
        val allKeys = data.allPreviewButtons + listOfNotNull(data.primaryTestKey, data.secondaryTestKey)
        uiState.update {
            it.copy(
                currentRemoteIndex = newIndex,
                verifiedFunctions = progressStore.verifiedFor(it, remoteId, allKeys),
                observations = progressStore.observationsFor(it, remoteId, allKeys),
                distinguishingKeys = data.distinguishingKeys,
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

    private fun updateModelIndex(newIndex: Int) {
        val state = uiState.value
        if (state.isSendingTest || state.isSaving || isSelectingBrand || (state.isLoading && !isSwitchingModel)) return
        val remotes = state.remotes
        val model = remotes.getOrNull(newIndex) ?: return
        if (newIndex == state.currentRemoteIndex && !isSwitchingModel) return

        checkpoint()
        clearFeedback()
        modelCache[model.remoteId]?.let { cached ->
            cancelLoad()
            applyPreparedModel(newIndex, model.remoteId, cached)
            return
        }

        val epoch = beginLoading()
        pendingModelIndex = newIndex
        loadJob = scope.launch {
            try {
                val prepared = modelCache.prepare(model, remotes)
                if (epoch != loadEpoch) return@launch
                modelCache[model.remoteId] = prepared
                finishLoading()
                applyPreparedModel(newIndex, model.remoteId, prepared)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == loadEpoch) loadFailed(e) { updateModelIndex(newIndex) }
            }
        }
    }

    companion object {
        private const val LOADING_INDICATOR_DELAY_MS = 180L
    }
}
