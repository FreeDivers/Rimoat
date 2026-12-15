package org.qinyan.rimoat.ui.learning

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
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
import org.qinyan.rimoat.data.db.getBrandsForApplianceType
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitLog
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.hardware.learning.LearningState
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
    private val brandLibrary: org.qinyan.rimoat.data.db.IrCatalog? = null,
    val initialBrand: org.qinyan.rimoat.data.db.IrBrand? = null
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

    fun dismissFeedback(log: TransmitLog) = signals.dismissFeedback(log)

    suspend fun brandsFor(type: ApplianceType): List<org.qinyan.rimoat.data.db.IrBrand> {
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

    fun setForceMockMode(forced: Boolean) {
        cancelCurrentKeyLearning()
        learnerManager?.setForceMockMode(forced)
    }

    fun setRemoteName(name: String) {
        _uiState.update { it.copy(remoteName = name.take(100), errorMessage = null) }
    }

    fun setBrand(brand: String) {
        _uiState.update { it.copy(brand = brand.take(100), catalogBrand = null) }
    }

    fun selectCatalogBrand(brand: org.qinyan.rimoat.data.db.IrBrand) {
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
        _uiState.update {
            it.copy(
                step = WizardStep.LEARNING,
                currentIndex = it.currentIndex.coerceIn(0, it.keyQueue.lastIndex.coerceAtLeast(0)),
                errorMessage = null
            )
        }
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
            _uiState.update {
                it.copy(
                    step = WizardStep.LEARNING,
                    currentIndex = it.currentIndex.coerceIn(0, it.keyQueue.lastIndex.coerceAtLeast(0)),
                    errorMessage = null
                )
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
        cancelCurrentKeyLearning()
        signals.cancelTest()
        draft.flush()
    }

    fun confirmCurrentKey() {
        val key = _uiState.value.currentKey ?: return
        if (key.status == KeyLearnStatus.SKIPPED) { skipCurrentKey(); return }
        if (key.capturedSignal == null || key.status !in setOf(KeyLearnStatus.CAPTURED, KeyLearnStatus.LEARNED)) return
        signals.cancelTest()
        cancelCurrentKeyLearning()
        _uiState.update { current ->
            val key = current.currentKey ?: return@update current
            val updatedKey = key.copy(status = KeyLearnStatus.LEARNED)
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

    fun addCustomKey(label: String, acAction: AcAction? = null) {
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
            current.copy(keyQueue = newQueue)
        }
        if (acAction != null) bindCustomKeyToAcAction(newKey.id, acAction)
    }

    fun bindCustomKeyToAcAction(keyId: String, action: AcAction): Boolean {
        val state = _uiState.value
        val target = state.keyQueue.firstOrNull { it.id == keyId } ?: return false
        if (state.category != DeviceCategory.AC || state.isSaving || state.isRestoring || target.builtinLabel != null) return false
        if (state.keyQueue.any {
            it.id != keyId && it.acAction == action && (it.capturedSignal != null || it.builtinLabel == null)
        }) return false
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
        val profile = state.toLearnedProfile(resolvedName, rooms.value)

        viewModelScope.launch {
            try {
                repository?.saveRemote(profile)
                if (draft.completed) return@launch
                draft.close().join()
                _savedRemote.value = profile
                onSaved(profile)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        errorMessage = e.toAppError(R.string.control_unknown_error)
                            .wrapped(R.string.screen_save_learning_failed).message
                    )
                }
            } finally { _uiState.update { it.copy(isSaving = false) } }
        }
    }

    fun discardDraft() {
        if (draft.completed) return
        draft.close()
        onScreenStopped()
    }

    fun reset(category: DeviceCategory = initialCategory) {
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
        learnerManager?.cancel()
    }

    companion object {
        fun generateDefaultQueue(type: ApplianceType): List<WizardKeyItem> =
            WizardKeyTemplates.generateDefaultQueue(type)

        fun generateDefaultQueue(category: DeviceCategory): List<WizardKeyItem> =
            WizardKeyTemplates.generateDefaultQueue(category)
    }
}
