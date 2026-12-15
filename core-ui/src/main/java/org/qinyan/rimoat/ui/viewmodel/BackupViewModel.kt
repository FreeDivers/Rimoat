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

class BackupViewModel(
    private val repository: RemoteRepository,
    private val backupFiles: BackupFileStore?,
    private val isDynamicColorSupported: Boolean
) : OperationViewModel() {
    val allRemotes = repository.remotes
    private val _pendingImport = MutableStateFlow<ImportDocument?>(null)
    val pendingImport = _pendingImport.asStateFlow()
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
    private fun transfer(
        defaultAction: ErrorAction? = null,
        committingImport: Boolean = false,
        block: suspend () -> Unit
    ) {
        if (!_transferBusy.compareAndSet(false, true)) return
        clearError()
        clearTransferMessage()
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: BackupWriteException) {
                setOperationError(AppError.Resource(UiText.Resource(R.string.backup_export_write_failed), defaultAction))
            }
            catch (e: Exception) {
                val error = if (committingImport) {
                    e.toAppError(R.string.backup_import_failed)
                } else {
                    e.toAppError(R.string.msg_file_unavailable, defaultAction)
                        .wrapped(R.string.msg_file_operation_failed, defaultAction)
                }
                setOperationError(error)
            }
            finally { _transferBusy.value = false }
        }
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
            val exportedPreferences = preferences ?: if (includePreferences) repository.portablePreferences() else null
            val text = repository.exportRemotes(id, exportedPreferences)
            checkNotNull(backupFiles).write(uri, text)
            lastExportAction = null
            onSaved()
        }
    }

    fun exportFlipperIr(uri: android.net.Uri, id: String, onSaved: () -> Unit) {
        lastExportAction = { exportFlipperIr(uri, id, onSaved) }
        transfer(defaultAction = ErrorAction.Retry) {
            val text = repository.exportFlipperIr(id)
            checkNotNull(backupFiles).write(uri, text)
            lastExportAction = null
            onSaved()
        }
    }

}
