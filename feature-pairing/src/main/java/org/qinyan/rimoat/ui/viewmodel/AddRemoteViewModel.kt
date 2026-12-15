package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.data.verifiedFunctionId
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import org.qinyan.rimoat.ui.screens.BrandIndexGroup
import org.qinyan.rimoat.ui.screens.groupBrandsByIndex

class AddRemoteViewModel(
    private val irDbRepository: IrCatalog,
    private val remoteRepository: RemoteRepository,
    val transmitterManager: IrTransmitterManager,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val initialBrand: IrBrand? = null,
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
    private var allCategories: List<IrCategory> = emptyList()
    private var saveJob: Job? = null
    private var saveEpoch = 0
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
        onSessionFeedbackUpdated = { pending -> selection.applySessionFeedback(pending) },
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
        loadJob?.cancel()
        loadJob = null
        return ++loadEpoch
    }

    fun dismissFeedback(log: org.qinyan.rimoat.hardware.TransmitLog): Unit = tests.dismissFeedback(log)
    fun clearFeedback(): Unit = tests.clearFeedback()
    fun dismissError(message: UiText) { _uiState.update { if (it.error == message) it.copy(error = null, errorAction = null) else it } }
    fun retryLastAction() { retryAction?.invoke() }

    init {
        if (initialBrand != null && progress.categoryId == null && progress.step == AddRemoteStep.CATEGORY) {
            startFromBrand(initialBrand)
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
                        canUndoFeedback = state.canUndoFeedback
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
        selection.reset()
        tests.resetSession()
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
        tests.resetSession()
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
        val targetKey = progressStore.brandKey(category.id, brand.brandIdx)
        if (selection.isPending(targetKey) && _uiState.value.step != AddRemoteStep.WIZARD) return
        restoring = false
        checkpoint()
        onScreenStopped()
        tests.resetSession()
        cancelLoad()
        selection.selectBrand(category, brand, restoredStep) { selectBrand(brand, restoredStep) }
    }

    fun testSignal(button: RemoteButton) {
        if (!selection.busy) tests.testSignal(button)
    }

    fun confirmTest(responded: Boolean): Unit = tests.confirmTest(responded)
    fun nextModel(): Unit = selection.nextModel()
    fun prevModel(): Unit = selection.prevModel()
    fun selectModel(index: Int): Unit = selection.selectModel(index)

    fun retryNoResponse() {
        val button = _uiState.value.pendingNoResponseButton ?: return
        testSignal(button)
    }

    fun skipNoResponse(): Unit = selection.skipNoResponse()
    fun undoLastFeedback(): Boolean = selection.undoLastFeedback()
    fun restoreAllCandidates(): Boolean = selection.restoreAllCandidates()

    fun proceedToConfirm() {
        if (_uiState.value.isSendingTest || _uiState.value.isLoading || selection.busy) return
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
        if (state.isSaving || state.isLoading || selection.busy) return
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
                val profile = built.copy(
                    room = org.qinyan.rimoat.data.resolveRoomName(state.room, rooms.value),
                    buttons = buttonsWithConclusions,
                    verifiedFunctions = verifiedFunctions
                )
                if (epoch != saveEpoch) return@launch
                remoteRepository.saveRemote(profile)
                if (epoch != saveEpoch) return@launch
                flowCompleted = true
                progressStore.clear()
                selection.reset()
                savedStateHandle.remove<String>("remote_room")
                tests.resetSession()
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
        val state = _uiState.value
        val category = state.selectedCategory ?: return
        val brand = state.selectedBrand ?: return
        if (saving || state.isSendingTest) return
        progressStore.clearBrandSession(category.id, brand.brandIdx)
        progress = progress.copy(brands = progress.brands - progressStore.brandKey(category.id, brand.brandIdx))
        _uiState.update {
            it.copy(
                remotes = emptyList(),
                verifiedFunctions = emptySet(),
                observations = emptyMap(),
                pendingNoResponseButton = null,
                canUndoFeedback = false,
                canRestoreCandidates = false,
                acTrialState = null,
                customRemoteName = ""
            )
        }
        tests.resetSession()
        selectBrand(brand)
    }

    fun reset() {
        savedStateHandle.remove<String>("remote_room")
        flowCompleted = false
        restoring = false
        progressStore.clear()
        selection.reset()
        tests.resetSession()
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
        checkpoint()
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
                tests.syncAcTrialDisplayForCurrentModel()
                true
            }
            AddRemoteStep.WIZARD -> {
                onScreenStopped()
                selection.reset()
                tests.resetSession()
                val state = _uiState.value
                if (state.lockedBrand != null) {
                    if (state.categories.size <= 1) {
                        _uiState.update { it.copy(acTrialState = null) }
                        false
                    } else {
                        _uiState.update {
                            it.copy(
                                step = AddRemoteStep.CATEGORY,
                                selectedCategory = null,
                                testedButton = null,
                                acTrialState = null
                            )
                        }
                        true
                    }
                } else {
                    _uiState.update { it.copy(step = AddRemoteStep.BRAND, testedButton = null, acTrialState = null) }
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
}
