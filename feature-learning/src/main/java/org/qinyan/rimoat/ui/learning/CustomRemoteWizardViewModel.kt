package org.qinyan.rimoat.ui.learning

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.buttonKey
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.data.db.getBrandsForApplianceType
import org.qinyan.rimoat.data.db.matchCapturedSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

class CustomRemoteWizardViewModel(
    val repository: RemoteRepository? = null,
    val transmitterManager: IrTransmitterManager? = null,
    val learnerManager: IrLearnerManager? = null,
    val initialCategory: DeviceCategory = DeviceCategory.CUSTOM,
    savedStateHandle: SavedStateHandle? = null,
    draftFile: File? = null,
    private val brandLibrary: IrCatalog? = null,
    val initialBrand: IrBrand? = null
) : ViewModel() {

    private val initialBrandName: String = initialBrand?.canonicalName.orEmpty()
    private val initialCatalogBrandIdx: Int? = initialBrand?.brandIdx

    private val draft = WizardDraftSession(
        viewModelScope, savedStateHandle, draftFile, repository?.appFilesDir,
        CustomRemoteWizardUiState(
            brand = initialBrandName,
            catalogBrand = initialBrand,
            initialBrand = initialBrandName,
            initialCatalogBrandIdx = initialCatalogBrandIdx,
            category = initialCategory,
            templateApplianceType = ApplianceType.fromCategory(initialCategory),
            keySchemaVersion = 1,
            keyQueue = generateDefaultQueue(initialCategory)
        )
    )
    private val _uiState = draft.state
    val uiState: StateFlow<CustomRemoteWizardUiState> = _uiState.asStateFlow()
    val rooms: StateFlow<List<String>> = repository?.rooms ?: MutableStateFlow(emptyList())

    fun setRoom(room: String) {
        if (_uiState.value.isSaving || _uiState.value.isRestoring) return
        _uiState.update { it.copy(room = org.qinyan.rimoat.data.resolveRoomName(room, rooms.value)) }
    }

    private val _savedRemote = MutableStateFlow<RemoteProfile?>(null)
    val savedRemote: StateFlow<RemoteProfile?> = _savedRemote.asStateFlow()

    val transmitterType: StateFlow<TransmitterType> = transmitterManager?.transmitterType
        ?: MutableStateFlow(TransmitterType.NONE).asStateFlow()
    val isTransmitterReady: StateFlow<Boolean> = transmitterManager?.isReady
        ?: MutableStateFlow(false).asStateFlow()
    val isTransmitterForceMock: StateFlow<Boolean> = transmitterManager?.forceMockMode
        ?: MutableStateFlow(false).asStateFlow()

    private val signals = WizardSignalSession(viewModelScope, _uiState, learnerManager, transmitterManager)
    val lastTransmitLog = signals.lastTransmitLog
    private var acQuickMatchJob: Job? = null
    private var acQuickMatchEpoch = 0
    private var catalogFallbackJob: Job? = null
    private var catalogFallbackEpoch = 0

    fun dismissFeedback(log: TransmitLog) = signals.dismissFeedback(log)

    val hasCatalogLibrary: Boolean
        get() = brandLibrary != null

    suspend fun brandsFor(type: ApplianceType): List<IrBrand> {
        val library = brandLibrary ?: return emptyList()
        return library.getBrandsForApplianceType(type)
    }

    val learnerState: StateFlow<LearningState> = learnerManager?.state
        ?: MutableStateFlow<LearningState>(LearningState.Idle).asStateFlow()

    val learnerType: StateFlow<LearnerType> = learnerManager?.learnerType
        ?: MutableStateFlow(LearnerType.NONE).asStateFlow()

    val forceMockMode = learnerManager?.forceMockMode ?: MutableStateFlow(false).asStateFlow()

    val receiveConfirmed = learnerManager?.receiveConfirmed ?: MutableStateFlow(false).asStateFlow()

    val isHardwareAvailable: StateFlow<Boolean> = learnerManager?.isAvailable
        ?: MutableStateFlow(false).asStateFlow()

    val hasPhysicalReceiver: Boolean
        get() = isHardwareAvailable.value &&
            learnerType.value != LearnerType.NONE &&
            learnerType.value != LearnerType.MOCK

    val canOfferAcQuickMatch: Boolean
        get() = hasCatalogLibrary && hasPhysicalReceiver

    fun setForceMockMode(forced: Boolean) {
        cancelCurrentKeyLearning()
        learnerManager?.setForceMockMode(forced)
    }

    fun setContinuousCapture(enabled: Boolean) {
        if (_uiState.value.isSaving || _uiState.value.isRestoring) return
        _uiState.update { it.copy(continuousCapture = enabled) }
    }

    fun setRemoteName(name: String) {
        _uiState.update { it.copy(remoteName = name.take(100), errorMessage = null) }
    }

    fun setBrand(brand: String) {
        _uiState.update { it.copy(brand = brand.take(100), catalogBrand = null) }
    }

    fun selectCatalogBrand(brand: IrBrand) {
        _uiState.update { it.copy(brand = brand.canonicalName, catalogBrand = brand) }
    }

    fun setCategory(category: DeviceCategory) {
        setApplianceType(ApplianceType.fromCategory(category))
    }

    fun setApplianceType(type: ApplianceType) {
        val state = _uiState.value
        if (state.selectedApplianceType == type || state.isSaving || state.isRestoring) return
        if (state.hasLearningProgress) {
            _uiState.update { it.copy(pendingApplianceType = type) }
        } else {
            applyApplianceType(type, keepLearnedKeys = false)
        }
    }

    fun selectApplianceTypeAndStart(type: ApplianceType) {
        val state = _uiState.value
        if (state.isSaving || state.isRestoring) return
        if (state.hasLearningProgress && state.selectedApplianceType != type) {
            _uiState.update { it.copy(pendingApplianceType = type, errorMessage = null) }
            return
        }
        if (state.selectedApplianceType != type || state.applianceType == null) {
            applyApplianceType(type, keepLearnedKeys = false)
        }
        if (type == ApplianceType.AC && !state.hasLearningProgress && canOfferAcQuickMatch) {
            _uiState.update {
                it.copy(
                    acQuickMatch = AcQuickMatchState(
                        phase = AcQuickMatchPhase.Prompt,
                        triggeredFromSetup = true
                    ),
                    errorMessage = null
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                step = WizardStep.LEARNING,
                currentIndex = it.currentIndex.coerceIn(0, it.keyQueue.lastIndex.coerceAtLeast(0)),
                acQuickMatch = null,
                errorMessage = null
            )
        }
    }

    fun openAcQuickMatch(fromSetup: Boolean = false) {
        val state = _uiState.value
        if (state.isSaving || state.isRestoring || !canOfferAcQuickMatch) return
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update {
            it.copy(
                acQuickMatch = AcQuickMatchState(
                    phase = AcQuickMatchPhase.Prompt,
                    triggeredFromSetup = fromSetup
                ),
                errorMessage = null
            )
        }
    }

    fun startAcQuickMatchCapture() {
        val currentQuickMatch = _uiState.value.acQuickMatch ?: return
        if (_uiState.value.isSaving || _uiState.value.isRestoring) return
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        acQuickMatchJob = null
        _uiState.update {
            it.copy(acQuickMatch = currentQuickMatch.copy(phase = AcQuickMatchPhase.Listening))
        }
        signals.captureSingleFrame(timeoutSeconds = 30) { result ->
            result.fold(
                onSuccess = { signal ->
                    if (signal.isDemo) {
                        _uiState.update { current ->
                            val qm = current.acQuickMatch ?: return@update current
                            current.copy(
                                acQuickMatch = qm.copy(
                                    phase = AcQuickMatchPhase.NoMatch(
                                        capturedSignal = null,
                                        errorMessage = UiText.Resource(R.string.learning_demo_preview)
                                    )
                                )
                            )
                        }
                        return@fold
                    }
                    _uiState.update { current ->
                        val qm = current.acQuickMatch ?: return@update current
                        current.copy(acQuickMatch = qm.copy(phase = AcQuickMatchPhase.Matching))
                    }
                    val matchEpoch = ++acQuickMatchEpoch
                    acQuickMatchJob = viewModelScope.launch {
                        try {
                            val library = brandLibrary
                            val scoped = library?.matchCapturedSignal(
                                signal = signal,
                                applianceType = ApplianceType.AC,
                                brandIdx = _uiState.value.catalogBrand?.brandIdx,
                                limit = 5
                            ).orEmpty()
                            val rawMatches = if (scoped.isNotEmpty() || _uiState.value.catalogBrand == null) {
                                scoped
                            } else {
                                library?.matchCapturedSignal(
                                    signal = signal,
                                    applianceType = ApplianceType.AC,
                                    brandIdx = null,
                                    limit = 5
                                ).orEmpty()
                            }
                            if (matchEpoch != acQuickMatchEpoch) return@launch
                            val ordered = rawMatches.sortedWith(
                                compareByDescending<IrSignalMatchCandidate> { it.acProtocolId != null }
                                    .thenByDescending { it.score }
                            )
                            _uiState.update { current ->
                                val qm = current.acQuickMatch ?: return@update current
                                val nextPhase = if (ordered.isNotEmpty()) {
                                    AcQuickMatchPhase.Matched(
                                        capturedSignal = signal,
                                        candidates = ordered,
                                        selectedIndex = 0
                                    )
                                } else {
                                    AcQuickMatchPhase.NoMatch(capturedSignal = signal)
                                }
                                current.copy(acQuickMatch = qm.copy(phase = nextPhase))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (matchEpoch != acQuickMatchEpoch) return@launch
                            _uiState.update { current ->
                                val qm = current.acQuickMatch ?: return@update current
                                current.copy(
                                    acQuickMatch = qm.copy(
                                        phase = AcQuickMatchPhase.NoMatch(
                                            capturedSignal = signal,
                                            errorMessage = e.toAppError(R.string.control_unknown_error).message
                                        )
                                    )
                                )
                            }
                        }
                    }
                },
                onFailure = { error ->
                    val timeout = isLearningTimeout(
                        error,
                        learnerManager?.state?.value ?: LearningState.Idle,
                        learnerManager?.activeLearner?.value?.state?.value ?: LearningState.Idle
                    )
                    _uiState.update { current ->
                        val qm = current.acQuickMatch ?: return@update current
                        current.copy(
                            acQuickMatch = qm.copy(
                                phase = AcQuickMatchPhase.NoMatch(
                                    capturedSignal = null,
                                    errorMessage = if (timeout) {
                                        UiText.Resource(R.string.screen_learn_timeout)
                                    } else {
                                        error.toAppError(R.string.screen_learn_failed)
                                            .wrapped(R.string.screen_learning_error_e).message
                                    }
                                )
                            )
                        )
                    }
                }
            )
        }
    }

    fun cancelAcQuickMatchCapture() {
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        acQuickMatchJob = null
        signals.cancelCurrentKeyLearning()
        _uiState.update { current ->
            val qm = current.acQuickMatch ?: return@update current
            current.copy(acQuickMatch = qm.copy(phase = AcQuickMatchPhase.Prompt))
        }
    }

    fun selectAcQuickMatchCandidate(index: Int) {
        _uiState.update { current ->
            val qm = current.acQuickMatch ?: return@update current
            val matched = qm.phase as? AcQuickMatchPhase.Matched ?: return@update current
            if (index !in matched.candidates.indices || matched.isAdopting) return@update current
            current.copy(
                acQuickMatch = qm.copy(
                    phase = matched.copy(
                        selectedIndex = index,
                        feedbackMessage = null,
                        feedbackIsError = false
                    )
                )
            )
        }
    }

    fun testAcQuickMatchCandidate() {
        val current = _uiState.value
        val qm = current.acQuickMatch ?: return
        val matched = qm.phase as? AcQuickMatchPhase.Matched ?: return
        val candidate = matched.selectedCandidate ?: return
        if (matched.isTesting || matched.isAdopting) return
        val library = brandLibrary ?: return
        _uiState.update { state ->
            val active = state.acQuickMatch ?: return@update state
            val phase = active.phase as? AcQuickMatchPhase.Matched ?: return@update state
            state.copy(
                acQuickMatch = active.copy(
                    phase = phase.copy(isTesting = true, feedbackMessage = null, feedbackIsError = false)
                )
            )
        }
        acQuickMatchJob?.cancel()
        val epoch = ++acQuickMatchEpoch
        acQuickMatchJob = viewModelScope.launch {
            try {
                val (primaryKey, secondaryKey) = library.getTestKeysForRemote(candidate.model.remoteId)
                val testKey = primaryKey ?: secondaryKey
                    ?: throw IllegalStateException("No test key")
                val testSignals = library.testSignalsFor(candidate.model, testKey)
                val result = signals.transmitTrialSignals(testSignals)
                if (epoch != acQuickMatchEpoch) return@launch
                _uiState.update { state ->
                    val active = state.acQuickMatch ?: return@update state
                    val phase = active.phase as? AcQuickMatchPhase.Matched ?: return@update state
                    result.fold(
                        onSuccess = { simulated ->
                            state.copy(
                                acQuickMatch = active.copy(
                                    phase = phase.copy(
                                        isTesting = false,
                                        feedbackMessage = UiText.Resource(
                                            if (simulated) R.string.screen_simulated_send else R.string.screen_test_sent
                                        ),
                                        feedbackIsError = false
                                    )
                                )
                            )
                        },
                        onFailure = { err ->
                            state.copy(
                                acQuickMatch = active.copy(
                                    phase = phase.copy(
                                        isTesting = false,
                                        feedbackMessage = err.toAppError(R.string.screen_hardware_error)
                                            .wrapped(R.string.screen_send_error_t).message,
                                        feedbackIsError = true
                                    )
                                )
                            )
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch != acQuickMatchEpoch) return@launch
                _uiState.update { state ->
                    val active = state.acQuickMatch ?: return@update state
                    val phase = active.phase as? AcQuickMatchPhase.Matched ?: return@update state
                    state.copy(
                        acQuickMatch = active.copy(
                            phase = phase.copy(
                                isTesting = false,
                                feedbackMessage = e.toAppError(R.string.screen_hardware_error)
                                    .wrapped(R.string.screen_send_error_t).message,
                                feedbackIsError = true
                            )
                        )
                    )
                }
            } finally {
                if (epoch == acQuickMatchEpoch) {
                    _uiState.update { state ->
                        val active = state.acQuickMatch ?: return@update state
                        val phase = active.phase as? AcQuickMatchPhase.Matched ?: return@update state
                        if (!phase.isTesting) state
                        else state.copy(acQuickMatch = active.copy(phase = phase.copy(isTesting = false)))
                    }
                }
            }
        }
    }

    fun adoptAcQuickMatchCandidate(
        customName: String? = null,
        onSaved: (RemoteProfile) -> Unit = {}
    ) {
        val state = _uiState.value
        if (state.isSaving || state.isRestoring || draft.completed) return
        val qm = state.acQuickMatch ?: return
        val matched = qm.phase as? AcQuickMatchPhase.Matched ?: return
        val candidate = matched.selectedCandidate ?: return
        if (matched.isAdopting) return
        val library = brandLibrary ?: return

        _uiState.update { current ->
            val active = current.acQuickMatch ?: return@update current
            val phase = active.phase as? AcQuickMatchPhase.Matched ?: return@update current
            current.copy(
                isSaving = true,
                acQuickMatch = active.copy(phase = phase.copy(isAdopting = true, feedbackMessage = null))
            )
        }
        viewModelScope.launch {
            try {
                val desiredName = state.remoteName.trim().ifBlank { customName?.trim().orEmpty() }.takeIf { it.isNotBlank() }
                val built = library.buildRemoteProfile(candidate.model, customName = desiredName)
                val resolvedRoom = org.qinyan.rimoat.data.resolveRoomName(state.room, rooms.value)
                val profile = if (resolvedRoom.isNotBlank()) built.copy(room = resolvedRoom) else built
                repository?.saveRemote(profile)
                if (draft.completed) return@launch
                draft.close().join()
                _uiState.update { it.copy(acQuickMatch = null, isSaving = false) }
                _savedRemote.value = profile
                onSaved(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { current ->
                    val active = current.acQuickMatch
                    val phase = active?.phase as? AcQuickMatchPhase.Matched
                    current.copy(
                        isSaving = false,
                        acQuickMatch = if (active != null && phase != null) {
                            active.copy(
                                phase = phase.copy(
                                    isAdopting = false,
                                    feedbackMessage = e.toAppError(R.string.control_unknown_error)
                                        .wrapped(R.string.screen_save_learning_failed).message,
                                    feedbackIsError = true
                                )
                            )
                        } else active
                    )
                }
            } finally {
                _uiState.update { current ->
                    val active = current.acQuickMatch
                    val phase = active?.phase as? AcQuickMatchPhase.Matched
                    val nextQm = if (active != null && phase != null && phase.isAdopting) {
                        active.copy(phase = phase.copy(isAdopting = false))
                    } else active
                    if (!current.isSaving && nextQm === active) current
                    else current.copy(isSaving = false, acQuickMatch = nextQm)
                }
            }
        }
    }

    fun proceedToAcStaticLearning() {
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        acQuickMatchJob = null
        signals.cancelCurrentKeyLearning()
        _uiState.update {
            it.copy(
                step = WizardStep.LEARNING,
                currentIndex = it.currentIndex.coerceIn(0, it.keyQueue.lastIndex.coerceAtLeast(0)),
                acQuickMatch = null,
                errorMessage = null
            )
        }
    }

    fun dismissAcQuickMatch() {
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        acQuickMatchJob = null
        signals.cancelCurrentKeyLearning()
        _uiState.update { it.copy(acQuickMatch = null) }
    }

    /** Opens lightweight offline catalog code matching for [brand] when switching from learning without an external nav callback. */
    fun openCatalogFallbackForBrand(brand: IrBrand) {
        val library = brandLibrary ?: return
        val type = _uiState.value.selectedApplianceType
        catalogFallbackJob?.cancel()
        val epoch = ++catalogFallbackEpoch
        _uiState.update {
            it.copy(
                catalogFallback = CatalogFallbackState(brand = brand, isLoading = true),
                errorMessage = null
            )
        }
        catalogFallbackJob = viewModelScope.launch {
            try {
                val categoryId = library.getCategories()
                    .firstOrNull { it.code == type.catalogCode }?.id
                val models = if (categoryId != null) {
                    library.getRemotesForBrand(categoryId, brand.brandIdx)
                } else {
                    emptyList()
                }
                if (epoch != catalogFallbackEpoch) return@launch
                _uiState.update { state ->
                    val fb = state.catalogFallback ?: return@update state
                    state.copy(
                        catalogFallback = fb.copy(
                            models = models,
                            selectedIndex = 0,
                            isLoading = false
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch != catalogFallbackEpoch) return@launch
                _uiState.update { state ->
                    val fb = state.catalogFallback ?: return@update state
                    state.copy(
                        catalogFallback = fb.copy(
                            isLoading = false,
                            feedbackMessage = e.toAppError(R.string.control_unknown_error).message,
                            feedbackIsError = true
                        )
                    )
                }
            } finally {
                if (epoch == catalogFallbackEpoch) {
                    _uiState.update { state ->
                        val fb = state.catalogFallback ?: return@update state
                        if (!fb.isLoading) state else state.copy(catalogFallback = fb.copy(isLoading = false))
                    }
                }
            }
        }
    }

    fun selectCatalogFallbackModel(index: Int) {
        _uiState.update { state ->
            val fb = state.catalogFallback ?: return@update state
            if (index !in fb.models.indices || fb.isAdopting) return@update state
            state.copy(
                catalogFallback = fb.copy(
                    selectedIndex = index,
                    feedbackMessage = null,
                    feedbackIsError = false
                )
            )
        }
    }

    fun testCatalogFallbackModel() {
        val fb = _uiState.value.catalogFallback ?: return
        val model = fb.selectedModel ?: return
        val library = brandLibrary ?: return
        if (fb.isTesting || fb.isAdopting) return
        _uiState.update { state ->
            val current = state.catalogFallback ?: return@update state
            state.copy(
                catalogFallback = current.copy(isTesting = true, feedbackMessage = null, feedbackIsError = false)
            )
        }
        catalogFallbackJob?.cancel()
        val epoch = ++catalogFallbackEpoch
        catalogFallbackJob = viewModelScope.launch {
            try {
                val (primaryKey, secondaryKey) = library.getTestKeysForRemote(model.remoteId)
                val key = primaryKey ?: secondaryKey ?: throw IllegalStateException("No test key")
                val testSignals = library.testSignalsFor(model, key)
                val result = signals.transmitTrialSignals(testSignals)
                if (epoch != catalogFallbackEpoch) return@launch
                _uiState.update { state ->
                    val current = state.catalogFallback ?: return@update state
                    result.fold(
                        onSuccess = { simulated ->
                            state.copy(
                                catalogFallback = current.copy(
                                    isTesting = false,
                                    feedbackMessage = UiText.Resource(
                                        if (simulated) R.string.screen_simulated_send else R.string.screen_test_sent
                                    ),
                                    feedbackIsError = false
                                )
                            )
                        },
                        onFailure = { err ->
                            state.copy(
                                catalogFallback = current.copy(
                                    isTesting = false,
                                    feedbackMessage = err.toAppError(R.string.screen_hardware_error)
                                        .wrapped(R.string.screen_send_error_t).message,
                                    feedbackIsError = true
                                )
                            )
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (epoch != catalogFallbackEpoch) return@launch
                _uiState.update { state ->
                    val current = state.catalogFallback ?: return@update state
                    state.copy(
                        catalogFallback = current.copy(
                            isTesting = false,
                            feedbackMessage = e.toAppError(R.string.screen_hardware_error)
                                .wrapped(R.string.screen_send_error_t).message,
                            feedbackIsError = true
                        )
                    )
                }
            } finally {
                if (epoch == catalogFallbackEpoch) {
                    _uiState.update { state ->
                        val current = state.catalogFallback ?: return@update state
                        if (!current.isTesting) state else state.copy(catalogFallback = current.copy(isTesting = false))
                    }
                }
            }
        }
    }

    fun adoptCatalogFallbackModel(
        customName: String? = null,
        onSaved: (RemoteProfile) -> Unit = {}
    ) {
        val state = _uiState.value
        val fb = state.catalogFallback ?: return
        val model = fb.selectedModel ?: return
        val library = brandLibrary ?: return
        if (state.isSaving || fb.isAdopting || draft.completed) return
        _uiState.update { current ->
            val active = current.catalogFallback ?: return@update current
            current.copy(isSaving = true, catalogFallback = active.copy(isAdopting = true, feedbackMessage = null))
        }
        viewModelScope.launch {
            try {
                val desiredName = state.remoteName.trim().ifBlank { customName?.trim().orEmpty() }.takeIf { it.isNotBlank() }
                val built = library.buildRemoteProfile(model, customName = desiredName)
                val resolvedRoom = org.qinyan.rimoat.data.resolveRoomName(state.room, rooms.value)
                val profile = if (resolvedRoom.isNotBlank()) built.copy(room = resolvedRoom) else built
                repository?.saveRemote(profile)
                if (draft.completed) return@launch
                draft.close().join()
                _uiState.update { it.copy(catalogFallback = null, isSaving = false) }
                _savedRemote.value = profile
                onSaved(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { current ->
                    val active = current.catalogFallback
                    current.copy(
                        isSaving = false,
                        catalogFallback = active?.copy(
                            isAdopting = false,
                            feedbackMessage = e.toAppError(R.string.control_unknown_error)
                                .wrapped(R.string.screen_save_learning_failed).message,
                            feedbackIsError = true
                        )
                    )
                }
            } finally {
                _uiState.update { current ->
                    val active = current.catalogFallback
                    val nextFb = if (active != null && active.isAdopting) active.copy(isAdopting = false) else active
                    if (!current.isSaving && nextFb === active) current
                    else current.copy(isSaving = false, catalogFallback = nextFb)
                }
            }
        }
    }

    fun dismissCatalogFallback() {
        catalogFallbackEpoch++
        catalogFallbackJob?.cancel()
        catalogFallbackJob = null
        _uiState.update { it.copy(catalogFallback = null) }
    }

    fun cancelApplianceTypeChange() {
        _uiState.update { it.copy(pendingApplianceType = null) }
    }

    fun confirmApplianceTypeChange(keepLearnedKeys: Boolean) {
        val state = _uiState.value
        val type = state.pendingApplianceType ?: return
        if (state.isSaving || state.isRestoring) return
        applyApplianceType(type, keepLearnedKeys)
        if (_uiState.value.pendingApplianceType == null) {
            if (!keepLearnedKeys && type == ApplianceType.AC && canOfferAcQuickMatch) {
                _uiState.update {
                    it.copy(
                        acQuickMatch = AcQuickMatchState(
                            phase = AcQuickMatchPhase.Prompt,
                            triggeredFromSetup = true
                        ),
                        errorMessage = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        step = WizardStep.LEARNING,
                        currentIndex = it.currentIndex.coerceIn(0, it.keyQueue.lastIndex.coerceAtLeast(0)),
                        errorMessage = null
                    )
                }
            }
        }
    }

    private fun applyApplianceType(type: ApplianceType, keepLearnedKeys: Boolean) {
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update { it.withApplianceType(type, keepLearnedKeys) }
    }

    fun proceedToLearning(): Boolean {
        if (_uiState.value.pendingApplianceType != null) return false
        _uiState.update {
            it.copy(
                step = WizardStep.LEARNING,
                currentIndex = it.currentIndex.coerceIn(0, it.keyQueue.lastIndex.coerceAtLeast(0)),
                errorMessage = null
            )
        }
        return true
    }

    fun startLearningCurrentKey() = signals.startLearningCurrentKey()
    fun cancelCurrentKeyLearning() = signals.cancelCurrentKeyLearning()
    fun testTransmitCurrentKey() = signals.testTransmitCurrentKey()

    fun onScreenStopped() {
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        acQuickMatchJob = null
        catalogFallbackEpoch++
        catalogFallbackJob?.cancel()
        catalogFallbackJob = null
        cancelCurrentKeyLearning()
        signals.cancelTest()
        _uiState.update { current ->
            val qm = current.acQuickMatch
            val nextQm = when (val phase = qm?.phase) {
                is AcQuickMatchPhase.Listening,
                is AcQuickMatchPhase.Matching -> qm.copy(phase = AcQuickMatchPhase.Prompt)
                is AcQuickMatchPhase.Matched -> if (phase.isTesting) {
                    qm.copy(phase = phase.copy(isTesting = false))
                } else qm
                else -> qm
            }
            val fb = current.catalogFallback
            val nextFb = if (fb != null && (fb.isLoading || fb.isTesting)) {
                fb.copy(isLoading = false, isTesting = false)
            } else fb
            if (nextQm === qm && nextFb === fb) current
            else current.copy(acQuickMatch = nextQm, catalogFallback = nextFb)
        }
        draft.flush()
    }

    fun confirmCurrentKey(autoStartNext: Boolean = _uiState.value.continuousCapture) {
        val key = _uiState.value.currentKey ?: return
        if (key.status == KeyLearnStatus.SKIPPED) {
            skipCurrentKey()
            return
        }
        if (key.capturedSignal == null || key.status !in setOf(KeyLearnStatus.CAPTURED, KeyLearnStatus.LEARNED)) return
        signals.cancelTest()
        cancelCurrentKeyLearning()
        if (advanceAfterConfirm(autoStartNext)) {
            startLearningCurrentKey()
        }
    }

    private fun advanceAfterConfirm(autoStartNext: Boolean): Boolean {
        while (true) {
            val current = _uiState.value
            val activeKey = current.currentKey ?: return false
            val updatedKey = activeKey.copy(status = KeyLearnStatus.LEARNED)
            val newQueue = current.keyQueue.toMutableList()
            if (current.currentIndex in newQueue.indices) {
                newQueue[current.currentIndex] = updatedKey
            }

            val nextIndex = if (autoStartNext) {
                ((current.currentIndex + 1) until newQueue.size)
                    .firstOrNull { newQueue[it].status == KeyLearnStatus.PENDING }
                    ?: (0 until current.currentIndex.coerceAtMost(newQueue.size))
                        .firstOrNull { newQueue[it].status == KeyLearnStatus.PENDING }
                    ?: newQueue.size
            } else if (current.currentIndex + 1 < newQueue.size) {
                current.currentIndex + 1
            } else {
                (0 until current.currentIndex.coerceAtMost(newQueue.size))
                    .firstOrNull { newQueue[it].status == KeyLearnStatus.PENDING }
                    ?: newQueue.size
            }

            val nextState = if (nextIndex >= newQueue.size) {
                current.copy(keyQueue = newQueue, step = WizardStep.REVIEW)
            } else {
                current.copy(keyQueue = newQueue, currentIndex = nextIndex)
            }
            if (_uiState.compareAndSet(current, nextState)) {
                return nextIndex < newQueue.size &&
                    autoStartNext &&
                    newQueue[nextIndex].status == KeyLearnStatus.PENDING &&
                    isHardwareAvailable.value &&
                    learnerType.value != LearnerType.NONE
            }
        }
    }

    fun skipCurrentKey() {
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update { current ->
            val key = current.currentKey ?: return@update current
            val updatedKey = key.copy(status = KeyLearnStatus.SKIPPED)
            val newQueue = current.keyQueue.toMutableList()
            if (current.currentIndex in newQueue.indices) {
                newQueue[current.currentIndex] = updatedKey
            }

            val nextIndex = current.currentIndex + 1
            if (nextIndex >= newQueue.size) {
                current.copy(keyQueue = newQueue, step = WizardStep.REVIEW)
            } else {
                current.copy(keyQueue = newQueue, currentIndex = nextIndex)
            }
        }
    }

    fun addCustomKey(
        label: String,
        acAction: AcAction? = null,
        selectAdded: Boolean = false
    ) {
        val trimmed = label.trim()
        if (trimmed.isBlank()) return
        if (trimmed.length > 100 || _uiState.value.keyQueue.size >= 256) {
            _uiState.update { it.copy(errorMessage = UiText.Resource(R.string.screen_key_limits)) }
            return
        }
        val newKey = WizardKeyItem(
            id = "custom_${UUID.randomUUID()}",
            label = trimmed
        )
        _uiState.update { current ->
            val newQueue = current.keyQueue + newKey
            current.copy(
                keyQueue = newQueue,
                currentIndex = if (selectAdded) newQueue.lastIndex else current.currentIndex
            )
        }
        if (acAction != null) bindCustomKeyToAcAction(newKey.id, acAction)
    }

    fun bindCustomKeyToAcAction(keyId: String, action: AcAction): Boolean {
        val state = _uiState.value
        val target = state.keyQueue.firstOrNull { it.id == keyId } ?: return false
        if (state.category != DeviceCategory.AC || state.isSaving || state.isRestoring || target.builtinLabel != null) return false
        if (state.keyQueue.any {
                it.id != keyId && it.acAction == action && (it.capturedSignal != null || it.builtinLabel == null)
            }
        ) return false
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update { current ->
            val queue = current.keyQueue.mapNotNull { item ->
                when {
                    item.id == keyId -> item.copy(
                        key = if (action == AcAction.POWER_ON) ButtonKey.POWER else action.buttonKey,
                        acAction = action
                    )
                    item.acAction == action && item.capturedSignal == null && item.builtinLabel != null -> null
                    else -> item
                }
            }
            current.copy(
                keyQueue = queue,
                currentIndex = queue.indexOfFirst { it.id == current.currentKey?.id }.takeIf { it >= 0 }
                    ?: queue.indexOfFirst { it.id == keyId }
            )
        }
        return true
    }

    fun selectKey(index: Int) {
        if (_uiState.value.isSaving || index !in _uiState.value.keyQueue.indices) return
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update { it.copy(currentIndex = index, errorMessage = null) }
    }

    fun finishEarly() {
        if (_uiState.value.canFinishEarly) {
            signals.cancelTest()
            cancelCurrentKeyLearning()
            _uiState.update { it.copy(step = WizardStep.REVIEW) }
        }
    }

    /**
     * Exits directly to REVIEW with only real hardware-captured keys ready to save.
     * Promotes any unconfirmed hardware CAPTURED key and drops demo-only captures so Save is never blocked.
     */
    fun finishWithRealLearnedKeys() {
        if (_uiState.value.saveableRealKeyCount <= 0) return
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update { current ->
            val cleanedQueue = current.keyQueue.map { item ->
                val signal = item.capturedSignal
                when {
                    signal != null && signal.isDemo -> item.copy(
                        status = KeyLearnStatus.PENDING,
                        capturedSignal = null,
                        alternateSignal = null,
                        detectedToggleProtocol = null,
                        pulseCount = 0,
                        durationMs = 0.0
                    )
                    signal != null && item.status == KeyLearnStatus.CAPTURED -> item.copy(
                        status = KeyLearnStatus.LEARNED
                    )
                    else -> item
                }
            }
            current.copy(
                keyQueue = cleanedQueue,
                step = WizardStep.REVIEW,
                errorMessage = null,
                learningNotice = null
            )
        }
    }

    fun returnToLearning() {
        _uiState.update {
            it.copy(
                step = WizardStep.LEARNING,
                currentIndex = it.firstKeyToRerecord.takeIf { index -> index >= 0 } ?: it.currentIndex,
                errorMessage = null
            )
        }
    }

    fun saveRemote(
        fallbackName: String? = null,
        resolvePresetLabel: (WizardKeyPreset) -> String = { preset -> AppStrings.get(preset.labelRes) },
        onSaved: (RemoteProfile) -> Unit = {}
    ) {
        val state = _uiState.value
        if (state.isSaving || state.isRestoring || draft.completed) return
        if (state.firstKeyToRerecord >= 0) {
            _uiState.update { it.copy(errorMessage = UiText.Resource(R.string.learning_demo_review)) }
            return
        }
        if (state.learnedCount == 0) {
            _uiState.update { it.copy(errorMessage = UiText.Resource(R.string.screen_need_learned_key)) }
            return
        }
        val resolvedName = state.remoteName.trim().ifBlank { fallbackName?.trim().orEmpty() }.take(100)
        if (resolvedName.isBlank()) {
            _uiState.update { it.copy(errorMessage = UiText.Resource(R.string.screen_enter_name)) }
            return
        }
        _uiState.update { it.copy(isSaving = true, errorMessage = null) }
        val profile = state.toLearnedProfile(resolvedName, rooms.value, resolvePresetLabel)

        viewModelScope.launch {
            try {
                repository?.saveRemote(profile)
                if (draft.completed) return@launch
                draft.close().join()
                _savedRemote.value = profile
                onSaved(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        errorMessage = e.toAppError(R.string.control_unknown_error)
                            .wrapped(R.string.screen_save_learning_failed).message
                    )
                }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun discardDraft() {
        if (draft.completed) return
        draft.close()
        onScreenStopped()
    }

    fun reset(category: DeviceCategory = initialCategory) {
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        acQuickMatchJob = null
        catalogFallbackEpoch++
        catalogFallbackJob?.cancel()
        catalogFallbackJob = null
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.value = CustomRemoteWizardUiState(
            brand = initialBrandName,
            catalogBrand = initialBrand,
            initialBrand = initialBrandName,
            initialCatalogBrandIdx = initialCatalogBrandIdx,
            category = category,
            templateApplianceType = ApplianceType.fromCategory(category),
            keySchemaVersion = 1,
            keyQueue = generateDefaultQueue(category)
        )
    }

    fun handleBack(): Boolean {
        if (draft.completed || _uiState.value.isSaving || _uiState.value.isRestoring) return true
        if (_uiState.value.acQuickMatch != null) {
            dismissAcQuickMatch()
            return true
        }
        if (_uiState.value.catalogFallback != null) {
            dismissCatalogFallback()
            return true
        }
        if (_uiState.value.pendingApplianceType != null) {
            cancelApplianceTypeChange()
            return true
        }
        signals.cancelTest()
        val current = _uiState.value
        return when (current.step) {
            WizardStep.REVIEW -> {
                returnToLearning()
                true
            }
            WizardStep.LEARNING -> {
                cancelCurrentKeyLearning()
                _uiState.update { it.copy(step = WizardStep.SETUP) }
                true
            }
            WizardStep.SETUP -> false
        }
    }

    override fun onCleared() {
        super.onCleared()
        acQuickMatchEpoch++
        acQuickMatchJob?.cancel()
        catalogFallbackEpoch++
        catalogFallbackJob?.cancel()
        signals.cancelOwnedLearning()
    }

    companion object {
        fun generateDefaultQueue(type: ApplianceType): List<WizardKeyItem> =
            WizardKeyTemplates.generateDefaultQueue(type)

        fun generateDefaultQueue(category: DeviceCategory): List<WizardKeyItem> =
            WizardKeyTemplates.generateDefaultQueue(category)
    }
}
