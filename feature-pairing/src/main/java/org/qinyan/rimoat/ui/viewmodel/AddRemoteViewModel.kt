package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrBrandKind
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.data.verifiedFunctionId
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.hardware.learning.LearningTimeoutException
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import org.qinyan.rimoat.ui.screens.BrandIndexGroup
import org.qinyan.rimoat.ui.screens.filterMatchableCategories
import org.qinyan.rimoat.ui.screens.groupBrandsByIndex
import java.util.Locale

class AddRemoteViewModel(
    private val irDbRepository: IrCatalog,
    private val remoteRepository: RemoteRepository,
    val transmitterManager: IrTransmitterManager,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val initialBrand: IrBrand? = null,
    val learnerManager: IrLearnerManager? = null,
    private val initialCategoryId: Int? = null,
    private val initialRemoteId: String? = null,
    private val autoSweepIntervalMs: Long = DEFAULT_AUTO_SWEEP_INTERVAL_MS,
    transmitSignals: (suspend (List<IrSignal>, String) -> Result<TransmissionReceipt>)? = null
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

    private fun checkpoint() {
        if (!restoring && !flowCompleted) progressStore.checkpoint(_uiState.value)
    }

    private var loadJob: Job? = null
    private var loadEpoch = 0
    private var filterJob: Job? = null
    private var captureEpoch = 0
    private var captureJob: Job? = null
    private var captureStateObserverJob: Job? = null
    private var activeCaptureLearner: IrLearnerManager? = null
    private var allCategories: List<IrCategory> = emptyList()
    private var unfilteredBrands: List<IrBrand> = emptyList()
    private var unfilteredMatchingModels: List<IrRemoteModel> = emptyList()
    private var saveJob: Job? = null
    private var saveEpoch = 0
    private var autoSweepJob: Job? = null
    private var autoSweepEpoch = 0
    private var sweep: PairingSweepPlan? = null
    private var retryAction: (() -> Unit)? = null
    private val saving: Boolean get() = _uiState.value.isSaving
    private val selection: PairingModelSelection = PairingModelSelection(
        viewModelScope, _uiState, irDbRepository, progressStore,
        onRetry = { retryAction = it },
        checkpoint = ::checkpoint,
        clearFeedback = { clearFeedback() },
        prepareAcTrial = ::prepareAcTrial,
        currentAcTrialState = ::currentAcTrialState,
        onFeedbackUndone = ::onFeedbackUndone
    )
    private val tests: PairingTestSession = PairingTestSession(
        scope = viewModelScope,
        uiState = _uiState,
        transmitterManager = transmitterManager,
        irDbRepository = irDbRepository,
        progress = progressStore,
        onSessionFeedbackUpdated = { pending ->
            selection.applySessionFeedback(
                pendingNoResponseButton = pending,
                autoAdvanceIfExcluded = pending != null
            )
        },
        initialAcTrialSignalKey = selection::initialAcTrialSignalKey,
        usesDefaultTransmitter = transmitSignals == null,
        transmitOnRoute = if (transmitSignals == null) {
            { signals, owner, route -> transmitterManager.transmitWithReceipt(signals, owner, expectedType = route) }
        } else {
            null
        },
        transmitSignals = transmitSignals ?: { signals, owner -> transmitterManager.transmitWithReceipt(signals, owner) }
    )
    val lastTransmitLog: StateFlow<org.qinyan.rimoat.hardware.TransmitLog?> = tests.lastTransmitLog

    private suspend fun prepareAcTrial(model: IrRemoteModel, buttons: List<RemoteButton>) =
        tests.prepareModelAcTrial(model, buttons)

    private fun currentAcTrialState(model: IrRemoteModel, buttons: List<RemoteButton>): AcTrialDisplayState? =
        tests.displayStateFor(model, buttons)

    private fun onFeedbackUndone(remoteId: String, sequence: Long) =
        tests.onFeedbackUndone(remoteId, sequence)

    private fun cancelLoad(): Int {
        selection.cancelLoad()
        filterJob?.cancel()
        filterJob = null
        loadJob?.cancel()
        loadJob = null
        return ++loadEpoch
    }

    private suspend fun filterPopulatedCategories(rawCategories: List<IrCategory>): List<IrCategory> {
        val matchable = filterMatchableCategories(rawCategories)
        if (matchable.isEmpty()) return emptyList()
        val verifyAll = irDbRepository is IrDatabaseRepository
        val populated = ArrayList<IrCategory>(matchable.size)
        for (category in matchable) {
            val normalizedCode = category.code.trim().lowercase(Locale.ROOT)
            val shouldProbe = verifyAll || normalizedCode !in KNOWN_BUNDLED_CATALOG_CODES
            if (!shouldProbe) {
                populated += category
                continue
            }
            val brands = irDbRepository.getBrandsForCategory(category.id, "")
            if (brands.any { it.remoteCount > 0 }) {
                populated += category
            }
        }
        return populated
    }

    private fun filterBrandsByKind(
        brands: List<IrBrand>,
        category: IrCategory?,
        filter: BrandKindFilter
    ): List<IrBrand> {
        if (!category.supportsBrandKindFilter()) return brands
        return when (filter) {
            BrandKindFilter.ALL -> brands
            BrandKindFilter.BROADCAST_OPERATOR -> brands.filter { it.isBroadcastOperator }
            BrandKindFilter.HARDWARE_MANUFACTURER -> brands.filter { it.brandKind == IrBrandKind.HARDWARE_MANUFACTURER }
        }
    }

    private fun filterMatchingModelsByKind(
        models: List<IrRemoteModel>,
        filteredBrands: List<IrBrand>,
        category: IrCategory?,
        filter: BrandKindFilter
    ): List<IrRemoteModel> {
        if (models.isEmpty() || !category.supportsBrandKindFilter() || filter == BrandKindFilter.ALL) {
            return models
        }
        val allowedBrandIds = filteredBrands.mapTo(HashSet()) { it.brandIdx }
        return models.filter { it.brandIdx in allowedBrandIds }
    }

    fun dismissFeedback(log: org.qinyan.rimoat.hardware.TransmitLog): Unit = tests.dismissFeedback(log)
    fun clearFeedback(): Unit = tests.clearFeedback()
    fun dismissError(message: UiText) { _uiState.update { if (it.error == message) it.copy(error = null, errorAction = null) else it } }
    fun retryLastAction() { retryAction?.invoke() }

    init {
        if (initialBrand != null && progress.categoryId == null && progress.step == AddRemoteStep.CATEGORY) {
            if (initialCategoryId != null) {
                startFromCatalogModel(initialBrand, initialCategoryId, initialRemoteId)
            } else {
                startFromBrand(initialBrand)
            }
        } else {
            loadCategories()
        }
        viewModelScope.launch {
            combine(
                transmitterManager.transmitterType,
                transmitterManager.forceMockMode
            ) { _, _ -> tests.activeChannelSimulatedSync() }
                .distinctUntilChanged()
                .collect { simulated ->
                    tests.syncAcTrialDisplayForCurrentModel(simulatedOverride = simulated)
                }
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
                        observations = state.observations,
                        activeCandidateIds = state.activeCandidateIds,
                        candidateStatus = state.candidateStatus,
                        canUndoFeedback = state.canUndoFeedback,
                        captureQuery = state.captureSession?.query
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
                val categories = filterPopulatedCategories(irDbRepository.getCategories())
                if (epoch != loadEpoch) return@launch
                allCategories = categories
                val draft = progress
                _uiState.update { it.copy(categories = categories, isLoading = restoring && draft.captureQuery != null) }
                val capture = draft.captureQuery?.takeIf {
                    restoring && draft.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)
                }
                val originId = if (capture == null) draft.categoryId else capture.categoryId
                val category = categories.firstOrNull { it.id == originId }
                if (capture != null && capture.returnStep == AddRemoteStep.CATEGORY) {
                    val locked = initialBrand?.takeIf { it.brandIdx == capture.brandIdx }
                    val supported = locked?.let { filterMatchableCategories(irDbRepository.getCategoriesForBrand(it.brandIdx)) }
                    if (epoch != loadEpoch) return@launch
                    _uiState.update {
                        it.copy(lockedBrand = locked, selectedBrand = locked, categories = supported ?: categories)
                    }
                } else if (restoring && category != null && draft.step != AddRemoteStep.CATEGORY) {
                    _uiState.update {
                        it.copy(
                            selectedCategory = category,
                            lockedBrand = initialBrand?.takeIf { b -> b.brandIdx == draft.brandId },
                            step = AddRemoteStep.BRAND,
                            brandSearchQuery = draft.query,
                            brandKindFilter = BrandKindFilter.ALL,
                            isLoading = true
                        )
                    }
                    val rawBrands = irDbRepository.getBrandsForCategory(category.id, draft.query)
                    val matchedModels = if (draft.query.isNotBlank()) {
                        irDbRepository.searchModels(draft.query, categoryId = category.id, limit = 12)
                    } else {
                        emptyList()
                    }
                    val brands = filterBrandsByKind(rawBrands, category, BrandKindFilter.ALL)
                    val visibleModels = filterMatchingModelsByKind(matchedModels, brands, category, BrandKindFilter.ALL)
                    val (groupsCn, groupsEn) = precomputeBrandGroups(brands)
                    if (epoch != loadEpoch) return@launch
                    unfilteredBrands = rawBrands
                    unfilteredMatchingModels = matchedModels
                    _uiState.update {
                        it.copy(
                            brands = brands,
                            matchingModels = visibleModels,
                            brandGroupsCn = groupsCn,
                            brandGroupsEn = groupsEn,
                            isLoading = draft.captureQuery != null
                        )
                    }
                    if (capture == null && draft.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)) {
                        val brand = brands.firstOrNull { it.brandIdx == draft.brandId }
                            ?: if (draft.brandId != null && draft.query.isNotBlank()) {
                                irDbRepository.getBrandsForCategory(category.id, "").firstOrNull { it.brandIdx == draft.brandId }
                            } else null
                        if (epoch != loadEpoch) return@launch
                        if (brand != null) selectBrand(brand, draft.step)
                    }
                }
                if (capture != null) {
                    val session = findCapturedSession(capture)
                    if (epoch != loadEpoch) return@launch
                    restoring = false
                    if (session.matches.isEmpty()) {
                        _uiState.update { it.copy(isLoading = false, captureMatchState = CaptureMatchState.NoMatch) }
                    } else {
                        selection.selectCapturedCandidates(session, draft.step) {
                            restoring = true
                            loadCategories()
                        }
                    }
                } else if (epoch == loadEpoch) {
                    restoring = false
                    _uiState.update { it.copy(isLoading = false) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == loadEpoch) {
                    retryAction = {
                        restoring = progress.captureQuery != null
                        loadCategories()
                    }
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
                if (epoch == loadEpoch) restoring = false
            }
        }
    }

    private fun startFromCatalogModel(
        brand: IrBrand,
        categoryId: Int,
        remoteId: String?
    ) {
        if (saving) return
        savedStateHandle.remove<String>("remote_room")
        flowCompleted = false
        restoring = false
        progressStore.clear()
        selection.reset()
        resetTestSession()
        saveEpoch++
        saveJob?.cancel()
        saveJob = null
        val epoch = cancelLoad()
        tests.cancel()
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
                val supported = filterMatchableCategories(irDbRepository.getCategoriesForBrand(brand.brandIdx))
                val targetCategory = supported.firstOrNull { it.id == categoryId }
                    ?: filterMatchableCategories(irDbRepository.getCategories()).firstOrNull { it.id == categoryId }
                if (epoch != loadEpoch) return@launch
                if (targetCategory != null) {
                    val effectiveCategories = supported.ifEmpty { listOf(targetCategory) }
                    _uiState.update {
                        it.copy(
                            categories = effectiveCategories,
                            selectedCategory = targetCategory,
                            lockedBrand = brand,
                            selectedBrand = brand
                        )
                    }
                    selectBrand(brand, preferredRemoteId = remoteId)
                } else {
                    startFromBrand(brand)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch == loadEpoch) {
                    retryAction = { startFromCatalogModel(brand, categoryId, remoteId) }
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

    fun startFromBrand(brand: IrBrand) {
        if (saving) return
        cancelCaptureMatch()
        savedStateHandle.remove<String>("remote_room")
        flowCompleted = false
        restoring = false
        progressStore.clear()
        selection.reset()
        resetTestSession()
        saveEpoch++
        saveJob?.cancel()
        saveJob = null
        val epoch = cancelLoad()
        tests.cancel()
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
                val supported = filterMatchableCategories(irDbRepository.getCategoriesForBrand(brand.brandIdx))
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
                        loadCategories()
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
        cancelCaptureMatch()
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
        selection.reset()
        resetTestSession()
        unfilteredBrands = emptyList()
        unfilteredMatchingModels = emptyList()
        val epoch = cancelLoad()
        _uiState.update { AddRemoteUiState(categories = it.categories, selectedCategory = category,
            step = AddRemoteStep.BRAND, brandKindFilter = BrandKindFilter.ALL, isLoading = true, sessionRevision = it.sessionRevision, room = it.room) }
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

    fun setBrandKindFilter(filter: BrandKindFilter) {
        val state = _uiState.value
        if (saving || state.step != AddRemoteStep.BRAND || !state.selectedCategory.supportsBrandKindFilter()) return
        if (state.brandKindFilter == filter) return
        filterJob?.cancel()
        filterJob = null
        val filtered = filterBrandsByKind(unfilteredBrands, state.selectedCategory, filter)
        val visibleModels = filterMatchingModelsByKind(unfilteredMatchingModels, filtered, state.selectedCategory, filter)
        if (android.os.Looper.getMainLooper() == null || filtered.size <= 64) {
            val groupsCn = groupBrandsByIndex(filtered, false)
            val groupsEn = groupBrandsByIndex(filtered, true)
            _uiState.update {
                it.copy(
                    brandKindFilter = filter,
                    brands = filtered,
                    matchingModels = visibleModels,
                    brandGroupsCn = groupsCn,
                    brandGroupsEn = groupsEn
                )
            }
        } else {
            val epoch = loadEpoch
            _uiState.update { it.copy(brandKindFilter = filter, matchingModels = visibleModels) }
            filterJob = viewModelScope.launch {
                val (groupsCn, groupsEn) = precomputeBrandGroups(filtered)
                if (epoch == loadEpoch &&
                    _uiState.value.brandKindFilter == filter &&
                    _uiState.value.step == AddRemoteStep.BRAND
                ) {
                    _uiState.update {
                        it.copy(
                            brands = filtered,
                            matchingModels = visibleModels,
                            brandGroupsCn = groupsCn,
                            brandGroupsEn = groupsEn
                        )
                    }
                }
            }
        }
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
            val rawBrands = irDbRepository.getBrandsForCategory(categoryId, query)
            val matchedModels = if (query.isNotBlank()) {
                irDbRepository.searchModels(query, categoryId = categoryId, limit = 12)
            } else {
                emptyList()
            }
            val category = _uiState.value.selectedCategory
            val filter = _uiState.value.brandKindFilter
            val filtered = filterBrandsByKind(rawBrands, category, filter)
            val visibleModels = filterMatchingModelsByKind(matchedModels, filtered, category, filter)
            val (groupsCn, groupsEn) = precomputeBrandGroups(filtered)
            if (epoch == loadEpoch) {
                unfilteredBrands = rawBrands
                unfilteredMatchingModels = matchedModels
                _uiState.update {
                    it.copy(
                        brands = filtered,
                        matchingModels = visibleModels,
                        brandGroupsCn = groupsCn,
                        brandGroupsEn = groupsEn,
                        isLoading = false
                    )
                }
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

    fun selectBrand(
        brand: IrBrand,
        restoredStep: AddRemoteStep = AddRemoteStep.WIZARD,
        preferredRemoteId: String? = null
    ) {
        val category = _uiState.value.selectedCategory ?: return
        if (saving) return
        val targetKey = progressStore.brandKey(category.id, brand.brandIdx)
        if (selection.isPending(targetKey) && _uiState.value.step != AddRemoteStep.WIZARD) return
        val resolvedPreferredId = preferredRemoteId
            ?: _uiState.value.matchingModels.firstOrNull { it.brandIdx == brand.brandIdx }?.remoteId
        restoring = false
        checkpoint()
        onScreenStopped()
        resetTestSession()
        cancelLoad()
        selection.selectBrand(category, brand, restoredStep, preferredRemoteId = resolvedPreferredId) {
            selectBrand(brand, restoredStep, resolvedPreferredId)
        }
    }

    fun selectCatalogModel(model: IrRemoteModel) {
        val category = _uiState.value.selectedCategory ?: return
        if (saving || model.categoryId != category.id) return
        val brand = unfilteredBrands.firstOrNull { it.brandIdx == model.brandIdx }
            ?: _uiState.value.brands.firstOrNull { it.brandIdx == model.brandIdx }
            ?: model.toCatalogBrand(
                remoteCount = unfilteredMatchingModels.count { it.brandIdx == model.brandIdx }.coerceAtLeast(1)
            )
        selectBrand(brand, preferredRemoteId = model.remoteId)
    }

    fun testSignal(button: RemoteButton) {
        stopAutoSweep()
        if (!selection.busy && _uiState.value.captureMatchState == CaptureMatchState.Idle) tests.testSignal(button)
    }

    fun confirmTest(responded: Boolean) {
        stopAutoSweep()
        tests.confirmTest(responded)
        refreshSweep()
    }

    fun nextModel() {
        if (_uiState.value.isSendingTest) return
        resetSweep()
        selection.nextModel()
    }

    fun prevModel() {
        if (_uiState.value.isSendingTest) return
        resetSweep()
        selection.prevModel()
    }

    fun selectModel(remoteId: String) {
        val index = _uiState.value.remotes.indexOfFirst { it.remoteId == remoteId }
        if (index >= 0) selectModel(index)
    }

    fun selectModel(index: Int) {
        if (_uiState.value.isSendingTest) return
        resetSweep()
        selection.selectModel(index)
    }

    fun retryNoResponse() {
        stopAutoSweep()
        val button = _uiState.value.pendingNoResponseButton ?: return
        testSignal(button)
    }

    fun skipNoResponse() {
        stopAutoSweep()
        selection.skipNoResponse()
    }

    fun undoLastFeedback(): Boolean {
        stopAutoSweep()
        val undone = selection.undoLastFeedback()
        if (undone) refreshSweep()
        return undone
    }

    fun restoreAllCandidates(): Boolean {
        stopAutoSweep()
        val restored = selection.restoreAllCandidates()
        if (restored) refreshSweep()
        return restored
    }

    fun dismissAllNoResponseDialog(): Unit = selection.dismissAllNoResponseDialog()

    fun toggleAutoSweep() {
        if (_uiState.value.isAutoSweeping) {
            stopAutoSweep()
        } else {
            startAutoSweep()
        }
    }

    fun stopAutoSweep() {
        autoSweepEpoch++
        autoSweepJob?.cancel()
        autoSweepJob = null
        if (_uiState.value.isAutoSweeping) {
            _uiState.update { it.copy(isAutoSweeping = false, nextSweepKey = null) }
        }
    }

    private fun resetTestSession() {
        resetSweep()
        tests.resetSession()
    }

    private fun resetSweep() {
        stopAutoSweep()
        sweep = null
        refreshSweep()
    }

    private fun refreshSweep() {
        val plan = sweep
        _uiState.update { state ->
            state.copy(
                hasSweepHistory = plan?.hasSent == true,
                canReturnToPreviousGroup = plan?.canReturn == true,
                autoSweepComplete = plan != null && plan.remaining(state).isEmpty()
            )
        }
    }

    fun previousSweepGroup() {
        val state = _uiState.value
        if (state.step != AddRemoteStep.WIZARD || state.isLoading || state.isSaving ||
            state.isSendingTest || selection.busy || state.captureMatchState != CaptureMatchState.Idle
        ) return
        val group = sweep?.previous() ?: return
        stopAutoSweep()
        // Sent representatives are already prepared, so restoring them needs no asynchronous load.
        selection.selectModel(state.remotes.indexOfFirst { it.remoteId == group.remoteId })
        _uiState.update {
            if (it.currentRemote?.remoteId != group.remoteId) return@update it
            val pending = !group.simulated && !tests.activeChannelSimulatedSync() &&
                it.observations[group.button.id]?.isConfirmed != true
            it.copy(
                focusedKeyId = group.button.id,
                testedButton = group.button.takeIf { pending },
                canConfirmTest = pending
            )
        }
        refreshSweep()
    }

    private suspend fun nextSweepTarget(plan: PairingSweepPlan): Pair<Int, RemoteButton>? {
        val state = _uiState.value
        for (index in plan.remaining(state)) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val model = state.remotes[index]
            val key = if (index == state.currentRemoteIndex) {
                preferredAutoSweepKey(state)
            } else {
                val (primary, secondary) = irDbRepository.getTestKeysForRemote(model.remoteId)
                primary?.takeIf { it.isAvailableForPairing() } ?: secondary?.takeIf { it.isAvailableForPairing() }
            } ?: continue
            val signal = tests.previewSweepSignal(model, key)
            kotlin.coroutines.coroutineContext.ensureActive()
            if (!plan.alreadySent(model.remoteId, key, signal)) return index to key
        }
        return null
    }

    fun startAutoSweep() {
        val initial = _uiState.value
        if (initial.isAutoSweeping || initial.autoSweepComplete ||
            initial.step != AddRemoteStep.WIZARD || initial.isSaving || initial.isLoading ||
            initial.isSendingTest || selection.busy || initial.remotes.size <= 1 ||
            initial.showAllNoResponseDialog || initial.captureMatchState != CaptureMatchState.Idle
        ) return
        val firstKey = preferredAutoSweepKey(initial) ?: return
        val plan = sweep ?: PairingSweepPlan(initial.currentRemoteIndex).also { sweep = it }
        val epoch = ++autoSweepEpoch
        _uiState.update {
            it.copy(
                isAutoSweeping = true,
                nextSweepKey = firstKey.takeUnless { plan.hasSent },
                pendingNoResponseButton = null,
                autoAdvanceNotice = null,
                error = null,
                errorAction = null
            )
        }
        autoSweepJob = viewModelScope.launch {
            try {
                var waitForInterval = plan.hasSent
                while (epoch == autoSweepEpoch) {
                    val target = nextSweepTarget(plan)
                    if (target == null) {
                        _uiState.update { it.copy(autoSweepComplete = true) }
                        break
                    }
                    val (index, preview) = target
                    _uiState.update { it.copy(nextSweepKey = preview) }
                    if (waitForInterval) delay(autoSweepIntervalMs)
                    if (epoch != autoSweepEpoch || index !in _uiState.value.activeCandidateIndices()) break
                    selection.selectSweepCandidate(index)
                    val current = _uiState.value
                    val remoteId = current.currentRemote?.remoteId ?: break
                    val key = preferredAutoSweepKey(current) ?: break
                    _uiState.update { it.copy(focusedKeyId = key.id, nextSweepKey = key) }
                    var sent = false
                    var duplicate = false
                    tests.sendTrial(
                        key,
                        beforeSend = { signal ->
                            duplicate = plan.alreadySent(remoteId, key, signal)
                            if (!duplicate && epoch == autoSweepEpoch) {
                                _uiState.update { it.copy(autoSweepEmitSeq = it.autoSweepEmitSeq + 1) }
                                true
                            } else false
                        },
                        onSent = { signal, simulated ->
                            sent = true
                            plan.record(remoteId, key, signal, simulated)
                            if (plan === sweep) refreshSweep()
                        }
                    )
                    uiState.first { !it.isSendingTest }
                    if (!sent && !duplicate) break
                    waitForInterval = sent
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _uiState.update { it.copy(error = e.toAppError(R.string.control_unknown_error).message) }
            } finally {
                if (epoch == autoSweepEpoch) {
                    autoSweepJob = null
                    _uiState.update { it.copy(isAutoSweeping = false, nextSweepKey = null) }
                }
            }
        }
    }

    fun switchTestKey() {
        stopAutoSweep()
        val initial = _uiState.value
        if (initial.isSendingTest || initial.isSaving || initial.isLoading || selection.busy) return
        if (initial.canConfirmTest || initial.testedButton != null) {
            tests.cancelPendingConfirmation()
        }
        _uiState.update { state ->
            val candidates = switchablePairingStageKeys(state)
            if (candidates.size <= 1) return@update state
            val current = activePairingStageButton(state)
            val currentIdx = candidates.indexOfFirst { it.id == current?.id }
            val next = candidates[if (currentIdx >= 0) (currentIdx + 1) % candidates.size else 0]
            state.copy(
                focusedKeyId = next.id,
                testedButton = null,
                canConfirmTest = false,
                pendingNoResponseButton = null,
                autoAdvanceNotice = null
            )
        }
    }

    private suspend fun findCapturedSession(query: CaptureQuery): CaptureSession {
        val matches = irDbRepository.matchCapturedSignal(query.signal, query.categoryId, query.brandIdx)
        kotlin.coroutines.coroutineContext.ensureActive()
        val candidates = matches.distinctBy { it.model.remoteId }
        val brands = if (irDbRepository is IrDatabaseRepository) {
            irDbRepository.getBrandsById(candidates.mapTo(mutableSetOf()) { it.model.brandIdx })
        } else {
            (unfilteredBrands + listOfNotNull(_uiState.value.lockedBrand)).associateBy { it.brandIdx }
        }
        kotlin.coroutines.coroutineContext.ensureActive()
        val initial = CaptureSession(query.copy(additionalKeys = emptyList(), skipped = false), candidates, brands)
        var session = irDbRepository.suggestKeys(initial)
        for (key in query.additionalKeys) {
            session = irDbRepository.refine(session, key) ?: break
        }
        return session.copy(query = session.query.copy(skipped = query.skipped))
    }

    fun startCaptureMatch(learner: IrLearnerManager? = learnerManager) = beginCapture(learner, null)

    fun captureAdditionalKey(keyType: Int, learner: IrLearnerManager? = learnerManager) {
        val state = _uiState.value
        if (!canEditCapture(state) || keyType !in state.captureSession?.suggestedKeyTypes.orEmpty()) return
        beginCapture(learner, keyType)
    }

    fun retryCaptureMatch(learner: IrLearnerManager? = learnerManager) =
        beginCapture(learner, _uiState.value.requestedCaptureKey)

    private fun canEditCapture(state: AddRemoteUiState) = state.step == AddRemoteStep.WIZARD &&
        !state.isSaving && !state.isLoading && !state.isSendingTest && !selection.busy &&
        state.captureMatchState == CaptureMatchState.Idle

    fun skipCaptureSuggestion() {
        val state = _uiState.value
        val session = state.captureSession ?: return
        if (!canEditCapture(state)) return
        _uiState.update { it.copy(captureSession = session.copy(query = session.query.copy(skipped = true))) }
    }

    fun undoCaptureKey() {
        val state = _uiState.value
        val session = state.captureSession ?: return
        val previous = session.previous ?: return
        if (!canEditCapture(state)) return
        applyCaptureRefinement(previous, session.query.additionalKeys.last().previousRemoteId)
    }

    private fun applyCaptureRefinement(session: CaptureSession, preferredId: String?) {
        checkpoint()
        resetSweep()
        clearFeedback()
        selection.selectCapturedCandidates(session, AddRemoteStep.WIZARD, preferredId) {
            applyCaptureRefinement(session, preferredId)
        }
    }

    private fun beginCapture(learner: IrLearnerManager?, requestedKey: Int?) {
        stopAutoSweep()
        val state = _uiState.value
        if (saving || state.isSendingTest || state.isLoading || selection.busy || captureJob?.isActive == true) return
        val manager = learner ?: learnerManager ?: return
        cancelCaptureMatch()
        _uiState.update { it.copy(requestedCaptureKey = requestedKey) }
        if (!isPhysicalReceiverReady(manager.learnerType.value, manager.isAvailable.value, manager.forceMockMode.value)) {
            _uiState.update {
                it.copy(captureMatchState = CaptureMatchState.Error(UiText.Resource(R.string.pairing_capture_match_demo_blocked)))
            }
            return
        }
        val epoch = captureEpoch
        activeCaptureLearner = manager
        val originStep = _uiState.value.step
        val scopeCategoryId = when (originStep) {
            AddRemoteStep.CATEGORY -> null
            AddRemoteStep.BRAND, AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM -> _uiState.value.selectedCategory?.id
        }
        val scopeBrandIdx = when (originStep) {
            AddRemoteStep.CATEGORY -> _uiState.value.lockedBrand?.brandIdx
            AddRemoteStep.BRAND -> null
            AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM -> _uiState.value.selectedBrand?.brandIdx
        }
        _uiState.update {
            it.copy(
                captureMatchState = CaptureMatchState.Listening(
                    remainingSeconds = CAPTURE_MATCH_TIMEOUT_SECONDS,
                    totalSeconds = CAPTURE_MATCH_TIMEOUT_SECONDS
                ),
                error = null,
                errorAction = null
            )
        }
        captureStateObserverJob = viewModelScope.launch {
            combine(manager.state, manager.isAvailable, manager.learnerType, manager.forceMockMode) {
                learningState, available, type, mock -> learningState to isPhysicalReceiverReady(type, available, mock)
            }.collect { (learningState, ready) ->
                if (epoch != captureEpoch) return@collect
                if (!ready) {
                    cancelCaptureMatch()
                    _uiState.update {
                        it.copy(requestedCaptureKey = requestedKey, captureMatchState = CaptureMatchState.Error(
                            UiText.Resource(R.string.pairing_capture_match_demo_blocked)
                        ))
                    }
                } else if (learningState is LearningState.Listening) {
                    _uiState.update { current ->
                        if (current.captureMatchState is CaptureMatchState.Listening) {
                            current.copy(
                                captureMatchState = CaptureMatchState.Listening(
                                    remainingSeconds = learningState.remainingSeconds,
                                    totalSeconds = learningState.totalSeconds
                                )
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }
        captureJob = viewModelScope.launch {
            try {
                val result = manager.startLearning(timeoutSeconds = CAPTURE_MATCH_TIMEOUT_SECONDS)
                ensureActive()
                captureStateObserverJob?.cancel()
                captureStateObserverJob = null
                val rawSignal = result.getOrElse { error ->
                    if (error is CancellationException) throw error
                    val nextState = if (error is LearningTimeoutException) {
                        CaptureMatchState.Timeout
                    } else {
                        CaptureMatchState.Error(error.toAppError(R.string.control_unknown_error).message)
                    }
                    _uiState.update { it.copy(captureMatchState = nextState) }
                    return@launch
                }
                if (rawSignal.isDemo || !isPhysicalReceiverReady(
                        manager.learnerType.value, manager.isAvailable.value, manager.forceMockMode.value
                    )
                ) {
                    _uiState.update {
                        it.copy(captureMatchState = CaptureMatchState.Error(UiText.Resource(R.string.pairing_capture_match_demo_blocked)))
                    }
                    return@launch
                }
                _uiState.update { it.copy(captureMatchState = CaptureMatchState.Searching) }
                val returnStep = when (originStep) {
                    AddRemoteStep.CATEGORY, AddRemoteStep.BRAND -> originStep
                    AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM ->
                        _uiState.value.captureMatchReturnStep
                            ?: if (_uiState.value.lockedBrand != null) AddRemoteStep.CATEGORY else AddRemoteStep.BRAND
                }
                val origin = state.captureSession?.query
                val session = if (requestedKey != null) {
                    val key = CapturedKey(requestedKey, rawSignal, requireNotNull(state.currentRemote).remoteId)
                    irDbRepository.refine(requireNotNull(state.captureSession), key)
                } else {
                    val query = origin?.copy(signal = rawSignal, additionalKeys = emptyList(), skipped = false)
                        ?: CaptureQuery(rawSignal, scopeCategoryId, scopeBrandIdx, returnStep)
                    findCapturedSession(query)
                }
                ensureActive()
                if (epoch != captureEpoch) return@launch
                if (session == null || session.matches.isEmpty()) {
                    _uiState.update { it.copy(captureMatchState = CaptureMatchState.NoMatch) }
                    return@launch
                }
                _uiState.update { it.copy(captureMatchState = CaptureMatchState.Idle, requestedCaptureKey = null) }
                activeCaptureLearner = null
                if (requestedKey != null) {
                    applyCaptureRefinement(session, state.currentRemote?.remoteId)
                    return@launch
                }
                restoring = false
                tests.cancel()
                resetTestSession()
                clearFeedback()
                cancelLoad()
                selection.selectCapturedCandidates(session) { startCaptureMatch(manager) }
            } catch (e: CancellationException) {
                if (epoch == captureEpoch) {
                    _uiState.update { it.copy(captureMatchState = CaptureMatchState.Idle, requestedCaptureKey = null) }
                }
                throw e
            } catch (e: Exception) {
                ensureActive()
                _uiState.update {
                    it.copy(captureMatchState = CaptureMatchState.Error(e.toAppError(R.string.control_unknown_error).message))
                }
            } finally {
                if (epoch == captureEpoch) {
                    captureStateObserverJob?.cancel()
                    captureStateObserverJob = null
                    activeCaptureLearner = null
                }
            }
        }
    }

    fun cancelCaptureMatch() {
        captureEpoch++
        captureStateObserverJob?.cancel()
        captureStateObserverJob = null
        captureJob?.cancel()
        captureJob = null
        activeCaptureLearner?.cancel()
        activeCaptureLearner = null
        _uiState.update { it.copy(captureMatchState = CaptureMatchState.Idle, requestedCaptureKey = null) }
    }

    fun dismissCaptureMatch() = cancelCaptureMatch()

    fun proceedToConfirm() {
        stopAutoSweep()
        if (_uiState.value.isSendingTest || _uiState.value.isLoading || selection.busy ||
            _uiState.value.captureMatchState != CaptureMatchState.Idle
        ) return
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
        stopAutoSweep()
        val state = _uiState.value
        val model = state.currentRemote ?: return
        if (state.isSaving || state.isLoading || selection.busy || state.captureMatchState != CaptureMatchState.Idle) return
        val epoch = ++saveEpoch
        _uiState.update { it.copy(isLoading = true, isSaving = true, error = null, errorAction = null) }
        saveJob = viewModelScope.launch {
            try {
                val built = LegacyRemoteMigration.normalizeKeys(irDbRepository.buildRemoteProfile(model, if (state.defaultRemoteName != null) displayedName else state.customRemoteName))
                val pairingButtonsById = mergeModelPairingButtons(
                    state.primaryTestKey,
                    state.secondaryTestKey,
                    state.allPreviewButtons
                ).associateBy { it.id }
                val buttonsWithConclusions = built.buttons.map { button ->
                    val observation = state.observations[button.id]
                    if (observation == null || !observation.isConfirmed) return@map button
                    if (button.captureSource == CaptureSource.DEMO) return@map button
                    if (!button.hasSignal && !built.isDynamicAcButton(button)) return@map button
                    val buttonSignalVersion = built.signalVersionFor(button)
                    val pairingSourceButton = pairingButtonsById[button.id]
                    val signalMatches = when {
                        pairingSourceButton != null ->
                            built.signalVersionFor(pairingSourceButton) == buttonSignalVersion
                        observation.signalVersion.isNotBlank() ->
                            observation.signalVersion == button.signalVersion()
                        else ->
                            observation.fingerprint == pairingFingerprint(button)
                    }
                    if (!signalMatches) return@map button
                    val outcome = when (observation.result) {
                        PairingResult.VALID -> MatchConclusionOutcome.VALID
                        PairingResult.INVALID -> MatchConclusionOutcome.INVALID
                        PairingResult.UNTESTED -> return@map button
                    }
                    val provenance = if (observation.isDirectConfirmation) {
                        MatchConclusionProvenance.USER_CONFIRMED
                    } else {
                        MatchConclusionProvenance.ALGORITHM_INFERRED
                    }
                    button.copy(
                        matchConclusion = ButtonMatchConclusion(
                            functionId = button.verifiedFunctionId,
                            signalVersion = buttonSignalVersion,
                            outcome = outcome,
                            provenance = provenance
                        )
                    )
                }
                val verifiedFunctions = buttonsWithConclusions
                    .filter { button ->
                        val conclusion = button.matchConclusion
                        conclusion != null &&
                            conclusion.outcome == MatchConclusionOutcome.VALID &&
                            conclusion.provenance == MatchConclusionProvenance.USER_CONFIRMED
                    }
                    .map { it.verifiedFunctionId }
                    .distinct()
                val carriedAcSettings = state.acTrialState
                    ?.takeIf { trial ->
                        built.category == DeviceCategory.AC &&
                            !built.useStaticAcButtons &&
                            !trial.simulated &&
                            trial.hasRealTestedState
                    }
                    ?.settings
                val profile = built.copy(
                    room = org.qinyan.rimoat.data.resolveRoomName(state.room, rooms.value),
                    buttons = buttonsWithConclusions,
                    verifiedFunctions = verifiedFunctions,
                    acSettings = carriedAcSettings ?: built.acSettings
                )
                if (epoch != saveEpoch) return@launch
                remoteRepository.saveRemote(profile)
                if (epoch != saveEpoch) return@launch
                flowCompleted = true
                progressStore.clear()
                selection.reset()
                savedStateHandle.remove<String>("remote_room")
                resetTestSession()
                clearFeedback()
                _uiState.update { it.copy(isLoading = false, isSaving = false, acTrialState = null) }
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
        stopAutoSweep()
        val state = _uiState.value
        val category = state.selectedCategory ?: return
        val brand = state.selectedBrand ?: return
        if (saving || state.isSendingTest) return
        val session = state.captureSession
        if (session == null) {
            progressStore.clearBrandSession(category.id, brand.brandIdx)
            progress = progress.copy(brands = progress.brands - progressStore.brandKey(category.id, brand.brandIdx))
        }
        _uiState.update {
            it.copy(
                remotes = emptyList(),
                verifiedFunctions = emptySet(),
                observations = emptyMap(),
                pendingNoResponseButton = null,
                autoAdvanceNotice = null,
                canUndoFeedback = false,
                canRestoreCandidates = false,
                acTrialState = null,
                focusedKeyId = null,
                showAllNoResponseDialog = false,
                customRemoteName = ""
            )
        }
        resetTestSession()
        if (session != null) {
            selection.selectCapturedCandidates(session) { restartMatching() }
        } else {
            selectBrand(brand)
        }
    }

    fun reset() {
        stopAutoSweep()
        savedStateHandle.remove<String>("remote_room")
        flowCompleted = false
        restoring = false
        progressStore.clear()
        selection.reset()
        resetTestSession()
        cancelCaptureMatch()
        unfilteredBrands = emptyList()
        unfilteredMatchingModels = emptyList()
        saveEpoch++
        saveJob?.cancel()
        saveJob = null
        cancelLoad()
        tests.cancel()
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
        stopAutoSweep()
        checkpoint()
        cancelCaptureMatch()
        tests.cancel()
        clearFeedback()
        _uiState.update {
            it.copy(
                isSendingTest = false,
                testedButton = null,
                canConfirmTest = false,
                pendingNoResponseButton = null
            )
        }
    }

    override fun onCleared() {
        stopAutoSweep()
        cancelCaptureMatch()
        super.onCleared()
    }

    fun handleBack(): Boolean {
        if (saving) return true
        if (_uiState.value.isAutoSweeping) {
            stopAutoSweep()
            tests.cancel()
            _uiState.update { it.copy(isSendingTest = false) }
            return true
        }
        if (_uiState.value.isSendingTest) return true
        if (_uiState.value.captureMatchState != CaptureMatchState.Idle) {
            cancelCaptureMatch()
            return true
        }
        restoring = false
        cancelLoad()
        _uiState.update { it.copy(isLoading = false, error = null) }
        clearFeedback()
        checkpoint()
        val current = _uiState.value.step
        return when (current) {
            AddRemoteStep.CONFIRM -> {
                _uiState.update { it.copy(step = AddRemoteStep.WIZARD) }
                tests.syncAcTrialDisplayForCurrentModel()
                true
            }
            AddRemoteStep.WIZARD -> {
                onScreenStopped()
                selection.reset()
                resetTestSession()
                val state = _uiState.value
                val captureReturn = state.captureMatchReturnStep.takeIf { state.isCaptureMatchedSession }
                when {
                    captureReturn != null -> {
                        val origin = state.captureSession?.query
                        _uiState.update {
                            AddRemoteUiState(
                                step = captureReturn,
                                categories = it.categories,
                                selectedCategory = if (captureReturn == AddRemoteStep.BRAND) {
                                    it.categories.firstOrNull { category -> category.id == origin?.categoryId }
                                } else null,
                                selectedBrand = it.lockedBrand,
                                lockedBrand = it.lockedBrand,
                                brands = it.brands,
                                brandGroupsCn = it.brandGroupsCn,
                                brandGroupsEn = it.brandGroupsEn,
                                brandSearchQuery = it.brandSearchQuery,
                                brandKindFilter = it.brandKindFilter,
                                matchingModels = it.matchingModels,
                                room = it.room,
                                sessionRevision = it.sessionRevision
                            )
                        }
                        true
                    }
                    state.lockedBrand != null -> {
                        if (state.categories.size <= 1) {
                            _uiState.update { it.copy(acTrialState = null) }
                            false
                        } else {
                            _uiState.update {
                                it.copy(
                                    step = AddRemoteStep.CATEGORY,
                                    selectedCategory = null,
                                    testedButton = null,
                                    acTrialState = null,
                                    autoAdvanceNotice = null
                                )
                            }
                            true
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                step = AddRemoteStep.BRAND,
                                testedButton = null,
                                acTrialState = null,
                                autoAdvanceNotice = null
                            )
                        }
                        true
                    }
                }
            }
            AddRemoteStep.BRAND -> {
                unfilteredBrands = emptyList()
                unfilteredMatchingModels = emptyList()
                _uiState.update {
                    it.copy(
                        step = AddRemoteStep.CATEGORY,
                        brandKindFilter = BrandKindFilter.ALL,
                        matchingModels = emptyList()
                    )
                }
                true
            }
            AddRemoteStep.CATEGORY -> false
        }
    }

    private companion object {
        private const val DEFAULT_AUTO_SWEEP_INTERVAL_MS = 1_500L
        private const val CAPTURE_MATCH_TIMEOUT_SECONDS = 15
        private val KNOWN_BUNDLED_CATALOG_CODES = setOf(
            "tv", "air", "fan", "pjt", "stb", "dvd", "cam", "light", "amp", "ipt", "box"
        )
    }
}
