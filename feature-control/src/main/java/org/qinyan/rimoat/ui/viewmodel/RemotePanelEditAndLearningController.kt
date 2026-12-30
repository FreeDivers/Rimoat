package org.qinyan.rimoat.ui.viewmodel

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteCommandExecutor
import org.qinyan.rimoat.data.RemoteCommandResult
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.verifiedFunctionId
import org.qinyan.rimoat.data.withUpdatedButtonConclusion
import org.qinyan.rimoat.data.withoutVerifiedButtons
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import org.qinyan.rimoat.ui.components.panelKey
import org.qinyan.rimoat.ui.learning.applySanitizedLearnedSignal

internal class RemotePanelEditAndLearningController(
    private val remoteId: String,
    private val repository: RemoteRepository?,
    private val learnerManager: IrLearnerManager?,
    private val operationScope: CoroutineScope,
    private val isOperationLifetimeActive: () -> Boolean,
    private val currentAuthoritativeProfile: () -> RemoteProfile?,
    private val manualProfile: MutableStateFlow<RemoteProfile?>,
    private val clearOperationError: () -> Unit,
    private val sendMutex: Mutex,
    private val isTransmitting: MutableStateFlow<Boolean>,
    private val lastSentButton: MutableStateFlow<RemoteButton?>,
    private val setAdHocButtonForStandaloneSend: (RemoteButton?) -> Unit,
    private val activeExecutor: () -> RemoteCommandExecutor,
    private val feedbackOwner: String,
    private val handleCommandResult: (RemoteCommandResult?) -> Unit,
    private val launchSend: (suspend (beginTransmission: () -> Unit) -> Unit) -> Unit
) {
    private sealed interface PanelWriteOp {
        data class Layout(val layout: RemotePanelLayout) : PanelWriteOp
        data class DeleteButton(
            val buttonId: String,
            val keyRef: String,
            val onDeleted: () -> Unit
        ) : PanelWriteOp
    }

    private val panelSaveLock = Any()
    private val panelWriteQueue = ArrayDeque<PanelWriteOp>()
    private var inFlightPanelOp: PanelWriteOp? = null
    private var latestFailedPanelLayout: RemotePanelLayout? = null
    private var activePanelSaveWriterId: Long? = null
    private var nextPanelSaveWriterId: Long = 0L

    private val _isLearningMode = MutableStateFlow(false)
    val isLearningMode: StateFlow<Boolean> = _isLearningMode.asStateFlow()

    private val _learningDialogButton = MutableStateFlow<RemoteButton?>(null)
    val learningDialogButton: StateFlow<RemoteButton?> = _learningDialogButton.asStateFlow()

    private val _capturedLearningSignal = MutableStateFlow<Pair<String, IrSignal.Raw>?>(null)
    val capturedLearningSignal: StateFlow<Pair<String, IrSignal.Raw>?> = _capturedLearningSignal.asStateFlow()

    private val _reverifyState = MutableStateFlow(MatchReverifyUiState())
    val reverifyState: StateFlow<MatchReverifyUiState> = _reverifyState.asStateFlow()

    private val _panelSaveError = MutableStateFlow<UiText?>(null)
    val panelSaveError: StateFlow<UiText?> = _panelSaveError.asStateFlow()

    private val _panelSaveAppError = MutableStateFlow<AppError?>(null)
    val panelSaveAppError: StateFlow<AppError?> = _panelSaveAppError.asStateFlow()

    private var learningSession = 0
    private val _learningError = MutableStateFlow<UiText?>(null)
    val learningError: StateFlow<UiText?> = _learningError.asStateFlow()

    private val _learningAppError = MutableStateFlow<AppError?>(null)
    val learningAppError: StateFlow<AppError?> = _learningAppError.asStateFlow()

    private var lastLearnedSave: Pair<RemoteButton, IrSignal.Raw>? = null
    private val _isSavingButton = MutableStateFlow(false)
    val isSavingButton: StateFlow<Boolean> = _isSavingButton.asStateFlow()

    fun clearReverifyState() {
        _reverifyState.value = MatchReverifyUiState()
    }

    fun toggleLearningMode() {
        _isLearningMode.value = !_isLearningMode.value
    }

    fun setLearningMode(enabled: Boolean) {
        _isLearningMode.value = enabled
    }

    fun clearPanelSaveError() {
        _panelSaveError.value = null
        _panelSaveAppError.value = null
    }

    fun retrySavePanelLayout() {
        val writerId = synchronized(panelSaveLock) {
            if (!isOperationLifetimeActive()) return
            // Avoid overwriting a newer queued or in-flight layout edit with an older failed snapshot.
            if (hasPendingOrInFlightLayoutLocked()) return
            val target = latestFailedPanelLayout ?: return
            enqueuePanelLayoutLocked(target)
        }
        if (writerId != null) {
            launchPanelLayoutWriter(writerId)
        }
    }

    fun updatePanelLayout(transform: (RemotePanelLayout) -> RemotePanelLayout) {
        val writerId = synchronized(panelSaveLock) {
            if (!isOperationLifetimeActive()) return
            val base = effectivePanelLayoutLocked()
            val next = transform(base)
            enqueuePanelLayoutLocked(next)
        }
        if (writerId != null) {
            launchPanelLayoutWriter(writerId)
        }
    }

    fun savePanelLayout(layout: RemotePanelLayout) {
        val writerId = synchronized(panelSaveLock) {
            if (!isOperationLifetimeActive()) return
            enqueuePanelLayoutLocked(layout)
        }
        if (writerId != null) {
            launchPanelLayoutWriter(writerId)
        }
    }

    private fun hasPendingOrInFlightLayoutLocked(): Boolean =
        inFlightPanelOp is PanelWriteOp.Layout ||
            panelWriteQueue.any { it is PanelWriteOp.Layout }

    private fun effectivePanelLayoutLocked(): RemotePanelLayout =
        (panelWriteQueue.lastOrNull { it is PanelWriteOp.Layout } as? PanelWriteOp.Layout)?.layout
            ?: (inFlightPanelOp as? PanelWriteOp.Layout)?.layout
            ?: currentAuthoritativeProfile()?.panelLayout
            ?: RemotePanelLayout()

    private fun enqueuePanelLayoutLocked(layout: RemotePanelLayout): Long? {
        val op = PanelWriteOp.Layout(layout)
        if (panelWriteQueue.lastOrNull() is PanelWriteOp.Layout) {
            panelWriteQueue[panelWriteQueue.lastIndex] = op
        } else {
            panelWriteQueue.addLast(op)
        }
        latestFailedPanelLayout = null
        return ensureWriterLocked()
    }

    private fun ensureWriterLocked(): Long? =
        if (activePanelSaveWriterId != null) {
            null
        } else {
            val writerId = ++nextPanelSaveWriterId
            activePanelSaveWriterId = writerId
            writerId
        }

    private fun RemotePanelLayout.withoutPanelKey(keyRef: String): RemotePanelLayout =
        if (keyRef !in hidden && keyRef !in order) {
            this
        } else {
            copy(
                hidden = hidden - keyRef,
                order = order.filterNot { it == keyRef }
            )
        }

    private fun launchPanelLayoutWriter(writerId: Long) {
        operationScope.launch {
            try {
                while (true) {
                    val op = synchronized(panelSaveLock) {
                        if (activePanelSaveWriterId != writerId) return@launch
                        if (panelWriteQueue.isEmpty()) {
                            inFlightPanelOp = null
                            activePanelSaveWriterId = null
                            return@launch
                        }
                        panelWriteQueue.removeFirst().also { inFlightPanelOp = it }
                    }
                    when (op) {
                        is PanelWriteOp.Layout -> {
                            try {
                                repository?.updatePanelLayout(remoteId, op.layout)
                                manualProfile.update { it?.copy(panelLayout = op.layout) }
                                val hasMoreLayout = synchronized(panelSaveLock) {
                                    if (activePanelSaveWriterId != writerId) return@launch
                                    inFlightPanelOp = null
                                    panelWriteQueue.any { it is PanelWriteOp.Layout }
                                }
                                if (!hasMoreLayout) {
                                    clearPanelSaveError()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val hasMoreLayout = synchronized(panelSaveLock) {
                                    if (activePanelSaveWriterId != writerId) return@launch
                                    inFlightPanelOp = null
                                    val moreLayout = panelWriteQueue.any { it is PanelWriteOp.Layout }
                                    if (!moreLayout) {
                                        latestFailedPanelLayout = op.layout
                                    }
                                    moreLayout
                                }
                                if (!hasMoreLayout) {
                                    val appError = e.toAppError(R.string.msg_storage_unavailable, ErrorAction.Retry)
                                        .wrapped(R.string.msg_remote_save_failed, ErrorAction.Retry)
                                    _panelSaveAppError.value = appError
                                    _panelSaveError.value = appError.message
                                }
                            }
                        }
                        is PanelWriteOp.DeleteButton -> {
                            var deleteCallback: (() -> Unit)? = null
                            try {
                                withContext(NonCancellable) {
                                    repository?.deleteButton(remoteId, op.buttonId, cleanedLayout = null)
                                }
                                if (repository == null) {
                                    manualProfile.update { profile ->
                                        if (profile == null) return@update null
                                        val removed = profile.buttons.firstOrNull { it.id == op.buttonId }
                                            ?: return@update profile
                                        val remaining = profile.buttons.filterNot { it.id == op.buttonId }
                                        val stillHasFunction = remaining.any {
                                            it.verifiedFunctionId == removed.verifiedFunctionId
                                        }
                                        val updatedVerified = if (stillHasFunction) {
                                            profile.verifiedFunctions
                                        } else {
                                            profile.verifiedFunctions.filterNot { it == removed.verifiedFunctionId }
                                        }
                                        profile.copy(
                                            buttons = remaining,
                                            panelLayout = profile.panelLayout.withoutPanelKey(op.keyRef),
                                            verifiedFunctions = updatedVerified
                                        )
                                    }
                                }
                                val shouldClearError = synchronized(panelSaveLock) {
                                    if (activePanelSaveWriterId != writerId) return@launch
                                    inFlightPanelOp = null
                                    latestFailedPanelLayout = latestFailedPanelLayout?.withoutPanelKey(op.keyRef)
                                    // Strip the confirmed-deleted key from queued layout snapshots only after deletion commits.
                                    for (index in panelWriteQueue.indices) {
                                        val queued = panelWriteQueue[index]
                                        if (queued is PanelWriteOp.Layout) {
                                            panelWriteQueue[index] = PanelWriteOp.Layout(
                                                queued.layout.withoutPanelKey(op.keyRef)
                                            )
                                        }
                                    }
                                    latestFailedPanelLayout == null &&
                                        panelWriteQueue.none { it is PanelWriteOp.Layout }
                                }
                                if (shouldClearError) {
                                    clearPanelSaveError()
                                }
                                deleteCallback = op.onDeleted
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                synchronized(panelSaveLock) {
                                    if (activePanelSaveWriterId != writerId) return@launch
                                    inFlightPanelOp = null
                                }
                                val appError = e.toAppError(R.string.msg_storage_unavailable)
                                    .wrapped(R.string.msg_remote_save_failed)
                                _panelSaveAppError.value = appError
                                _panelSaveError.value = appError.message
                            }
                            deleteCallback?.invoke()
                        }
                    }
                }
            } finally {
                synchronized(panelSaveLock) {
                    if (activePanelSaveWriterId == writerId) {
                        inFlightPanelOp = null
                        activePanelSaveWriterId = null
                    }
                }
            }
        }
    }

    fun addCustomButton(
        label: String,
        semanticKey: ButtonKey? = null,
        iconName: String? = null,
        onAdded: (RemoteButton) -> Unit = {}
    ) {
        if (!isOperationLifetimeActive()) return
        val trimmed = label.trim().take(RemoteControlViewModel.MAX_BUTTON_LABEL_LENGTH)
        if (trimmed.isEmpty()) return
        val current = currentAuthoritativeProfile() ?: return
        if (current.buttons.size >= RemoteControlViewModel.MAX_REMOTE_BUTTONS) {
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
                    manualProfile.value = manualProfile.value?.let { profile ->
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

    fun renameButton(
        buttonId: String,
        newLabel: String,
        onRenamed: () -> Unit = {}
    ) {
        if (!isOperationLifetimeActive()) return
        val trimmed = newLabel.trim().take(RemoteControlViewModel.MAX_BUTTON_LABEL_LENGTH)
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
                    manualProfile.value = manualProfile.value?.let { profile ->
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

    fun deleteButton(
        buttonId: String,
        onDeleted: () -> Unit = {}
    ) {
        val writerId = synchronized(panelSaveLock) {
            if (!isOperationLifetimeActive()) return
            val profile = currentAuthoritativeProfile() ?: return
            val removed = profile.buttons.firstOrNull { it.id == buttonId } ?: return
            panelWriteQueue.addLast(PanelWriteOp.DeleteButton(buttonId, panelKey(removed), onDeleted))
            ensureWriterLocked()
        }
        if (writerId != null) {
            launchPanelLayoutWriter(writerId)
        }
    }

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

    fun retrySaveLearnedButton() {
        lastLearnedSave?.let { (button, signal) -> saveLearnedButton(button, signal) }
    }

    fun saveLearnedButton(button: RemoteButton, signal: IrSignal.Raw, onSaved: () -> Unit = {}) {
        if (_isSavingButton.value || !isOperationLifetimeActive()) return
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
                val updatedButton = applySanitizedLearnedSignal(button, signal)
                withContext(NonCancellable) {
                    repository?.updateButton(remoteId, updatedButton, invalidateConclusion = true)
                }
                manualProfile.value?.let { profile ->
                    val buttons = profile.buttons.toMutableList()
                    val idx = buttons.indexOfFirst { it.id == updatedButton.id }
                    if (idx >= 0) buttons[idx] = updatedButton else buttons.add(updatedButton)
                    val invalidated = profile.withoutVerifiedButtons(listOf(button))
                    manualProfile.value = invalidated.copy(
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
                lastSentButton.value = button
                isTransmitting.value = true
                if (repository == null) {
                    val existing = manualProfile.value?.buttons?.firstOrNull { it.id == button.id }
                    if (existing == null || existing != button) {
                        setAdHocButtonForStandaloneSend(button)
                    }
                }
                try {
                    val result = activeExecutor().executeButton(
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
                    setAdHocButtonForStandaloneSend(null)
                    isTransmitting.value = false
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
            !isOperationLifetimeActive()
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
                    manualProfile.value = manualProfile.value?.withUpdatedButtonConclusion(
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
