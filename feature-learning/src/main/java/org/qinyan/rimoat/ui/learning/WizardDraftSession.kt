package org.qinyan.rimoat.ui.learning

import org.qinyan.rimoat.i18n.R
import android.util.Log
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import androidx.lifecycle.ViewModel
import androidx.lifecycle.SavedStateHandle
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.LegacyRemoteMigration
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CoroutineScope

@Serializable
private data class WizardDraftSnapshot(
    val step: WizardStep,
    val remoteName: String,
    val room: String = "",
    val brand: String,
    val category: DeviceCategory,
    val keyQueue: List<WizardKeyItem>,
    val currentIndex: Int,
    val continuousCapture: Boolean = false,
    val applianceType: ApplianceType?,
    val templateApplianceType: ApplianceType?,
    val keySchemaVersion: Int,
    val catalogBrand: org.qinyan.rimoat.data.db.IrBrand? = null,
    val initialBrand: String = "",
    val initialCatalogBrandIdx: Int? = null
)

private fun CustomRemoteWizardUiState.toDraftSnapshot(): WizardDraftSnapshot = WizardDraftSnapshot(
    step = step,
    remoteName = remoteName,
    room = room,
    brand = brand,
    catalogBrand = catalogBrand,
    initialBrand = initialBrand,
    initialCatalogBrandIdx = initialCatalogBrandIdx,
    category = category,
    keyQueue = keyQueue,
    currentIndex = currentIndex,
    continuousCapture = continuousCapture,
    applianceType = applianceType,
    templateApplianceType = templateApplianceType,
    keySchemaVersion = keySchemaVersion
)

private val LEGACY_SCHEMA0_AC_ACTIONS: List<Pair<ButtonKey, AcAction>> = listOf(
    ButtonKey.POWER to AcAction.POWER_ON,
    ButtonKey.TEMPERATURE_UP to AcAction.TEMP_UP,
    ButtonKey.TEMPERATURE_DOWN to AcAction.TEMP_DOWN,
    ButtonKey.MODE to AcAction.MODE,
    ButtonKey.FAN_SPEED to AcAction.FAN,
    ButtonKey.SWING to AcAction.SWING
)

private fun normalizeRestored(state: CustomRemoteWizardUiState): CustomRemoteWizardUiState {
    val normalizedQueue = state.keyQueue.map { item ->
        val key = item.key ?: LegacyRemoteMigration.restoredBuiltinKey(item.builtinLabel)
        item.copy(
            key = key,
            builtinLabel = if (item.builtinLabel != null && key != null) key.name else item.builtinLabel,
            status = if (item.status == KeyLearnStatus.LEARNING) {
                if (item.capturedSignal == null) KeyLearnStatus.PENDING else KeyLearnStatus.CAPTURED
            } else item.status
        )
    }
    val defaults = WizardKeyTemplates.generateDefaultQueue(state.selectedApplianceType)
    val builtinKeys = normalizedQueue.filter { it.builtinLabel != null }.map { it.key }
    val matchesLegacyAcTemplate = state.keySchemaVersion == 0 &&
        state.selectedApplianceType == ApplianceType.AC &&
        builtinKeys == LEGACY_SCHEMA0_AC_ACTIONS.map { it.first }
    val template = state.templateApplianceType ?: state.selectedApplianceType.takeIf {
        state.keySchemaVersion == 0 &&
            (matchesLegacyAcTemplate || builtinKeys == defaults.map { it.key })
    }
    val actionsByKey = if (matchesLegacyAcTemplate) {
        LEGACY_SCHEMA0_AC_ACTIONS.toMap()
    } else {
        defaults.associate { it.key to it.acAction }
    }
    return state.copy(
        isSaving = false,
        isTestingTransmit = false,
        isRestoring = false,
        pendingApplianceType = null,
        acQuickMatch = null,
        catalogFallback = null,
        templateApplianceType = template,
        keySchemaVersion = 1,
        keyQueue = normalizedQueue.map { item ->
            if (state.keySchemaVersion == 0 && template == ApplianceType.AC && item.builtinLabel != null) {
                item.copy(acAction = item.acAction ?: actionsByKey[item.key])
            } else item
        }
    )
}

