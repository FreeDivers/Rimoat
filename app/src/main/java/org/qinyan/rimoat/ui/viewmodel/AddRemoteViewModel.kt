package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.verifiedFunctionId
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.ui.screens.BrandIndexGroup
import org.qinyan.rimoat.ui.screens.groupBrandsByIndex
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.TransmissionReceipt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@kotlinx.serialization.Serializable
enum class AddRemoteStep {
    CATEGORY,
    BRAND,
    WIZARD,
    CONFIRM
}

data class AddRemoteUiState(
    val step: AddRemoteStep = AddRemoteStep.CATEGORY,
    val categories: List<IrCategory> = emptyList(),
    val selectedCategory: IrCategory? = null,
    val brands: List<IrBrand> = emptyList(),
    val brandGroupsCn: List<BrandIndexGroup>? = null,
    val brandGroupsEn: List<BrandIndexGroup>? = null,
    val selectedBrand: IrBrand? = null,
    val lockedBrand: IrBrand? = null,
    val brandSearchQuery: String = "",
    val remotes: List<IrRemoteModel> = emptyList(),
    val currentRemoteIndex: Int = 0,
    val primaryTestKey: RemoteButton? = null,
    val secondaryTestKey: RemoteButton? = null,
    val allPreviewButtons: List<RemoteButton> = emptyList(),
    val isSendingTest: Boolean = false,
    val customRemoteName: String = "",
    val room: String = "",
    val defaultRemoteName: UiText? = null,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val error: UiText? = null,
    val errorAction: ErrorAction? = null,
    val testedButton: RemoteButton? = null,
    val canConfirmTest: Boolean = false,
    val verifiedFunctions: Set<String> = emptySet(),
    val observations: Map<String, PairingObservation> = emptyMap(),
    val distinguishingKeys: Set<String> = emptySet(),
    val sessionRevision: Int = 0
) {
    val verifiedCount: Int
        get() = observations.values.count { it.result == PairingResult.VALID }

    val currentRemote: IrRemoteModel?
        get() = remotes.getOrNull(currentRemoteIndex)
}

