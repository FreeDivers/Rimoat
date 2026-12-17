package org.qinyan.rimoat.ui.viewmodel

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AcStateChoice
import org.qinyan.rimoat.data.AcStateCommand
import org.qinyan.rimoat.data.AcUnavailableReason
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ComboRemoteBindings
import org.qinyan.rimoat.data.FavoriteChannelMacro
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandResult
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.ResolvedComboTargets
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.resolveAcControlState
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerHardwareState
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.serial.SerialIrSettings
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import org.qinyan.rimoat.ui.screens.ComboDispatchTarget
import org.qinyan.rimoat.ui.screens.ControlReceiveCapability
import org.qinyan.rimoat.ui.screens.buildComboEffectiveProfile
import org.qinyan.rimoat.ui.screens.resolveComboButtonDispatch
import org.qinyan.rimoat.ui.screens.resolveComboDigitButtons
import org.qinyan.rimoat.ui.screens.resolveControlReceiveCapability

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
    @Suppress("UNUSED_PARAMETER")
    irCatalog: IrCatalog? = null
) : ViewModel() {

    private val operationLifetime = SupervisorJob()
    private val operationScope = CoroutineScope(viewModelScope.coroutineContext + operationLifetime)

    private val _manualProfile = MutableStateFlow<RemoteProfile?>(initialProfile)
    private val _manualLinkedRemotes = MutableStateFlow<List<RemoteProfile>>(emptyList())
    private val manualInstanceVersion = MutableStateFlow(1L)
    @Volatile private var adHocButtonForStandaloneSend: RemoteButton? = null

    @VisibleForTesting
    var macroStepDelayForTesting: (suspend (Long) -> Unit)? = null

    val isRepositoryLoaded: StateFlow<Boolean> = repository?.isLoaded
        ?: MutableStateFlow(true).asStateFlow()

    val allRemotes: StateFlow<List<RemoteProfile>> = repository?.remotes
        ?: _manualLinkedRemotes.asStateFlow()

    val remoteProfile: StateFlow<RemoteProfile?> = if (repository != null) {
        repository.getRemoteFlow(remoteId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, initialProfile)
    } else {
        _manualProfile.asStateFlow()
    }

    val resolvedComboTargets: StateFlow<ResolvedComboTargets> = combine(remoteProfile, allRemotes) { primary, remotes ->
        if (primary == null) {
            ResolvedComboTargets()
        } else {
            primary.comboBindings.resolveActiveTargets(
                primaryRemoteId = primary.id,
                availableRemotes = remotes.associateBy { it.id }
            )
        }
    }.distinctUntilChanged().stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        initialProfile?.comboBindings?.resolveActiveTargets(
            primaryRemoteId = initialProfile.id,
            availableRemotes = (repository?.remotes?.value ?: emptyList()).associateBy { it.id }
        ) ?: ResolvedComboTargets()
    )

    val effectiveControlProfile: StateFlow<RemoteProfile?> = combine(remoteProfile, resolvedComboTargets) { primary, targets ->
        primary?.let { buildComboEffectiveProfile(it, targets) }
    }.distinctUntilChanged().stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        initialProfile?.let { buildComboEffectiveProfile(it, resolvedComboTargets.value) }
    )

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

    private fun computeReceiveCapability(): ControlReceiveCapability {
        val learner = learnerManager
        val transmitter = transmitterManager
        return resolveControlReceiveCapability(
            hasLearnerManager = learner != null,
            hasTransmitterManager = transmitter != null,
            learnerCheckComplete = learner?.isInitialCheckComplete?.value
                ?: transmitter?.isInitialCheckComplete?.value
                ?: true,
            learnerType = learner?.learnerType?.value ?: LearnerType.NONE,
            isLearnerAvailable = learner?.isAvailable?.value ?: false,
            learnerForceMock = learner?.forceMockMode?.value ?: false,
            learnerHardwareState = learner?.hardwareState?.value ?: LearnerHardwareState.Unavailable,
            availableTransmitterTypes = transmitter?.availableTransmitters?.value
                ?.mapTo(mutableSetOf()) { it.type }
                .orEmpty(),
            usbDevices = transmitter?.usbDevices?.value.orEmpty(),
            serialSettings = transmitter?.serialSettings?.value ?: SerialIrSettings(),
            serialSettingsLoaded = transmitter?.serialSettingsLoaded?.value ?: false
        )
    }

    val receiveCapability: StateFlow<ControlReceiveCapability> = run {
        val flows = buildList<Flow<*>> {
            learnerManager?.let {
                add(it.isInitialCheckComplete)
                add(it.learnerType)
                add(it.isAvailable)
                add(it.forceMockMode)
                add(it.hardwareState)
            }
            transmitterManager?.let {
                add(it.isInitialCheckComplete)
                add(it.availableTransmitters)
                add(it.usbDevices)
                add(it.serialSettings)
                add(it.serialSettingsLoaded)
            }
        }
        if (flows.isEmpty()) {
            MutableStateFlow<ControlReceiveCapability>(ControlReceiveCapability.Unmanaged).asStateFlow()
        } else {
            combine(flows) { computeReceiveCapability() }
                .distinctUntilChanged()
                .stateIn(viewModelScope, SharingStarted.Eagerly, computeReceiveCapability())
        }
    }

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
                    } else {
                        _manualLinkedRemotes.value.firstOrNull { it.id == id }
                    }
                },
                commitSettings = { id, settings ->
                    if (id == remoteId) {
                        val realSentAt = (timerNowMillis ?: System::currentTimeMillis)()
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
                    val realSentAt = (timerNowMillis ?: System::currentTimeMillis)()
                    _manualProfile.value = current.copy(acSettings = settings, lastSentAt = realSentAt)
                },
                nowMillis = timerNowMillis ?: System::currentTimeMillis
            )
        }

    private val feedbackOwner = UUID.randomUUID().toString()
    private val _feedback = MutableStateFlow<TransmitLog?>(null)
    val lastTransmitLog = _feedback.asStateFlow()

    private val _operationAppError = MutableStateFlow<AppError?>(null)
    val operationAppError: StateFlow<AppError?> = _operationAppError.asStateFlow()
    private val _operationError = MutableStateFlow<UiText?>(null)
    val operationError: StateFlow<UiText?> = _operationError.asStateFlow()

    private val _isTransmitting = MutableStateFlow(false)
    val isTransmitting: StateFlow<Boolean> = _isTransmitting.asStateFlow()

    private val _lastSentButton = MutableStateFlow<RemoteButton?>(null)
    val lastSentButton: StateFlow<RemoteButton?> = _lastSentButton.asStateFlow()

    private val _activeChannelMacro = MutableStateFlow<ActiveChannelMacroState?>(null)
    val activeChannelMacro: StateFlow<ActiveChannelMacroState?> = _activeChannelMacro.asStateFlow()

    private val sendMutex = Mutex()
    private val sendGateLock = Any()
    private val macroLock = Any()
    private var channelMacroJob: Job? = null
    private var channelMacroGeneration: Long = 0L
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

    val isLearningMode: StateFlow<Boolean> get() = editAndLearningController.isLearningMode
    val learningDialogButton: StateFlow<RemoteButton?> get() = editAndLearningController.learningDialogButton
    val capturedLearningSignal: StateFlow<Pair<String, IrSignal.Raw>?> get() = editAndLearningController.capturedLearningSignal
    val reverifyState: StateFlow<MatchReverifyUiState> get() = editAndLearningController.reverifyState
    val panelSaveError: StateFlow<UiText?> get() = editAndLearningController.panelSaveError
    val panelSaveAppError: StateFlow<AppError?> get() = editAndLearningController.panelSaveAppError
    val learningError: StateFlow<UiText?> get() = editAndLearningController.learningError
    val learningAppError: StateFlow<AppError?> get() = editAndLearningController.learningAppError
    val isSavingButton: StateFlow<Boolean> get() = editAndLearningController.isSavingButton

    fun clearReverifyState() = editAndLearningController.clearReverifyState()
    fun toggleLearningMode() {
        val next = !isLearningMode.value
        if (next) cancelChannelMacro()
        editAndLearningController.setLearningMode(next)
    }
    fun setLearningMode(enabled: Boolean) {
        if (enabled) cancelChannelMacro()
        editAndLearningController.setLearningMode(enabled)
    }
    fun clearPanelSaveError() = editAndLearningController.clearPanelSaveError()
    fun retrySavePanelLayout() = editAndLearningController.retrySavePanelLayout()
    fun savePanelLayout(layout: RemotePanelLayout) = editAndLearningController.savePanelLayout(layout)

    fun saveComboBindings(bindings: ComboRemoteBindings) {
        val cleaned = bindings.sanitizedFor(remoteId).takeIf { it.hasAnyBinding }
        editAndLearningController.updatePanelLayout { layout ->
            layout.copy(comboBindings = cleaned)
        }
    }

    fun saveFavoriteChannel(macro: FavoriteChannelMacro) {
        val cleaned = macro.sanitized()
        if (cleaned.name.isBlank() || !FavoriteChannelMacro.isValidDigits(cleaned.digits)) return
        val resolvedId = cleaned.id.ifBlank {
            "ch_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        }
        val finalMacro = cleaned.copy(id = resolvedId)
        editAndLearningController.updatePanelLayout { layout ->
            val existingIndex = layout.favoriteChannels.indexOfFirst { it.id == finalMacro.id }
            val nextList = when {
                existingIndex >= 0 -> layout.favoriteChannels.toMutableList().apply {
                    this[existingIndex] = finalMacro
                }
                layout.favoriteChannels.size < FavoriteChannelMacro.MAX_MACROS_PER_REMOTE ->
                    layout.favoriteChannels + finalMacro
                else -> layout.favoriteChannels
            }
            layout.copy(favoriteChannels = nextList)
        }
    }

    fun deleteFavoriteChannel(macroId: String) {
        if (_activeChannelMacro.value?.macroId == macroId) {
            cancelChannelMacro()
        }
        editAndLearningController.updatePanelLayout { layout ->
            layout.copy(favoriteChannels = layout.favoriteChannels.filterNot { it.id == macroId })
        }
    }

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
        cancelChannelMacro()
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

    private fun computeAcState(): AcControlState =
        resolveAcControlState(
            profile = currentAuthoritativeProfile(),
            simulated = transmitterType.value == TransmitterType.MOCK || isForceMock.value,
            record = activeExecutor.journal.records.value[remoteId]
        ).settings

    private val _acState = MutableStateFlow(computeAcState())
    val acState: StateFlow<AcControlState> = _acState.asStateFlow()

    private fun refreshAcState() {
        _acState.value = computeAcState()
    }

    fun setProfileForTesting(profile: RemoteProfile) {
        manualInstanceVersion.value += 1L
        _manualProfile.value = profile
        operationScope.launch { activeExecutor.invalidateRemotes(setOf(remoteId)) }
        refreshAcState()
    }

    @VisibleForTesting
    fun setLinkedRemotesForTesting(remotes: List<RemoteProfile>) {
        _manualLinkedRemotes.value = remotes
    }

    private fun currentResolvedComboTargets(): ResolvedComboTargets {
        val primary = currentAuthoritativeProfile() ?: return ResolvedComboTargets()
        val remotes = repository?.remotes?.value ?: _manualLinkedRemotes.value
        return primary.comboBindings.resolveActiveTargets(
            primaryRemoteId = primary.id,
            availableRemotes = remotes.associateBy { it.id }
        )
    }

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

    init {
        viewModelScope.launch {
            runCatching { activeExecutor.journal.load() }
            refreshAcState()
        }
        if (learnerManager != null && transmitterManager != null) {
            viewModelScope.launch(Dispatchers.IO) {
                transmitterManager.usbDevices.drop(1).collect {
                    learnerManager.scanUsbDevices()
                }
            }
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
                refreshAcState()
            }
        }
        viewModelScope.launch {
            combine(
                remoteProfile,
                isDemonstrating,
                activeExecutor.journal.records
            ) { _, _, _ ->
                computeAcState()
            }.collect { state ->
                _acState.value = state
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

    fun cancelChannelMacro() {
        val jobToCancel = synchronized(macroLock) {
            channelMacroGeneration += 1L
            _activeChannelMacro.value = null
            channelMacroJob.also { channelMacroJob = null }
        }
        jobToCancel?.cancel()
    }

    fun triggerFavoriteChannelMacro(macro: FavoriteChannelMacro) {
        if (isLearningMode.value) return
        val currentlyRunningSame = synchronized(macroLock) {
            _activeChannelMacro.value?.macroId == macro.id
        }
        if (currentlyRunningSame) {
            cancelChannelMacro()
            return
        }
        cancelChannelMacro()
        val primary = currentAuthoritativeProfile() ?: return
        val digits = macro.digits
        if (!FavoriteChannelMacro.isValidDigits(digits)) return
        val digitMap = resolveComboDigitButtons(primary, currentResolvedComboTargets())
        val steps = mutableListOf<ComboDispatchTarget>()
        for (ch in digits) {
            val digitValue = ch - '0'
            val target = digitMap[digitValue]
            if (target == null) {
                setOperationError(
                    AppError.Resource(
                        UiText.resource(R.string.control_fav_channel_error_missing_digit, ch.toString())
                    )
                )
                return
            }
            steps.add(target)
        }
        val activeNow = synchronized(sendGateLock) { screenActive }
        if (!activeNow) return
        val generation = synchronized(macroLock) {
            channelMacroGeneration += 1L
            val gen = channelMacroGeneration
            _activeChannelMacro.value = ActiveChannelMacroState(
                macroId = macro.id,
                name = macro.name,
                digits = macro.digits,
                currentDigitIndex = 0,
                totalDigits = steps.size
            )
            gen
        }
        val stepDelayMs = macro.stepDelayMs.coerceIn(
            FavoriteChannelMacro.MIN_STEP_DELAY_MS,
            FavoriteChannelMacro.MAX_STEP_DELAY_MS
        ).toLong()
        val job = operationScope.launch {
            try {
                for ((index, step) in steps.withIndex()) {
                    ensureActive()
                    val screenStillActive = synchronized(sendGateLock) { screenActive }
                    if (!screenStillActive) break
                    synchronized(macroLock) {
                        if (channelMacroGeneration != generation) return@launch
                        _activeChannelMacro.value = ActiveChannelMacroState(
                            macroId = macro.id,
                            name = macro.name,
                            digits = macro.digits,
                            currentDigitIndex = index,
                            totalDigits = steps.size
                        )
                    }
                    sendMutex.withLock {
                        ensureActive()
                        if (!synchronized(sendGateLock) { screenActive }) {
                            throw CancellationException("Screen stopped")
                        }
                        _lastSentButton.value = step.button
                        _isTransmitting.value = true
                        try {
                            val result = activeExecutor.executeButton(
                                remoteId = step.remoteId,
                                buttonId = step.button.id,
                                owner = feedbackOwner,
                                beforeTransmission = {
                                    if (!synchronized(sendGateLock) { screenActive }) {
                                        throw CancellationException("Screen stopped")
                                    }
                                },
                                isRepeat = false
                            )
                            handleCommandResult(result)
                        } finally {
                            _isTransmitting.value = false
                        }
                    }
                    if (index < steps.lastIndex) {
                        val customDelay = macroStepDelayForTesting
                        if (customDelay != null) customDelay(stepDelayMs) else delay(stepDelayMs)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setOperationError(
                    e.toAppError(R.string.control_unknown_error).wrapped(R.string.msg_send_failed)
                )
            } finally {
                synchronized(macroLock) {
                    if (channelMacroGeneration == generation) {
                        _activeChannelMacro.value = null
                        channelMacroJob = null
                    }
                }
            }
        }
        synchronized(macroLock) {
            if (channelMacroGeneration == generation && job.isActive) {
                channelMacroJob = job
            } else if (channelMacroGeneration != generation) {
                job.cancel()
            }
        }
    }

    fun sendAuxiliaryComboButton(targetRemoteId: String, button: RemoteButton) {
        if (isLearningMode.value) return
        cancelChannelMacro()
        if (!button.hasSignal) {
            setOperationError(AppError.Resource(UiText.Resource(R.string.msg_button_no_signal)))
            return
        }
        launchSend { beginTransmission ->
            sendMutex.withLock {
                _lastSentButton.value = button
                _isTransmitting.value = true
                try {
                    val result = activeExecutor.executeButton(
                        remoteId = targetRemoteId,
                        buttonId = button.id,
                        owner = feedbackOwner,
                        beforeTransmission = { beginTransmission() },
                        isRepeat = false
                    )
                    handleCommandResult(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setOperationError(
                        e.toAppError(R.string.control_unknown_error).wrapped(R.string.msg_send_failed)
                    )
                } finally {
                    _isTransmitting.value = false
                }
            }
        }
    }

    fun repeatButton(button: RemoteButton) {
        if (!_isTransmitting.value && !isLearningMode.value) sendButtonInternal(button, isRepeat = true)
    }

    fun sendButton(button: RemoteButton) = sendButtonInternal(button, isRepeat = false)

    private fun sendButtonInternal(button: RemoteButton, isRepeat: Boolean) {
        lastAttemptedButton = button
        cancelChannelMacro()
        if (isLearningMode.value) {
            startLearningButton(button)
            return
        }
        val acAction = button.acAction
        if (acAction != null && !button.isLearned && remoteProfile.value?.useStaticAcButtons == false) {
            performAcAction(acAction)
            return
        }
        val primary = currentAuthoritativeProfile()
        val dispatch = if (primary != null) {
            resolveComboButtonDispatch(primary, button, currentResolvedComboTargets())
        } else {
            button.takeIf { it.hasSignal }?.let {
                ComboDispatchTarget(remoteId, it, isRouted = false, targetRemoteName = remoteId)
            }
        }
        if (dispatch == null) {
            if (button.id.startsWith("custom_") &&
                !isLearnerForceMock.value &&
                hasPhysicalIrReceiver(learnerType.value, isLearnerAvailable.value)
            ) {
                startLearningButton(button)
                return
            }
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
                _lastSentButton.value = dispatch.button
                _isTransmitting.value = true
                if (repository == null && dispatch.remoteId == remoteId) {
                    val existing = _manualProfile.value?.buttons?.firstOrNull { it.id == dispatch.button.id }
                    if (existing == null || existing != dispatch.button) {
                        adHocButtonForStandaloneSend = dispatch.button
                    }
                }
                try {
                    val result = activeExecutor.executeButton(
                        remoteId = dispatch.remoteId,
                        buttonId = dispatch.button.id,
                        owner = feedbackOwner,
                        beforeTransmission = { beginTransmission() },
                        isRepeat = isRepeat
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
        cancelChannelMacro()
        if (isLearningMode.value) {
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
                    val appError = e.toAppError(R.string.control_unknown_error).wrapped(R.string.msg_send_incomplete)
                    setOperationError(appError)
                } finally {
                    _isTransmitting.value = false
                }
            }
        }
    }

    private fun handleCommandResult(result: RemoteCommandResult?) {
        val committedSettings = result?.settings
        if (result != null && !result.simulated && !result.persistenceFailed &&
            committedSettings != null && repository == null
        ) {
            val sentAt = (timerNowMillis ?: System::currentTimeMillis)()
            _manualProfile.value = _manualProfile.value?.copy(
                acSettings = committedSettings,
                lastSentAt = sentAt
            )
        }
        refreshAcState()
        result?.warning?.let { setOperationError(AppError.Resource(it)) }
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

    companion object {
        const val MAX_REMOTE_BUTTONS = 256
        const val MAX_BUTTON_LABEL_LENGTH = 100
    }
}
