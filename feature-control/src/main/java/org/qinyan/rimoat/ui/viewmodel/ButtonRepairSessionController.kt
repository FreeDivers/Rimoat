package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonRepairConflictException
import org.qinyan.rimoat.data.ButtonRepairConflictKind
import org.qinyan.rimoat.data.CachedBrandCatalogRemotes
import org.qinyan.rimoat.data.CatalogButtonRepairLookupStatus
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.StaticButtonRepairReplacement
import org.qinyan.rimoat.data.StaticButtonSignalPayload
import org.qinyan.rimoat.data.buttonKey
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.findCatalogButtonRepairCandidates
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.staticFunctionIdentity
import org.qinyan.rimoat.data.supportsStaticButtonRepair
import org.qinyan.rimoat.data.withRepairedStaticButton
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

internal class ButtonRepairSessionController(
    private val remoteId: String,
    private val repository: RemoteRepository?,
    private val irCatalog: IrCatalog?,
    private val learnerManager: IrLearnerManager?,
    private val uiScope: CoroutineScope,
    private val operationScope: CoroutineScope,
    private val isOperationLifetimeActive: () -> Boolean,
    private val currentAuthoritativeProfile: () -> RemoteProfile?,
    private val manualProfile: MutableStateFlow<RemoteProfile?>,
    private val learnerType: StateFlow<LearnerType>,
    private val isLearnerAvailable: StateFlow<Boolean>,
    private val isLearnerForceMock: StateFlow<Boolean>,
    private val sendMutex: Mutex,
    private val isTransmitting: MutableStateFlow<Boolean>,
    private val activeExecutor: () -> RemoteCommandExecutor,
    private val feedbackOwner: String,
    private val clearReverifyState: () -> Unit,
    private val launchSend: (suspend (beginTransmission: () -> Unit) -> Unit) -> Unit
) {
    private val _repairState = MutableStateFlow(ButtonRepairUiState())
    val repairState: StateFlow<ButtonRepairUiState> = _repairState.asStateFlow()

    private var repairSessionId = 0
    private var repairLookupJob: Job? = null
    private var repairBrandSearchJob: Job? = null
    private var repairCategoriesCache: List<IrCategory>? = null
    private val repairBrandCache = mutableMapOf<Pair<Int, Int>, CachedBrandCatalogRemotes>()
    private val repairTrialPressCounts = mutableMapOf<String, Int>()

    fun onScreenStopped() {
        val repair = _repairState.value
        if (repair.isOpen && repair.trialPhase == ButtonRepairTrialPhase.SENDING) {
            _repairState.value = repair.copy(
                trialPhase = ButtonRepairTrialPhase.IDLE,
                confirmedRealTrialOptionId = null
            )
        }
    }

    fun openButtonRepair(buttonId: String): Boolean {
        val profile = currentAuthoritativeProfile() ?: return false
        val button = profile.buttons.firstOrNull { it.id == buttonId } ?: return false
        if (!profile.supportsStaticButtonRepair(button)) return false

        clearReverifyState()
        repairLookupJob?.cancel()
        repairLookupJob = null
        repairBrandSearchJob?.cancel()
        repairBrandSearchJob = null
        repairTrialPressCounts.clear()
        val sessionId = ++repairSessionId

        val originalOption = StaticButtonSignalPayload
            .fromButton(button, strictStorageLimits = true)
            ?.let { payload ->
                ButtonRepairOption(
                    optionId = RemoteControlViewModel.REPAIR_ORIGINAL_OPTION_ID,
                    sourceKind = ButtonRepairSourceKind.ORIGINAL,
                    signalPayload = payload
                )
            }

        val catalog = irCatalog
        if (catalog == null) {
            val status = when {
                button.staticFunctionIdentity() == null && button.acAction?.buttonKey == null ->
                    CatalogButtonRepairLookupStatus.AMBIGUOUS_FUNCTION
                profile.brandIdx == null && profile.brand.isBlank() ->
                    CatalogButtonRepairLookupStatus.NO_BRAND_OR_CATEGORY
                else -> CatalogButtonRepairLookupStatus.NO_CATALOG_CANDIDATES
            }
            _repairState.value = ButtonRepairUiState(
                isOpen = true,
                buttonId = button.id,
                originalButtonSnapshot = button,
                isLoadingCandidates = false,
                catalogLookupStatus = status,
                originalOption = originalOption,
                selectedOptionId = originalOption?.optionId,
                canPickTemporaryBrand = false
            )
            return true
        }

        _repairState.value = ButtonRepairUiState(
            isOpen = true,
            buttonId = button.id,
            originalButtonSnapshot = button,
            isLoadingCandidates = true,
            catalogLookupStatus = CatalogButtonRepairLookupStatus.IDLE,
            originalOption = originalOption,
            selectedOptionId = originalOption?.optionId,
            canPickTemporaryBrand = true
        )
        loadRepairCandidates(sessionId, catalog, profile, button)
        return true
    }

    private fun loadRepairCandidates(
        sessionId: Int,
        catalog: IrCatalog,
        profile: RemoteProfile,
        button: RemoteButton,
        temporaryBrand: IrBrand? = null,
        selectedLookupCategory: IrCategory? = null,
        temporaryFunctionKey: ButtonKey? = null
    ) {
        repairLookupJob?.cancel()
        repairLookupJob = uiScope.launch {
            try {
                val effectiveButton = if (
                    temporaryFunctionKey != null &&
                    button.staticFunctionIdentity() == null &&
                    button.acAction?.buttonKey == null
                ) {
                    button.copy(key = temporaryFunctionKey)
                } else {
                    button
                }
                val baseLookupProfile = if (temporaryBrand != null) {
                    val lookupAppliance = selectedLookupCategory?.code?.let { ApplianceType.fromCatalogCode(it) }
                        ?: profile.effectiveApplianceType().takeUnless { it == ApplianceType.CUSTOM }
                        ?: ApplianceType.TV
                    profile.copy(
                        brand = temporaryBrand.canonicalName,
                        brandIdx = temporaryBrand.brandIdx,
                        applianceType = lookupAppliance,
                        category = lookupAppliance.category
                    )
                } else {
                    profile
                }
                val effectiveProfile = if (effectiveButton !== button) {
                    baseLookupProfile.copy(
                        buttons = baseLookupProfile.buttons.map { if (it.id == button.id) effectiveButton else it }
                    )
                } else {
                    baseLookupProfile
                }
                val result = findCatalogButtonRepairCandidates(
                    catalog = catalog,
                    profile = effectiveProfile,
                    targetButton = effectiveButton,
                    brandCache = repairBrandCache
                )
                if (sessionId != repairSessionId || !_repairState.value.isOpen) return@launch
                val catalogOptions = result.candidates.mapIndexed { index, candidate ->
                    ButtonRepairOption(
                        optionId = "${RemoteControlViewModel.REPAIR_CATALOG_OPTION_PREFIX}$index",
                        sourceKind = ButtonRepairSourceKind.CATALOG_CANDIDATE,
                        signalPayload = candidate.payload,
                        supportingRemoteCount = candidate.supportingRemoteCount,
                        sampleModelName = candidate.sampleModelName,
                        sourceRemoteIds = candidate.sourceRemoteIds,
                        candidateIndex = index + 1
                    )
                }
                val current = _repairState.value
                val shouldFocusFirstCandidate = catalogOptions.isNotEmpty() &&
                    current.learnedOption == null &&
                    current.trialPhase == ButtonRepairTrialPhase.IDLE &&
                    current.confirmedRealTrialOptionId == null &&
                    (current.selectedOptionId == null ||
                        temporaryBrand != null ||
                        (current.selectedOptionId == RemoteControlViewModel.REPAIR_ORIGINAL_OPTION_ID &&
                            profile.resolveMatchConclusion(button).isInvalid))
                val nextSelectedId = when {
                    shouldFocusFirstCandidate -> catalogOptions.first().optionId
                    current.selectedOptionId != null &&
                        (current.selectedOptionId == RemoteControlViewModel.REPAIR_ORIGINAL_OPTION_ID ||
                            current.selectedOptionId == RemoteControlViewModel.REPAIR_LEARNED_OPTION_ID ||
                            catalogOptions.any { it.optionId == current.selectedOptionId }) -> current.selectedOptionId
                    else -> current.originalOption?.optionId ?: catalogOptions.firstOrNull()?.optionId
                }
                _repairState.value = current.copy(
                    isLoadingCandidates = false,
                    catalogLookupStatus = result.status,
                    catalogLoadError = null,
                    catalogOptions = catalogOptions,
                    selectedOptionId = nextSelectedId
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (sessionId != repairSessionId || !_repairState.value.isOpen) return@launch
                val error = e.toAppError(R.string.control_unknown_error)
                    .wrapped(R.string.button_repair_candidates_load_failed)
                _repairState.value = _repairState.value.copy(
                    isLoadingCandidates = false,
                    catalogLookupStatus = CatalogButtonRepairLookupStatus.LOAD_ERROR,
                    catalogLoadError = error.message
                )
            }
        }
    }

    fun retryLoadRepairCandidates() {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy || current.isLoadingCandidates) return
        val catalog = irCatalog ?: return
        val profile = currentAuthoritativeProfile() ?: return
        val snapshot = current.originalButtonSnapshot ?: return
        _repairState.value = current.copy(
            isLoadingCandidates = true,
            catalogLookupStatus = CatalogButtonRepairLookupStatus.IDLE,
            catalogLoadError = null
        )
        loadRepairCandidates(
            sessionId = repairSessionId,
            catalog = catalog,
            profile = profile,
            button = snapshot,
            temporaryBrand = current.temporaryBrand,
            selectedLookupCategory = current.selectedLookupCategory,
            temporaryFunctionKey = current.temporaryFunctionKey
        )
    }

    fun openRepairBrandPicker() {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy || !current.canPickTemporaryBrand) return
        val catalog = irCatalog ?: return
        val profile = currentAuthoritativeProfile() ?: return
        val sessionId = repairSessionId
        _repairState.value = current.copy(
            isBrandPickerOpen = true,
            isLoadingBrands = true,
            brandPickerError = null
        )
        repairBrandSearchJob?.cancel()
        repairBrandSearchJob = uiScope.launch {
            try {
                val (categories, chosenCategory, brands) = withContext(Dispatchers.IO) {
                    val loadedCategories = repairCategoriesCache ?: catalog.getCategories().also {
                        repairCategoriesCache = it
                    }
                    val preferredCode = profile.effectiveApplianceType().catalogCode
                    val selected = _repairState.value.selectedLookupCategory
                        ?: loadedCategories.firstOrNull { it.code.equals(preferredCode, ignoreCase = true) }
                        ?: loadedCategories.firstOrNull { it.code.equals("tv", ignoreCase = true) }
                        ?: loadedCategories.firstOrNull()
                    val query = _repairState.value.brandSearchQuery.trim()
                    val loadedBrands = if (selected != null) {
                        catalog.getBrandsForCategory(selected.id, query).filterNot { it.isOther }
                    } else {
                        emptyList()
                    }
                    Triple(loadedCategories, selected, loadedBrands)
                }
                if (sessionId != repairSessionId || !_repairState.value.isOpen) return@launch
                _repairState.value = _repairState.value.copy(
                    availableCategories = categories,
                    selectedLookupCategory = chosenCategory,
                    availableBrands = brands,
                    isLoadingBrands = false,
                    brandPickerError = null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (sessionId != repairSessionId || !_repairState.value.isOpen) return@launch
                _repairState.value = _repairState.value.copy(
                    isLoadingBrands = false,
                    brandPickerError = e.toAppError(R.string.control_unknown_error).message
                )
            }
        }
    }

    fun closeRepairBrandPicker() {
        repairBrandSearchJob?.cancel()
        repairBrandSearchJob = null
        val current = _repairState.value
        if (current.isOpen && current.isBrandPickerOpen) {
            _repairState.value = current.copy(isBrandPickerOpen = false, isLoadingBrands = false)
        }
    }

    fun selectRepairLookupCategory(category: IrCategory) {
        val current = _repairState.value
        if (!current.isOpen || !current.isBrandPickerOpen) return
        if (current.selectedLookupCategory?.id == category.id) return
        _repairState.value = current.copy(
            selectedLookupCategory = category,
            isLoadingBrands = true,
            brandPickerError = null
        )
        loadRepairBrandsForPicker(category, current.brandSearchQuery)
    }

    fun updateRepairBrandQuery(query: String) {
        val current = _repairState.value
        if (!current.isOpen || !current.isBrandPickerOpen) return
        _repairState.value = current.copy(
            brandSearchQuery = query,
            isLoadingBrands = true,
            brandPickerError = null
        )
        val category = current.selectedLookupCategory ?: return
        loadRepairBrandsForPicker(category, query)
    }

    fun selectRepairTemporaryFunctionKey(key: ButtonKey?) {
        val current = _repairState.value
        if (!current.isOpen) return
        _repairState.value = current.copy(temporaryFunctionKey = key)
    }

    private fun loadRepairBrandsForPicker(category: IrCategory, query: String) {
        val catalog = irCatalog ?: return
        val sessionId = repairSessionId
        repairBrandSearchJob?.cancel()
        repairBrandSearchJob = uiScope.launch {
            try {
                val brands = withContext(Dispatchers.IO) {
                    catalog.getBrandsForCategory(category.id, query.trim()).filterNot { it.isOther }
                }
                if (sessionId != repairSessionId || !_repairState.value.isOpen) return@launch
                _repairState.value = _repairState.value.copy(
                    availableBrands = brands,
                    isLoadingBrands = false,
                    brandPickerError = null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (sessionId != repairSessionId || !_repairState.value.isOpen) return@launch
                _repairState.value = _repairState.value.copy(
                    isLoadingBrands = false,
                    brandPickerError = e.toAppError(R.string.control_unknown_error).message
                )
            }
        }
    }

    fun applyTemporaryRepairBrand(brand: IrBrand) {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy) return
        val catalog = irCatalog ?: return
        val profile = currentAuthoritativeProfile() ?: return
        val snapshot = current.originalButtonSnapshot ?: return
        repairBrandSearchJob?.cancel()
        repairBrandSearchJob = null
        val selectedCategory = current.selectedLookupCategory
        val tempKey = current.temporaryFunctionKey
        _repairState.value = current.copy(
            isBrandPickerOpen = false,
            isLoadingBrands = false,
            temporaryBrand = brand,
            isLoadingCandidates = true,
            catalogLookupStatus = CatalogButtonRepairLookupStatus.IDLE,
            catalogLoadError = null,
            catalogOptions = emptyList(),
            trialPhase = ButtonRepairTrialPhase.IDLE,
            confirmedRealTrialOptionId = null,
            notice = null,
            conflictKind = null
        )
        loadRepairCandidates(
            sessionId = repairSessionId,
            catalog = catalog,
            profile = profile,
            button = snapshot,
            temporaryBrand = brand,
            selectedLookupCategory = selectedCategory,
            temporaryFunctionKey = tempKey
        )
    }

    fun clearTemporaryRepairBrand() {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy) return
        val catalog = irCatalog ?: return
        val profile = currentAuthoritativeProfile() ?: return
        val snapshot = current.originalButtonSnapshot ?: return
        _repairState.value = current.copy(
            temporaryBrand = null,
            temporaryFunctionKey = null,
            isLoadingCandidates = true,
            catalogLookupStatus = CatalogButtonRepairLookupStatus.IDLE,
            catalogLoadError = null,
            catalogOptions = emptyList(),
            trialPhase = ButtonRepairTrialPhase.IDLE,
            confirmedRealTrialOptionId = null,
            notice = null,
            conflictKind = null
        )
        loadRepairCandidates(
            sessionId = repairSessionId,
            catalog = catalog,
            profile = profile,
            button = snapshot
        )
    }

    fun reloadButtonRepair() {
        val buttonId = _repairState.value.buttonId ?: return
        val profile = currentAuthoritativeProfile()
        if (profile == null) {
            _repairState.value = _repairState.value.copy(
                trialPhase = ButtonRepairTrialPhase.CONFLICT,
                conflictKind = ButtonRepairConflictKind.REMOTE_DELETED,
                notice = UiText.Resource(R.string.button_repair_conflict_remote_deleted)
            )
            return
        }
        val button = profile.buttons.firstOrNull { it.id == buttonId }
        if (button == null) {
            _repairState.value = _repairState.value.copy(
                trialPhase = ButtonRepairTrialPhase.CONFLICT,
                conflictKind = ButtonRepairConflictKind.BUTTON_DELETED,
                notice = UiText.Resource(R.string.button_repair_conflict_button_deleted)
            )
            return
        }
        if (!profile.supportsStaticButtonRepair(button)) {
            _repairState.value = _repairState.value.copy(
                trialPhase = ButtonRepairTrialPhase.CONFLICT,
                conflictKind = ButtonRepairConflictKind.STATEFUL_AC_UNSUPPORTED,
                notice = UiText.Resource(R.string.button_repair_conflict_stateful_ac)
            )
            return
        }
        openButtonRepair(buttonId)
    }

    fun selectRepairOption(optionId: String) {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy || current.trialPhase == ButtonRepairTrialPhase.CONFLICT) return
        if (current.allOptions.none { it.optionId == optionId }) return
        if (current.selectedOptionId == optionId) return
        _repairState.value = current.copy(
            selectedOptionId = optionId,
            trialPhase = ButtonRepairTrialPhase.IDLE,
            confirmedRealTrialOptionId = null,
            notice = null,
            conflictKind = null
        )
    }

    fun sendRepairTrial(optionId: String? = null) {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy || current.trialPhase == ButtonRepairTrialPhase.CONFLICT) return
        val targetOption = if (optionId != null) {
            current.allOptions.firstOrNull { it.optionId == optionId }
        } else {
            current.selectedOption
        } ?: return

        val sessionId = repairSessionId
        val pressIndex = repairTrialPressCounts[targetOption.optionId] ?: 0
        repairTrialPressCounts[targetOption.optionId] = (pressIndex + 1) and 1
        val signal = targetOption.signalPayload.toIrSignal(pressIndex)

        _repairState.value = current.copy(
            selectedOptionId = targetOption.optionId,
            trialPhase = ButtonRepairTrialPhase.SENDING,
            confirmedRealTrialOptionId = null,
            notice = null,
            conflictKind = null
        )

        launchSend { beginTransmission ->
            sendMutex.withLock {
                isTransmitting.value = true
                try {
                    val receipt = activeExecutor().transmitEphemeralSignals(
                        signals = listOf(signal),
                        owner = feedbackOwner,
                        beforeTransmission = { beginTransmission() }
                    )
                    val latest = _repairState.value
                    if (sessionId == repairSessionId && latest.isOpen && latest.selectedOptionId == targetOption.optionId) {
                        _repairState.value = if (receipt.simulated) {
                            latest.copy(
                                trialPhase = ButtonRepairTrialPhase.DEMO_BLOCKED,
                                confirmedRealTrialOptionId = null,
                                notice = UiText.Resource(R.string.button_repair_demo_blocked)
                            )
                        } else {
                            latest.copy(
                                trialPhase = ButtonRepairTrialPhase.AWAITING_CONFIRMATION,
                                confirmedRealTrialOptionId = targetOption.optionId,
                                notice = null
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    val latest = _repairState.value
                    if (sessionId == repairSessionId && latest.trialPhase == ButtonRepairTrialPhase.SENDING) {
                        _repairState.value = latest.copy(
                            trialPhase = ButtonRepairTrialPhase.IDLE,
                            confirmedRealTrialOptionId = null
                        )
                    }
                    throw e
                } catch (e: Exception) {
                    val latest = _repairState.value
                    if (sessionId == repairSessionId && latest.isOpen && latest.selectedOptionId == targetOption.optionId) {
                        _repairState.value = latest.copy(
                            trialPhase = ButtonRepairTrialPhase.SEND_FAILED,
                            confirmedRealTrialOptionId = null,
                            notice = e.toAppError(R.string.button_repair_send_failed).message
                        )
                    }
                } finally {
                    isTransmitting.value = false
                }
            }
        }
    }

    fun markRepairTrialDidNotWork() {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy) return
        val selected = current.selectedOption
        val nextCatalogOption = when (selected?.sourceKind) {
            ButtonRepairSourceKind.ORIGINAL -> current.catalogOptions.firstOrNull()
            ButtonRepairSourceKind.CATALOG_CANDIDATE -> {
                val index = current.catalogOptions.indexOfFirst { it.optionId == selected.optionId }
                if (index >= 0) current.catalogOptions.getOrNull(index + 1) else null
            }
            else -> null
        }
        _repairState.value = if (nextCatalogOption != null) {
            current.copy(
                selectedOptionId = nextCatalogOption.optionId,
                trialPhase = ButtonRepairTrialPhase.IDLE,
                confirmedRealTrialOptionId = null,
                notice = UiText.Resource(R.string.button_repair_advanced_next_candidate),
                conflictKind = null
            )
        } else {
            current.copy(
                trialPhase = ButtonRepairTrialPhase.IDLE,
                confirmedRealTrialOptionId = null,
                notice = UiText.Resource(R.string.button_repair_no_more_candidates),
                conflictKind = null
            )
        }
    }

    fun confirmAndSaveRepair(onSaved: () -> Unit = {}) {
        val current = _repairState.value
        if (!current.canConfirmSave || !isOperationLifetimeActive()) return
        val buttonId = current.buttonId ?: return
        val originalSnapshot = current.originalButtonSnapshot ?: return
        val selected = current.selectedOption ?: return
        if (current.confirmedRealTrialOptionId != selected.optionId) return
        if (selected.signalPayload.captureSource == CaptureSource.DEMO) {
            _repairState.value = current.copy(
                trialPhase = ButtonRepairTrialPhase.DEMO_BLOCKED,
                confirmedRealTrialOptionId = null,
                notice = UiText.Resource(R.string.learning_demo_preview)
            )
            return
        }

        val sessionId = repairSessionId
        val replacement = if (selected.sourceKind == ButtonRepairSourceKind.ORIGINAL) {
            StaticButtonRepairReplacement.KeepOriginal
        } else {
            StaticButtonRepairReplacement.ReplaceSignal(selected.signalPayload)
        }
        _repairState.value = current.copy(
            trialPhase = ButtonRepairTrialPhase.SAVING,
            notice = null,
            conflictKind = null
        )

        operationScope.launch {
            try {
                withContext(NonCancellable) {
                    if (repository != null) {
                        repository.repairStaticButtonChecked(
                            remoteId = remoteId,
                            buttonId = buttonId,
                            expectedOriginalButton = originalSnapshot,
                            replacement = replacement
                        )
                    } else {
                        val latest = manualProfile.value
                            ?: throw ButtonRepairConflictException(
                                kind = ButtonRepairConflictKind.REMOTE_DELETED,
                                uiText = UiText.Resource(R.string.button_repair_conflict_remote_deleted)
                            )
                        manualProfile.value = latest.withRepairedStaticButton(
                            buttonId = buttonId,
                            expectedOriginalButton = originalSnapshot,
                            replacement = replacement
                        )
                    }
                }
                if (sessionId == repairSessionId) {
                    repairLookupJob?.cancel()
                    repairLookupJob = null
                    repairTrialPressCounts.clear()
                    _repairState.value = ButtonRepairUiState()
                    onSaved()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ButtonRepairConflictException) {
                if (sessionId == repairSessionId && _repairState.value.isOpen) {
                    _repairState.value = _repairState.value.copy(
                        trialPhase = ButtonRepairTrialPhase.CONFLICT,
                        conflictKind = e.kind,
                        notice = e.uiText
                    )
                }
            } catch (e: Exception) {
                if (sessionId == repairSessionId && _repairState.value.isOpen) {
                    val appError = e.toAppError(R.string.msg_storage_unavailable)
                        .wrapped(R.string.button_repair_save_failed)
                    _repairState.value = _repairState.value.copy(
                        trialPhase = ButtonRepairTrialPhase.SAVE_FAILED,
                        notice = appError.message
                    )
                }
            }
        }
    }

    fun openRepairLearningCapture() {
        val current = _repairState.value
        if (!current.isOpen || current.isBusy || current.trialPhase == ButtonRepairTrialPhase.CONFLICT) return
        if (!hasPhysicalIrReceiver(learnerType.value, isLearnerAvailable.value)) {
            _repairState.value = current.copy(
                notice = UiText.Resource(
                    if (isLearnerForceMock.value) R.string.button_repair_receiver_demo_active
                    else R.string.button_repair_no_receiver_title
                )
            )
            return
        }
        _repairState.value = current.copy(
            isLearningCaptureOpen = true,
            notice = null
        )
    }

    fun closeRepairLearningCapture() {
        learnerManager?.cancel()
        val current = _repairState.value
        if (current.isOpen && current.isLearningCaptureOpen) {
            _repairState.value = current.copy(isLearningCaptureOpen = false)
        }
    }

    fun acceptRepairLearnedSignal(signal: IrSignal.Raw) {
        val current = _repairState.value
        if (!current.isOpen) return
        if (signal.isDemo) {
            _repairState.value = current.copy(
                isLearningCaptureOpen = false,
                notice = UiText.Resource(R.string.learning_demo_preview)
            )
            return
        }
        val payload = StaticButtonSignalPayload.fromLearnedSignal(signal)
        if (payload == null) {
            _repairState.value = current.copy(
                isLearningCaptureOpen = false,
                notice = UiText.Resource(R.string.msg_pulses_invalid)
            )
            return
        }
        val learnedOption = ButtonRepairOption(
            optionId = RemoteControlViewModel.REPAIR_LEARNED_OPTION_ID,
            sourceKind = ButtonRepairSourceKind.LEARNED_CAPTURE,
            signalPayload = payload
        )
        _repairState.value = current.copy(
            isLearningCaptureOpen = false,
            learnedOption = learnedOption,
            selectedOptionId = RemoteControlViewModel.REPAIR_LEARNED_OPTION_ID,
            trialPhase = ButtonRepairTrialPhase.IDLE,
            confirmedRealTrialOptionId = null,
            notice = UiText.Resource(R.string.button_repair_learned_ready_to_test),
            conflictKind = null
        )
    }

    fun cancelButtonRepair() {
        if (_repairState.value.isLearningCaptureOpen) {
            learnerManager?.cancel()
        }
        repairSessionId++
        repairLookupJob?.cancel()
        repairLookupJob = null
        repairBrandSearchJob?.cancel()
        repairBrandSearchJob = null
        repairTrialPressCounts.clear()
        _repairState.value = ButtonRepairUiState()
    }
}
