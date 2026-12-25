package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import androidx.lifecycle.viewModelScope
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.RemoteRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update

import kotlinx.coroutines.CoroutineScope

class TrashViewModel(private val repository: RemoteRepository) : OperationViewModel() {
    private val _trash = MutableStateFlow<List<org.qinyan.rimoat.data.DeletedRemoteEntry>?>(null)
    val trash = _trash.asStateFlow()
    fun loadTrash() = performStorageOperation { _trash.value = repository.deletedEntries() }
    private val _trashBusy = MutableStateFlow(false)
    val trashBusy = _trashBusy.asStateFlow()
    fun emptyTrash(onDeleted: () -> Unit = {}) {
        if (!_trashBusy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                repository.emptyTrash()
                _trash.value = repository.deletedEntries()
                onDeleted()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                try {
                    _trash.value = repository.deletedEntries()
                } catch (refreshError: CancellationException) {
                    throw refreshError
                } catch (refreshError: Exception) {
                    if (refreshError !== e) e.addSuppressed(refreshError)
                }
                setOperationError(e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_permanent_delete_failed))
            }
            finally { _trashBusy.value = false }
        }
    }
    fun restoreDeleted(id: String, entryId: String? = null) {
        if (!_trashBusy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                repository.restoreDeleted(id, entryId)
                if (_trash.value != null) _trash.value = repository.deletedEntries()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                setOperationError(
                    e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_operation_failed)
                )
            }
            finally { _trashBusy.value = false }
        }
    }
    fun permanentlyDelete(entryId: String, onDeleted: () -> Unit) {
        if (!_trashBusy.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                repository.permanentlyDelete(entryId)
                _trash.value = repository.deletedEntries()
                onDeleted()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                setOperationError(
                    e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_permanent_delete_failed)
                )
            }
            finally { _trashBusy.value = false }
        }
    }
}