@OptIn(FlowPreview::class)
internal class WizardDraftSession(
    private val scope: CoroutineScope,
    private val savedStateHandle: SavedStateHandle?,
    draftFile: File?,
    filesDir: File?,
    initialState: CustomRemoteWizardUiState
) {
    private val draftJson = Json { ignoreUnknownKeys = true }

    private val initialSavedState = savedStateHandle?.get<String>(KEY_WIZARD_STATE)
    private val initialInlineState = initialSavedState
        ?.takeIf { it.trimStart().startsWith("{") }
        ?.let { encoded ->
            runCatching { draftJson.decodeFromString<CustomRemoteWizardUiState>(encoded) }
                .getOrNull()
                ?.let(::normalizeRestored)
        }
    private val resolvedDraftFile: File? = draftFile ?: if (savedStateHandle != null) {
        val sessionId = savedStateHandle.get<String>(KEY_DRAFT_SESSION_ID)
            ?.takeIf { WizardDrafts.isValidSessionId(it) }
            ?: UUID.randomUUID().toString()
        val baseDir = filesDir
            ?: File(System.getProperty("java.io.tmpdir") ?: ".", "rimoat-drafts")
        WizardDrafts.file(baseDir, sessionId)
    } else null
    private val draftSessionId: String? = if (draftFile == null && savedStateHandle != null) {
        resolvedDraftFile?.nameWithoutExtension
    } else null
    private val shouldRestoreFromDisk: Boolean = initialInlineState == null &&
        (draftFile != null || (initialSavedState == LOCAL_DRAFT_MARKER && resolvedDraftFile != null))
    val state = MutableStateFlow(initialInlineState ?: initialState.copy(isRestoring = shouldRestoreFromDisk))
    var completed = false
        private set
    private var draftJob: Job? = null
    private var draftFlushJob: Job? = null
    @Volatile private var initialSettledSnapshot: WizardDraftSnapshot? =
        if (shouldRestoreFromDisk) null else state.value.toDraftSnapshot()
    @Volatile private var lastWrittenSnapshot: WizardDraftSnapshot? = null

    init {
        val targetFile = resolvedDraftFile
        if (targetFile != null) draftJob = scope.launch {
            if (state.value.isRestoring) {
                val initial = state.value.copy(isRestoring = false)
                try {
                    val restored = withContext(Dispatchers.IO) {
                        WizardDrafts.read(targetFile)?.let {
                            draftJson.decodeFromString<CustomRemoteWizardUiState>(it)
                        }
                    }
                    val resumable = restored?.let(::normalizeRestored)
                    val settled = (resumable ?: initial).toDraftSnapshot()
                    initialSettledSnapshot = settled
                    if (resumable != null) lastWrittenSnapshot = settled
                    state.update { current -> resumable ?: current.copy(isRestoring = false) }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    state.update {
                        it.copy(
                            isRestoring = false,
                            errorMessage = e.toAppError(R.string.control_unknown_error)
                                .wrapped(R.string.screen_restore_draft_failed)
                                .message
                        )
                    }
                    // Keep an unreadable draft intact for recovery.
                    return@launch
                }
            }
            var skipInitialIfUnchanged = true
            withContext(Dispatchers.IO) {
                state
                    .filter { !it.isRestoring }
                    .map { it.toDraftSnapshot() }
                    .distinctUntilChanged()
                    .debounce(DRAFT_WRITE_DEBOUNCE_MS)
                    .collect { snapshot ->
                        if (skipInitialIfUnchanged) {
                            skipInitialIfUnchanged = false
                            if (snapshot == initialSettledSnapshot) return@collect
                        }
                        writeDraftSnapshot(targetFile, snapshot)
                    }
            }
        }
    }

    private suspend fun writeDraftSnapshot(file: File, snapshot: WizardDraftSnapshot) {
        try {
            withContext(Dispatchers.IO) {
                WizardDrafts.write(file, draftJson.encodeToString(WizardDraftSnapshot.serializer(), snapshot))
            }
            lastWrittenSnapshot = snapshot
            if (savedStateHandle != null) {
                withContext(Dispatchers.Main.immediate) {
                    draftSessionId?.let { savedStateHandle.set(KEY_DRAFT_SESSION_ID, it) }
                    savedStateHandle.set(KEY_WIZARD_STATE, LOCAL_DRAFT_MARKER)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update {
                it.copy(
                    errorMessage = e.toAppError(R.string.control_unknown_error)
                        .wrapped(R.string.screen_save_draft_failed)
                        .message
                )
            }
        }
    }

    fun flush() {
        val targetFile = resolvedDraftFile ?: return
        if (completed || state.value.isRestoring) return
        val snapshot = state.value.toDraftSnapshot()
        val hasPendingChange = snapshot != lastWrittenSnapshot &&
            !(lastWrittenSnapshot == null && snapshot == initialSettledSnapshot)
        if (!hasPendingChange) return
        val previousFlush = draftFlushJob
        draftFlushJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                previousFlush?.join()
                if (!completed) writeDraftSnapshot(targetFile, snapshot)
            }
        }
    }

    fun close(): Job {
        completed = true
        val writer = draftJob
        draftJob = null
        writer?.cancel()
        val flush = draftFlushJob
        draftFlushJob = null
        savedStateHandle?.remove<String>(KEY_WIZARD_STATE)
        savedStateHandle?.remove<String>(KEY_DRAFT_SESSION_ID)
        // Exiting the route may clear this ViewModel immediately. Finish the file cleanup first.
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                writer?.cancelAndJoin()
                flush?.cancelAndJoin()
                resolvedDraftFile?.let { file ->
                    withContext(Dispatchers.IO) {
                        try {
                            if (!WizardDrafts.delete(file)) Log.w("WizardDrafts", "Could not delete wizard draft")
                        } catch (e: SecurityException) {
                            Log.w("WizardDrafts", "Could not delete wizard draft", e)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val KEY_WIZARD_STATE = "wizard_state"
        private const val KEY_DRAFT_SESSION_ID = "wizard_draft_id"
        private const val LOCAL_DRAFT_MARKER = "local-draft"
        private const val DRAFT_WRITE_DEBOUNCE_MS = 300L
    }
}
