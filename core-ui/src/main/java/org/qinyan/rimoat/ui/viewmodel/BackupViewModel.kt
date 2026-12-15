package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import androidx.lifecycle.viewModelScope
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.RemoteRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

data class PendingExportResolution(
    val blocked: BackupExportPreflight.Blocked,
    val completedOptionIds: Set<String> = emptySet(),
    val lastSavedOption: BackupExportOption? = null,
    val lastSavedUri: String? = null,
    val inlineError: UiText? = null
)

data class PendingUndoImport(
    val preview: BackupImportUndoPreview,
    val inlineError: UiText? = null
)

class BackupViewModel(
    private val repository: RemoteRepository,
    private val backupFiles: BackupFileStore?,
    val isDynamicColorSupported: Boolean
) : OperationViewModel() {
    val allRemotes = repository.remotes
    val undoImportStatus = repository.undoImportStatus
    private val _pendingImport = MutableStateFlow<ImportDocument?>(null)
    val pendingImport = _pendingImport.asStateFlow()
    private val _pendingExportResolution = MutableStateFlow<PendingExportResolution?>(null)
    val pendingExportResolution = _pendingExportResolution.asStateFlow()
    private val _pendingUndoImport = MutableStateFlow<PendingUndoImport?>(null)
    val pendingUndoImport = _pendingUndoImport.asStateFlow()
    private val _transferBusy = MutableStateFlow(false)
    val transferBusy = _transferBusy.asStateFlow()
    private val _transferMessage = MutableStateFlow<UiText?>(null)
    val transferMessage = _transferMessage.asStateFlow()
    fun reportTransferError(error: AppError) { setOperationError(error) }
    fun reportTransferError(message: UiText) { reportTransferError(AppError.Resource(message)) }
    fun clearTransferMessage() { _transferMessage.value = null }
    fun cancelImport() {
        if (!_transferBusy.value && _pendingImport.value != null) {
            _pendingImport.value = null
            clearError()
        }
    }
    fun dismissExportResolution() {
        if (!_transferBusy.value && _pendingExportResolution.value != null) {
            _pendingExportResolution.value = null
            clearError()
        }
    }
    fun dismissUndoImport() {
        if (!_transferBusy.value && _pendingUndoImport.value != null) {
            _pendingUndoImport.value = null
            clearError()
        }
    }
    fun refreshUndoImportStatus() {
        if (_transferBusy.value) return
        viewModelScope.launch {
            runCatching { repository.refreshUndoImportStatus() }
        }
    }
    private fun transfer(
        defaultAction: ErrorAction? = null,
        committingImport: Boolean = false,
        committingUndo: Boolean = false,
        routeErrorToResolution: Boolean = false,
        routeErrorToUndo: Boolean = false,
        block: suspend () -> Unit
    ) {
        if (!_transferBusy.compareAndSet(false, true)) return
        clearError()
        clearTransferMessage()
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: BackupWriteException) {
                val writeError = UiText.Resource(R.string.backup_export_write_failed)
                val resolution = _pendingExportResolution.value
                if (routeErrorToResolution && resolution != null) {
                    _pendingExportResolution.value = resolution.copy(inlineError = writeError)
                } else {
                    setOperationError(AppError.Resource(writeError, defaultAction))
                }
            }
            catch (e: Exception) {
                val error = when {
                    committingImport -> e.toAppError(R.string.backup_import_failed)
                    committingUndo -> e.toAppError(R.string.backup_undo_failed)
                    else -> e.toAppError(R.string.msg_file_unavailable, defaultAction)
                        .wrapped(R.string.msg_file_operation_failed, defaultAction)
                }
                val resolution = _pendingExportResolution.value
                val undo = _pendingUndoImport.value
                when {
                    routeErrorToResolution && resolution != null -> {
                        _pendingExportResolution.value = resolution.copy(inlineError = error.message)
                    }
                    routeErrorToUndo && undo != null -> {
                        val refreshed = runCatching { repository.prepareUndoLastImport() }.getOrNull()
                        _pendingUndoImport.value = if (refreshed != null && refreshed !is BackupImportUndoPreview.None) {
                            PendingUndoImport(preview = refreshed, inlineError = error.message)
                        } else {
                            undo.copy(inlineError = error.message)
                        }
                    }
                    else -> setOperationError(error)
                }
            }
            finally { _transferBusy.value = false }
        }
    }
    fun requestUndoLastImport() = transfer(committingUndo = true) {
        val preview = repository.prepareUndoLastImport()
        if (preview is BackupImportUndoPreview.None) {
            _pendingUndoImport.value = null
            setOperationError(AppError.Resource(UiText.Resource(R.string.backup_undo_unavailable)))
        } else {
            _pendingUndoImport.value = PendingUndoImport(preview = preview)
        }
    }
    fun confirmUndoLastImport() {
        val current = _pendingUndoImport.value ?: return
        val expected = current.preview as? BackupImportUndoPreview.Ready ?: return
        if (!expected.canCommit) return
        transfer(committingUndo = true, routeErrorToUndo = true) {
            _pendingUndoImport.value = current.copy(inlineError = null)
            val result = repository.undoLastImport(expectedPreview = expected)
            _pendingUndoImport.value = null
            _transferMessage.value = result.message()
        }
    }
    private fun BackupImportUndoResult.message(): UiText {
        val lines = buildList {
            if (remotesRestored > 0) {
                add(UiText.plural(R.plurals.backup_undo_done_restored, remotesRestored, remotesRestored))
            }
            if (totalRemotesRemoved > 0) {
                add(UiText.plural(R.plurals.backup_undo_done_removed, totalRemotesRemoved, totalRemotesRemoved))
            }
            if (roomsRemoved > 0) {
                add(UiText.plural(R.plurals.backup_undo_done_rooms, roomsRemoved, roomsRemoved))
            }
            if (preferencesRestored) {
                add(UiText.Resource(R.string.backup_undo_done_preferences))
            }
            if (skippedConflicts.isNotEmpty()) {
                add(UiText.plural(R.plurals.backup_undo_done_protected, skippedConflicts.size, skippedConflicts.size))
            }
        }
        return lines.reduceOrNull { first, next -> UiText.resource(R.string.backup_import_lines, first, next) }
            ?: UiText.Resource(R.string.backup_undo_done_summary_fallback)
    }
    fun readImport(uri: android.net.Uri) = transfer {
        _pendingImport.value = checkNotNull(backupFiles).readDocument(uri)
    }
    fun readInfraredImport(uri: android.net.Uri) = transfer {
        _pendingImport.value = checkNotNull(backupFiles).readDocument(uri, infrared = true)
    }
    fun commitImport(mode: ImportMode) =
        commitImport(emptyMap(), null, copyAll = mode == ImportMode.COPIES)

    fun commitImport(choices: Map<String, ConflictChoice>, preferences: PortablePreferences?) =
        commitImport(choices, preferences, copyAll = false)

    private fun commitImport(choices: Map<String, ConflictChoice>, preferences: PortablePreferences?, copyAll: Boolean) {
        val document = _pendingImport.value ?: return
        val decisions = choices.toMap()
        val applicablePreferences = preferences?.let {
            if (isDynamicColorSupported) it else it.copy(dynamicColors = null)
        }?.takeIf { it.hasAny() }
        transfer(committingImport = true) {
            val result = repository.importBackupWithResult(document.backup, decisions, applicablePreferences, copyAll)
            _pendingImport.value = null
            _transferMessage.value = result.message(document.skippedSignals.size)
        }
    }

    private fun BackupImportResult.message(skippedSignals: Int): UiText {
        val lines = buildList {
            with(summary) {
                when {
                    written == 0 && kept > 0 -> add(UiText.plural(R.plurals.backup_import_kept, kept, kept))
                    copied + overwritten + kept > 0 -> add(
                        UiText.resource(R.string.backup_import_counts, newRemotes, copied, overwritten, kept)
                    )
                    newRemotes > 0 -> add(UiText.plural(R.plurals.msg_import_finished, newRemotes, newRemotes))
                }
            }
            if (roomsAdded > 0) add(UiText.plural(R.plurals.backup_import_rooms, roomsAdded, roomsAdded))
            if (preferencesApplied) add(UiText.Resource(R.string.backup_import_preferences))
            if (skippedSignals > 0) add(UiText.plural(R.plurals.backup_import_signals, skippedSignals, skippedSignals))
        }
        return lines.reduceOrNull { first, next -> UiText.resource(R.string.backup_import_lines, first, next) }
            ?: UiText.Resource(R.string.backup_import_unchanged)
    }

    private var lastExportAction: (() -> Unit)? = null
    fun retryLastExport(): Boolean {
        val action = lastExportAction ?: return false
        action()
        return true
    }

    fun export(
        uri: android.net.Uri,
        id: String?,
        preferences: PortablePreferences? = null,
        includePreferences: Boolean = id == null,
        onSaved: () -> Unit
    ) {
        lastExportAction = { export(uri, id, preferences, includePreferences, onSaved) }
        transfer(defaultAction = ErrorAction.Retry) {
            val scope = if (id == null) {
                BackupExportScope.Full(includePreferences = includePreferences)
            } else {
                BackupExportScope.SingleRemote(remoteId = id, includePreferences = includePreferences)
            }
            val exportedPreferences = preferences ?: if (includePreferences) repository.portablePreferences() else null
            when (val preflight = repository.prepareBackupExport(scope, exportedPreferences)) {
                is BackupExportPreflight.Ready -> {
                    checkNotNull(backupFiles).write(uri, preflight.export.text)
                    lastExportAction = null
                    _pendingExportResolution.value = null
                    onSaved()
                }
                is BackupExportPreflight.Blocked -> {
                    lastExportAction = null
                    if (id == null) {
                        _pendingExportResolution.value = PendingExportResolution(blocked = preflight)
                    } else {
                        setOperationError(AppError.Resource(preflight.summary))
                    }
                }
            }
        }
    }

    fun exportOption(
        uri: android.net.Uri,
        option: BackupExportOption,
        onSaved: (String) -> Unit
    ) {
        lastExportAction = { exportOption(uri, option, onSaved) }
        transfer(defaultAction = ErrorAction.Retry, routeErrorToResolution = true) {
            _pendingExportResolution.value = _pendingExportResolution.value?.copy(inlineError = null)
            val exportedPreferences = if (option.includesPreferences) repository.portablePreferences() else null
            when (val preflight = repository.prepareBackupExport(option.scope, exportedPreferences)) {
                is BackupExportPreflight.Ready -> {
                    checkNotNull(backupFiles).write(uri, preflight.export.text)
                    lastExportAction = null
                    val current = _pendingExportResolution.value
                    val isMultiPart = option.kind == BackupExportOptionKind.BATCH_PART && (option.partTotal ?: 0) > 1
                    if (current != null && isMultiPart) {
                        val updatedCompleted = current.completedOptionIds + option.id
                        val allBatchParts = current.blocked.options
                            .filter { it.kind == BackupExportOptionKind.BATCH_PART }
                            .mapTo(HashSet()) { it.id }
                        if (allBatchParts.isNotEmpty() && updatedCompleted.containsAll(allBatchParts)) {
                            _pendingExportResolution.value = null
                            onSaved(uri.toString())
                        } else {
                            _pendingExportResolution.value = current.copy(
                                completedOptionIds = updatedCompleted,
                                lastSavedOption = option,
                                lastSavedUri = uri.toString(),
                                inlineError = null
                            )
                        }
                    } else {
                        _pendingExportResolution.value = null
                        onSaved(uri.toString())
                    }
                }
                is BackupExportPreflight.Blocked -> {
                    lastExportAction = null
                    val current = _pendingExportResolution.value
                    if (current != null) {
                        _pendingExportResolution.value = current.copy(inlineError = preflight.summary)
                    } else {
                        setOperationError(AppError.Resource(preflight.summary))
                    }
                }
            }
        }
    }

    fun reloadAndRecheckExport(onReadyToExport: () -> Unit) {
        transfer(routeErrorToResolution = true) {
            repository.loadAllRemotes()
            when (val preflight = repository.prepareBackupExport(BackupExportScope.Full(includePreferences = true))) {
                is BackupExportPreflight.Ready -> {
                    _pendingExportResolution.value = null
                    onReadyToExport()
                }
                is BackupExportPreflight.Blocked -> {
                    _pendingExportResolution.value = PendingExportResolution(blocked = preflight)
                }
            }
        }
    }

    fun exportFlipperIr(uri: android.net.Uri, id: String, onSaved: () -> Unit) {
        lastExportAction = { exportFlipperIr(uri, id, onSaved) }
        transfer(defaultAction = ErrorAction.Retry) {
            val text = repository.exportFlipperIr(id)
            checkNotNull(backupFiles).write(uri, text, infrared = true)
            lastExportAction = null
            onSaved()
        }
    }

}
