package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.R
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
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.ui.screens.HomeHardwareState
import org.qinyan.rimoat.ui.screens.resolveHomeHardwareState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import org.qinyan.rimoat.data.db.IrBrand

enum class HomeSearchFilter {
    REMOTES,
    ROOMS,
    BRANDS
}

data class RoomSearchResult(
    val name: String,
    val remoteCount: Int
)

class RemoteListViewModel(
    private val repository: RemoteRepository,
    val transmitterManager: IrTransmitterManager,
    private val loadBrands: suspend (Set<Int>) -> Map<Int, IrBrand> = { emptyMap() },
    private val searchCatalogBrands: suspend (String, Int) -> List<IrBrand> = { _, _ -> emptyList() },
    private val loadPopularBrands: suspend (Int) -> List<IrBrand> = { emptyList() },
    private val brandSearchDebounceMs: Long = 150L,
    val homeCardSubtitleMode: StateFlow<HomeCardSubtitleMode> =
        MutableStateFlow(HomeCardSubtitleMode.ROOM_AND_BRAND),
    val learnerManager: IrLearnerManager? = null
) : OperationViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedSearchFilters = MutableStateFlow<Set<HomeSearchFilter>>(emptySet())
    val selectedSearchFilters: StateFlow<Set<HomeSearchFilter>> = _selectedSearchFilters.asStateFlow()

    private val _activeSearchRoom = MutableStateFlow<String?>(null)
    val activeSearchRoom: StateFlow<String?> = _activeSearchRoom.asStateFlow()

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
    val visibleAllRemotes: StateFlow<List<RemoteProfile>> = repository.remotes
        .distinctUntilChanged { old, new ->
            old.size == new.size && old.indices.all { i ->
                old[i].copy(lastUsedAt = 0L, lastSentAt = 0L) == new[i].copy(lastUsedAt = 0L, lastSentAt = 0L)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), repository.remotes.value)
    val storageError = repository.errorAppMessage
    val isRepositoryLoaded: StateFlow<Boolean> = repository.isLoaded
    val repositoryLoadError: StateFlow<AppError?> = repository.loadError
    fun clearStorageError() = repository.clearError()
    fun reportError(message: UiText) = setOperationError(AppError.Resource(message))
    fun retryLoadRemotes() {
        performStorageOperation {
            repository.loadAllRemotes()
        }
    }
    fun setLearnerForceMockMode(forced: Boolean) {
        learnerManager?.setForceMockMode(forced)
    }
    fun refreshHardware(fromForegroundResume: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            transmitterManager.refreshHardware(fromForegroundResume = fromForegroundResume)
            learnerManager?.scanUsbDevices()
        }
    }

    private fun computeCurrentHardwareState(): HomeHardwareState {
        val audioOutput = transmitterManager.audioTransmitter.output.value
        val rawAvailable = transmitterManager.availableTransmitters.value.map { it.type }.toSet() - TransmitterType.AUDIO
        val availableTypes = if (audioOutput.confirmed) rawAvailable + TransmitterType.AUDIO else rawAvailable
        val learner = learnerManager
        return resolveHomeHardwareState(
            transmitterCheckComplete = transmitterManager.isInitialCheckComplete.value,
            channelChoice = transmitterManager.channelChoice.value,
            activeTransmitterType = transmitterManager.transmitterType.value,
            isActiveTransmitterReady = transmitterManager.isReady.value,
            availableTransmitterTypes = availableTypes,
            usbDevices = transmitterManager.usbDevices.value,
            audioOutput = audioOutput,
            serialSettings = transmitterManager.serialSettings.value,
            serialSettingsLoaded = transmitterManager.serialSettingsLoaded.value,
            learnerCheckComplete = learner?.isInitialCheckComplete?.value
                ?: transmitterManager.isInitialCheckComplete.value,
            hasLearnerManager = learner != null,
            learnerType = learner?.learnerType?.value ?: LearnerType.NONE,
            isLearnerAvailable = learner?.isAvailable?.value ?: false,
            learnerForceMock = learner?.forceMockMode?.value ?: false
        )
    }

    private val hardwareFlows: List<Flow<*>> = buildList {
        add(transmitterManager.isInitialCheckComplete)
        add(transmitterManager.channelChoice)
        add(transmitterManager.transmitterType)
        add(transmitterManager.isReady)
        add(transmitterManager.availableTransmitters)
        add(transmitterManager.usbDevices)
        add(transmitterManager.audioTransmitter.output)
        add(transmitterManager.serialSettings)
        add(transmitterManager.serialSettingsLoaded)
        if (learnerManager != null) {
            add(learnerManager.isInitialCheckComplete)
            add(learnerManager.learnerType)
            add(learnerManager.isAvailable)
            add(learnerManager.forceMockMode)
        }
    }

    val homeHardwareState: StateFlow<HomeHardwareState> = combine(hardwareFlows) {
        computeCurrentHardwareState()
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), computeCurrentHardwareState())

    init {
        if (learnerManager != null) {
            viewModelScope.launch(Dispatchers.IO) {
                transmitterManager.usbDevices.drop(1).collect {
                    learnerManager.scanUsbDevices()
                }
            }
        }
    }

    private val _recentFirst = MutableStateFlow(false)
    val recentFirst = _recentFirst.asStateFlow()
    fun selectRoom(room: String?) { _selectedRoom.value = room }
    fun onRoomEdited(oldName: String?, newName: String?) {
        if (oldName != null) {
            _selectedRoom.compareAndSet(oldName, newName)
            _activeSearchRoom.compareAndSet(oldName, newName)
        }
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
        catalogBrands,
        _selectedSearchFilters
    ) { remotes, query, labels, brands, filters ->
        val includeRemotes = filters.isEmpty() || HomeSearchFilter.REMOTES in filters
        if (!includeRemotes) return@combine emptyList()
        val trimmed = query.trim()
        val expandedQueries = expandSearchQueries(trimmed)
        val matchedJpIds = matchingJapaneseBrandIds(trimmed)
        remotes.filter { remote ->
            if (expandedQueries.isEmpty()) return@filter true
            val catalogBrand = brands[remote.brandIdx]
            matchesAnyQuery(remote.name, expandedQueries) ||
                matchesAnyQuery(remote.brand, expandedQueries) ||
                matchesAnyQuery(catalogBrand?.nameCn, expandedQueries) ||
                matchesAnyQuery(catalogBrand?.nameEn, expandedQueries) ||
                matchesAnyQuery(catalogBrand?.pinyin, expandedQueries) ||
                matchesAnyQuery(remote.room, expandedQueries) ||
                matchesAnyQuery(labels[remote.category], expandedQueries) ||
                (remote.brandIdx?.let { it in matchedJpIds } == true)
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

    val roomSearchResults: StateFlow<List<RoomSearchResult>> = combine(
        repository.rooms,
        repository.remotes,
        _searchQuery,
        _selectedSearchFilters
    ) { roomList, remotes, query, filters ->
        val trimmed = query.trim()
        val explicitlyRooms = HomeSearchFilter.ROOMS in filters
        val includeRooms = if (trimmed.isEmpty()) explicitlyRooms else (filters.isEmpty() || explicitlyRooms)
        if (!includeRooms) return@combine emptyList()
        val expandedQueries = expandSearchQueries(trimmed)
        val counts = remotes.groupingBy { it.room }.eachCount()
        roomList.filter { room ->
            expandedQueries.isEmpty() || matchesAnyQuery(room, expandedQueries)
        }.map { room ->
            RoomSearchResult(name = room, remoteCount = counts[room] ?: 0)
        }
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    @OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val brandSearchResults: StateFlow<List<IrBrand>> = combine(
        _searchQuery.map { it.trim() }.distinctUntilChanged().let { flow ->
            if (brandSearchDebounceMs > 0L) {
                flow.debounce { q -> if (q.isEmpty()) 0L else brandSearchDebounceMs }
            } else {
                flow
            }
        },
        _selectedSearchFilters
    ) { trimmed, filters -> trimmed to filters }
        .distinctUntilChanged()
        .mapLatest { (trimmed, filters) ->
            val explicitlyBrands = HomeSearchFilter.BRANDS in filters
            try {
                when {
                    trimmed.isEmpty() && explicitlyBrands -> loadPopularBrands(20)
                    trimmed.isNotEmpty() && (filters.isEmpty() || explicitlyBrands) -> searchCatalogBrands(trimmed, 20)
                    else -> emptyList()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeRoomRemotes: StateFlow<List<RemoteProfile>> = combine(
        repository.remotes,
        _activeSearchRoom
    ) { remotes, room ->
        if (room == null) return@combine emptyList()
        remotes.filter { it.room == room }
            .sortedWith(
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
        if (_searchQuery.value != query) {
            _searchQuery.value = query
            if (_activeSearchRoom.value != null) {
                _activeSearchRoom.value = null
            }
        }
    }

    fun toggleSearchFilter(filter: HomeSearchFilter) {
        _activeSearchRoom.value = null
        _selectedSearchFilters.update { current ->
            if (filter in current) current - filter else current + filter
        }
    }

    fun clearSearchFilters() {
        _selectedSearchFilters.value = emptySet()
        _activeSearchRoom.value = null
    }

    fun openSearchRoom(room: String) {
        _activeSearchRoom.value = room
    }

    fun closeSearchRoom() {
        _activeSearchRoom.value = null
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
    fun updateName(id: String, name: String, onError: (UiText) -> Unit, onSaved: () -> Unit) = performStorageOperation(onError) {
        repository.updateName(id, name); onSaved()
    }
    fun updateRoom(id: String, room: String, onError: (UiText) -> Unit, onSaved: () -> Unit) = performStorageOperation(onError) {
        repository.updateRoom(id, room); onSaved()
    }
    fun updateBrand(id: String, brand: String, brandIdx: Int?, onError: (UiText) -> Unit, onSaved: () -> Unit) = performStorageOperation(onError) {
        repository.updateBrand(id, brand, brandIdx); onSaved()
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
