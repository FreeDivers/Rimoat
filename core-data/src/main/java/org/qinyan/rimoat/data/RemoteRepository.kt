package org.qinyan.rimoat.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.db.LegacyJsonToRoomMigrator
import org.qinyan.rimoat.data.db.LegacyMigrationResult
import org.qinyan.rimoat.data.db.REMOTE_ID_REGEX
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.TrashRemoteEntity
import org.qinyan.rimoat.data.db.getByRemoteIdsGrouped
import org.qinyan.rimoat.data.db.inferAcProtocol
import org.qinyan.rimoat.data.db.insertNewRoomIfAbsent
import org.qinyan.rimoat.data.db.loadProfileById
import org.qinyan.rimoat.data.db.upsertRemoteWithButtons
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.requireUiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

class RemoteRepository(
    internal val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    internal val acSignals: AcSignalEncoder? = null,
    internal val upgradeCatalog: (suspend (RemoteProfile) -> RemoteProfile)? = null
) {
    val appFilesDir: File
        get() = context.filesDir

    private val databaseTarget = RimoatDatabase.resolveTarget(context)
    @VisibleForTesting
    val databaseFile: File = databaseTarget.file

    private val closed = AtomicBoolean(false)
    private val dbLock = Any()
    @Volatile
    private var databaseInstance: RimoatDatabase? = null

    @VisibleForTesting
    var beforeWriteForTest: (() -> Unit)? = null
    @VisibleForTesting
    var afterImportDbCommitForTest: (() -> Unit)? = null
    @VisibleForTesting
    var afterUndoDbCommitForTest: (() -> Unit)? = null
    @VisibleForTesting
    var clockForTest: (() -> Long)? = null

    internal val mutex = Mutex()
    internal val nextInstanceVersion = AtomicLong(1L)
    internal val _instanceVersions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val instanceVersions: StateFlow<Map<String, Long>> = _instanceVersions.asStateFlow()
    private val profileInvalidationListeners = CopyOnWriteArrayList<(Set<String>) -> Unit>()
    private val permanentDeletionListeners = CopyOnWriteArrayList<(Set<String>) -> Unit>()
    internal val _remotes = MutableStateFlow<List<RemoteProfile>>(emptyList())
    val remotes: StateFlow<List<RemoteProfile>> = _remotes.asStateFlow()

    fun remoteInstanceVersion(id: String): Long? = _instanceVersions.value[id]

    fun addProfileInvalidationListener(listener: (Set<String>) -> Unit) {
        profileInvalidationListeners.add(listener)
    }

    fun addPermanentDeletionListener(listener: (Set<String>) -> Unit) {
        permanentDeletionListeners.add(listener)
    }

    fun removePermanentDeletionListener(listener: (Set<String>) -> Unit) {
        permanentDeletionListeners.remove(listener)
    }

    internal fun notifyProfilesInvalidated(ids: Set<String>) {
        if (ids.isNotEmpty()) {
            profileInvalidationListeners.forEach { listener -> listener(ids) }
        }
    }

    internal fun notifyProfilesPermanentlyDeleted(ids: Set<String>) {
        if (ids.isNotEmpty()) {
            val snapshot = ids.toSet()
            permanentDeletionListeners.forEach { listener -> listener(snapshot) }
        }
    }

    private val _errorAppMessage = MutableStateFlow<AppError?>(null)
    val errorAppMessage: StateFlow<AppError?> = _errorAppMessage.asStateFlow()
    private val _errorMessage = MutableStateFlow<UiText?>(null)
    val errorMessage: StateFlow<UiText?> = _errorMessage.asStateFlow()
    internal val _loadError = MutableStateFlow<AppError?>(null)
    val loadError: StateFlow<AppError?> = _loadError.asStateFlow()

    internal fun setRepositoryError(error: AppError?) {
        _errorAppMessage.value = error
        _errorMessage.value = error?.message
    }

    fun clearError() {
        setRepositoryError(null)
    }

    internal val _rooms = MutableStateFlow<List<String>>(emptyList())
    val rooms: StateFlow<List<String>> = _rooms.asStateFlow()

    internal val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val initialLoad = CompletableDeferred<Unit>()
    suspend fun awaitLoaded() {
        initialLoad.await()
    }

    internal val _undoImportStatus = MutableStateFlow<BackupImportUndoStatus>(BackupImportUndoStatus.None)
    val undoImportStatus: StateFlow<BackupImportUndoStatus> = _undoImportStatus.asStateFlow()

    internal val recoverySnapshot: File
        get() = File(File(context.filesDir, "migration"), "before-import.json")

    internal val stagedRecoverySnapshot: File
        get() = File(File(context.filesDir, "migration"), "before-import.staged.json")

    private val exporter = RemoteBackupExporter(this)
    private val importCoordinator = RemoteBackupImportCoordinator(this)

    init {
        scope.coroutineContext[Job]?.let { job ->
            if (!job.isCompleted) {
                job.invokeOnCompletion { close() }
            }
        }
        scope.launch {
            try {
                loadAllRemotes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_remote_load_failed)
                setRepositoryError(err)
                if (_remotes.value.isEmpty()) {
                    _loadError.value = err
                }
            } finally {
                _isLoaded.value = true
                initialLoad.complete(Unit)
            }
        }
    }

    internal fun requireDatabase(): RimoatDatabase {
        databaseInstance?.let { return it }
        return synchronized(dbLock) {
            databaseInstance?.let { return@synchronized it }
            check(!closed.get()) { "RemoteRepository database is closed" }
            RimoatDatabase.build(databaseTarget).also { databaseInstance = it }
        }
    }

    @VisibleForTesting
    fun openDatabaseForTest(): RimoatDatabase = requireDatabase()

    @VisibleForTesting
    suspend fun setTrashDeletedAtForTest(entryId: String, deletedAt: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireDatabase().trashRemoteDao().updateDeletedAt(entryId, deletedAt)
        }
    }

    @VisibleForTesting
    suspend fun setUpdatedAtForTest(id: String, updatedAt: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val updated = requireDatabase().remoteDao().updateUpdatedAt(id, updatedAt)
            if (updated > 0) {
                _remotes.value = _remotes.value
                    .map { if (it.id == id) it.copy(updatedAt = updatedAt) else it }
                    .sortedRemotes()
            }
        }
    }

    @VisibleForTesting
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val instance = synchronized(dbLock) {
            databaseInstance.also { databaseInstance = null }
        }
        instance?.let { runCatching { it.close() } }
    }

    internal suspend fun ensureMigratedLocked(): LegacyMigrationResult =
        LegacyJsonToRoomMigrator.ensureMigrated(
            context = context,
            database = requireDatabase(),
            acSignals = acSignals,
            upgradeCatalog = upgradeCatalog,
            onWarning = ::setRepositoryError
        )

    internal suspend fun refreshRoomsLocked(db: RimoatDatabase): List<String> {
        val merged = mergeOrderedRoomNames(
            dbRooms = db.roomDao().getAllOrdered(),
            remoteRooms = _remotes.value.map { it.room }
        )
        _rooms.value = merged
        return merged
    }

    internal suspend fun loadSingleRemoteOrNull(db: RimoatDatabase, id: String): RemoteProfile? =
        try {
            db.loadProfileById(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    suspend fun loadAllRemotes(): List<RemoteProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            setRepositoryError(null)
            try {
                val migration = ensureMigratedLocked()
                var unreadableRemoteError: AppError? = migration.unreadableRemoteError
                val db = requireDatabase()
                val entities = db.remoteDao().getAll()
                val buttonsByRemoteId = db.remoteButtonDao().getByRemoteIdsGrouped(entities.map { it.id })
                val list = mutableListOf<RemoteProfile>()

                for (entity in entities) {
                    try {
                        val loaded = RemoteEntityMapper.toProfile(
                            entity = entity,
                            buttonEntities = buttonsByRemoteId[entity.id].orEmpty()
                        )
                        val finalProfile = if (entity.id in migration.migratedRemoteIds) {
                            loaded
                        } else {
                            var upgraded = LegacyRemoteMigration.normalizeKeys(
                                LegacyRemoteMigration.upgradeLegacyAc(loaded)
                            )
                            RemoteBackupCodec.validate(upgraded)
                            try {
                                val candidate = upgradeCatalog?.invoke(upgraded) ?: upgraded
                                if (candidate != upgraded) RemoteBackupCodec.validate(candidate)
                                upgraded = candidate
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                setRepositoryError(
                                    AppError.Resource(
                                        UiText.resource(R.string.msg_button_upgrade_failed, loaded.name)
                                    )
                                )
                            }
                            upgraded = inferAcProtocol(upgraded, acSignals)
                            if (upgraded != loaded) {
                                try {
                                    // Write back automatic upgrades without bumping updatedAt.
                                    db.withTransaction {
                                        db.upsertRemoteWithButtons(upgraded)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    setRepositoryError(
                                        AppError.Resource(UiText.Resource(R.string.msg_configuration_upgrade_unsaved))
                                    )
                                }
                            }
                            upgraded
                        }
                        list.add(finalProfile)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        val err = AppError.Resource(UiText.resource(R.string.msg_remote_file_unreadable, entity.id))
                        if (unreadableRemoteError == null) unreadableRemoteError = err
                        setRepositoryError(err)
                    }
                }

                val sorted = list.sortedRemotes()
                val previousById = _remotes.value.associateBy { it.id }
                val previousVersions = _instanceVersions.value
                val nextVersions = HashMap<String, Long>(sorted.size)
                val invalidated = mutableSetOf<String>()
                for (profile in sorted) {
                    val previous = previousById[profile.id]
                    val existingVersion = previousVersions[profile.id]
                    if (previous != null && existingVersion != null &&
                        RemoteAcBaseStamp.from(previous) == RemoteAcBaseStamp.from(profile)
                    ) {
                        nextVersions[profile.id] = existingVersion
                    } else {
                        nextVersions[profile.id] = nextInstanceVersion.getAndIncrement()
                        if (previous != null) invalidated += profile.id
                    }
                }
                invalidated += (previousVersions.keys - nextVersions.keys)
                _instanceVersions.value = nextVersions
                _remotes.value = sorted
                _loadError.value = if (sorted.isEmpty()) unreadableRemoteError else null
                _isLoaded.value = true
                refreshRoomsLocked(db)
                runCatching { importCoordinator.refreshUndoImportStatusLocked(db) }
                    .onFailure { _undoImportStatus.value = BackupImportUndoStatus.Corrupted }
                notifyProfilesInvalidated(invalidated)
                sorted
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.toAppError(R.string.msg_storage_unavailable).wrapped(R.string.msg_remote_load_failed)
                setRepositoryError(err)
                if (_remotes.value.isEmpty()) {
                    _loadError.value = err
                }
                throw e
            }
        }
    }

    fun getRemoteFlow(id: String) = _remotes.map { list ->
        list.find { it.id == id }
    }

    suspend fun getRemote(id: String): RemoteProfile? = _remotes.value.find { it.id == id }

    suspend fun saveRemote(profile: RemoteProfile) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            RemoteBackupCodec.validate(profile)
            val updated = LegacyRemoteMigration.normalizeKeys(profile)
                .copy(updatedAt = System.currentTimeMillis())
            beforeWriteForTest?.invoke()
            val db = requireDatabase()
            db.withTransaction {
                db.upsertRemoteWithButtons(updated)
                if (updated.room.isNotBlank()) {
                    db.roomDao().insertNewRoomIfAbsent(updated.room)
                }
            }
            _instanceVersions.value = _instanceVersions.value + (updated.id to nextInstanceVersion.getAndIncrement())
            _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
            _loadError.value = null
            refreshRoomsLocked(db)
            notifyProfilesInvalidated(setOf(updated.id))
        }
    }

    suspend fun updateButton(
        remoteId: String,
        updatedButton: RemoteButton,
        invalidateConclusion: Boolean = false
    ) = performUpdateButton(remoteId, updatedButton, invalidateConclusion)

    suspend fun updateButtonMatchConclusion(
        remoteId: String,
        buttonId: String,
        outcome: MatchConclusionOutcome,
        provenance: MatchConclusionProvenance = MatchConclusionProvenance.USER_CONFIRMED
    ) = performUpdateButtonMatchConclusion(remoteId, buttonId, outcome, provenance)

    /**
     * Atomically verifies that the target remote and button still exist and match [expectedOriginalButton]
     * before applying a single-button static repair. Preserves remote/button IDs, label, layout, room,
     * favorite, all other buttons, and widget bindings while updating only the target button's signal
     * and user-confirmed valid conclusion.
     */
    suspend fun repairStaticButtonChecked(
        remoteId: String,
        buttonId: String,
        expectedOriginalButton: RemoteButton,
        replacement: StaticButtonRepairReplacement
    ): RemoteProfile = performRepairStaticButtonChecked(remoteId, buttonId, expectedOriginalButton, replacement)

    suspend fun deleteButton(
        remoteId: String,
        buttonId: String,
        cleanedLayout: RemotePanelLayout? = null
    ) = performDeleteButton(remoteId, buttonId, cleanedLayout)

    suspend fun deleteRemote(id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireUiText(id.matches(REMOTE_ID_REGEX), R.string.msg_remote_id_invalid)
            beforeWriteForTest?.invoke()
            val db = requireDatabase()
            db.withTransaction {
                val profile = db.loadProfileById(id) ?: return@withTransaction
                val deletedAt = System.currentTimeMillis()
                // Unique entryId preserves multiple deleted revisions of the same remote ID.
                val entryId = "$id-$deletedAt-${UUID.randomUUID()}"
                db.trashRemoteDao().insert(
                    TrashRemoteEntity(
                        entryId = entryId,
                        remoteId = id,
                        profileJson = RemoteEntityMapper.encodeProfile(profile),
                        deletedAt = deletedAt
                    )
                )
                val removed = db.remoteDao().deleteById(id)
                checkUiText(removed == 1, R.string.msg_delete_failed)
            }
            _instanceVersions.value = _instanceVersions.value - id
            _remotes.value = _remotes.value.filter { it.id != id }
            notifyProfilesInvalidated(setOf(id))
            true
        }
    }

    suspend fun updateAcSettings(id: String, settings: AcSettings) =
        updateAcSettingsChecked(id = id, settings = settings)

    suspend fun updateAcSettingsChecked(
        id: String,
        settings: AcSettings,
        expectedInstanceVersion: Long? = null,
        expectedCurrentSettings: AcSettings? = null
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val current = _remotes.value.find { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            if (expectedInstanceVersion != null && _instanceVersions.value[id] != expectedInstanceVersion) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
            }
            if (expectedCurrentSettings != null && current.acSettings != expectedCurrentSettings) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
            }
            RemoteBackupCodec.validateAcSettings(settings)
            val ts = settings.lastRealSentAtEpochMs.takeIf { it > 0L }
                ?: clockForTest?.invoke()
                ?: System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = requireDatabase().remoteDao().updateAcSettings(
                id = id,
                acSettingsJson = RemoteEntityMapper.encodeAcSettings(settings),
                ts = ts
            )
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(acSettings = settings, lastSentAt = ts)
            _remotes.value = _remotes.value.map { if (it.id == id) updated else it }
        }
    }

    suspend fun calibrateAcSettings(id: String, settings: AcSettings) =
        calibrateAcSettingsChecked(id = id, settings = settings)

    /**
     * Persists locally calibrated AC settings without fabricating or advancing [RemoteProfile.lastSentAt].
     */
    suspend fun calibrateAcSettingsChecked(
        id: String,
        settings: AcSettings,
        expectedInstanceVersion: Long? = null,
        expectedCurrentSettings: AcSettings? = null
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val current = _remotes.value.find { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            if (expectedInstanceVersion != null && _instanceVersions.value[id] != expectedInstanceVersion) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
            }
            if (expectedCurrentSettings != null && current.acSettings != expectedCurrentSettings) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_changed))
            }
            RemoteBackupCodec.validateAcSettings(settings)
            beforeWriteForTest?.invoke()
            val count = requireDatabase().remoteDao().updateAcSettingsOnly(
                id = id,
                acSettingsJson = RemoteEntityMapper.encodeAcSettings(settings)
            )
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(acSettings = settings)
            _remotes.value = _remotes.value.map { if (it.id == id) updated else it }
        }
    }

    suspend fun toggleFavorite(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == id }
                ?: loadSingleRemoteOrNull(db, id)
                ?: return@withLock
            val nextFavorite = !current.isFavorite
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = db.remoteDao().updateFavorite(id, nextFavorite, ts)
            if (count == 0) return@withLock
            val updated = current.copy(isFavorite = nextFavorite, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
        }
    }

    suspend fun updateDetails(id: String, name: String, room: String) = withContext(Dispatchers.IO) {
        requireUiText(
            name.isNotBlank() && name.length <= 100 && room.length <= 60,
            R.string.msg_enter_valid_name_room
        )
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            val trimmedName = name.trim()
            val resolvedRoom = resolveRoomName(room, _rooms.value)
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            db.withTransaction {
                if (resolvedRoom.isNotBlank()) {
                    db.roomDao().insertNewRoomIfAbsent(resolvedRoom)
                }
                val count = db.remoteDao().updateDetails(id, trimmedName, resolvedRoom, ts)
                if (count == 0) {
                    throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
                }
            }
            val updated = current.copy(name = trimmedName, room = resolvedRoom, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
            refreshRoomsLocked(db)
        }
    }

    suspend fun updateName(id: String, name: String) = withContext(Dispatchers.IO) {
        requireUiText(
            name.isNotBlank() && name.length <= 100,
            R.string.msg_enter_valid_name
        )
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            val trimmedName = name.trim()
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = db.remoteDao().updateName(id, trimmedName, ts)
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(name = trimmedName, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
        }
    }

    suspend fun updateRoom(id: String, room: String) = withContext(Dispatchers.IO) {
        requireUiText(
            room.length <= 60,
            R.string.msg_enter_valid_room
        )
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            val resolvedRoom = resolveRoomName(room, _rooms.value)
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            db.withTransaction {
                if (resolvedRoom.isNotBlank()) {
                    db.roomDao().insertNewRoomIfAbsent(resolvedRoom)
                }
                val count = db.remoteDao().updateRoom(id, resolvedRoom, ts)
                if (count == 0) {
                    throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
                }
            }
            val updated = current.copy(room = resolvedRoom, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
            refreshRoomsLocked(db)
        }
    }

    suspend fun updateBrand(id: String, brand: String, brandIdx: Int?) = withContext(Dispatchers.IO) {
        requireUiText(
            brand.length <= 100,
            R.string.msg_enter_valid_brand
        )
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            val trimmedBrand = brand.trim()
            val resolvedBrandIdx = brandIdx.takeIf { trimmedBrand.isNotEmpty() }
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = db.remoteDao().updateBrand(id, trimmedBrand, resolvedBrandIdx, ts)
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(brand = trimmedBrand, brandIdx = resolvedBrandIdx, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
        }
    }

    /**
     * Safely updates an existing remote's [ApplianceType] and linked [DeviceCategory] without modifying
     * saved buttons, IR signals, verification conclusions, or panel layout.
     */
    suspend fun updateApplianceType(id: String, applianceType: ApplianceType): RemoteProfile = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == id }
                ?: loadSingleRemoteOrNull(db, id)
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            val newCategory = applianceType.category
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = db.remoteDao().updateApplianceType(
                id = id,
                applianceType = applianceType.name,
                category = newCategory.name,
                ts = ts
            )
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(
                applianceType = applianceType,
                category = newCategory,
                updatedAt = ts
            )
            if (current.category != newCategory) {
                _instanceVersions.value = _instanceVersions.value + (id to nextInstanceVersion.getAndIncrement())
            }
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
            if (current.category != newCategory) {
                notifyProfilesInvalidated(setOf(id))
            }
            updated
        }
    }

    suspend fun markUsed(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val current = _remotes.value.find { it.id == id } ?: return@withLock
            val ts = System.currentTimeMillis()
            val count = requireDatabase().remoteDao().updateLastUsedAt(id, ts)
            if (count > 0) {
                val updated = current.copy(lastUsedAt = ts)
                _remotes.value = _remotes.value.map { if (it.id == id) updated else it }
            }
        }
    }

    suspend fun deletedEntries(): List<DeletedRemoteEntry> = performDeletedEntries()

    suspend fun deletedRemotes(): List<RemoteProfile> = deletedEntries().map { it.profile }

    suspend fun emptyTrash() = performEmptyTrash()

    /** Remove exactly one trash version by primary key without path interpretation. */
    suspend fun permanentlyDelete(entryId: String) = performPermanentlyDelete(entryId)

    suspend fun restoreDeleted(id: String, entryId: String? = null) = performRestoreDeleted(id, entryId)

    suspend fun exportRemotes(
        id: String? = null,
        preferences: PortablePreferences? = null,
        widgetBindings: List<WidgetBindingSnapshot> = emptyList()
    ): String {
        val scope = if (id == null) {
            BackupExportScope.Full(includePreferences = preferences != null)
        } else {
            BackupExportScope.SingleRemote(remoteId = id, includePreferences = preferences != null)
        }
        return exportBackup(scope, preferences, widgetBindings).text
    }

    suspend fun exportBackup(
        scope: BackupExportScope,
        preferences: PortablePreferences? = null,
        widgetBindings: List<WidgetBindingSnapshot> = emptyList()
    ): ValidatedBackupExport = when (val preflight = prepareBackupExport(scope, preferences, widgetBindings)) {
        is BackupExportPreflight.Ready -> preflight.export
        is BackupExportPreflight.Blocked -> throw BackupExportBlockedException(preflight)
    }

    suspend fun prepareBackupExport(
        scope: BackupExportScope = BackupExportScope.Full(includePreferences = true),
        preferences: PortablePreferences? = null,
        widgetBindings: List<WidgetBindingSnapshot> = emptyList()
    ): BackupExportPreflight = exporter.prepareBackupExport(scope, preferences, widgetBindings)

    suspend fun exportFlipperIr(id: String): String = exporter.exportFlipperIr(id)

    suspend fun importRemotes(profiles: List<RemoteProfile>, mode: ImportMode): Int =
        importBackup(
            RemoteBackup(remotes = profiles),
            emptyMap(),
            copyAll = mode == ImportMode.COPIES
        )

    fun portablePreferences(): PortablePreferences = PortablePreferenceStore.read(context)

    suspend fun readRecoverySnapshot(): RemoteBackup = importCoordinator.readRecoverySnapshot()

    suspend fun refreshUndoImportStatus(): BackupImportUndoStatus = importCoordinator.refreshUndoImportStatus()

    suspend fun prepareUndoLastImport(): BackupImportUndoPreview = importCoordinator.prepareUndoLastImport()

    suspend fun undoLastImport(
        expectedPreview: BackupImportUndoPreview.Ready? = null
    ): BackupImportUndoResult = importCoordinator.undoLastImport(expectedPreview)

    /** Number of profiles written, including copies and replacements. */
    suspend fun importBackup(
        backup: RemoteBackup,
        choices: Map<String, ConflictChoice>,
        preferences: PortablePreferences? = null,
        copyAll: Boolean = false
    ): Int = importBackupWithResult(backup, choices, preferences, copyAll).summary.written

    suspend fun importBackupWithResult(
        backup: RemoteBackup,
        choices: Map<String, ConflictChoice>,
        preferences: PortablePreferences? = null,
        copyAll: Boolean = false
    ): BackupImportResult = importCoordinator.importBackupWithResult(backup, choices, preferences, copyAll)

    suspend fun editRoom(oldName: String?, newName: String?) = performEditRoom(oldName, newName)

    suspend fun reorderRooms(orderedNames: List<String>) = performReorderRooms(orderedNames)

    suspend fun updatePanelLayout(id: String, layout: RemotePanelLayout) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val current = _remotes.value.firstOrNull { it.id == id }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = requireDatabase().remoteDao().updatePanelLayout(
                id = id,
                panelLayoutJson = RemoteEntityMapper.encodePanelLayout(layout),
                ts = ts
            )
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(panelLayout = layout, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != id } + updated).sortedRemotes()
        }
    }

    suspend fun moveToRoom(remoteId: String, room: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val current = _remotes.value.firstOrNull { it.id == remoteId }
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            requireUiText(room.length <= 60, R.string.msg_name_room_invalid)
            requireUiText(room.isBlank() || room in _rooms.value, R.string.msg_room_missing)
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val count = requireDatabase().remoteDao().updateRoom(remoteId, room, ts)
            if (count == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            val updated = current.copy(room = room, updatedAt = ts)
            _remotes.value = (_remotes.value.filter { it.id != remoteId } + updated).sortedRemotes()
        }
    }
}

internal fun List<RemoteProfile>.sortedRemotes(): List<RemoteProfile> = sortedWith(
    compareByDescending<RemoteProfile> { it.isFavorite }
        .thenByDescending { it.updatedAt }
)
