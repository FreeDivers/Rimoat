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
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandResult
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.resolveAcControlState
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
                    _manualProfile.value = current.copy(acSettings = settings)
                }
            )
        }

    private val feedbackOwner = UUID.randomUUID().toString()
    private val _feedback = MutableStateFlow<TransmitLog?>(null)
    val lastTransmitLog = _feedback.asStateFlow()

    private val _operationAppError = MutableStateFlow<AppError?>(null)
    val operationAppError: StateFlow<AppError?> = _operationAppError.asStateFlow()
    private val _operationError = MutableStateFlow<UiText?>(null)
    val operationError: StateFlow<UiText?> = _operationError.asStateFlow()
    private var lastPersistenceError: AppError? = null

    private val _isTransmitting = MutableStateFlow(false)
    val isTransmitting: StateFlow<Boolean> = _isTransmitting.asStateFlow()

    private val _lastSentButton = MutableStateFlow<RemoteButton?>(null)
    val lastSentButton: StateFlow<RemoteButton?> = _lastSentButton.asStateFlow()

    private val sendMutex = Mutex()
    private val sendGateLock = Any()
    private var screenActive = true
    private val pendingSends = mutableSetOf<Job>()
    private val acceptedSends = mutableSetOf<Job>()

    private val editAndLearningController = RemotePanelEditAndLearningController(
        remoteId = remoteId,
        repository = repository,
        learnerManager = learnerManager,
        operationScope = operationScope,
        isOperationLifetimeActive = { operationLifetime.isActive },
        currentAuthoritativeProfile = ::currentAuthoritativeProfile,
        manualProfile = _manualProfile,
        clearOperationError = { clearOperationError() },
        sendMutex = sendMutex,
        isTransmitting = _isTransmitting,
        lastSentButton = _lastSentButton,
        setAdHocButtonForStandaloneSend = { adHocButtonForStandaloneSend = it },
        activeExecutor = { activeExecutor },
        feedbackOwner = feedbackOwner,
        handleCommandResult = ::handleCommandResult,
        launchSend = ::launchSend
    )

    private val repairController = ButtonRepairSessionController(
        remoteId = remoteId,
        repository = repository,
        irCatalog = irCatalog,
        learnerManager = learnerManager,
        uiScope = viewModelScope,
        operationScope = operationScope,
        isOperationLifetimeActive = { operationLifetime.isActive },
        currentAuthoritativeProfile = ::currentAuthoritativeProfile,
        manualProfile = _manualProfile,
        learnerType = learnerType,
        isLearnerAvailable = isLearnerAvailable,
        isLearnerForceMock = isLearnerForceMock,
        sendMutex = sendMutex,
        isTransmitting = _isTransmitting,
        activeExecutor = { activeExecutor },
        feedbackOwner = feedbackOwner,
        clearReverifyState = editAndLearningController::clearReverifyState,
        launchSend = ::launchSend
    )

    val isLearningMode: StateFlow<Boolean> get() = editAndLearningController.isLearningMode
    val learningDialogButton: StateFlow<RemoteButton?> get() = editAndLearningController.learningDialogButton
    val capturedLearningSignal: StateFlow<Pair<String, IrSignal.Raw>?> get() = editAndLearningController.capturedLearningSignal
    val reverifyState: StateFlow<MatchReverifyUiState> get() = editAndLearningController.reverifyState
    val panelSaveError: StateFlow<UiText?> get() = editAndLearningController.panelSaveError
    val panelSaveAppError: StateFlow<AppError?> get() = editAndLearningController.panelSaveAppError
    val learningError: StateFlow<UiText?> get() = editAndLearningController.learningError
    val learningAppError: StateFlow<AppError?> get() = editAndLearningController.learningAppError
    val isSavingButton: StateFlow<Boolean> get() = editAndLearningController.isSavingButton
    val repairState: StateFlow<ButtonRepairUiState> get() = repairController.repairState

    fun clearReverifyState() = editAndLearningController.clearReverifyState()
    fun toggleLearningMode() = editAndLearningController.toggleLearningMode()
    fun setLearningMode(enabled: Boolean) = editAndLearningController.setLearningMode(enabled)
    fun clearPanelSaveError() = editAndLearningController.clearPanelSaveError()
    fun retrySavePanelLayout() = editAndLearningController.retrySavePanelLayout()
    fun savePanelLayout(layout: RemotePanelLayout) = editAndLearningController.savePanelLayout(layout)

    fun addCustomButton(
        label: String,
        semanticKey: ButtonKey? = null,
        iconName: String? = null,
        onAdded: (RemoteButton) -> Unit = {}
    ) = editAndLearningController.addCustomButton(label, semanticKey, iconName, onAdded)

    fun renameButton(
        buttonId: String,
        newLabel: String,
        onRenamed: () -> Unit = {}
    ) = editAndLearningController.renameButton(buttonId, newLabel, onRenamed)

    fun deleteButton(
        buttonId: String,
        onDeleted: () -> Unit = {}
    ) = editAndLearningController.deleteButton(buttonId, onDeleted)

    fun startLearningButton(button: RemoteButton) = editAndLearningController.startLearningButton(button)
    fun updateLearningCapture(buttonId: String, signal: IrSignal.Raw?) =
        editAndLearningController.updateLearningCapture(buttonId, signal)
    fun dismissLearningDialog() = editAndLearningController.dismissLearningDialog()
    fun retrySaveLearnedButton() = editAndLearningController.retrySaveLearnedButton()
    fun saveLearnedButton(button: RemoteButton, signal: IrSignal.Raw, onSaved: () -> Unit = {}) =
        editAndLearningController.saveLearnedButton(button, signal, onSaved)

    fun testReverifyButton(button: RemoteButton) = editAndLearningController.testReverifyButton(button)
    fun confirmReverifyButton(
        buttonId: String,
        responded: Boolean,
        onConfirmed: () -> Unit = {}
    ) = editAndLearningController.confirmReverifyButton(buttonId, responded, onConfirmed)

    fun openButtonRepair(buttonId: String): Boolean = repairController.openButtonRepair(buttonId)
    fun retryLoadRepairCandidates() = repairController.retryLoadRepairCandidates()
    fun openRepairBrandPicker() = repairController.openRepairBrandPicker()
    fun closeRepairBrandPicker() = repairController.closeRepairBrandPicker()
    fun selectRepairLookupCategory(category: IrCategory) = repairController.selectRepairLookupCategory(category)
    fun updateRepairBrandQuery(query: String) = repairController.updateRepairBrandQuery(query)
    fun selectRepairTemporaryFunctionKey(key: ButtonKey?) = repairController.selectRepairTemporaryFunctionKey(key)
    fun applyTemporaryRepairBrand(brand: IrBrand) = repairController.applyTemporaryRepairBrand(brand)
    fun clearTemporaryRepairBrand() = repairController.clearTemporaryRepairBrand()
    fun reloadButtonRepair() = repairController.reloadButtonRepair()
    fun selectRepairOption(optionId: String) = repairController.selectRepairOption(optionId)
    fun sendRepairTrial(optionId: String? = null) = repairController.sendRepairTrial(optionId)
    fun markRepairTrialDidNotWork() = repairController.markRepairTrialDidNotWork()
    fun confirmAndSaveRepair(onSaved: () -> Unit = {}) = repairController.confirmAndSaveRepair(onSaved)
    fun openRepairLearningCapture() = repairController.openRepairLearningCapture()
    fun closeRepairLearningCapture() = repairController.closeRepairLearningCapture()
    fun acceptRepairLearnedSignal(signal: IrSignal.Raw) = repairController.acceptRepairLearnedSignal(signal)
    fun cancelButtonRepair() = repairController.cancelButtonRepair()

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

    fun dismissFeedback(log: TransmitLog) {
        _feedback.compareAndSet(log, null)
    }

    fun clearFeedback() {
        _feedback.value = null
    }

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
        repairController.onScreenStopped()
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
        if (!_isTransmitting.value && !isLearningMode.value) sendButton(button)
    }

    fun sendButton(button: RemoteButton) {
        lastAttemptedButton = button
        if (isLearningMode.value) {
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
        if (isLearningMode.value) {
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

    private fun handleCommandResult(result: RemoteCommandResult?) {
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

    fun sendAcTargetSettings(target: AcSettings, onSent: () -> Unit = {}) {
        executeAc(
            command = AcStateCommand.ApplyTarget(target),
            reportSyncNotice = true,
            onDelivered = onSent
        )
    }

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
            if (profile.useStaticAcButtons || isLearningMode.value) return emptyList()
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

    companion object {
        const val REPAIR_ORIGINAL_OPTION_ID = "original"
        const val REPAIR_CATALOG_OPTION_PREFIX = "catalog_"
        const val REPAIR_LEARNED_OPTION_ID = "learned"
        const val MAX_REMOTE_BUTTONS = 256
        const val MAX_BUTTON_LABEL_LENGTH = 100
    }
}
