package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.R
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped
import androidx.lifecycle.viewModelScope
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmitterType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import org.qinyan.rimoat.data.db.IrBrand

class RemoteListViewModel(
    private val repository: RemoteRepository,
    val transmitterManager: IrTransmitterManager,
    private val loadBrands: suspend (Set<Int>) -> Map<Int, IrBrand> = { emptyMap() }
) : OperationViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategory = MutableStateFlow<DeviceCategory?>(null)
    val selectedCategory: StateFlow<DeviceCategory?> = _selectedCategory.asStateFlow()

    val transmitterType: StateFlow<TransmitterType> = transmitterManager.transmitterType
    val selectedTransmitterType: StateFlow<TransmitterType?> = transmitterManager.selectedTransmitterType
    val isHardwareReady: StateFlow<Boolean> = transmitterManager.isReady
    val isForceMock: StateFlow<Boolean> = transmitterManager.forceMockMode

    private val _selectedRoom = MutableStateFlow<String?>(null)
    val selectedRoom = _selectedRoom.asStateFlow()
    val rooms = repository.rooms
    val allRemotes = repository.remotes
    val storageError = repository.errorAppMessage
    fun clearStorageError() = repository.clearError()
    fun reportError(message: UiText) = setOperationError(AppError.Resource(message))

    private val _recentFirst = MutableStateFlow(false)
    val recentFirst = _recentFirst.asStateFlow()
    fun selectRoom(room: String?) { _selectedRoom.value = room }
    fun onRoomEdited(oldName: String?, newName: String?) {
        if (oldName != null) _selectedRoom.compareAndSet(oldName, newName)
    }
    fun setRecentFirst(value: Boolean) { _recentFirst.value = value }

    private val categoryLabels = MutableStateFlow<Map<DeviceCategory, String>>(emptyMap())
    fun setCategoryLabels(labels: Map<DeviceCategory, String>) { categoryLabels.value = labels.toMap() }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val catalogBrands = repository.remotes.map { remotes -> remotes.mapNotNull { it.brandIdx }.toSet() }
        .distinctUntilChanged().mapLatest { ids ->
            try { if (ids.isEmpty()) emptyMap() else loadBrands(ids) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { emptyMap() }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val filteredRemotes: StateFlow<List<RemoteProfile>> = combine(
        repository.remotes,
        _selectedCategory, selectedRoom, _recentFirst
    ) { remotes, category, room, recent ->
        remotes.filter { remote ->
            val matchesCategory = category == null || remote.category == category
            matchesCategory && (room == null || remote.room == room)
        }.let { matches ->
            if (recent) matches.sortedByDescending { it.lastUsedAt }
            else matches.sortedWith(compareByDescending<RemoteProfile> { it.isFavorite }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    }.distinctUntilChanged { old, new ->
        old.size == new.size && old.indices.all { i ->
            old[i].copy(lastUsedAt = 0L, lastSentAt = 0L) == new[i].copy(lastUsedAt = 0L, lastSentAt = 0L)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val searchResults: StateFlow<List<RemoteProfile>> = combine(
        repository.remotes,
        _searchQuery,
        categoryLabels,
        catalogBrands
    ) { remotes, query, labels, brands ->
        val trimmed = query.trim()
        remotes.filter { remote ->
            if (trimmed.isEmpty()) return@filter true
            val catalogBrand = brands[remote.brandIdx]
            remote.name.contains(trimmed, ignoreCase = true) ||
                remote.brand.contains(trimmed, ignoreCase = true) ||
                catalogBrand?.nameCn?.contains(trimmed, ignoreCase = true) == true ||
                catalogBrand?.nameEn?.contains(trimmed, ignoreCase = true) == true ||
                remote.room.contains(trimmed, ignoreCase = true) ||
                labels[remote.category]?.contains(trimmed, ignoreCase = true) == true
        }.sortedWith(
            compareByDescending<RemoteProfile> { it.isFavorite }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        )
    }.distinctUntilChanged { old, new ->
        old.size == new.size && old.indices.all { i ->
            old[i].copy(lastUsedAt = 0L, lastSentAt = 0L) == new[i].copy(lastUsedAt = 0L, lastSentAt = 0L)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectCategory(category: DeviceCategory?) {
        _selectedCategory.value = category
    }

    /** Clears any active home search or filter that would hide [profile] upon returning to the list. */
    fun ensureVisibleForCreatedRemote(profile: RemoteProfile) {
        if (_searchQuery.value.isNotBlank()) {
            _searchQuery.value = ""
        }
        val category = _selectedCategory.value
        if (category != null && category != profile.category) {
            _selectedCategory.value = null
        }
        val room = _selectedRoom.value
        if (room != null && room != profile.room) {
            _selectedRoom.value = null
        }
    }

    fun toggleFavorite(remoteId: String) {
        performStorageOperation {
            repository.toggleFavorite(remoteId)
        }
    }

    private val _deletedIds = MutableStateFlow<List<String>>(emptyList())
    val deletedIds: StateFlow<List<String>> = _deletedIds.asStateFlow()
    fun consumeDeleted(ids: List<String>) { _deletedIds.compareAndSet(ids, emptyList()) }
    private val _trashBusy = MutableStateFlow(false)
    val trashBusy = _trashBusy.asStateFlow()
    fun restoreDeleted(ids: List<String>) {
        if (ids.isEmpty() || !_trashBusy.compareAndSet(false, true)) return
        viewModelScope.launch {
            val restored = mutableSetOf<String>()
            try {
                ids.asReversed().forEach { id -> repository.restoreDeleted(id); restored += id }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                setOperationError(e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_operation_failed))
            } finally {
                _deletedIds.update { current -> current.filterNot(restored::contains) }
                _trashBusy.value = false
            }
        }
    }
    fun updateDetails(id: String, name: String, room: String, onError: (UiText) -> Unit, onSaved: () -> Unit) = performStorageOperation(onError) {
        repository.updateDetails(id, name, room); onSaved()
    }
    fun deleteRemote(remoteId: String): Deferred<Boolean> = viewModelScope.async {
        try {
            val removed = repository.deleteRemote(remoteId)
            if (removed) {
                _deletedIds.update { current -> if (remoteId in current) current else current + remoteId }
            }
            removed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setOperationError(
                e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_operation_failed)
            )
            false
        }
    }

}