class AddRemoteViewModel(
    private val irDbRepository: IrCatalog,
    private val remoteRepository: RemoteRepository,
    val transmitterManager: IrTransmitterManager,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val initialBrand: IrBrand? = null,
    private val transmitSignals: suspend (List<IrSignal>, String) -> Result<TransmissionReceipt> = { signals, owner ->
        transmitterManager.transmitWithReceipt(signals, owner)
    }
) : ViewModel() {

    private val _uiState = MutableStateFlow(AddRemoteUiState(isLoading = true, room = savedStateHandle["remote_room"] ?: ""))
    val uiState: StateFlow<AddRemoteUiState> = _uiState.asStateFlow()
    val rooms = remoteRepository.rooms

    private val progressStore = PairingProgressStore(savedStateHandle)
    private var progress: PairingProgress
        get() = progressStore.progress
        set(value) { progressStore.progress = value }
    private var restoring = true
    private var flowCompleted = false
    private fun brandKey(category: Int, brand: Int) = progressStore.brandKey(category, brand)
    private fun updateBrandProgress(key: String, update: (BrandProgress) -> BrandProgress) =
        progressStore.updateBrandProgress(key, update)
    private fun checkpoint() {
        if (restoring || flowCompleted) return
        val state = _uiState.value
        progress = progress.copy(categoryId = state.selectedCategory?.id, brandId = state.selectedBrand?.brandIdx,
            step = state.step, query = state.brandSearchQuery)
        val category = state.selectedCategory
        val brand = state.selectedBrand
        val model = state.currentRemote
        if (category != null && brand != null && model != null && state.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)) {
            val key = brandKey(category.id, brand.brandIdx)
            updateBrandProgress(key) { previous ->
                previous.copy(remoteId = model.remoteId, name = state.customRemoteName)
            }
        }
        persistProgress()
    }
    private fun persistProgress() = progressStore.persistProgress()
    private fun observationsFor(
        remoteId: String,
        buttons: List<RemoteButton>,
        brandIdx: Int? = _uiState.value.selectedBrand?.brandIdx
    ): Map<String, PairingObservation> {
        val state = _uiState.value
        val key = brandKey(state.selectedCategory?.id ?: return emptyMap(), brandIdx ?: return emptyMap())
        val brand = progress.brands[key] ?: return emptyMap()
        val legacy = brand.verified[remoteId].orEmpty().mapValues { PairingObservation(it.value, PairingResult.VALID, sent = true) }
        val records = legacy + brand.observations[remoteId].orEmpty()
        return buttons.distinctBy { it.id }.mapNotNull { button ->
            records[button.id]?.takeIf { it.fingerprint == pairingFingerprint(button) }?.let { button.id to it }
        }.toMap()
    }
    private fun verifiedFor(
        remoteId: String,
        buttons: List<RemoteButton>,
        brandIdx: Int? = _uiState.value.selectedBrand?.brandIdx
    ): Set<String> {
        val records = observationsFor(remoteId, buttons, brandIdx)
        return buttons.filter { records[it.id]?.result == PairingResult.VALID }.map { it.id }.toSet()
    }
    private fun recordObservation(button: RemoteButton, observation: PairingObservation) {
        val state = _uiState.value
        val key = brandKey(state.selectedCategory?.id ?: return, state.selectedBrand?.brandIdx ?: return)
        val model = state.currentRemote?.remoteId ?: return
        updateBrandProgress(key) { brand ->
            brand.copy(
                observations = brand.observations + (model to (brand.observations[model].orEmpty() + (button.id to observation))),
                verified = brand.verified + (model to (brand.verified[model].orEmpty() - button.id))
            )
        }
        persistProgress()
    }
    private data class PreparedModelData(
        val primaryTestKey: RemoteButton?,
        val secondaryTestKey: RemoteButton?,
        val allPreviewButtons: List<RemoteButton>,
        val distinguishingKeys: Set<String>
    )

    private val preparedModels = mutableMapOf<String, PreparedModelData>()
    private val profileButtonsCache = mutableMapOf<String, List<RemoteButton>>()
    private var pendingModelIndex: Int? = null
    private var pendingBrandKey: String? = null
    private var loadingIndicatorJob: Job? = null

    private fun clearModelCaches() {
        preparedModels.clear()
        profileButtonsCache.clear()
    }

    private suspend fun cachedProfileButtons(model: IrRemoteModel): List<RemoteButton> {
        profileButtonsCache[model.remoteId]?.let { return it }
        return irDbRepository.buildRemoteProfile(model).buttons.also {
            profileButtonsCache[model.remoteId] = it
        }
    }

    private suspend fun differences(model: IrRemoteModel, remotes: List<IrRemoteModel>, keys: List<RemoteButton>): Set<String> {
        if (keys.none { it.acAction == null && it.hasSignal }) return emptySet()
        val neighbour = remotes.firstOrNull { it.remoteId != model.remoteId } ?: return emptySet()
        return runCatching { distinguishingPairingKeys(keys, cachedProfileButtons(neighbour)) }
            .getOrElse { if (it is CancellationException) throw it else emptySet() }
    }

    private var loadJob: Job? = null
    private var loadEpoch = 0
    private var allCategories: List<IrCategory> = emptyList()
    private var saveJob: Job? = null
    private var saveEpoch = 0
    private var retryAction: (() -> Unit)? = null
    private val saving: Boolean get() = _uiState.value.isSaving
    private val isSwitchingModel: Boolean get() = pendingModelIndex != null
    private val isSelectingBrand: Boolean get() = pendingBrandKey != null
    private fun cancelLoad(): Int {
        loadJob?.cancel()
        loadJob = null
        loadingIndicatorJob?.cancel()
        loadingIndicatorJob = null
        pendingModelIndex = null
        pendingBrandKey = null
        return ++loadEpoch
    }
    private var testJob: Job? = null
    private var testEpoch = 0
    private val feedbackOwner = java.util.UUID.randomUUID().toString()
    private val _feedback = MutableStateFlow<org.qinyan.rimoat.hardware.TransmitLog?>(null)
    val lastTransmitLog = _feedback.asStateFlow()
    fun dismissFeedback(log: org.qinyan.rimoat.hardware.TransmitLog) { _feedback.compareAndSet(log, null) }
    fun clearFeedback() { _feedback.value = null }
    fun dismissError(message: UiText) { _uiState.update { if (it.error == message) it.copy(error = null, errorAction = null) else it } }
    fun retryLastAction() { retryAction?.invoke() }

    init {
        viewModelScope.launch {
            transmitterManager.lastTransmitLog.collect { log -> if (log?.ownerId == feedbackOwner) _feedback.value = log }
        }
        if (initialBrand != null && progress.categoryId == null && progress.step == AddRemoteStep.CATEGORY) {
            startFromBrand(initialBrand)
        } else {
            loadCategories()
        }
        viewModelScope.launch {
            uiState
                .filter { !it.isLoading }
                .map { state ->
                    ProgressCheckpointKey(
                        categoryId = state.selectedCategory?.id,
                        brandId = state.selectedBrand?.brandIdx,
                        step = state.step,
                        query = state.brandSearchQuery,
                        remoteId = state.currentRemote?.remoteId,
                        customName = state.customRemoteName,
                        observations = state.observations
                    )
                }
                .distinctUntilChanged()
                .collect { checkpoint() }
        }
    }

    private fun loadCategories() {
        val epoch = cancelLoad()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null, errorAction = null) }
            try {
                val categories = irDbRepository.getCategories()
                if (epoch != loadEpoch) return@launch
                allCategories = categories
                _uiState.update { it.copy(categories = categories, isLoading = false) }
                val draft = progress
                val category = categories.firstOrNull { it.id == draft.categoryId }
                if (restoring && category != null && draft.step != AddRemoteStep.CATEGORY) {
                    _uiState.update {
                        it.copy(
                            selectedCategory = category,
                            lockedBrand = initialBrand?.takeIf { b -> b.brandIdx == draft.brandId },
                            step = AddRemoteStep.BRAND,
                            brandSearchQuery = draft.query,
                            isLoading = true
                        )
                    }
                    val brands = irDbRepository.getBrandsForCategory(category.id, draft.query)
                    val (groupsCn, groupsEn) = precomputeBrandGroups(brands)
                    if (epoch != loadEpoch) return@launch
                    _uiState.update { it.copy(brands = brands, brandGroupsCn = groupsCn, brandGroupsEn = groupsEn, isLoading = false) }
                    val brand = brands.firstOrNull { it.brandIdx == draft.brandId }
                        ?: if (draft.brandId != null && draft.query.isNotBlank() && draft.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)) {
                            irDbRepository.getBrandsForCategory(category.id, "").firstOrNull { it.brandIdx == draft.brandId }
                        } else null
                    if (epoch != loadEpoch) return@launch
                    restoring = false
                    if (brand != null && draft.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)) {
                        selectBrand(brand, draft.step)
                    }
                } else restoring = false
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == loadEpoch) {
                    retryAction = ::loadCategories
                    val mapped = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                        .wrapped(R.string.msg_categories_load_failed, ErrorAction.Retry)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = mapped.message,
                            errorAction = mapped.action
                        )
                    }
                }
            } finally {
                restoring = false
            }
        }
    }

    fun startFromBrand(brand: IrBrand) {
        if (saving) return
        savedStateHandle.remove<String>("remote_room")
        flowCompleted = false
        restoring = false
        progressStore.clear()
        clearModelCaches()
        testPressCounts.clear()
        saveEpoch++
        saveJob?.cancel()
        saveJob = null
        val epoch = cancelLoad()
        testEpoch++
        testJob?.cancel()
        clearFeedback()
        _uiState.update {
            AddRemoteUiState(
                step = AddRemoteStep.CATEGORY,
                lockedBrand = brand,
                selectedBrand = brand,
                isLoading = true,
                sessionRevision = it.sessionRevision + 1
            )
        }
        loadJob = viewModelScope.launch {
            try {
                val supported = irDbRepository.getCategoriesForBrand(brand.brandIdx)
                if (epoch != loadEpoch) return@launch
                when {
                    supported.size == 1 -> {
                        val onlyCategory = supported.first()
                        _uiState.update {
                            it.copy(
                                categories = supported,
                                selectedCategory = onlyCategory,
                                lockedBrand = brand,
                                selectedBrand = brand
                            )
                        }
                        selectBrand(brand)
                    }
                    supported.isNotEmpty() -> {
                        _uiState.update {
                            it.copy(
                                step = AddRemoteStep.CATEGORY,
                                categories = supported,
                                lockedBrand = brand,
                                selectedBrand = brand,
                                isLoading = false
                            )
                        }
                    }
                    else -> {
                        _uiState.update { it.copy(lockedBrand = null, selectedBrand = null) }
                        if (initialBrand != null && progress.categoryId == null && progress.step == AddRemoteStep.CATEGORY) {
            startFromBrand(initialBrand)
        } else {
            loadCategories()
        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) {
                    retryAction = { startFromBrand(brand) }
                    val mapped = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                        .wrapped(R.string.msg_categories_load_failed, ErrorAction.Retry)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = mapped.message,
                            errorAction = mapped.action
                        )
                    }
                }
            }
        }
    }

    fun selectCategory(category: IrCategory) {
        if (saving) return
        val locked = _uiState.value.lockedBrand
        if (locked != null) {
            flowCompleted = false
            checkpoint()
            restoring = false
            _uiState.update {
                it.copy(
                    selectedCategory = category,
                    selectedBrand = locked,
                    error = null,
                    errorAction = null
                )
            }
            selectBrand(locked)
            return
        }
        flowCompleted = false
        checkpoint()
        restoring = false
        clearModelCaches()
        val epoch = cancelLoad()
        _uiState.update { AddRemoteUiState(categories = it.categories, selectedCategory = category,
            step = AddRemoteStep.BRAND, isLoading = true, sessionRevision = it.sessionRevision, room = it.room) }
        loadJob = viewModelScope.launch { loadBrands(category.id, "", epoch) }
    }

    fun searchBrand(query: String) {
        val state = _uiState.value
        if (state.step != AddRemoteStep.BRAND || saving) return
        val categoryId = state.selectedCategory?.id ?: return
        restoring = false
        val epoch = cancelLoad()
        _uiState.update { it.copy(brandSearchQuery = query, isLoading = true, error = null, errorAction = null) }
        loadJob = viewModelScope.launch { loadBrands(categoryId, query, epoch) }
    }

    private suspend fun precomputeBrandGroups(brands: List<IrBrand>): Pair<List<BrandIndexGroup>, List<BrandIndexGroup>> {
        if (android.os.Looper.getMainLooper() == null) {
            return groupBrandsByIndex(brands, false) to groupBrandsByIndex(brands, true)
        }
        return withContext(Dispatchers.Default) {
            groupBrandsByIndex(brands, false) to groupBrandsByIndex(brands, true)
        }
    }

    private suspend fun loadBrands(categoryId: Int, query: String, epoch: Int) {
        try {
            val brands = irDbRepository.getBrandsForCategory(categoryId, query)
            val (groupsCn, groupsEn) = precomputeBrandGroups(brands)
            if (epoch == loadEpoch) _uiState.update {
                it.copy(brands = brands, brandGroupsCn = groupsCn, brandGroupsEn = groupsEn, isLoading = false)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (epoch == loadEpoch) {
                retryAction = { searchBrand(query) }
                val mapped = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                    .wrapped(R.string.msg_brands_load_failed, ErrorAction.Retry)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = mapped.message,
                        errorAction = mapped.action
                    )
                }
            }
        }
    }

    fun selectBrand(brand: IrBrand, restoredStep: AddRemoteStep = AddRemoteStep.WIZARD) {
        val category = _uiState.value.selectedCategory ?: return
        if (saving) return
        val targetKey = brandKey(category.id, brand.brandIdx)
        if (pendingBrandKey == targetKey && _uiState.value.step != AddRemoteStep.WIZARD) return
        restoring = false
        checkpoint()
        onScreenStopped()
        clearModelCaches()
        val saved = progress.brands[targetKey]
        val epoch = cancelLoad()
        pendingBrandKey = targetKey
        val currentState = _uiState.value
        if (currentState.error != null || currentState.errorAction != null) {
            _uiState.update { it.copy(error = null, errorAction = null) }
        }
        if (!currentState.isLoading) {
            loadingIndicatorJob = viewModelScope.launch {
                kotlinx.coroutines.delay(LOADING_INDICATOR_DELAY_MS)
                if (epoch == loadEpoch && pendingBrandKey == targetKey) {
                    _uiState.update { it.copy(isLoading = true) }
                }
            }
        }
        loadJob = viewModelScope.launch {
            try {
                val remotes = irDbRepository.getRemotesForBrand(category.id, brand.brandIdx)
                if (epoch != loadEpoch) return@launch
                if (remotes.isEmpty()) {
                    pendingBrandKey = null
                    loadingIndicatorJob?.cancel()
                    loadingIndicatorJob = null
                    _uiState.update {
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
                val (primaryKey, secondaryKey) = irDbRepository.getTestKeysForRemote(firstRemote.remoteId)
                val previewKeys = cachedProfileButtons(firstRemote)
                val distinctions = differences(firstRemote, remotes, previewKeys)

                val defaultName = UiText.resource(R.string.screen_default_remote_name, brand.displayText, category.displayText)
                if (epoch != loadEpoch) return@launch
                preparedModels[firstRemote.remoteId] = PreparedModelData(
                    primaryTestKey = primaryKey,
                    secondaryTestKey = secondaryKey,
                    allPreviewButtons = previewKeys,
                    distinguishingKeys = distinctions
                )
                val allKeys = previewKeys + listOfNotNull(primaryKey, secondaryKey)
                pendingBrandKey = null
                loadingIndicatorJob?.cancel()
                loadingIndicatorJob = null
                _uiState.update {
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
                        verifiedFunctions = verifiedFor(firstRemote.remoteId, allKeys, brand.brandIdx),
                        observations = observationsFor(firstRemote.remoteId, allKeys, brand.brandIdx),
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
                if (epoch == loadEpoch) {
                    pendingBrandKey = null
                    loadingIndicatorJob?.cancel()
                    loadingIndicatorJob = null
                    retryAction = { selectBrand(brand, restoredStep) }
                    val mapped = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                        .wrapped(R.string.msg_codes_load_failed, ErrorAction.Retry)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = mapped.message,
                            errorAction = mapped.action
                        )
                    }
                }
            }
        }
    }

    private val testPressCounts = mutableMapOf<String, Int>()
    fun testSignal(button: RemoteButton) {
        if (_uiState.value.isSendingTest || _uiState.value.isLoading || isSwitchingModel || isSelectingBrand || _uiState.value.step != AddRemoteStep.WIZARD) return
        val modelId = _uiState.value.currentRemote?.remoteId ?: return
        val epoch = ++testEpoch
        val logBefore = _feedback.value
        _uiState.update { it.copy(isSendingTest = true, testedButton = button, canConfirmTest = false) }
        testJob = viewModelScope.launch {
            try {
                val countKey = "${transmitterManager.currentTransmitterTypeAfterCheck()}:${button.id}"
                val index = testPressCounts[countKey] ?: 0
                val model = _uiState.value.currentRemote ?: run {
                    _uiState.update {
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
                if (epoch == testEpoch && _uiState.value.currentRemote?.remoteId == modelId) {
                    val prior = _uiState.value.observations[button.id]?.takeIf { it.fingerprint == pairingFingerprint(button) }
                    val observation = (prior ?: PairingObservation(pairingFingerprint(button))).copy(sent = true, simulated = receipt.simulated)
                    recordObservation(button, observation)
                    _uiState.update {
                        it.copy(
                            testedButton = if (receipt.simulated) null else button,
                            canConfirmTest = !receipt.simulated,
                            observations = it.observations + (button.id to observation)
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == testEpoch) {
                    val emittedFailureLog = _feedback.value !== logBefore && _feedback.value?.isSuccess == false
                    _uiState.update {
                        it.copy(
                            testedButton = null,
                            error = if (emittedFailureLog) it.error else e.toAppError(R.string.control_unknown_error)
                                .wrapped(R.string.msg_test_failed)
                                .message,
                            errorAction = if (emittedFailureLog) it.errorAction else null
                        )
                    }
                }
            }
            finally { if (epoch == testEpoch) _uiState.update { it.copy(isSendingTest = false) } }
        }
    }

    fun confirmTest(responded: Boolean) {
        val state = _uiState.value
        val button = state.testedButton ?: return
        if (!state.canConfirmTest) return
        val observation = PairingObservation(pairingFingerprint(button),
            if (responded) PairingResult.VALID else PairingResult.INVALID, sent = true)
        recordObservation(button, observation)
        _uiState.update {
            it.copy(
                testedButton = null,
                canConfirmTest = false,
                observations = it.observations + (button.id to observation),
                verifiedFunctions = if (responded) it.verifiedFunctions + button.id else it.verifiedFunctions - button.id
            )
        }
    }

    fun nextModel() {
        val state = _uiState.value
        val baseIndex = pendingModelIndex ?: state.currentRemoteIndex
        if (baseIndex < state.remotes.size - 1) {
            updateModelIndex(baseIndex + 1)
        }
    }

    fun prevModel() {
        val state = _uiState.value
        val baseIndex = pendingModelIndex ?: state.currentRemoteIndex
        if (baseIndex > 0) {
            updateModelIndex(baseIndex - 1)
        }
    }

    private fun applyPreparedModel(newIndex: Int, remoteId: String, data: PreparedModelData) {
        val allKeys = data.allPreviewButtons + listOfNotNull(data.primaryTestKey, data.secondaryTestKey)
        _uiState.update {
            it.copy(
                currentRemoteIndex = newIndex,
                verifiedFunctions = verifiedFor(remoteId, allKeys),
                observations = observationsFor(remoteId, allKeys),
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
        val state = _uiState.value
        if (state.isSendingTest || state.isSaving || isSelectingBrand || (state.isLoading && !isSwitchingModel)) return
        val remotes = state.remotes
        val model = remotes.getOrNull(newIndex) ?: return
        if (newIndex == state.currentRemoteIndex && !isSwitchingModel) return

        checkpoint()
        clearFeedback()
        val epoch = cancelLoad()
        preparedModels[model.remoteId]?.let { cached ->
            applyPreparedModel(newIndex, model.remoteId, cached)
            return
        }

        pendingModelIndex = newIndex
        if (state.error != null || state.errorAction != null) {
            _uiState.update { it.copy(error = null, errorAction = null) }
        }
        loadingIndicatorJob = viewModelScope.launch {
            kotlinx.coroutines.delay(LOADING_INDICATOR_DELAY_MS)
            if (epoch == loadEpoch && pendingModelIndex == newIndex) {
                _uiState.update { it.copy(isLoading = true) }
            }
        }
        loadJob = viewModelScope.launch {
            try {
                val (primaryKey, secondaryKey) = irDbRepository.getTestKeysForRemote(model.remoteId)
                val previewKeys = cachedProfileButtons(model)
                val distinctions = differences(model, remotes, previewKeys)
                if (epoch != loadEpoch) return@launch
                val prepared = PreparedModelData(primaryKey, secondaryKey, previewKeys, distinctions)
                preparedModels[model.remoteId] = prepared
                pendingModelIndex = null
                loadingIndicatorJob?.cancel()
                loadingIndicatorJob = null
                applyPreparedModel(newIndex, model.remoteId, prepared)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == loadEpoch) {
                    pendingModelIndex = null
                    loadingIndicatorJob?.cancel()
                    loadingIndicatorJob = null
                    retryAction = { updateModelIndex(newIndex) }
                    val mapped = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                        .wrapped(R.string.msg_codes_load_failed, ErrorAction.Retry)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = mapped.message,
                            errorAction = mapped.action
                        )
                    }
                }
            }
        }
    }

    fun proceedToConfirm() {
        if (_uiState.value.isSendingTest || _uiState.value.isLoading || isSwitchingModel || isSelectingBrand) return
        _uiState.update { it.copy(step = AddRemoteStep.CONFIRM, error = null, errorAction = null) }
    }

    fun updateCustomName(name: String) {
        _uiState.update { it.copy(customRemoteName = name.take(100), defaultRemoteName = null, error = null, errorAction = null) }
    }

    fun updateRoom(room: String) {
        if (_uiState.value.isSaving) return
        val selected = org.qinyan.rimoat.data.resolveRoomName(room, rooms.value)
        savedStateHandle["remote_room"] = selected
        _uiState.update { it.copy(room = selected) }
    }

    fun saveRemote(displayedName: String? = null, onSaved: (RemoteProfile) -> Unit) {
        val state = _uiState.value
        val model = state.currentRemote ?: return
        if (state.isSaving || state.isLoading || isSwitchingModel || isSelectingBrand) return
        val epoch = ++saveEpoch
        _uiState.update { it.copy(isLoading = true, isSaving = true, error = null, errorAction = null) }
        saveJob = viewModelScope.launch {
            try {
                val built = LegacyRemoteMigration.normalizeKeys(irDbRepository.buildRemoteProfile(model, if (state.defaultRemoteName != null) displayedName else state.customRemoteName))
                val profile = built.copy(room = org.qinyan.rimoat.data.resolveRoomName(state.room, rooms.value), verifiedFunctions = built.buttons
                    .filter { it.id in state.verifiedFunctions }.map { it.verifiedFunctionId }.distinct())
                if (epoch != saveEpoch) return@launch
                remoteRepository.saveRemote(profile)
                if (epoch != saveEpoch) return@launch
                flowCompleted = true
                progressStore.clear()
                clearModelCaches()
                savedStateHandle.remove<String>("remote_room")
                testPressCounts.clear()
                clearFeedback()
                _uiState.update { it.copy(isLoading = false, isSaving = false) }
                onSaved(profile)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch != saveEpoch) return@launch
                retryAction = { saveRemote(displayedName, onSaved) }
                val mapped = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                    .wrapped(R.string.msg_remote_save_failed, ErrorAction.Retry)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = mapped.message,
                        errorAction = mapped.action
                    )
                }
            } finally {
                if (epoch == saveEpoch) {
                    _uiState.update { it.copy(isSaving = false) }
                }
            }
        }
    }

    fun restartMatching() {
        val state = _uiState.value
        val category = state.selectedCategory ?: return
        val brand = state.selectedBrand ?: return
        if (saving || state.isSendingTest) return
        progress = progress.copy(brands = progress.brands - brandKey(category.id, brand.brandIdx))
        _uiState.update { it.copy(remotes = emptyList(), verifiedFunctions = emptySet(), customRemoteName = "") }
        testPressCounts.clear()
        selectBrand(brand)
    }

    fun reset() {
        savedStateHandle.remove<String>("remote_room")
        flowCompleted = false
        restoring = false
        progressStore.clear()
        clearModelCaches()
        testPressCounts.clear()
        saveEpoch++
        saveJob?.cancel()
        saveJob = null
        cancelLoad()
        testEpoch++
        testJob?.cancel()
        clearFeedback()
        val cachedCategories = allCategories
        _uiState.update {
            AddRemoteUiState(
                step = AddRemoteStep.CATEGORY,
                categories = cachedCategories,
                isLoading = cachedCategories.isEmpty(),
                sessionRevision = it.sessionRevision + 1
            )
        }
        if (cachedCategories.isEmpty()) loadCategories()
    }

    fun onScreenStopped() {
        checkpoint()
        testEpoch++
        testJob?.cancel()
        testJob = null
        clearFeedback()
        _uiState.update { it.copy(isSendingTest = false, testedButton = null, canConfirmTest = false) }
    }

    fun handleBack(): Boolean {
        if (saving || _uiState.value.isSendingTest) return true
        restoring = false
        cancelLoad()
        _uiState.update { it.copy(isLoading = false, error = null) }
        clearFeedback()
        checkpoint()
        val current = _uiState.value.step
        return when (current) {
            AddRemoteStep.CONFIRM -> {
                _uiState.update { it.copy(step = AddRemoteStep.WIZARD) }
                true
            }
            AddRemoteStep.WIZARD -> {
                onScreenStopped()
                clearModelCaches()
                val state = _uiState.value
                if (state.lockedBrand != null) {
                    if (state.categories.size <= 1) {
                        false
                    } else {
                        _uiState.update {
                            it.copy(
                                step = AddRemoteStep.CATEGORY,
                                selectedCategory = null,
                                testedButton = null
                            )
                        }
                        true
                    }
                } else {
                    _uiState.update { it.copy(step = AddRemoteStep.BRAND, testedButton = null) }
                    true
                }
            }
            AddRemoteStep.BRAND -> {
                _uiState.update { it.copy(step = AddRemoteStep.CATEGORY) }
                true
            }
            AddRemoteStep.CATEGORY -> false
        }
    }

    companion object {
        private const val LOADING_INDICATOR_DELAY_MS = 180L
    }

}
