package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.UiText

class EditRemoteBrandViewModel(
    val remoteId: String,
    private val repository: RemoteRepository,
    private val loadBrandsForAppliance: suspend (ApplianceType) -> List<IrBrand>,
    private val loadBrandsById: suspend (Set<Int>) -> Map<Int, IrBrand> = { emptyMap() }
) : OperationViewModel() {

    val remote: StateFlow<RemoteProfile?> = repository.remotes
        .map { remotes -> remotes.firstOrNull { it.id == remoteId } }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            repository.remotes.value.firstOrNull { it.id == remoteId }
        )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val catalogBrand: StateFlow<IrBrand?> = remote
        .map { it?.brandIdx }
        .distinctUntilChanged()
        .mapLatest { brandIdx ->
            if (brandIdx == null) {
                null
            } else {
                try {
                    loadBrandsById(setOf(brandIdx))[brandIdx]
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    suspend fun brandsFor(type: ApplianceType): List<IrBrand> = loadBrandsForAppliance(type)

    fun saveCatalogBrand(
        brand: IrBrand,
        onError: (UiText) -> Unit,
        onSaved: () -> Unit
    ) {
        if (!_isSaving.compareAndSet(false, true)) return
        performStorageOperation(
            onError = { err ->
                _isSaving.value = false
                onError(err)
            }
        ) {
            repository.updateBrand(remoteId, brand.canonicalName, brand.brandIdx)
            _isSaving.value = false
            onSaved()
        }
    }

    fun saveCustomBrand(
        brand: String,
        onError: (UiText) -> Unit,
        onSaved: () -> Unit
    ) {
        if (!_isSaving.compareAndSet(false, true)) return
        performStorageOperation(
            onError = { err ->
                _isSaving.value = false
                onError(err)
            }
        ) {
            repository.updateBrand(remoteId, brand.trim(), null)
            _isSaving.value = false
            onSaved()
        }
    }
}
