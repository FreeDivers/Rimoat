package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

/** Operation feedback belongs to the page that initiated the operation. */
abstract class OperationViewModel : ViewModel() {
    private val operationError = MutableStateFlow<AppError?>(null)
    val errorAppMessage = operationError.asStateFlow()
    private val operationMessage = MutableStateFlow<UiText?>(null)
    val errorMessage = operationMessage.asStateFlow()

    protected fun setOperationError(error: AppError?) {
        operationError.value = error
        operationMessage.value = error?.message
    }

    fun clearError() = setOperationError(null)

    protected fun performStorageOperation(onError: ((UiText) -> Unit)? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val error = e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_operation_failed)
                if (onError != null) onError(error.message) else setOperationError(error)
            }
        }
    }
}
