package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedAcControlState
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.resolveAcControlState
import org.qinyan.rimoat.data.withUpdatedButtonConclusion
import org.qinyan.rimoat.data.withoutVerifiedButtons
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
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

class RemoteControlViewModel(
    val remoteId: String,
    val repository: RemoteRepository? = null,
    val transmitterManager: IrTransmitterManager? = null,
    val learnerManager: IrLearnerManager? = null,
    initialProfile: RemoteProfile? = null,
    private val onTransmitSignal: ((IrSignal) -> Unit)? = null,
    private val acSignalEncoder: AcSignalEncoder? = null,
    private val commandExecutor: RemoteCommandExecutor? = null,
    val timerNowMillis: (() -> Long)? = null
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
                        _manualProfile.value
                            ?: adHocButtonForStandaloneSend?.let { btn ->
                                RemoteProfile(id, id, buttons = listOf(btn))
                            }
                    } else null
                },
                commitSettings = { id, settings ->
                    if (id == remoteId) {
                        _manualProfile.value = _manualProfile.value?.copy(acSettings = settings)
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
                    _manualProfile.value = current.copy(acSettings = settings)
                },
                nowMillis = timerNowMillis ?: System::currentTimeMillis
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

    private val _acState = MutableStateFlow(computeResolvedAcState().settings)
    val acState: StateFlow<AcControlState> = _acState.asStateFlow()

    private val _isAcStatePendingConfirmation = MutableStateFlow(computeResolvedAcState().pendingConfirmation)
    val isAcStatePendingConfirmation: StateFlow<Boolean> = _isAcStatePendingConfirmation.asStateFlow()

    private val _hasPendingAcSave = MutableStateFlow(computeResolvedAcState().pendingSave)
    val hasPendingAcSave: StateFlow<Boolean> = _hasPendingAcSave.asStateFlow()

    private fun refreshResolvedAcState() {
        val resolved = computeResolvedAcState()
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
                    _manualProfile.value = _manualProfile.value?.copy(acSettings = pendingSnapshot)
                }
                refreshResolvedAcState()
                if (!_hasPendingAcSave.value) {
                    clearOperationAppError(lastPersistenceError)
                    lastPersistenceError = null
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
                        val reasons = AcAction.entries.mapNotNull { action ->
                            val reason = acSignalEncoder.unavailableReason(protocol, state, action)
                                ?: if (!ready && transmitterManager != null) AcUnavailableReason.HARDWARE_UNAVAILABLE else null
                            reason?.let { action to it }
                        }.toMap()
                        _acUnavailableReasons.value = reasons
                        _availableAcActions.value = AcAction.entries.filter { it !in reasons }.toSet()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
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
                if (repository == null && _manualProfile.value == null) {
                    adHocButtonForStandaloneSend = button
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

    private fun executeAc(command: AcStateCommand) {
        if (_isLearningMode.value) {
            setOperationError(AppError.Resource(UiText.Resource(R.string.msg_tap_button_to_learn)))
            return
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
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setOperationError(
                        e.toAppError(R.string.control_unknown_error).wrapped(R.string.msg_send_incomplete)
                    )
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
            _manualProfile.value = _manualProfile.value?.copy(acSettings = committedSettings)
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
                if (repository == null && _manualProfile.value == null) {
                    adHocButtonForStandaloneSend = button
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
}
