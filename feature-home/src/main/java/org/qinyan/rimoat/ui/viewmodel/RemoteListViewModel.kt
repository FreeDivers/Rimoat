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
import org.qinyan.rimoat.data.db.IrRemoteModel

enum class HomeSearchFilter {
    REMOTES,
    ROOMS,
    BRANDS
}

data class RoomSearchResult(
    val name: String,
    val remoteCount: Int
)

private data class HomeSearchLabels(
    val categories: Map<DeviceCategory, String> = emptyMap(),
    val applianceTypes: Map<ApplianceType, String> = emptyMap(),
    val favorite: String = ""
)

private val homeCategoryDisplayOrder = listOf(
    DeviceCategory.TV,
    DeviceCategory.AC,
    DeviceCategory.FAN,
    DeviceCategory.PROJECTOR,
    DeviceCategory.AUDIO,
    DeviceCategory.CUSTOM
)

internal val homeDefaultRemoteComparator: Comparator<RemoteProfile> =
    compareByDescending<RemoteProfile> { it.isFavorite }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.room }
        .thenBy { it.effectiveApplianceType().ordinal }
        .thenBy { it.id }

internal val homeRecentRemoteComparator: Comparator<RemoteProfile> =
    compareByDescending<RemoteProfile> { it.lastUsedAt }
        .then(homeDefaultRemoteComparator)

internal fun matchesHomeFilters(
    remote: RemoteProfile,
    selectedCategory: DeviceCategory?,
    selectedApplianceType: ApplianceType?,
    selectedRoom: String?
): Boolean {
    val matchesType = when {
        selectedApplianceType != null -> remote.effectiveApplianceType() == selectedApplianceType
        selectedCategory != null -> remote.effectiveCategory() == selectedCategory
        else -> true
    }
    return matchesType && (selectedRoom == null || remote.room == selectedRoom)
}

private fun List<RemoteProfile>.specificApplianceTypesByCategory(): Map<DeviceCategory, List<ApplianceType>> =
    asSequence()
        .map { it.effectiveApplianceType() }
        .filter { it.isSpecificSubtype }
        .distinct()
        .sortedBy { it.ordinal }
        .groupBy { it.category }

private fun Map<DeviceCategory, List<ApplianceType>>.flattenInCategoryOrder(): List<ApplianceType> =
    buildList {
        homeCategoryDisplayOrder.forEach { category ->
            this@flattenInCategoryOrder[category]?.let(::addAll)
        }
    }

