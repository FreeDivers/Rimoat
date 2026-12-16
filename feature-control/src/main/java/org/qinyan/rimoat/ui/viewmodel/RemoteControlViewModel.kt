package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcStateChoice
import org.qinyan.rimoat.data.AcStateCommand
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ButtonRepairConflictException
import org.qinyan.rimoat.data.ButtonRepairConflictKind
import org.qinyan.rimoat.data.CachedBrandCatalogRemotes
import org.qinyan.rimoat.data.CatalogButtonRepairLookupStatus
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.StaticButtonRepairReplacement
import org.qinyan.rimoat.data.StaticButtonSignalPayload
import org.qinyan.rimoat.data.buttonKey
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.findCatalogButtonRepairCandidates
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.resolveAcControlState
import org.qinyan.rimoat.data.resolveMatchConclusion
import org.qinyan.rimoat.data.staticFunctionIdentity
import org.qinyan.rimoat.data.supportsStaticButtonRepair
import org.qinyan.rimoat.data.verifiedFunctionId
import org.qinyan.rimoat.data.withRepairedStaticButton
import org.qinyan.rimoat.data.withUpdatedButtonConclusion
import org.qinyan.rimoat.data.withoutVerifiedButtons
import org.qinyan.rimoat.ui.components.panelKey
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

typealias AcMode = org.qinyan.rimoat.data.AcMode
typealias AcFanSpeed = org.qinyan.rimoat.data.AcFanSpeed
typealias AcControlState = org.qinyan.rimoat.data.AcSettings

enum class MatchReverifyPhase {
    IDLE,
    SENDING,
    AWAITING_CONFIRMATION,
    DEMO_BLOCKED,
    SEND_FAILED,
    SAVING
}

data class MatchReverifyUiState(
    val buttonId: String? = null,
    val phase: MatchReverifyPhase = MatchReverifyPhase.IDLE,
    val notice: UiText? = null
)

enum class ButtonRepairSourceKind {
    ORIGINAL,
    CATALOG_CANDIDATE,
    LEARNED_CAPTURE
}

enum class ButtonRepairTrialPhase {
    IDLE,
    SENDING,
    AWAITING_CONFIRMATION,
    DEMO_BLOCKED,
    SEND_FAILED,
    SAVING,
    CONFLICT,
    SAVE_FAILED
}

data class ButtonRepairOption(
    val optionId: String,
    val sourceKind: ButtonRepairSourceKind,
    val signalPayload: StaticButtonSignalPayload,
    val supportingRemoteCount: Int = 0,
    val sampleModelName: String? = null,
    val sourceRemoteIds: List<String> = emptyList(),
    val candidateIndex: Int = 0
)

data class ButtonRepairUiState(
    val isOpen: Boolean = false,
    val buttonId: String? = null,
    val originalButtonSnapshot: RemoteButton? = null,
    val isLoadingCandidates: Boolean = false,
    val catalogLookupStatus: CatalogButtonRepairLookupStatus = CatalogButtonRepairLookupStatus.IDLE,
    val catalogLoadError: UiText? = null,
    val originalOption: ButtonRepairOption? = null,
    val catalogOptions: List<ButtonRepairOption> = emptyList(),
    val learnedOption: ButtonRepairOption? = null,
    val selectedOptionId: String? = null,
    val trialPhase: ButtonRepairTrialPhase = ButtonRepairTrialPhase.IDLE,
    val confirmedRealTrialOptionId: String? = null,
    val notice: UiText? = null,
    val conflictKind: ButtonRepairConflictKind? = null,
    val isLearningCaptureOpen: Boolean = false,
    val canPickTemporaryBrand: Boolean = false,
    val isBrandPickerOpen: Boolean = false,
    val availableCategories: List<IrCategory> = emptyList(),
    val selectedLookupCategory: IrCategory? = null,
    val availableBrands: List<IrBrand> = emptyList(),
    val isLoadingBrands: Boolean = false,
    val brandSearchQuery: String = "",
    val temporaryBrand: IrBrand? = null,
    val temporaryFunctionKey: ButtonKey? = null,
    val brandPickerError: UiText? = null
) {
    val allOptions: List<ButtonRepairOption>
        get() = listOfNotNull(originalOption) + catalogOptions + listOfNotNull(learnedOption)

    val selectedOption: ButtonRepairOption?
        get() = allOptions.firstOrNull { it.optionId == selectedOptionId }

    val isBusy: Boolean
        get() = trialPhase == ButtonRepairTrialPhase.SENDING || trialPhase == ButtonRepairTrialPhase.SAVING

    val canConfirmSave: Boolean
        get() = isOpen &&
            (trialPhase == ButtonRepairTrialPhase.AWAITING_CONFIRMATION ||
                trialPhase == ButtonRepairTrialPhase.SAVE_FAILED) &&
            confirmedRealTrialOptionId != null &&
            confirmedRealTrialOptionId == selectedOptionId &&
            selectedOption != null &&
            originalButtonSnapshot != null
}

fun hasPhysicalIrReceiver(learnerType: LearnerType, isAvailable: Boolean): Boolean =
    isAvailable && learnerType in setOf(
        LearnerType.USB_TIQIAA,
        LearnerType.USB_ELKSMART,
        LearnerType.HUAWEI_OEM
    )