class RemoteListViewModel(
    private val repository: RemoteRepository,
    val transmitterManager: IrTransmitterManager,
    private val loadBrands: suspend (Set<Int>) -> Map<Int, IrBrand> = { emptyMap() },
    private val searchCatalogBrands: suspend (String, Int) -> List<IrBrand> = { _, _ -> emptyList() },
    private val loadPopularBrands: suspend (Int) -> List<IrBrand> = { emptyList() },
    private val brandSearchDebounceMs: Long = 150L,
    val homeCardSubtitleMode: StateFlow<HomeCardSubtitleMode> =
        MutableStateFlow(HomeCardSubtitleMode.ROOM_AND_BRAND),
    val learnerManager: IrLearnerManager? = null,
    private val searchCatalogModels: suspend (String, Int) -> List<IrRemoteModel> = { _, _ -> emptyList() }
) : OperationViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedSearchFilters = MutableStateFlow<Set<HomeSearchFilter>>(emptySet())
    val selectedSearchFilters: StateFlow<Set<HomeSearchFilter>> = _selectedSearchFilters.asStateFlow()

    private val _selectedSearchApplianceTypes = MutableStateFlow<Set<ApplianceType>>(emptySet())
    val selectedSearchApplianceTypes: StateFlow<Set<ApplianceType>> = _selectedSearchApplianceTypes.asStateFlow()

    private val _activeSearchRoom = MutableStateFlow<String?>(null)
    val activeSearchRoom: StateFlow<String?> = _activeSearchRoom.asStateFlow()

    private val _selectedCategory = MutableStateFlow<DeviceCategory?>(null)
    val selectedCategory: StateFlow<DeviceCategory?> = _selectedCategory.asStateFlow()

    private val _selectedApplianceType = MutableStateFlow<ApplianceType?>(null)
    val selectedApplianceType: StateFlow<ApplianceType?> = _selectedApplianceType.asStateFlow()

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

    val homeHardwareState: StateFlow<HomeHardwareState> by lazy {
        val hardwareFlows: List<Flow<*>> = buildList {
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
        combine(hardwareFlows) {
            computeCurrentHardwareState()
        }.distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), computeCurrentHardwareState())
    }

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

    private val _searchLabels = MutableStateFlow(HomeSearchLabels())

    fun setCategoryLabels(labels: Map<DeviceCategory, String>) {
        val copy = labels.toMap()
        _searchLabels.update { current ->
            val syncedTypes = if (current.applianceTypes.isEmpty()) {
                current.applianceTypes
            } else {
                buildMap {
                    current.applianceTypes.forEach { (type, value) ->
                        if (!type.isSpecificSubtype) {
                            copy[type.category]?.let { put(type, it) }
                        } else {
                            put(type, value)
                        }
                    }
                }
            }
            current.copy(categories = copy, applianceTypes = syncedTypes)
        }
    }

    fun setApplianceTypeLabels(labels: Map<ApplianceType, String>) {
        _searchLabels.update { it.copy(applianceTypes = labels.toMap()) }
    }

    fun setFavoriteLabel(label: String) {
        _searchLabels.update { it.copy(favorite = label) }
    }

    fun setSearchLabels(
        categories: Map<DeviceCategory, String>,
        applianceTypes: Map<ApplianceType, String>,
        favorite: String = ""
    ) {
        _searchLabels.value = HomeSearchLabels(
            categories = categories.toMap(),
            applianceTypes = applianceTypes.toMap(),
            favorite = favorite
        )
    }

    val availableSpecificApplianceTypes: StateFlow<Map<DeviceCategory, List<ApplianceType>>> =
        repository.remotes
            .map { it.specificApplianceTypesByCategory() }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                repository.remotes.value.specificApplianceTypesByCategory()
            )

    val availableSearchApplianceTypes: StateFlow<List<ApplianceType>> =
        availableSpecificApplianceTypes
            .map { it.flattenInCategoryOrder() }
            .distinctUntilChanged()
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5000),
                repository.remotes.value.specificApplianceTypesByCategory().flattenInCategoryOrder()
            )

    private val searchCriteria: Flow<Pair<Set<HomeSearchFilter>, Set<ApplianceType>>> =
        combine(_selectedSearchFilters, _selectedSearchApplianceTypes) { filters, applianceTypes ->
            filters to applianceTypes
        }.distinctUntilChanged()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val catalogBrands = repository.remotes.map { remotes -> remotes.mapNotNull { it.brandIdx }.toSet() }
        .distinctUntilChanged().mapLatest { ids ->
            try { if (ids.isEmpty()) emptyMap() else loadBrands(ids) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { emptyMap() }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val filteredRemotes: StateFlow<List<RemoteProfile>> = combine(
        repository.remotes,
        _selectedCategory,
        _selectedApplianceType,
        selectedRoom,
        _recentFirst
    ) { remotes, category, applianceType, room, recent ->
        remotes.filter { remote ->
            matchesHomeFilters(
                remote = remote,
                selectedCategory = category,
                selectedApplianceType = applianceType,
                selectedRoom = room
            )
        }.sortedWith(if (recent) homeRecentRemoteComparator else homeDefaultRemoteComparator)
    }.distinctUntilChanged { old, new ->
        old.size == new.size && old.indices.all { i ->
            old[i].copy(lastUsedAt = 0L, lastSentAt = 0L) == new[i].copy(lastUsedAt = 0L, lastSentAt = 0L)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val searchResults: StateFlow<List<RemoteProfile>> = combine(
        repository.remotes,
        _searchQuery,
        _searchLabels,
        catalogBrands,
        searchCriteria
    ) { remotes, query, labels, brands, (filters, applianceTypes) ->
        val includeRemotes = (filters.isEmpty() && applianceTypes.isEmpty()) ||
            HomeSearchFilter.REMOTES in filters ||
            applianceTypes.isNotEmpty()
        if (!includeRemotes) return@combine emptyList()
        val trimmed = query.trim()
        val expandedQueries = expandSearchQueries(trimmed)
        val matchedJpIds = matchingJapaneseBrandIds(trimmed)
        remotes.asSequence()
            .filter { remote ->
                val effectiveType = remote.effectiveApplianceType()
                if (applianceTypes.isNotEmpty() && effectiveType !in applianceTypes) {
                    return@filter false
                }
                if (expandedQueries.isEmpty()) return@filter true
                val effectiveCategory = effectiveType.category
                val catalogBrand = brands[remote.brandIdx]
                matchesAnyQuery(remote.name, expandedQueries) ||
                    matchesAnyQuery(remote.brand, expandedQueries) ||
                    matchesAnyQuery(catalogBrand?.nameCn, expandedQueries) ||
                    matchesAnyQuery(catalogBrand?.nameEn, expandedQueries) ||
                    matchesAnyQuery(catalogBrand?.pinyin, expandedQueries) ||
                    matchesAnyQuery(remote.room, expandedQueries) ||
                    matchesAnyQuery(labels.categories[effectiveCategory], expandedQueries) ||
                    matchesAnyQuery(labels.applianceTypes[effectiveType], expandedQueries) ||
                    (remote.isFavorite && matchesAnyQuery(labels.favorite, expandedQueries)) ||
                    (remote.brandIdx?.let { it in matchedJpIds } == true)
            }
            .distinctBy { it.id }
            .sortedWith(homeDefaultRemoteComparator)
            .toList()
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
        searchCriteria
    ) { roomList, remotes, query, (filters, applianceTypes) ->
        val trimmed = query.trim()
        val explicitlyRooms = HomeSearchFilter.ROOMS in filters
        val hasAnyFilter = filters.isNotEmpty() || applianceTypes.isNotEmpty()
        val includeRooms = if (trimmed.isEmpty()) explicitlyRooms else (!hasAnyFilter || explicitlyRooms)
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
        searchCriteria
    ) { trimmed, criteria -> trimmed to criteria }
        .distinctUntilChanged()
        .mapLatest { (trimmed, criteria) ->
            val (filters, applianceTypes) = criteria
            val explicitlyBrands = HomeSearchFilter.BRANDS in filters
            val hasAnyFilter = filters.isNotEmpty() || applianceTypes.isNotEmpty()
            try {
                when {
                    trimmed.isEmpty() && explicitlyBrands -> loadPopularBrands(20)
                    trimmed.isNotEmpty() && (!hasAnyFilter || explicitlyBrands) -> searchCatalogBrands(trimmed, 20)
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

    @OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val catalogModelSearchResults: StateFlow<List<IrRemoteModel>> = combine(
        _searchQuery.map { it.trim() }.distinctUntilChanged().let { flow ->
            if (brandSearchDebounceMs > 0L) {
                flow.debounce { q -> if (q.isEmpty()) 0L else brandSearchDebounceMs }
            } else {
                flow
            }
        },
        searchCriteria
    ) { trimmed, criteria -> trimmed to criteria }
        .distinctUntilChanged()
        .mapLatest { (trimmed, criteria) ->
            val (filters, applianceTypes) = criteria
            val hasAnyFilter = filters.isNotEmpty() || applianceTypes.isNotEmpty()
            val includeModels = trimmed.isNotEmpty() && (
                !hasAnyFilter ||
                    HomeSearchFilter.BRANDS in filters ||
                    HomeSearchFilter.REMOTES in filters ||
                    applianceTypes.isNotEmpty()
                )
            if (!includeModels) return@mapLatest emptyList()
            try {
                val queryLimit = if (applianceTypes.isEmpty()) 12 else 40
                searchCatalogModels(trimmed, queryLimit)
                    .filter { applianceTypes.isEmpty() || it.resolvedApplianceType() in applianceTypes }
                    .take(12)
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
            .sortedWith(homeDefaultRemoteComparator)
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

    fun toggleSearchApplianceType(type: ApplianceType) {
        _activeSearchRoom.value = null
        _selectedSearchApplianceTypes.update { current ->
            if (type in current) current - type else current + type
        }
    }

    fun clearSearchFilters() {
        _selectedSearchFilters.value = emptySet()
        _selectedSearchApplianceTypes.value = emptySet()
        _activeSearchRoom.value = null
    }

    fun clearSearch() {
        _searchQuery.value = ""
        clearSearchFilters()
    }

    fun openSearchRoom(room: String) {
        _activeSearchRoom.value = room
    }

    fun closeSearchRoom() {
        _activeSearchRoom.value = null
    }

    fun selectCategory(category: DeviceCategory?) {
        _selectedCategory.value = category
        _selectedApplianceType.value = null
    }

    fun selectApplianceType(type: ApplianceType?) {
        _selectedApplianceType.value = type
        _selectedCategory.value = type?.category
    }

    fun resetFilters() {
        _selectedRoom.value = null
        _selectedCategory.value = null
        _selectedApplianceType.value = null
        _recentFirst.value = false
    }

    /** Clears any active home search or filter that would hide [profile] upon returning to the list. */
    fun ensureVisibleForCreatedRemote(profile: RemoteProfile) {
        if (_searchQuery.value.isNotBlank()) {
            _searchQuery.value = ""
        }
        val effectiveType = profile.effectiveApplianceType()
        val applianceType = _selectedApplianceType.value
        if (applianceType != null && applianceType != effectiveType) {
            _selectedApplianceType.value = null
        }
        val category = _selectedCategory.value
        if (category != null && category != effectiveType.category) {
            _selectedCategory.value = null
            _selectedApplianceType.value = null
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
    fun updateApplianceType(id: String, applianceType: ApplianceType, onError: (UiText) -> Unit, onSaved: () -> Unit) = performStorageOperation(onError) {
        repository.updateApplianceType(id, applianceType); onSaved()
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