class RemoteControlViewModel(
    val remoteId: String,
    val repository: RemoteRepository? = null,
    val transmitterManager: IrTransmitterManager? = null,
    val learnerManager: IrLearnerManager? = null,
    initialProfile: RemoteProfile? = null,
    private val onTransmitSignal: ((IrSignal) -> Unit)? = null,
    private val acSignalEncoder: AcSignalEncoder? = null,
    private val commandExecutor: RemoteCommandExecutor? = null,
    val timerNowMillis: (() -> Long)? = null,
    private val irCatalog: IrCatalog? = null
) : ViewModel() {

    private val operationLifetime = SupervisorJob()
    private val operationScope = CoroutineScope(viewModelScope.coroutineContext + operationLifetime)
    private val panelSaveLock = Any()
    private var pendingPanelLayout: RemotePanelLayout? = null
    private var panelSaveActive = false

    private val _isLearningMode = MutableStateFlow(false)
    val isLearningMode: StateFlow<Boolean> = _isLearningMode.asStateFlow()

    private val _learningDialogButton = MutableStateFlow<RemoteButton?>(null)
    val learningDialogButton: StateFlow<RemoteButton?> = _learningDialogButton.asStateFlow()
    private val _capturedLearningSignal = MutableStateFlow<Pair<String, IrSignal.Raw>?>(null)
    val capturedLearningSignal: StateFlow<Pair<String, IrSignal.Raw>?> = _capturedLearningSignal.asStateFlow()

    private val _reverifyState = MutableStateFlow(MatchReverifyUiState())
    val reverifyState: StateFlow<MatchReverifyUiState> = _reverifyState.asStateFlow()

    private val _repairState = MutableStateFlow(ButtonRepairUiState())
    val repairState: StateFlow<ButtonRepairUiState> = _repairState.asStateFlow()
    private var repairSessionId = 0
    private var repairLookupJob: Job? = null
    private var repairBrandSearchJob: Job? = null
    private var repairCategoriesCache: List<IrCategory>? = null
    private val repairBrandCache = mutableMapOf<Pair<Int, Int>, CachedBrandCatalogRemotes>()
    private val repairTrialPressCounts = mutableMapOf<String, Int>()

    fun clearReverifyState() {
        _reverifyState.value = MatchReverifyUiState()
    }

    fun toggleLearningMode() {
        _isLearningMode.value = !_isLearningMode.value
    }

    fun setLearningMode(enabled: Boolean) {
        _isLearningMode.value = enabled
    }

    private val _panelSaveError = MutableStateFlow<UiText?>(null)
    val panelSaveError: StateFlow<UiText?> = _panelSaveError.asStateFlow()
    private val _panelSaveAppError = MutableStateFlow<AppError?>(null)
    val panelSaveAppError: StateFlow<AppError?> = _panelSaveAppError.asStateFlow()
    private var lastPanelLayout: RemotePanelLayout? = null
    fun clearPanelSaveError() {
        _panelSaveError.value = null
        _panelSaveAppError.value = null
    }
    fun retrySavePanelLayout() {
        lastPanelLayout?.let(::savePanelLayout)
    }

    fun savePanelLayout(layout: RemotePanelLayout) {
        lastPanelLayout = layout
        val shouldLaunch = synchronized(panelSaveLock) {
            if (!operationLifetime.isActive) return
            pendingPanelLayout = layout
            if (panelSaveActive) false else {
                panelSaveActive = true
                true
            }
        }
        if (!shouldLaunch) return
        operationScope.launch {
            try {
                while (true) {
                    val next = synchronized(panelSaveLock) {
                        pendingPanelLayout.also { pendingPanelLayout = null }
                            ?: run {
                                panelSaveActive = false
                                return@launch
                            }
                    }
                    try {
                        repository?.updatePanelLayout(remoteId, next)
                        _manualProfile.value = _manualProfile.value?.copy(panelLayout = next)
                        clearPanelSaveError()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val appError = e.toAppError(R.string.msg_storage_unavailable, ErrorAction.Retry)
                            .wrapped(R.string.msg_remote_save_failed, ErrorAction.Retry)
                        _panelSaveAppError.value = appError
                        _panelSaveError.value = appError.message
                    }
                }
            } finally {
                synchronized(panelSaveLock) {
                    panelSaveActive = false
                }
            }
        }
    }

    /** Appends a new static custom button that can be immediately recorded or repaired from catalog. */
    fun addCustomButton(
        label: String,
        semanticKey: ButtonKey? = null,
        iconName: String? = null,
        onAdded: (RemoteButton) -> Unit = {}
    ) {
        if (!operationLifetime.isActive) return
        val trimmed = label.trim().take(MAX_BUTTON_LABEL_LENGTH)
        if (trimmed.isEmpty()) return
        val current = currentAuthoritativeProfile() ?: return
        if (current.buttons.size >= MAX_REMOTE_BUTTONS) {
            val appError = AppError.Resource(UiText.Resource(R.string.panel_editor_limit_reached))
            _panelSaveAppError.value = appError
            _panelSaveError.value = appError.message
            return
        }
        val newButton = RemoteButton(
            id = "custom_${UUID.randomUUID().toString().replace("-", "").take(12)}",
            label = trimmed,
            key = semanticKey,
            iconName = iconName,
            builtinLabel = null,
            signalType = SignalType.RAW,
            frequencyHz = 38000,
            rawPattern = emptyList(),
            row = 0,
            col = 0,
            spanCol = 1
        )
        operationScope.launch {
            try {
                withContext(NonCancellable) {
                    repository?.updateButton(remoteId, newButton, invalidateConclusion = false)
                }
                if (repository == null) {
                    _manualProfile.value = _manualProfile.value?.let { profile ->
                        profile.copy(buttons = profile.buttons + newButton)
                    }
                }
                clearPanelSaveError()
                onAdded(newButton)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val appError = e.toAppError(R.string.msg_storage_unavailable)
                    .wrapped(R.string.msg_remote_save_failed)
                _panelSaveAppError.value = appError
                _panelSaveError.value = appError.message
            }
        }
    }

    /** Renames a button's display text while keeping its stable [ButtonKey], signal, and verification state. */
    fun renameButton(
        buttonId: String,
        newLabel: String,
        onRenamed: () -> Unit = {}
    ) {
        if (!operationLifetime.isActive) return
        val trimmed = newLabel.trim().take(MAX_BUTTON_LABEL_LENGTH)
        if (trimmed.isEmpty()) return
        val existing = currentAuthoritativeProfile()?.buttons?.firstOrNull { it.id == buttonId } ?: return
        val renamed = existing.copy(
            label = trimmed,
            builtinLabel = null,
            catalogLabel = null,
            sourceKeyType = null
        )
        operationScope.launch {
            try {
                withContext(NonCancellable) {
                    repository?.updateButton(remoteId, renamed, invalidateConclusion = false)
                }
                if (repository == null) {
                    _manualProfile.value = _manualProfile.value?.let { profile ->
                        profile.copy(
                            buttons = profile.buttons.map { if (it.id == buttonId) renamed else it }
                        )
                    }
                }
                clearPanelSaveError()
                onRenamed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val appError = e.toAppError(R.string.msg_storage_unavailable)
                    .wrapped(R.string.msg_remote_save_failed)
                _panelSaveAppError.value = appError
                _panelSaveError.value = appError.message
            }
        }
    }

    /** Deletes a static button from the remote and cleans up panel layout references. */
    fun deleteButton(
        buttonId: String,
        onDeleted: () -> Unit = {}
    ) {
        if (!operationLifetime.isActive) return
        val profile = currentAuthoritativeProfile() ?: return
        val removed = profile.buttons.firstOrNull { it.id == buttonId } ?: return
        val remaining = profile.buttons.filterNot { it.id == buttonId }
        val keyRef = panelKey(removed)
        val cleanedLayout = profile.panelLayout.copy(
            hidden = profile.panelLayout.hidden - keyRef,
            order = profile.panelLayout.order.filterNot { it == keyRef }
        )
        val stillHasFunction = remaining.any { it.verifiedFunctionId == removed.verifiedFunctionId }
        val updatedVerified = if (stillHasFunction) {
            profile.verifiedFunctions
        } else {
            profile.verifiedFunctions.filterNot { it == removed.verifiedFunctionId }
        }
        val updatedProfile = profile.copy(
            buttons = remaining,
            panelLayout = cleanedLayout,
            verifiedFunctions = updatedVerified
        )
        operationScope.launch {
            try {
                withContext(NonCancellable) {
                    repository?.saveRemote(updatedProfile)
                }
                if (repository == null) {
                    _manualProfile.value = updatedProfile
                }
                clearPanelSaveError()
                onDeleted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val appError = e.toAppError(R.string.msg_storage_unavailable)
                    .wrapped(R.string.msg_remote_save_failed)
                _panelSaveAppError.value = appError
                _panelSaveError.value = appError.message
            }
        }
    }

    private var learningSession = 0
    private val _learningError = MutableStateFlow<UiText?>(null)
    val learningError = _learningError.asStateFlow()
    private val _learningAppError = MutableStateFlow<AppError?>(null)
    val learningAppError = _learningAppError.asStateFlow()
    private var lastLearnedSave: Pair<RemoteButton, IrSignal.Raw>? = null

    fun startLearningButton(button: RemoteButton) {
        learningSession++
        lastLearnedSave = null
        _learningError.value = null
        _learningAppError.value = null
        clearOperationError()
        _capturedLearningSignal.value = null
        _learningDialogButton.value = button
    }

    fun updateLearningCapture(buttonId: String, signal: IrSignal.Raw?) {
        if (_learningDialogButton.value?.id == buttonId) {
            if (_capturedLearningSignal.value?.second !== signal) {
                lastLearnedSave = null
                _learningError.value = null
                _learningAppError.value = null
            }
            _capturedLearningSignal.value = signal?.let { buttonId to it }
        }
    }

    fun dismissLearningDialog() {
        learnerManager?.cancel()
        learningSession++
        lastLearnedSave = null
        _learningError.value = null
        _learningAppError.value = null
        clearOperationError()
        _capturedLearningSignal.value = null
        _learningDialogButton.value = null
    }

    private val _operationAppError = MutableStateFlow<AppError?>(null)
    val operationAppError: StateFlow<AppError?> = _operationAppError.asStateFlow()
    private val _operationError = MutableStateFlow<UiText?>(null)
    val operationError: StateFlow<UiText?> = _operationError.asStateFlow()
    private var lastPersistenceError: AppError? = null

    private fun setOperationError(error: AppError?) {
        _operationAppError.value = error
        _operationError.value = error?.message
    }
    fun clearOperationError(expected: UiText? = null) {
        if (expected == null || _operationError.value == expected) {
            _operationError.value = null
            _operationAppError.value = null
        }
    }
    fun clearOperationAppError(expected: AppError? = null) {
        if (expected == null || _operationAppError.value == expected) {
            _operationAppError.value = null
            _operationError.value = null
        }
    }
    private val _isSavingButton = MutableStateFlow(false)
    val isSavingButton = _isSavingButton.asStateFlow()

    fun retrySaveLearnedButton() {
        lastLearnedSave?.let { (button, signal) -> saveLearnedButton(button, signal) }
    }

    fun saveLearnedButton(button: RemoteButton, signal: IrSignal.Raw, onSaved: () -> Unit = {}) {
        if (_isSavingButton.value || !operationLifetime.isActive) return
        lastLearnedSave = null
        if (signal.isDemo) {
            val message = UiText.Resource(R.string.learning_demo_preview)
            _learningError.value = message
            _learningAppError.value = AppError.Resource(message)
            return
        }
        _isSavingButton.value = true
        val session = learningSession
        _learningError.value = null
        _learningAppError.value = null
        clearOperationError()
        operationScope.launch {
            try {
                val updatedButton = button.withLearnedSignal(signal)
                withContext(NonCancellable) {
                    repository?.updateButton(remoteId, updatedButton, invalidateConclusion = true)
                }
                _manualProfile.value?.let { profile ->
                    val buttons = profile.buttons.toMutableList()
                    val idx = buttons.indexOfFirst { it.id == updatedButton.id }
                    if (idx >= 0) buttons[idx] = updatedButton else buttons.add(updatedButton)
                    val invalidated = profile.withoutVerifiedButtons(listOf(button))
                    _manualProfile.value = invalidated.copy(
                        buttons = buttons.map { current ->
                            if (current.key != null) current
                            else current.copy(key = invalidated.buttons.firstOrNull { it.id == current.id }?.key)
                        }
                    )
                }
                if (session == learningSession) {
                    dismissLearningDialog()
                    onSaved()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (session == learningSession) {
                    lastLearnedSave = button to signal
                    val appError = e.toAppError(R.string.control_unknown_error, ErrorAction.Retry)
                        .wrapped(R.string.msg_captured_save_failed, ErrorAction.Retry)
                    _learningAppError.value = appError
                    _learningError.value = appError.message
                }
            } finally {
                _isSavingButton.value = false
            }
        }
    }

    fun testTransmitSignal(signal: IrSignal.Raw) {
        launchSend { beginTransmission ->
            sendMutex.withLock {
                transmitterManager?.transmitWithReceipt(
                    listOf(signal),
                    feedbackOwner,
                    beforeTransmission = { beginTransmission() }
                )
            }
        }
    }

    private val _manualProfile = MutableStateFlow<RemoteProfile?>(initialProfile)
    private val manualInstanceVersion = MutableStateFlow(1L)
    @Volatile private var adHocButtonForStandaloneSend: RemoteButton? = null

    val isRepositoryLoaded: StateFlow<Boolean> = repository?.isLoaded
        ?: MutableStateFlow(true).asStateFlow()

    val remoteProfile: StateFlow<RemoteProfile?> = if (repository != null) {
        repository.getRemoteFlow(remoteId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, initialProfile)
    } else {
        _manualProfile.asStateFlow()
    }

    val transmitterType: StateFlow<TransmitterType> = transmitterManager?.transmitterType
        ?: MutableStateFlow(TransmitterType.NONE).asStateFlow()
    val isHardwareReady: StateFlow<Boolean> = transmitterManager?.isReady
        ?: MutableStateFlow(false).asStateFlow()
    val isForceMock: StateFlow<Boolean> = transmitterManager?.forceMockMode
        ?: MutableStateFlow(false).asStateFlow()
    val learnerType: StateFlow<LearnerType> = learnerManager?.learnerType
        ?: MutableStateFlow(LearnerType.NONE).asStateFlow()
    val isLearnerAvailable: StateFlow<Boolean> = learnerManager?.isAvailable
        ?: MutableStateFlow(false).asStateFlow()
    val isLearnerForceMock: StateFlow<Boolean> = learnerManager?.forceMockMode
        ?: MutableStateFlow(false).asStateFlow()

    private val activeExecutor: RemoteCommandExecutor = commandExecutor
        ?: if (repository != null) {
            RemoteCommandExecutor.create(
                repository = repository,
                encoder = acSignalEncoder,
                transmitterManager = transmitterManager,
                invalidationScope = operationScope,
                onTransmitSignal = onTransmitSignal,
                nowMillis = timerNowMillis ?: System::currentTimeMillis
            )
        } else {
            RemoteCommandExecutor(
                readProfile = { id ->
                    if (id == remoteId) {
                        val base = _manualProfile.value
                        val adHoc = adHocButtonForStandaloneSend
                        when {
                            base == null -> adHoc?.let { btn ->
                                RemoteProfile(id, id, buttons = listOf(btn))
                            }
                            adHoc != null -> {
                                val updated = base.buttons.toMutableList()
                                val idx = updated.indexOfFirst { it.id == adHoc.id }
                                if (idx >= 0) updated[idx] = adHoc else updated.add(adHoc)
                                base.copy(buttons = updated)
                            }
                            else -> base
                        }
                    } else null
                },
                commitSettings = { id, settings ->
                    if (id == remoteId) {
                        val realSentAt = settings.lastRealSentAtEpochMs.takeIf { it > 0L }
                            ?: (timerNowMillis ?: System::currentTimeMillis)()
                        _manualProfile.value = _manualProfile.value?.copy(
                            acSettings = settings,
                            lastSentAt = realSentAt
                        )
                    }
                },
                encoder = acSignalEncoder,
                route = {
                    transmitterManager?.currentTransmitterTypeAfterCheck() ?: TransmitterType.NONE
                },
                transmit = { signals, owner, selectedRoute, before ->
                    if (transmitterManager != null) {
                        transmitterManager.transmitWithReceipt(signals, owner, selectedRoute, before).getOrThrow()
                    } else {
                        before()
                        signals.forEach { onTransmitSignal?.invoke(it) }
                        TransmissionReceipt(simulated = false)
                    }
                },
                readInstanceVersion = { id -> if (id == remoteId) manualInstanceVersion.value else null },
                commitCheckedSettings = { id, settings, expectedVersion, expectedBase ->
                    val current = _manualProfile.value?.takeIf { it.id == id }
                        ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
                    val versionMatches = expectedVersion == null || manualInstanceVersion.value == expectedVersion
                    val baseMatches = expectedBase == null || current.acSettings == expectedBase
                    if (!versionMatches || !baseMatches) {
                        throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
                    }
                    val realSentAt = settings.lastRealSentAtEpochMs.takeIf { it > 0L }
                        ?: (timerNowMillis ?: System::currentTimeMillis)()
                    _manualProfile.value = current.copy(acSettings = settings, lastSentAt = realSentAt)
                },
                nowMillis = timerNowMillis ?: System::currentTimeMillis,
                commitCalibratedSettings = { id, settings, expectedVersion, expectedBase ->
                    val current = _manualProfile.value?.takeIf { it.id == id }
                        ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
                    val versionMatches = expectedVersion == null || manualInstanceVersion.value == expectedVersion
                    val baseMatches = expectedBase == null || current.acSettings == expectedBase
                    if (!versionMatches || !baseMatches) {
                        throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
                    }
                    // Local calibration updates acSettings without fabricating a real-send timestamp.
                    _manualProfile.value = current.copy(acSettings = settings)
                }
            )
        }

    private val feedbackOwner = UUID.randomUUID().toString()
    private val _feedback = MutableStateFlow<TransmitLog?>(null)
    val lastTransmitLog = _feedback.asStateFlow()
    fun dismissFeedback(log: TransmitLog) { _feedback.compareAndSet(log, null) }
    fun clearFeedback() { _feedback.value = null }
    fun onVisible() {
        clearFeedback()
        clearOperationError()
        viewModelScope.launch {
            try {
                repository?.markUsed(remoteId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                setOperationError(AppError.Resource(UiText.Resource(R.string.msg_recent_history_save_failed)))
            }
        }
    }

    private val sendGateLock = Any()
    private var screenActive = true
    private val pendingSends = mutableSetOf<Job>()
    private val acceptedSends = mutableSetOf<Job>()

    fun onScreenStarted() {
        synchronized(sendGateLock) { screenActive = true }
    }

    fun onScreenStopped() {
        val jobsToCancel = synchronized(sendGateLock) {
            screenActive = false
            pendingSends.toList().also { pendingSends.clear() }
        }
        jobsToCancel.forEach { it.cancel() }
        clearFeedback()
        clearReverifyState()
        val repair = _repairState.value
        if (repair.isOpen && repair.trialPhase == ButtonRepairTrialPhase.SENDING) {
            _repairState.value = repair.copy(
                trialPhase = ButtonRepairTrialPhase.IDLE,
                confirmedRealTrialOptionId = null
            )
        }
    }

    override fun onCleared() {
        onScreenStopped()
        // Let submitted layout edits, learned button saves, and accepted transmissions finish saving.
        operationLifetime.complete()
    }

    /** Cancel waiting/encoding jobs on exit; an accepted transmission keeps its state commit. */
    private fun launchSend(block: suspend (beginTransmission: () -> Unit) -> Unit) {
        synchronized(sendGateLock) { if (!screenActive) return }
        val job = operationScope.launch {
            val self = checkNotNull(kotlin.coroutines.coroutineContext[Job])
            synchronized(sendGateLock) {
                if (!screenActive) return@launch
                if (self !in acceptedSends) pendingSends.add(self)
            }
            try {
                block {
                    synchronized(sendGateLock) {
                        if (!screenActive) throw CancellationException("Screen stopped")
                        self.ensureActive()
                        pendingSends.remove(self)
                        acceptedSends.add(self)
                    }
                }
            } finally {
                synchronized(sendGateLock) {
                    pendingSends.remove(self)
                    acceptedSends.remove(self)
                }
            }
        }
        synchronized(sendGateLock) {
            if (screenActive && job.isActive && job !in acceptedSends) pendingSends.add(job)
            else if (!screenActive && job !in acceptedSends) job.cancel()
        }
    }

    private val _isTransmitting = MutableStateFlow(false)
    val isTransmitting: StateFlow<Boolean> = _isTransmitting.asStateFlow()

    private val _lastSentButton = MutableStateFlow<RemoteButton?>(null)
    val lastSentButton: StateFlow<RemoteButton?> = _lastSentButton.asStateFlow()

    val isDemonstrating = transmitterType.combine(isForceMock) { type, forced ->
        type == TransmitterType.MOCK || forced
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        transmitterType.value == TransmitterType.MOCK || isForceMock.value
    )

    private fun currentAuthoritativeProfile(): RemoteProfile? =
        if (repository != null) {
            val loaded = repository.isLoaded.value
            val fromRepo = repository.remotes.value.firstOrNull { it.id == remoteId }
            if (loaded) fromRepo else (fromRepo ?: remoteProfile.value)
        } else {
            _manualProfile.value
        }

    private fun currentInstanceVersion(): Long? =
        if (repository != null) repository.remoteInstanceVersion(remoteId)
        else manualInstanceVersion.value

    private fun computeResolvedAcState(): ResolvedAcControlState =
        resolveAcControlState(
            profile = currentAuthoritativeProfile(),
            simulated = transmitterType.value == TransmitterType.MOCK || isForceMock.value,
            record = activeExecutor.journal.records.value[remoteId],
            pendingSave = activeExecutor.pendingAcSaves.value[remoteId],
            instanceVersion = currentInstanceVersion()
        )

    private val _resolvedAcState = MutableStateFlow(computeResolvedAcState())
    val resolvedAcState: StateFlow<ResolvedAcControlState> = _resolvedAcState.asStateFlow()

    private val _acState = MutableStateFlow(_resolvedAcState.value.settings)
    val acState: StateFlow<AcControlState> = _acState.asStateFlow()

    private val _isAcStatePendingConfirmation = MutableStateFlow(_resolvedAcState.value.pendingConfirmation)
    val isAcStatePendingConfirmation: StateFlow<Boolean> = _isAcStatePendingConfirmation.asStateFlow()

    private val _hasPendingAcSave = MutableStateFlow(_resolvedAcState.value.pendingSave)
    val hasPendingAcSave: StateFlow<Boolean> = _hasPendingAcSave.asStateFlow()

    private val _isCalibratingAc = MutableStateFlow(false)
    val isCalibratingAc: StateFlow<Boolean> = _isCalibratingAc.asStateFlow()

    private val _acSyncNotice = MutableStateFlow<UiText?>(null)
    val acSyncNotice: StateFlow<UiText?> = _acSyncNotice.asStateFlow()

    fun clearAcSyncNotice() {
        _acSyncNotice.value = null
    }

    private fun refreshResolvedAcState() {
        val resolved = computeResolvedAcState()
        _resolvedAcState.value = resolved
        _acState.value = resolved.settings
        _isAcStatePendingConfirmation.value = resolved.pendingConfirmation
        _hasPendingAcSave.value = resolved.pendingSave
    }

    fun setProfileForTesting(profile: RemoteProfile) {
        manualInstanceVersion.value += 1L
        _manualProfile.value = profile
        activeExecutor.dropInMemoryPendingSaves(setOf(remoteId))
        operationScope.launch { activeExecutor.invalidateRemotes(setOf(remoteId)) }
        refreshResolvedAcState()
    }

    private val sendMutex = Mutex()
    private val _availableAcActions = MutableStateFlow<Set<AcAction>>(emptySet())
    val availableAcActions = _availableAcActions.asStateFlow()
    private val _protocolDeclaredAcActions = MutableStateFlow<Set<AcAction>>(emptySet())
    val protocolDeclaredAcActions: StateFlow<Set<AcAction>> = _protocolDeclaredAcActions.asStateFlow()
    private val _supportedAcModes = MutableStateFlow<List<AcMode>>(AcMode.entries.toList())
    val supportedAcModes: StateFlow<List<AcMode>> = _supportedAcModes.asStateFlow()
    private val _acUnavailableReasons = MutableStateFlow<Map<AcAction, AcUnavailableReason>>(emptyMap())
    val acUnavailableReasons = _acUnavailableReasons.asStateFlow()
    private val acReloadTrigger = MutableStateFlow(0)
    private var lastAttemptedButton: RemoteButton? = null

    fun reloadAcCapabilities() {
        acReloadTrigger.value += 1
        viewModelScope.launch {
            try {
                repository?.loadAllRemotes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setOperationError(
                    e.toAppError(R.string.msg_storage_unavailable, ErrorAction.Reload)
                        .wrapped(R.string.msg_ac_functions_load_failed, ErrorAction.Reload)
                )
            }
        }
    }

    fun learnButtonById(buttonId: String) {
        val target = remoteProfile.value?.buttons?.firstOrNull { it.id == buttonId }
            ?: lastAttemptedButton?.takeIf { it.id == buttonId }
            ?: return
        startLearningButton(target)
    }

    fun retrySaveAcSettings() {
        retryPendingAcSettingsSave(expectedSequence = null)
    }

    internal fun retryPendingAcSettingsSave(expectedSequence: Long?) {
        if (!operationLifetime.isActive) return
        operationScope.launch {
            try {
                val pendingSnapshot = activeExecutor.pendingAcSaves.value[remoteId]?.settings
                    ?: activeExecutor.journal.records.value[remoteId]?.pendingAcSettings
                val saved = activeExecutor.retryPendingAcSave(remoteId, expectedSequence)
                if (saved && repository == null && pendingSnapshot != null) {
                    val sentAt = pendingSnapshot.lastRealSentAtEpochMs.takeIf { it > 0L }
                        ?: _manualProfile.value?.lastSentAt
                        ?: 0L
                    _manualProfile.value = _manualProfile.value?.copy(
                        acSettings = pendingSnapshot,
                        lastSentAt = sentAt
                    )
                }
                refreshResolvedAcState()
                if (!_hasPendingAcSave.value) {
                    clearOperationAppError(lastPersistenceError)
                    lastPersistenceError = null
                    _acSyncNotice.value = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val appError = e.toAppError(R.string.msg_storage_unavailable, ErrorAction.Retry)
                    .wrapped(R.string.msg_sent_settings_save_failed, ErrorAction.Retry)
                lastPersistenceError = appError
                setOperationError(appError)
            }
        }
    }

    init {
        viewModelScope.launch {
            runCatching { activeExecutor.journal.load() }
            refreshResolvedAcState()
        }
        viewModelScope.launch {
            transmitterManager?.lastTransmitLog?.collect { log ->
                val active = synchronized(sendGateLock) { screenActive }
                if (active && log?.ownerId == feedbackOwner) _feedback.value = log
            }
        }
        viewModelScope.launch {
            transmitterType.collect {
                clearFeedback()
                refreshResolvedAcState()
            }
        }
        val versionFlow: StateFlow<Map<String, Long>> = repository?.instanceVersions
            ?: MutableStateFlow(emptyMap<String, Long>()).asStateFlow()
        viewModelScope.launch {
            combine(
                remoteProfile,
                isDemonstrating,
                activeExecutor.pendingAcSaves,
                activeExecutor.journal.records,
                versionFlow
            ) { _, _, _, _, _ ->
                computeResolvedAcState()
            }.collect { resolved ->
                _resolvedAcState.value = resolved
                _acState.value = resolved.settings
                _isAcStatePendingConfirmation.value = resolved.pendingConfirmation
                _hasPendingAcSave.value = resolved.pendingSave
                if (!resolved.pendingSave && lastPersistenceError != null) {
                    clearOperationAppError(lastPersistenceError)
                    lastPersistenceError = null
                }
            }
        }
        viewModelScope.launch {
            combine(remoteProfile, acState, isHardwareReady, acReloadTrigger) { profile, state, ready, reload ->
                Triple(profile?.takeUnless { it.useStaticAcButtons }?.acProtocolId, state, ready) to reload
            }.distinctUntilChanged().collect { (triple, _) ->
                val (protocol, state, ready) = triple
                if (protocol != null && acSignalEncoder != null) {
                    try {
                        val declared = acSignalEncoder.availableActions(protocol)
                        val modes = runCatching { acSignalEncoder.supportedModes(protocol) }
                            .getOrDefault(AcMode.entries.toList())
                            .ifEmpty { AcMode.entries.toList() }
                        val reasons = AcAction.entries.mapNotNull { action ->
                            val reason = acSignalEncoder.unavailableReason(protocol, state, action)
                                ?: if (!ready && transmitterManager != null) AcUnavailableReason.HARDWARE_UNAVAILABLE else null
                            reason?.let { action to it }
                        }.toMap()
                        _protocolDeclaredAcActions.value = declared
                        _supportedAcModes.value = modes
                        _acUnavailableReasons.value = reasons
                        _availableAcActions.value = AcAction.entries.filter { it !in reasons }.toSet()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _protocolDeclaredAcActions.value = emptySet()
                        _supportedAcModes.value = AcMode.entries.toList()
                        _availableAcActions.value = emptySet()
                        _acUnavailableReasons.value = AcAction.entries.associateWith {
                            AcUnavailableReason.CAPABILITY_UNAVAILABLE
                        }
                        setOperationError(
                            e.toAppError(R.string.control_unknown_error, ErrorAction.Reload)
                                .wrapped(R.string.msg_ac_functions_load_failed, ErrorAction.Reload)
                        )
                    }
                } else {
                    _protocolDeclaredAcActions.value = emptySet()
                    _supportedAcModes.value = AcMode.entries.toList()
                    _availableAcActions.value = emptySet()
                    _acUnavailableReasons.value = AcAction.entries.associateWith {
                        AcUnavailableReason.CAPABILITY_UNAVAILABLE
                    }
                }
            }
        }
    }

    fun repeatButton(button: RemoteButton) {
        if (!_isTransmitting.value && !_isLearningMode.value) sendButton(button)
    }

    fun sendButton(button: RemoteButton) {
        lastAttemptedButton = button
        if (_isLearningMode.value) {
            startLearningButton(button)
            return
        }
        val acAction = button.acAction
        if (acAction != null && !button.isLearned && remoteProfile.value?.useStaticAcButtons == false) {
            performAcAction(acAction)
            return
        }
        if (!button.hasSignal) {
            setOperationError(
                AppError.Resource(
                    UiText.Resource(R.string.msg_button_learn_first),
                    ErrorAction.Learn(button.id)
                )
            )
            return
        }
        launchSend { beginTransmission ->
            sendMutex.withLock {
                _lastSentButton.value = button
                _isTransmitting.value = true
                if (repository == null) {
                    val existing = _manualProfile.value?.buttons?.firstOrNull { it.id == button.id }
                    if (existing == null || existing != button) {
                        adHocButtonForStandaloneSend = button
                    }
                }
                try {
                    val result = activeExecutor.executeButton(
                        remoteId = remoteId,
                        buttonId = button.id,
                        owner = feedbackOwner,
                        beforeTransmission = { beginTransmission() }
                    )
                    handleCommandResult(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setOperationError(
                        e.toAppError(R.string.control_unknown_error).wrapped(R.string.msg_send_failed)
                    )
                } finally {
                    adHocButtonForStandaloneSend = null
                    _isTransmitting.value = false
                }
            }
        }
    }

    private fun executeAc(
        command: AcStateCommand,
        reportSyncNotice: Boolean = false,
        onDelivered: (() -> Unit)? = null
    ) {
        if (_isLearningMode.value) {
            setOperationError(AppError.Resource(UiText.Resource(R.string.msg_tap_button_to_learn)))
            return
        }
        if (reportSyncNotice) {
            _acSyncNotice.value = null
        }
        launchSend { beginTransmission ->
            sendMutex.withLock {
                _isTransmitting.value = true
                try {
                    val result = activeExecutor.executeAcCommand(
                        remoteId = remoteId,
                        command = command,
                        owner = feedbackOwner,
                        beforeTransmission = { beginTransmission() }
                    )
                    handleCommandResult(result)
                    if (result != null) {
                        val persistenceErr = result.persistenceError
                        if (persistenceErr != null) {
                            if (reportSyncNotice) _acSyncNotice.value = persistenceErr.message
                        } else {
                            if (reportSyncNotice) _acSyncNotice.value = null
                            onDelivered?.invoke()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val appError = e.toAppError(R.string.control_unknown_error).wrapped(R.string.msg_send_incomplete)
                    setOperationError(appError)
                    if (reportSyncNotice) {
                        _acSyncNotice.value = appError.message
                    }
                } finally {
                    _isTransmitting.value = false
                }
            }
        }
    }

    private fun handleCommandResult(result: org.qinyan.rimoat.data.RemoteCommandResult?) {
        val committedSettings = result?.settings
        if (result != null && !result.simulated && result.persistenceError == null &&
            committedSettings != null && repository == null
        ) {
            val sentAt = committedSettings.lastRealSentAtEpochMs.takeIf { it > 0L }
                ?: _manualProfile.value?.lastSentAt
                ?: 0L
            _manualProfile.value = _manualProfile.value?.copy(
                acSettings = committedSettings,
                lastSentAt = sentAt
            )
        }
        refreshResolvedAcState()
        val persistenceError = result?.persistenceError
        if (persistenceError != null) {
            lastPersistenceError = persistenceError
            setOperationError(persistenceError)
        } else {
            if (lastPersistenceError != null && !_hasPendingAcSave.value) {
                clearOperationAppError(lastPersistenceError)
                lastPersistenceError = null
            }
            result?.warning?.let { setOperationError(AppError.Resource(it)) }
        }
    }

    /**
     * Locally calibrates stored AC settings to match the physical appliance without transmitting IR
     * and without fabricating a real-send timestamp.
     */
    fun calibrateAcSettingsLocally(target: AcSettings, onSaved: () -> Unit = {}) {
        if (_isCalibratingAc.value || !operationLifetime.isActive) return
        _acSyncNotice.value = null
        _isCalibratingAc.value = true
        operationScope.launch {
            sendMutex.withLock {
                try {
                    val calibrated = withContext(NonCancellable) {
                        activeExecutor.calibrateAcLocally(remoteId, target)
                    }
                    if (repository == null) {
                        _manualProfile.value = _manualProfile.value?.copy(acSettings = calibrated)
                    }
                    refreshResolvedAcState()
                    if (!_hasPendingAcSave.value && lastPersistenceError != null) {
                        clearOperationAppError(lastPersistenceError)
                        lastPersistenceError = null
                    }
                    _acSyncNotice.value = null
                    onSaved()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val appError = e.toAppError(R.string.msg_storage_unavailable)
                        .wrapped(R.string.ac_source_calibration_save_failed)
                    _acSyncNotice.value = appError.message
                    setOperationError(appError)
                } finally {
                    _isCalibratingAc.value = false
                }
            }
        }
    }

    /** Actively submits one formal command carrying the target AC setting. */
    fun sendAcTargetSettings(target: AcSettings, onSent: () -> Unit = {}) {
        executeAc(
            command = AcStateCommand.ApplyTarget(target),
            reportSyncNotice = true,
            onDelivered = onSent
        )
    }

    /** Explicitly transmits a discrete POWER_ON or POWER_OFF command when supported by protocol. */
    fun sendExplicitAcPower(powerOn: Boolean, onSent: () -> Unit = {}) {
        executeAc(
            command = AcStateCommand.PerformAction(if (powerOn) AcAction.POWER_ON else AcAction.POWER_OFF),
            reportSyncNotice = true,
            onDelivered = onSent
        )
    }

    fun resendAcSettings() = executeAc(AcStateCommand.Resend)

    fun applyAcPreset(settings: AcSettings) = executeAc(AcStateCommand.ApplyPreset(settings))

    fun toggleAcPower() = executeAc(AcStateCommand.TogglePower)

    fun increaseTemp() = executeAc(AcStateCommand.StepTemperature(AcAction.TEMP_UP))

    fun decreaseTemp() = executeAc(AcStateCommand.StepTemperature(AcAction.TEMP_DOWN))

    fun protocolAcTempUnavailableReason(action: AcAction): AcUnavailableReason? {
        if (action !in _availableAcActions.value) {
            return _acUnavailableReasons.value[action]
                ?: AcUnavailableReason.CAPABILITY_UNAVAILABLE
        }
        acState.value.temperatureBoundaryReason(action)?.let { return it }
        if (!isHardwareReady.value && transmitterManager != null) {
            return AcUnavailableReason.HARDWARE_UNAVAILABLE
        }
        return null
    }

    fun cycleAcMode() = executeAc(AcStateCommand.PerformAction(AcAction.MODE))

    fun cycleAcFanSpeed() = executeAc(AcStateCommand.PerformAction(AcAction.FAN))

    fun toggleAcSwing() = executeAc(AcStateCommand.PerformAction(AcAction.SWING))

    suspend fun availableAcChoices(action: AcAction): List<AcStateChoice> {
        try {
            val profile = remoteProfile.value ?: return emptyList()
            if (profile.useStaticAcButtons || _isLearningMode.value) return emptyList()
            val protocol = profile.acProtocolId ?: return emptyList()
            val encoder = acSignalEncoder ?: return emptyList()
            val modes = if (action == AcAction.MODE) encoder.supportedModes(protocol) else emptyList()
            val state = acState.value
            return AcStateChoice.forAction(action).filter { choice ->
                val target = choice.applyTo(state)
                (action != AcAction.MODE || target.mode in modes) && encoder.supportsAction(protocol, target, action)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setOperationError(
                e.toAppError(R.string.control_unknown_error, ErrorAction.Reload)
                    .wrapped(R.string.msg_states_load_failed, ErrorAction.Reload)
            )
            return emptyList()
        }
    }

    fun selectAcState(choice: AcStateChoice) = executeAc(AcStateCommand.SelectChoice(choice))

    fun performAcAction(action: AcAction, timerMinutes: Int = 0) =
        executeAc(AcStateCommand.PerformAction(action, timerMinutes))

    fun toggleForceMock() {
        val current = transmitterManager?.forceMockMode?.value ?: return
        transmitterManager.setForceMockMode(!current)
    }

    fun testReverifyButton(button: RemoteButton) {
        if (_isLearningMode.value) return
        val currentPhase = _reverifyState.value.phase
        if (currentPhase == MatchReverifyPhase.SENDING || currentPhase == MatchReverifyPhase.SAVING) return
        val profile = currentAuthoritativeProfile()
        val canSend = button.hasSignal || (profile != null && profile.isDynamicAcButton(button))
        if (!canSend) {
            _reverifyState.value = MatchReverifyUiState(
                buttonId = button.id,
                phase = MatchReverifyPhase.SEND_FAILED,
                notice = UiText.Resource(R.string.match_reverify_no_signal)
            )
            return
        }
        _reverifyState.value = MatchReverifyUiState(
            buttonId = button.id,
            phase = MatchReverifyPhase.SENDING
        )
        launchSend { beginTransmission ->
            sendMutex.withLock {
                _lastSentButton.value = button
                _isTransmitting.value = true
                if (repository == null) {
                    val existing = _manualProfile.value?.buttons?.firstOrNull { it.id == button.id }
                    if (existing == null || existing != button) {
                        adHocButtonForStandaloneSend = button
                    }
                }
                try {
                    val result = activeExecutor.executeButton(
                        remoteId = remoteId,
                        buttonId = button.id,
                        owner = feedbackOwner,
                        beforeTransmission = { beginTransmission() }
                    )
                    handleCommandResult(result)
                    if (_reverifyState.value.buttonId == button.id) {
                        _reverifyState.value = when {
                            result == null -> MatchReverifyUiState(
                                buttonId = button.id,
                                phase = MatchReverifyPhase.SEND_FAILED,
                                notice = UiText.Resource(R.string.match_reverify_failed)
                            )
                            result.simulated -> MatchReverifyUiState(
                                buttonId = button.id,
                                phase = MatchReverifyPhase.DEMO_BLOCKED,
                                notice = UiText.Resource(R.string.match_reverify_demo_blocked)
                            )
                            else -> MatchReverifyUiState(
                                buttonId = button.id,
                                phase = MatchReverifyPhase.AWAITING_CONFIRMATION
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    if (_reverifyState.value.buttonId == button.id &&
                        _reverifyState.value.phase == MatchReverifyPhase.SENDING
                    ) {
                        _reverifyState.value = MatchReverifyUiState()
                    }
                    throw e
                } catch (e: Exception) {
                    if (_reverifyState.value.buttonId == button.id) {
                        _reverifyState.value = MatchReverifyUiState(
                            buttonId = button.id,
                            phase = MatchReverifyPhase.SEND_FAILED,
                            notice = e.toAppError(R.string.match_reverify_failed).message
                        )
                    }
                } finally {
                    adHocButtonForStandaloneSend = null
                    _isTransmitting.value = false
                }
            }
        }
    }

    fun confirmReverifyButton(
        buttonId: String,
        responded: Boolean,
        onConfirmed: () -> Unit = {}
    ) {
        val current = _reverifyState.value
        if (current.buttonId != buttonId ||
            current.phase != MatchReverifyPhase.AWAITING_CONFIRMATION ||
            !operationLifetime.isActive
        ) {
            return
        }
        _reverifyState.value = current.copy(phase = MatchReverifyPhase.SAVING, notice = null)
        val outcome = if (responded) MatchConclusionOutcome.VALID else MatchConclusionOutcome.INVALID
        operationScope.launch {
            try {
                withContext(NonCancellable) {
                    repository?.updateButtonMatchConclusion(
                        remoteId = remoteId,
                        buttonId = buttonId,
                        outcome = outcome,
                        provenance = MatchConclusionProvenance.USER_CONFIRMED
                    )
                }
                if (repository == null) {
                    _manualProfile.value = _manualProfile.value?.withUpdatedButtonConclusion(
                        buttonId = buttonId,
                        outcome = outcome,
                        provenance = MatchConclusionProvenance.USER_CONFIRMED
                    )
                }
                _reverifyState.value = MatchReverifyUiState()
                onConfirmed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_reverifyState.value.buttonId == buttonId) {
                    _reverifyState.value = MatchReverifyUiState(
                        buttonId = buttonId,
                        phase = MatchReverifyPhase.AWAITING_CONFIRMATION,
                        notice = e.toAppError(R.string.msg_remote_save_failed).message
                    )
                }
            }
        }
    }

    /** Opens the static single-button repair flow. Stateful AC actions stay on their dedicated AC flow. */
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
                    optionId = REPAIR_ORIGINAL_OPTION_ID,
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
        repairLookupJob = viewModelScope.launch {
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
                        optionId = "$REPAIR_CATALOG_OPTION_PREFIX$index",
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
                        (current.selectedOptionId == REPAIR_ORIGINAL_OPTION_ID &&
                            profile.resolveMatchConclusion(button).isInvalid))
                val nextSelectedId = when {
                    shouldFocusFirstCandidate -> catalogOptions.first().optionId
                    current.selectedOptionId != null &&
                        (current.selectedOptionId == REPAIR_ORIGINAL_OPTION_ID ||
                            current.selectedOptionId == REPAIR_LEARNED_OPTION_ID ||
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
        repairBrandSearchJob = viewModelScope.launch {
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
        repairBrandSearchJob = viewModelScope.launch {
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
                _isTransmitting.value = true
                try {
                    val receipt = activeExecutor.transmitEphemeralSignals(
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
                    _isTransmitting.value = false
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
        if (!current.canConfirmSave || !operationLifetime.isActive) return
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
                        val latest = _manualProfile.value
                            ?: throw ButtonRepairConflictException(
                                kind = ButtonRepairConflictKind.REMOTE_DELETED,
                                uiText = UiText.Resource(R.string.button_repair_conflict_remote_deleted)
                            )
                        _manualProfile.value = latest.withRepairedStaticButton(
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
            optionId = REPAIR_LEARNED_OPTION_ID,
            sourceKind = ButtonRepairSourceKind.LEARNED_CAPTURE,
            signalPayload = payload
        )
        _repairState.value = current.copy(
            isLearningCaptureOpen = false,
            learnedOption = learnedOption,
            selectedOptionId = REPAIR_LEARNED_OPTION_ID,
            trialPhase = ButtonRepairTrialPhase.IDLE,
            confirmedRealTrialOptionId = null,
            notice = UiText.Resource(R.string.button_repair_learned_ready_to_test),
            conflictKind = null
        )
    }

    fun refreshIrReceiver() {
        val manager = learnerManager ?: return
        viewModelScope.launch(Dispatchers.IO) {
            manager.scanUsbDevices()
        }
    }

    fun exitLearnerDemoMode() {
        val manager = learnerManager ?: return
        manager.setForceMockMode(false)
        viewModelScope.launch(Dispatchers.IO) {
            manager.scanUsbDevices()
        }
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

    companion object {
        const val REPAIR_ORIGINAL_OPTION_ID = "original"
        const val REPAIR_CATALOG_OPTION_PREFIX = "catalog_"
        const val REPAIR_LEARNED_OPTION_ID = "learned"
        const val MAX_REMOTE_BUTTONS = 256
        const val MAX_BUTTON_LABEL_LENGTH = 100
    }
}
