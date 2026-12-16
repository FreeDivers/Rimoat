package org.qinyan.rimoat.data

import org.qinyan.rimoat.i18n.R
import android.content.Context
import androidx.room.withTransaction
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
import org.qinyan.rimoat.data.db.RemoteChunkedRow
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.RoomEntity
import org.qinyan.rimoat.data.db.TrashRemoteEntity
import org.qinyan.rimoat.data.db.getByIdChunked
import org.qinyan.rimoat.data.db.inferAcProtocol
import org.qinyan.rimoat.data.db.materializeRow
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.requireUiText
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.uiTextDetail
import org.qinyan.rimoat.i18n.wrapped
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class RemoteRepository(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val acSignals: AcSignalEncoder? = null,
    private val upgradeCatalog: (suspend (RemoteProfile) -> RemoteProfile)? = null
) {
    val appFilesDir: File
        get() = context.filesDir

    private val databaseTarget = RimoatDatabase.resolveTarget(context)
    internal val databaseFile: File = databaseTarget.file

    private val closed = AtomicBoolean(false)
    private val dbLock = Any()
    @Volatile
    private var databaseInstance: RimoatDatabase? = null

    internal var beforeWriteForTest: (() -> Unit)? = null
    internal var afterImportDbCommitForTest: (() -> Unit)? = null
    internal var afterUndoDbCommitForTest: (() -> Unit)? = null
    internal var clockForTest: (() -> Long)? = null

    private val mutex = Mutex()
    private val nextInstanceVersion = AtomicLong(1L)
    private val _instanceVersions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val instanceVersions: StateFlow<Map<String, Long>> = _instanceVersions.asStateFlow()
    private val profileInvalidationListeners = CopyOnWriteArrayList<(Set<String>) -> Unit>()
    private val permanentDeletionListeners = CopyOnWriteArrayList<(Set<String>) -> Unit>()
    private val _remotes = MutableStateFlow<List<RemoteProfile>>(emptyList())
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

    private fun notifyProfilesInvalidated(ids: Set<String>) {
        if (ids.isNotEmpty()) {
            profileInvalidationListeners.forEach { listener -> listener(ids) }
        }
    }

    private fun notifyProfilesPermanentlyDeleted(ids: Set<String>) {
        if (ids.isNotEmpty()) {
            val snapshot = ids.toSet()
            permanentDeletionListeners.forEach { listener -> listener(snapshot) }
        }
    }

    private val _errorAppMessage = MutableStateFlow<AppError?>(null)
    val errorAppMessage: StateFlow<AppError?> = _errorAppMessage.asStateFlow()
    private val _errorMessage = MutableStateFlow<UiText?>(null)
    val errorMessage: StateFlow<UiText?> = _errorMessage.asStateFlow()
    private val _loadError = MutableStateFlow<AppError?>(null)
    val loadError: StateFlow<AppError?> = _loadError.asStateFlow()

    private fun setRepositoryError(error: AppError?) {
        _errorAppMessage.value = error
        _errorMessage.value = error?.message
    }

    fun clearError() { setRepositoryError(null) }

    private val _rooms = MutableStateFlow<List<String>>(emptyList())
    val rooms: StateFlow<List<String>> = _rooms.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val initialLoad = CompletableDeferred<Unit>()
    suspend fun awaitLoaded() { initialLoad.await() }

    private val _undoImportStatus = MutableStateFlow<BackupImportUndoStatus>(BackupImportUndoStatus.None)
    val undoImportStatus: StateFlow<BackupImportUndoStatus> = _undoImportStatus.asStateFlow()

    private val recoverySnapshot: File
        get() = File(File(context.filesDir, "migration"), "before-import.json")

    private val stagedRecoverySnapshot: File
        get() = File(File(context.filesDir, "migration"), "before-import.staged.json")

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

    private fun requireDatabase(): RimoatDatabase {
        databaseInstance?.let { return it }
        return synchronized(dbLock) {
            databaseInstance?.let { return@synchronized it }
            check(!closed.get()) { "RemoteRepository database is closed" }
            RimoatDatabase.build(databaseTarget).also { databaseInstance = it }
        }
    }

    internal fun openDatabaseForTest(): RimoatDatabase = requireDatabase()

    internal suspend fun setTrashDeletedAtForTest(entryId: String, deletedAt: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireDatabase().trashRemoteDao().updateDeletedAt(entryId, deletedAt)
        }
    }

    internal suspend fun setUpdatedAtForTest(id: String, updatedAt: Long) = withContext(Dispatchers.IO) {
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

    internal fun close() {
        if (!closed.compareAndSet(false, true)) return
        val instance = synchronized(dbLock) {
            databaseInstance.also { databaseInstance = null }
        }
        instance?.let { runCatching { it.close() } }
    }

    private suspend fun ensureMigratedLocked(): LegacyMigrationResult =
        LegacyJsonToRoomMigrator.ensureMigrated(
            context = context,
            database = requireDatabase(),
            acSignals = acSignals,
            upgradeCatalog = upgradeCatalog,
            onWarning = ::setRepositoryError
        )

    private suspend fun refreshRoomsLocked(db: RimoatDatabase): List<String> {
        val merged = (db.roomDao().getAllNames() + _remotes.value.map { it.room })
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
        _rooms.value = merged
        return merged
    }

    private suspend fun loadSingleRemoteOrNull(db: RimoatDatabase, id: String): RemoteProfile? =
        try {
            db.remoteDao().getByIdChunked(id)?.let(RemoteEntityMapper::toProfile)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun List<RemoteProfile>.sortedRemotes(): List<RemoteProfile> = sortedWith(
        compareByDescending<RemoteProfile> { it.isFavorite }
            .thenByDescending { it.updatedAt }
    )

    suspend fun loadAllRemotes(): List<RemoteProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            setRepositoryError(null)
            try {
                val migration = ensureMigratedLocked()
                var unreadableRemoteError: AppError? = migration.unreadableRemoteError
                val db = requireDatabase()
                val rows = db.remoteDao().getAllChunkedRows()
                val list = mutableListOf<RemoteProfile>()

                for (row in rows) {
                    try {
                        val entity = db.remoteDao().materializeRow(row)
                        val loaded = RemoteEntityMapper.toProfile(entity)
                        val finalProfile = if (row.id in migration.migratedRemoteIds) {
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
                                    db.remoteDao().upsert(RemoteEntityMapper.toEntity(upgraded))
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
                        val err = AppError.Resource(UiText.resource(R.string.msg_remote_file_unreadable, row.id))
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
                runCatching { refreshUndoImportStatusLocked(db) }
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
                db.remoteDao().upsert(RemoteEntityMapper.toEntity(updated))
                if (updated.room.isNotBlank()) {
                    db.roomDao().insertIgnore(RoomEntity(name = updated.room))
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
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == remoteId }
                ?: loadSingleRemoteOrNull(db, remoteId)
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing_save_button))

            val updatedButtons = current.buttons.toMutableList()
            val index = updatedButtons.indexOfFirst { it.id == updatedButton.id }
            val existing = if (index >= 0) updatedButtons[index] else null
            val signalChanged = invalidateConclusion ||
                existing == null ||
                current.signalVersionFor(existing) != current.signalVersionFor(updatedButton)
            val resolvedButton = if (signalChanged) {
                updatedButton.copy(matchConclusion = null)
            } else {
                val preservedConclusion = updatedButton.matchConclusion ?: existing.matchConclusion
                updatedButton.copy(matchConclusion = preservedConclusion)
            }
            if (index >= 0) {
                updatedButtons[index] = resolvedButton
            } else {
                updatedButtons.add(resolvedButton)
            }
            val baseProfile = if (signalChanged) {
                current.withoutVerifiedButtons(listOfNotNull(existing, resolvedButton))
            } else {
                LegacyRemoteMigration.normalizeKeys(current)
            }
            val candidate = baseProfile.copy(
                buttons = updatedButtons.map { button ->
                    if (button.key != null) button
                    else button.copy(key = baseProfile.buttons.firstOrNull { it.id == button.id }?.key)
                }
            )
            RemoteBackupCodec.validate(candidate)
            val ts = System.currentTimeMillis()
            val updated = LegacyRemoteMigration.normalizeKeys(candidate).copy(updatedAt = ts)
            beforeWriteForTest?.invoke()
            val rowsUpdated = db.remoteDao().updateButtonsAndMetadata(
                id = updated.id,
                buttonsJson = RemoteEntityMapper.encodeButtons(updated.buttons),
                verifiedFunctionsJson = RemoteEntityMapper.encodeVerifiedFunctions(updated.verifiedFunctions),
                keySchemaVersion = updated.keySchemaVersion,
                panelLayoutJson = RemoteEntityMapper.encodePanelLayout(updated.panelLayout),
                applianceType = updated.applianceType?.name,
                brandIdx = updated.brandIdx,
                ts = ts
            )
            if (rowsUpdated == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing_save_button))
            }
            _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
            if (updated.room.isNotBlank() && updated.room !in _rooms.value) {
                refreshRoomsLocked(db)
            }
        }
    }

    suspend fun updateButtonMatchConclusion(
        remoteId: String,
        buttonId: String,
        outcome: MatchConclusionOutcome,
        provenance: MatchConclusionProvenance = MatchConclusionProvenance.USER_CONFIRMED
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val current = _remotes.value.find { it.id == remoteId }
                ?: loadSingleRemoteOrNull(db, remoteId)
                ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing_save_button))
            if (current.buttons.none { it.id == buttonId }) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing_save_button))
            }
            val candidate = current.withUpdatedButtonConclusion(buttonId, outcome, provenance)
            RemoteBackupCodec.validate(candidate)
            val ts = System.currentTimeMillis()
            val updated = LegacyRemoteMigration.normalizeKeys(candidate).copy(updatedAt = ts)
            beforeWriteForTest?.invoke()
            val rowsUpdated = db.remoteDao().updateButtonsAndMetadata(
                id = updated.id,
                buttonsJson = RemoteEntityMapper.encodeButtons(updated.buttons),
                verifiedFunctionsJson = RemoteEntityMapper.encodeVerifiedFunctions(updated.verifiedFunctions),
                keySchemaVersion = updated.keySchemaVersion,
                panelLayoutJson = RemoteEntityMapper.encodePanelLayout(updated.panelLayout),
                applianceType = updated.applianceType?.name,
                brandIdx = updated.brandIdx,
                ts = ts
            )
            if (rowsUpdated == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing_save_button))
            }
            _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
        }
    }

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
    ): RemoteProfile = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val inMemory = if (_isLoaded.value) {
                _remotes.value.find { it.id == remoteId }
            } else {
                _remotes.value.find { it.id == remoteId } ?: loadSingleRemoteOrNull(db, remoteId)
            } ?: throw ButtonRepairConflictException(
                kind = ButtonRepairConflictKind.REMOTE_DELETED,
                uiText = UiText.Resource(R.string.button_repair_conflict_remote_deleted)
            )
            // Validate pre-repair snapshot before touching disk or opening a write transaction.
            inMemory.withRepairedStaticButton(
                buttonId = buttonId,
                expectedOriginalButton = expectedOriginalButton,
                replacement = replacement
            )
            val ts = System.currentTimeMillis()
            beforeWriteForTest?.invoke()
            val updated = db.withTransaction {
                val persisted = loadSingleRemoteOrNull(db, remoteId)
                    ?: throw ButtonRepairConflictException(
                        kind = ButtonRepairConflictKind.REMOTE_DELETED,
                        uiText = UiText.Resource(R.string.button_repair_conflict_remote_deleted)
                    )
                val repaired = persisted.withRepairedStaticButton(
                    buttonId = buttonId,
                    expectedOriginalButton = expectedOriginalButton,
                    replacement = replacement
                ).copy(updatedAt = ts)
                val rowsUpdated = db.remoteDao().updateButtonsAndMetadata(
                    id = repaired.id,
                    buttonsJson = RemoteEntityMapper.encodeButtons(repaired.buttons),
                    verifiedFunctionsJson = RemoteEntityMapper.encodeVerifiedFunctions(repaired.verifiedFunctions),
                    keySchemaVersion = repaired.keySchemaVersion,
                    panelLayoutJson = RemoteEntityMapper.encodePanelLayout(repaired.panelLayout),
                    applianceType = repaired.applianceType?.name,
                    brandIdx = repaired.brandIdx,
                    ts = ts
                )
                if (rowsUpdated == 0) {
                    throw ButtonRepairConflictException(
                        kind = ButtonRepairConflictKind.REMOTE_DELETED,
                        uiText = UiText.Resource(R.string.button_repair_conflict_remote_deleted)
                    )
                }
                repaired
            }
            _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
            if (updated.room.isNotBlank() && updated.room !in _rooms.value) {
                refreshRoomsLocked(db)
            }
            updated
        }
    }

    suspend fun deleteRemote(id: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireUiText(id.matches(REMOTE_ID_REGEX), R.string.msg_remote_id_invalid)
            beforeWriteForTest?.invoke()
            val db = requireDatabase()
            db.withTransaction {
                val existing = db.remoteDao().getByIdChunked(id) ?: return@withTransaction
                val profile = RemoteEntityMapper.toProfile(existing)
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
                    db.roomDao().insertIgnore(RoomEntity(name = resolvedRoom))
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
                    db.roomDao().insertIgnore(RoomEntity(name = resolvedRoom))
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

    suspend fun deletedEntries(): List<DeletedRemoteEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireDatabase().trashRemoteDao().deletedEntries()
        }
    }

    suspend fun deletedRemotes(): List<RemoteProfile> = deletedEntries().map { it.profile }

    suspend fun emptyTrash() = withContext(Dispatchers.IO) {
        val permanentlyRemovedIds = mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            beforeWriteForTest?.invoke()
            db.withTransaction {
                val trashedRemoteIds = db.trashRemoteDao().getAllDistinctRemoteIds()
                db.trashRemoteDao().deleteAll()
                if (trashedRemoteIds.isEmpty()) {
                    emptySet()
                } else {
                    val activeIds = db.remoteDao().getAllIds().toSet()
                    trashedRemoteIds.filterTo(LinkedHashSet()) { it !in activeIds }
                }
            }
        }
        notifyProfilesPermanentlyDeleted(permanentlyRemovedIds)
    }

    /** Remove exactly one trash version by primary key without path interpretation. */
    suspend fun permanentlyDelete(entryId: String) = withContext(Dispatchers.IO) {
        val permanentlyRemovedIds = mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val remoteId = db.trashRemoteDao().getRemoteIdByEntryId(entryId)
                ?: throw UiTextException(UiText.Resource(R.string.msg_trash_remote_missing))
            beforeWriteForTest?.invoke()
            db.withTransaction {
                val deleted = db.trashRemoteDao().deleteByEntryId(entryId)
                if (deleted != 1) {
                    throw UiTextException(UiText.Resource(R.string.msg_trash_remote_missing))
                }
                val stillReferenced = db.remoteDao().existsById(remoteId) ||
                    db.trashRemoteDao().existsByRemoteId(remoteId)
                if (stillReferenced) emptySet() else setOf(remoteId)
            }
        }
        notifyProfilesPermanentlyDeleted(permanentlyRemovedIds)
    }

    suspend fun restoreDeleted(id: String, entryId: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireUiText(id.matches(REMOTE_ID_REGEX), R.string.msg_remote_id_invalid)
            val db = requireDatabase()
            val candidate = db.trashRemoteDao().findCandidate(id, entryId)
                ?: throw UiTextException(UiText.Resource(R.string.msg_trash_remote_missing))
            checkUiText(
                _remotes.value.none { it.id == id } && !db.remoteDao().existsById(id),
                R.string.msg_trash_existing_id
            )
            // Keep catalog upgrades outside the SQLite write transaction.
            val upgraded = upgradeCatalog?.invoke(candidate.profile) ?: candidate.profile
            val normalized = LegacyRemoteMigration.normalizeKeys(upgraded)
                .copy(updatedAt = System.currentTimeMillis())
            RemoteBackupCodec.validate(normalized)
            checkUiText(
                _remotes.value.none { it.id == normalized.id } && !db.remoteDao().existsById(normalized.id),
                R.string.msg_trash_existing_id
            )
            beforeWriteForTest?.invoke()
            db.withTransaction {
                checkUiText(!db.remoteDao().existsById(normalized.id), R.string.msg_trash_existing_id)
                if (!db.trashRemoteDao().existsByEntryId(candidate.entryId)) {
                    throw UiTextException(UiText.Resource(R.string.msg_trash_remote_missing))
                }
                db.remoteDao().insert(RemoteEntityMapper.toEntity(normalized))
                if (normalized.room.isNotBlank()) {
                    db.roomDao().insertIgnore(RoomEntity(name = normalized.room))
                }
                val removed = db.trashRemoteDao().deleteByEntryId(candidate.entryId)
                checkUiText(removed == 1, R.string.msg_restore_cleanup_failed)
            }
            _instanceVersions.value = _instanceVersions.value + (normalized.id to nextInstanceVersion.getAndIncrement())
            _remotes.value = (_remotes.value.filter { it.id != normalized.id } + normalized).sortedRemotes()
            _loadError.value = null
            refreshRoomsLocked(db)
            notifyProfilesInvalidated(setOf(normalized.id))
        }
    }

    private data class StorageExportSnapshot(
        val readableProfiles: List<RemoteProfile>,
        val rooms: List<String>,
        val unreadableRecords: List<UnreadableRemoteRecord>
    )

    private data class PackedBackupBatch(
        val remotes: List<RemoteProfile>,
        val rooms: List<String>,
        val preferences: PortablePreferences?,
        val utf8ByteCount: Int
    )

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
    ): BackupExportPreflight = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val exportedPreferences = preferences ?: if (scope.includePreferences) portablePreferences() else null
            when (scope) {
                is BackupExportScope.SingleRemote -> prepareSingleRemoteExportLocked(
                    db = db,
                    scope = scope,
                    preferences = exportedPreferences,
                    widgetBindings = widgetBindings
                )
                is BackupExportScope.Full -> prepareCollectionExportLocked(
                    db = db,
                    scope = scope,
                    preferences = exportedPreferences,
                    allowIncompleteStorage = false,
                    widgetBindings = widgetBindings
                )
                is BackupExportScope.Room -> prepareCollectionExportLocked(
                    db = db,
                    scope = scope,
                    preferences = exportedPreferences,
                    allowIncompleteStorage = scope.allowIncompleteStorage,
                    widgetBindings = widgetBindings
                )
                is BackupExportScope.Subset -> prepareCollectionExportLocked(
                    db = db,
                    scope = scope,
                    preferences = exportedPreferences,
                    allowIncompleteStorage = scope.allowIncompleteStorage,
                    widgetBindings = widgetBindings
                )
            }
        }
    }

    private suspend fun materializeExportProfileLocked(
        db: RimoatDatabase,
        row: RemoteChunkedRow
    ): RemoteProfile {
        val entity = db.remoteDao().materializeRow(row)
        val loaded = RemoteEntityMapper.toProfile(entity)
        var normalized = LegacyRemoteMigration.normalizeKeys(LegacyRemoteMigration.upgradeLegacyAc(loaded))
        RemoteBackupCodec.validate(normalized)
        normalized = inferAcProtocol(normalized, acSignals)
        RemoteBackupCodec.validate(normalized)
        return normalized
    }

    private suspend fun readStorageForExportLocked(db: RimoatDatabase): StorageExportSnapshot {
        val rows = db.remoteDao().getAllChunkedRows()
        val readable = mutableListOf<RemoteProfile>()
        val unreadable = mutableListOf<UnreadableRemoteRecord>()
        for (row in rows) {
            try {
                readable += materializeExportProfileLocked(db, row)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unreadable += UnreadableRemoteRecord(
                    id = row.id,
                    displayName = row.name.takeIf { it.isNotBlank() },
                    source = UnreadableRecordSource.DATABASE
                )
            }
        }
        val legacyRemotesDir = File(context.filesDir, "remotes")
        if (legacyRemotesDir.isDirectory) {
            val leftover = legacyRemotesDir.listFiles { file ->
                file.isFile && file.name.endsWith(".json") && file.name != ".import-pending.json"
            }.orEmpty().sortedBy { it.name }
            for (file in leftover) {
                unreadable += UnreadableRemoteRecord(
                    id = file.name,
                    displayName = null,
                    source = UnreadableRecordSource.LEGACY_FILE
                )
            }
        }
        val sortedReadable = readable.sortedRemotes()
        val mergedRooms = (db.roomDao().getAllNames() + sortedReadable.map { it.room })
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
        return StorageExportSnapshot(
            readableProfiles = sortedReadable,
            rooms = mergedRooms,
            unreadableRecords = unreadable
        )
    }

    private suspend fun prepareSingleRemoteExportLocked(
        db: RimoatDatabase,
        scope: BackupExportScope.SingleRemote,
        preferences: PortablePreferences?,
        widgetBindings: List<WidgetBindingSnapshot> = emptyList()
    ): BackupExportPreflight {
        val row = db.remoteDao().getChunkedRowById(scope.remoteId)
            ?: throw UiTextException(UiText.Resource(R.string.msg_no_remotes_export))
        val profile = try {
            materializeExportProfileLocked(db, row)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val record = UnreadableRemoteRecord(
                id = row.id,
                displayName = row.name.takeIf { it.isNotBlank() },
                source = UnreadableRecordSource.DATABASE
            )
            return BackupExportPreflight.Blocked(
                requestedScope = scope,
                summary = UiText.Resource(R.string.backup_export_summary_single_unreadable),
                issues = listOf(BackupExportIssue.UnreadableRecords(listOf(record), readableCount = 0)),
                options = emptyList(),
                unreadableRecords = listOf(record),
                readableRemoteCount = 0
            )
        }
        val candidate = RemoteBackup(
            remotes = listOf(profile),
            rooms = listOf(profile.room).filter { it.isNotBlank() },
            preferences = preferences,
            widgetBindings = widgetBindings
        )
        return try {
            BackupExportPreflight.Ready(RemoteBackupCodec.encodeValidatedExport(candidate))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val encodedBytes = runCatching {
                RemoteBackupCodec.encode(candidate).toByteArray(Charsets.UTF_8).size
            }.getOrDefault(0)
            if (encodedBytes > RemoteBackupCodec.MAX_BYTES) {
                BackupExportPreflight.Blocked(
                    requestedScope = scope,
                    summary = UiText.resource(
                        R.string.backup_export_summary_single_too_large,
                        formatMegabytesUiText(encodedBytes),
                        formatMaxMegabytesUiText()
                    ),
                    issues = listOf(
                        BackupExportIssue.PayloadTooLarge(
                            actualBytes = encodedBytes,
                            maxBytes = RemoteBackupCodec.MAX_BYTES,
                            oversizedRemoteIds = listOf(profile.id)
                        )
                    ),
                    options = emptyList(),
                    oversizedRemoteNames = listOf(profile.name),
                    readableRemoteCount = 1
                )
            } else {
                val detail = e.uiTextDetail(R.string.msg_backup_format_unsupported)
                BackupExportPreflight.Blocked(
                    requestedScope = scope,
                    summary = detail,
                    issues = listOf(BackupExportIssue.InvalidContent(detail)),
                    options = emptyList(),
                    readableRemoteCount = 1
                )
            }
        }
    }

    private suspend fun prepareCollectionExportLocked(
        db: RimoatDatabase,
        scope: BackupExportScope,
        preferences: PortablePreferences?,
        allowIncompleteStorage: Boolean,
        widgetBindings: List<WidgetBindingSnapshot> = emptyList()
    ): BackupExportPreflight {
        val snapshot = readStorageForExportLocked(db)
        val selectedProfiles: List<RemoteProfile>
        val selectedRooms: List<String>
        when (scope) {
            is BackupExportScope.Full -> {
                selectedProfiles = snapshot.readableProfiles
                selectedRooms = snapshot.rooms
            }
            is BackupExportScope.Room -> {
                selectedProfiles = snapshot.readableProfiles.filter { it.room == scope.room }
                selectedRooms = listOf(scope.room).filter { it.isNotBlank() }
            }
            is BackupExportScope.Subset -> {
                val byId = snapshot.readableProfiles.associateBy { it.id }
                selectedProfiles = scope.remoteIds.mapNotNull { byId[it] }
                selectedRooms = (scope.rooms + selectedProfiles.map { it.room })
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()
            }
            is BackupExportScope.SingleRemote -> error("Single remote scope is handled separately")
        }

        val issues = mutableListOf<BackupExportIssue>()
        val hasBlockingUnreadable = !allowIncompleteStorage && snapshot.unreadableRecords.isNotEmpty()
        if (hasBlockingUnreadable) {
            issues += BackupExportIssue.UnreadableRecords(
                records = snapshot.unreadableRecords,
                readableCount = selectedProfiles.size
            )
        }

        val usedRooms = selectedProfiles.map { it.room }.filter { it.isNotBlank() }.distinct().sorted()
        if (selectedProfiles.size > RemoteBackupCodec.MAX_PROFILES) {
            issues += BackupExportIssue.TooManyRemotes(selectedProfiles.size, RemoteBackupCodec.MAX_PROFILES)
        }
        if (selectedRooms.size > RemoteBackupCodec.MAX_ROOMS) {
            issues += BackupExportIssue.TooManyRooms(
                actualCount = selectedRooms.size,
                maxCount = RemoteBackupCodec.MAX_ROOMS,
                usedRoomCount = usedRooms.size
            )
        }

        val withinCounts = selectedProfiles.size <= RemoteBackupCodec.MAX_PROFILES &&
            selectedRooms.size <= RemoteBackupCodec.MAX_ROOMS
        if (withinCounts) {
            val candidate = RemoteBackup(
                remotes = selectedProfiles,
                rooms = selectedRooms,
                preferences = preferences,
                widgetBindings = widgetBindings
            )
            if (issues.isEmpty()) {
                try {
                    return BackupExportPreflight.Ready(RemoteBackupCodec.encodeValidatedExport(candidate))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val encodedBytes = runCatching {
                        RemoteBackupCodec.encode(candidate).toByteArray(Charsets.UTF_8).size
                    }.getOrDefault(0)
                    if (encodedBytes > RemoteBackupCodec.MAX_BYTES) {
                        issues += BackupExportIssue.PayloadTooLarge(
                            actualBytes = encodedBytes,
                            maxBytes = RemoteBackupCodec.MAX_BYTES
                        )
                    } else {
                        issues += BackupExportIssue.InvalidContent(
                            e.uiTextDetail(R.string.msg_backup_format_unsupported)
                        )
                    }
                }
            } else {
                val encodedBytes = runCatching {
                    RemoteBackupCodec.encode(candidate).toByteArray(Charsets.UTF_8).size
                }.getOrDefault(0)
                if (encodedBytes > RemoteBackupCodec.MAX_BYTES) {
                    issues += BackupExportIssue.PayloadTooLarge(
                        actualBytes = encodedBytes,
                        maxBytes = RemoteBackupCodec.MAX_BYTES
                    )
                }
            }
        }

        val (options, oversizedProfiles) = buildActionableExportOptions(
            profiles = selectedProfiles,
            allRooms = selectedRooms,
            preferences = preferences,
            unreadableRecords = snapshot.unreadableRecords
        )
        val enrichedIssues = if (oversizedProfiles.isEmpty()) {
            issues
        } else {
            val oversizedIds = oversizedProfiles.map { it.id }
            val hasPayloadIssue = issues.any { it is BackupExportIssue.PayloadTooLarge }
            if (hasPayloadIssue) {
                issues.map { issue ->
                    if (issue is BackupExportIssue.PayloadTooLarge) {
                        issue.copy(oversizedRemoteIds = oversizedIds)
                    } else issue
                }
            } else {
                val largestBytes = oversizedProfiles.maxOf {
                    RemoteBackupCodec.encodedSingleProfileBackupUtf8Size(it)
                }
                issues + BackupExportIssue.PayloadTooLarge(
                    actualBytes = largestBytes,
                    maxBytes = RemoteBackupCodec.MAX_BYTES,
                    oversizedRemoteIds = oversizedIds
                )
            }
        }

        return BackupExportPreflight.Blocked(
            requestedScope = scope,
            summary = primaryBlockedSummary(enrichedIssues),
            issues = enrichedIssues,
            options = options,
            unreadableRecords = snapshot.unreadableRecords,
            oversizedRemoteNames = oversizedProfiles.map { it.name },
            readableRemoteCount = selectedProfiles.size
        )
    }

    private fun buildActionableExportOptions(
        profiles: List<RemoteProfile>,
        allRooms: List<String>,
        preferences: PortablePreferences?,
        unreadableRecords: List<UnreadableRemoteRecord>
    ): Pair<List<BackupExportOption>, List<RemoteProfile>> {
        val validAllRooms = allRooms.filter { it.isNotBlank() && it.length <= 60 }.distinct().sorted()
        val hasUnreadable = unreadableRecords.isNotEmpty()
        val unreadableCount = unreadableRecords.size
        val (batches, oversizedProfiles) = packValidatedBatches(profiles, validAllRooms, preferences)
        val fittingProfiles = if (oversizedProfiles.isEmpty()) {
            profiles
        } else {
            val oversizedIds = oversizedProfiles.mapTo(HashSet()) { it.id }
            profiles.filter { it.id !in oversizedIds }
        }
        val usedRooms = fittingProfiles.map { it.room }
            .filter { it.isNotBlank() && it.length <= 60 }
            .distinct()
            .sorted()

        val options = mutableListOf<BackupExportOption>()

        // When room count alone exceeds 500, offer exporting remotes with only their used rooms in one file.
        if (validAllRooms.size > RemoteBackupCodec.MAX_ROOMS &&
            fittingProfiles.size <= RemoteBackupCodec.MAX_PROFILES &&
            usedRooms.size <= RemoteBackupCodec.MAX_ROOMS &&
            (fittingProfiles.isNotEmpty() || preferences != null)
        ) {
            val usedRoomsExport = runCatching {
                RemoteBackupCodec.encodeValidatedExport(
                    RemoteBackup(
                        remotes = fittingProfiles,
                        rooms = usedRooms,
                        preferences = preferences
                    )
                )
            }.getOrNull()
            if (usedRoomsExport != null) {
                options += BackupExportOption(
                    id = "omit_unused_rooms",
                    kind = BackupExportOptionKind.OMIT_UNUSED_ROOMS,
                    scope = BackupExportScope.Subset(
                        remoteIds = fittingProfiles.map { it.id },
                        rooms = usedRooms,
                        includePreferences = preferences != null,
                        allowIncompleteStorage = hasUnreadable
                    ),
                    suggestedFileName = "Rimoat-backup-used-rooms.json",
                    remoteCount = fittingProfiles.size,
                    roomCount = usedRooms.size,
                    estimatedBytes = usedRoomsExport.utf8ByteCount,
                    includesPreferences = preferences != null,
                    unreadableExcludedCount = unreadableCount
                )
            }
        }

        if (batches.size == 1 && hasUnreadable && oversizedProfiles.isEmpty()) {
            val batch = batches.single()
            if (batch.remotes.isNotEmpty() || batch.rooms.isNotEmpty() || batch.preferences != null) {
                options += BackupExportOption(
                    id = "readable_subset",
                    kind = BackupExportOptionKind.READABLE_SUBSET,
                    scope = BackupExportScope.Subset(
                        remoteIds = batch.remotes.map { it.id },
                        rooms = batch.rooms,
                        includePreferences = batch.preferences != null,
                        allowIncompleteStorage = true
                    ),
                    suggestedFileName = "Rimoat-backup-partial.json",
                    remoteCount = batch.remotes.size,
                    roomCount = batch.rooms.size,
                    estimatedBytes = batch.utf8ByteCount,
                    includesPreferences = batch.preferences != null,
                    unreadableExcludedCount = unreadableCount
                )
            }
        } else if (batches.size > 1 || (batches.size == 1 && oversizedProfiles.isNotEmpty())) {
            batches.forEachIndexed { index, batch ->
                val partNumber = index + 1
                options += BackupExportOption(
                    id = "batch_${partNumber}_of_${batches.size}",
                    kind = BackupExportOptionKind.BATCH_PART,
                    scope = BackupExportScope.Subset(
                        remoteIds = batch.remotes.map { it.id },
                        rooms = batch.rooms,
                        includePreferences = batch.preferences != null,
                        allowIncompleteStorage = hasUnreadable
                    ),
                    suggestedFileName = if (batches.size == 1) {
                        "Rimoat-backup-partial.json"
                    } else {
                        "Rimoat-backup-part${partNumber}of${batches.size}.json"
                    },
                    remoteCount = batch.remotes.size,
                    roomCount = batch.rooms.size,
                    estimatedBytes = batch.utf8ByteCount,
                    partIndex = partNumber,
                    partTotal = batches.size,
                    includesPreferences = batch.preferences != null,
                    unreadableExcludedCount = unreadableCount
                )
            }
        }

        val byRoomGroups = fittingProfiles
            .filter { it.room.isNotBlank() && it.room.length <= 60 }
            .groupBy { it.room }
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, List<RemoteProfile>>> { it.value.size }.thenBy { it.key })
            .take(MAX_ROOM_EXPORT_OPTIONS)
        for ((roomName, roomProfiles) in byRoomGroups) {
            if (roomProfiles.size > RemoteBackupCodec.MAX_PROFILES) continue
            val validatedRoom = runCatching {
                RemoteBackupCodec.encodeValidatedExport(
                    RemoteBackup(
                        remotes = roomProfiles,
                        rooms = listOf(roomName),
                        preferences = null
                    )
                )
            }.getOrNull() ?: continue
            options += BackupExportOption(
                id = "room:$roomName",
                kind = BackupExportOptionKind.BY_ROOM,
                scope = BackupExportScope.Room(
                    room = roomName,
                    includePreferences = false,
                    allowIncompleteStorage = hasUnreadable
                ),
                suggestedFileName = roomBackupFileName(roomName),
                remoteCount = roomProfiles.size,
                roomCount = 1,
                estimatedBytes = validatedRoom.utf8ByteCount,
                roomName = roomName,
                includesPreferences = false,
                unreadableExcludedCount = unreadableCount
            )
        }

        return options to oversizedProfiles
    }

    private fun packValidatedBatches(
        profiles: List<RemoteProfile>,
        allValidRooms: List<String>,
        preferences: PortablePreferences?
    ): Pair<List<PackedBackupBatch>, List<RemoteProfile>> {
        val oversized = mutableListOf<RemoteProfile>()
        val fitting = mutableListOf<RemoteProfile>()
        val estimatedCosts = HashMap<String, Int>(profiles.size)

        for (profile in profiles) {
            val fastEstimate = estimateProfileBytes(profile)
            if (fastEstimate >= RemoteBackupCodec.MAX_BYTES / 4) {
                val singleBytes = RemoteBackupCodec.encodedSingleProfileBackupUtf8Size(profile)
                if (singleBytes > RemoteBackupCodec.MAX_BYTES) {
                    oversized += profile
                    continue
                }
                estimatedCosts[profile.id] = singleBytes
            } else {
                estimatedCosts[profile.id] = fastEstimate
            }
            fitting += profile
        }

        val batches = mutableListOf<PackedBackupBatch>()
        val coveredRooms = LinkedHashSet<String>()
        var preferencesAttached = preferences == null
        var cursor = 0

        while (cursor < fitting.size) {
            val batchRemotes = mutableListOf<RemoteProfile>()
            val batchRooms = LinkedHashSet<String>()
            var estBytes = 512
            val batchStart = cursor
            val tryPrefs = preferences.takeIf { !preferencesAttached }

            while (cursor < fitting.size && batchRemotes.size < RemoteBackupCodec.MAX_PROFILES) {
                val next = fitting[cursor]
                val nextRoom = next.room.takeIf { it.isNotBlank() && it.length <= 60 }
                val additionalRoom = if (nextRoom != null && nextRoom !in batchRooms) 1 else 0
                if (batchRooms.size + additionalRoom > RemoteBackupCodec.MAX_ROOMS) break
                val itemCost = estimatedCosts[next.id] ?: estimateProfileBytes(next)
                if (batchRemotes.isNotEmpty() && estBytes + itemCost > RemoteBackupCodec.MAX_BYTES - BATCH_SIZE_MARGIN_BYTES) {
                    break
                }
                batchRemotes += next
                if (nextRoom != null) batchRooms += nextRoom
                estBytes += itemCost
                cursor++
            }

            val candidateRooms = batchRooms.sorted()
            val validated = tryValidateBatch(batchRemotes, candidateRooms, tryPrefs)
            if (validated != null) {
                if (tryPrefs != null) preferencesAttached = true
                coveredRooms += candidateRooms
                batches += PackedBackupBatch(batchRemotes.toList(), candidateRooms, tryPrefs, validated.utf8ByteCount)
                continue
            }

            if (batchRemotes.size == 1) {
                val withoutPrefs = if (tryPrefs != null) {
                    tryValidateBatch(batchRemotes, candidateRooms, null)
                } else null
                if (withoutPrefs != null) {
                    coveredRooms += candidateRooms
                    batches += PackedBackupBatch(batchRemotes.toList(), candidateRooms, null, withoutPrefs.utf8ByteCount)
                } else {
                    oversized += batchRemotes.single()
                }
                continue
            }

            // Binary-search the largest prefix that satisfies exact UTF-8 byte & import validation limits.
            var low = 1
            var high = batchRemotes.size - 1
            var bestCount = 0
            var bestExport: ValidatedBackupExport? = null
            var bestPrefs: PortablePreferences? = null
            var bestRooms: List<String> = emptyList()
            while (low <= high) {
                val mid = (low + high) ushr 1
                val prefix = batchRemotes.subList(0, mid)
                val prefixRooms = prefix.map { it.room }.filter { it.isNotBlank() && it.length <= 60 }.distinct().sorted()
                val resWithPrefs = tryValidateBatch(prefix, prefixRooms, tryPrefs)
                val res = resWithPrefs ?: if (tryPrefs != null) tryValidateBatch(prefix, prefixRooms, null) else null
                if (res != null) {
                    bestCount = mid
                    bestExport = res
                    bestPrefs = if (resWithPrefs != null) tryPrefs else null
                    bestRooms = prefixRooms
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            if (bestCount > 0 && bestExport != null) {
                if (bestPrefs != null) preferencesAttached = true
                coveredRooms += bestRooms
                batches += PackedBackupBatch(
                    remotes = batchRemotes.subList(0, bestCount).toList(),
                    rooms = bestRooms,
                    preferences = bestPrefs,
                    utf8ByteCount = bestExport.utf8ByteCount
                )
                cursor = batchStart + bestCount
            } else {
                oversized += batchRemotes.first()
                cursor = batchStart + 1
            }
        }

        val remainingUnusedRooms = ArrayDeque(allValidRooms.filter { it !in coveredRooms })
        for (index in batches.indices) {
            if (remainingUnusedRooms.isEmpty()) break
            val existing = batches[index]
            val roomSlots = RemoteBackupCodec.MAX_ROOMS - existing.rooms.size
            if (roomSlots <= 0) continue
            val candidateExtra = mutableListOf<String>()
            repeat(minOf(roomSlots, remainingUnusedRooms.size)) {
                candidateExtra += remainingUnusedRooms.removeFirst()
            }
            val mergedRooms = (existing.rooms + candidateExtra).distinct().sorted()
            val mergedExport = tryValidateBatch(existing.remotes, mergedRooms, existing.preferences)
            if (mergedExport != null) {
                batches[index] = existing.copy(rooms = mergedRooms, utf8ByteCount = mergedExport.utf8ByteCount)
            } else {
                var low = 1
                var high = candidateExtra.size - 1
                var bestCount = 0
                var bestExport: ValidatedBackupExport? = null
                var bestRooms: List<String> = existing.rooms
                while (low <= high) {
                    val mid = (low + high) ushr 1
                    val attemptRooms = (existing.rooms + candidateExtra.subList(0, mid)).distinct().sorted()
                    val attemptExport = tryValidateBatch(existing.remotes, attemptRooms, existing.preferences)
                    if (attemptExport != null) {
                        bestCount = mid
                        bestExport = attemptExport
                        bestRooms = attemptRooms
                        low = mid + 1
                    } else {
                        high = mid - 1
                    }
                }
                if (bestCount > 0 && bestExport != null) {
                    batches[index] = existing.copy(rooms = bestRooms, utf8ByteCount = bestExport.utf8ByteCount)
                }
                for (i in candidateExtra.lastIndex downTo bestCount) {
                    remainingUnusedRooms.addFirst(candidateExtra[i])
                }
            }
        }

        while (remainingUnusedRooms.isNotEmpty()) {
            val chunk = mutableListOf<String>()
            repeat(minOf(RemoteBackupCodec.MAX_ROOMS, remainingUnusedRooms.size)) {
                chunk += remainingUnusedRooms.removeFirst()
            }
            val tryPrefs = preferences.takeIf { !preferencesAttached }
            val validated = tryValidateBatch(emptyList(), chunk, tryPrefs)
                ?: if (tryPrefs != null) tryValidateBatch(emptyList(), chunk, null) else null
            if (validated != null) {
                val attached = tryPrefs != null && validated.backup.preferences != null
                if (attached) preferencesAttached = true
                batches += PackedBackupBatch(
                    remotes = emptyList(),
                    rooms = chunk,
                    preferences = if (attached) tryPrefs else null,
                    utf8ByteCount = validated.utf8ByteCount
                )
            } else {
                // Shrink room-only batch if UTF-8 size ever exceeds MAX_BYTES.
                val half = (chunk.size / 2).coerceAtLeast(1)
                val firstHalf = chunk.subList(0, half)
                for (i in chunk.lastIndex downTo half) {
                    remainingUnusedRooms.addFirst(chunk[i])
                }
                val reduced = tryValidateBatch(emptyList(), firstHalf, null) ?: break
                batches += PackedBackupBatch(emptyList(), firstHalf.toList(), null, reduced.utf8ByteCount)
            }
        }

        return batches to oversized
    }

    private fun tryValidateBatch(
        remotes: List<RemoteProfile>,
        rooms: List<String>,
        preferences: PortablePreferences?
    ): ValidatedBackupExport? = runCatching {
        RemoteBackupCodec.encodeValidatedExport(
            RemoteBackup(
                remotes = remotes,
                rooms = rooms,
                preferences = preferences
            )
        )
    }.getOrNull()

    private fun estimateProfileBytes(profile: RemoteProfile): Int {
        val textBytes = (profile.id.length + profile.name.length + profile.brand.length + profile.room.length) * 3
        val buttonBytes = profile.buttons.sumOf { button ->
            256 + (button.id.length + button.label.length) * 3 +
                button.rawPattern.size * 12 +
                button.alternateRawPattern.size * 12
        }
        return 512 + textBytes + buttonBytes
    }

    private fun primaryBlockedSummary(issues: List<BackupExportIssue>): UiText {
        issues.firstIsInstanceOrNull<BackupExportIssue.UnreadableRecords>()?.let { unreadable ->
            return UiText.plural(
                R.plurals.backup_export_summary_unreadable,
                unreadable.unreadableCount,
                unreadable.unreadableCount
            )
        }
        issues.firstIsInstanceOrNull<BackupExportIssue.TooManyRemotes>()?.let { limit ->
            return UiText.resource(R.string.backup_export_summary_remote_limit, limit.actualCount, limit.maxCount)
        }
        issues.firstIsInstanceOrNull<BackupExportIssue.TooManyRooms>()?.let { limit ->
            return UiText.resource(R.string.backup_export_summary_room_limit, limit.actualCount, limit.maxCount)
        }
        issues.firstIsInstanceOrNull<BackupExportIssue.PayloadTooLarge>()?.let { large ->
            return UiText.resource(
                R.string.backup_export_summary_size_limit,
                formatMegabytesUiText(large.actualBytes),
                formatMaxMegabytesUiText()
            )
        }
        issues.firstIsInstanceOrNull<BackupExportIssue.InvalidContent>()?.let { invalid ->
            return invalid.detail
        }
        return UiText.Resource(R.string.msg_backup_split_needed)
    }

    private inline fun <reified T> List<*>.firstIsInstanceOrNull(): T? = firstOrNull { it is T } as? T

    private fun formatMegabytesUiText(bytes: Int): UiText {
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        val rounded = if (bytes > RemoteBackupCodec.MAX_BYTES) {
            kotlin.math.max(8.01, kotlin.math.ceil(mb * 100.0) / 100.0)
        } else {
            mb
        }
        return UiText.resource(R.string.backup_export_size_mb, String.format(Locale.US, "%.2f", rounded))
    }

    private fun formatMaxMegabytesUiText(): UiText =
        UiText.resource(R.string.backup_export_size_mb, "8")

    private fun roomBackupFileName(roomName: String): String {
        val safe = roomName
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .take(32)
            .ifBlank { "room" }
        return "Rimoat-backup-$safe.json"
    }

    suspend fun exportFlipperIr(id: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val row = db.remoteDao().getChunkedRowById(id)
                ?: throw UiTextException(UiText.Resource(R.string.msg_no_remotes_export))
            val profile = try {
                materializeExportProfileLocked(db, row)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw UiTextException(UiText.Resource(R.string.backup_export_summary_single_unreadable), e)
            }
            FlipperIrExporter.encode(profile).also { encoded ->
                checkUiText(
                    encoded.toByteArray(Charsets.UTF_8).size <= RemoteBackupCodec.MAX_BYTES,
                    R.string.msg_backup_split_needed
                )
                val decoded = IrFileImporter.decode(encoded, "export.ir")
                RemoteBackupCodec.validateBackup(decoded.backup)
            }
        }
    }

    private companion object {
        const val BATCH_SIZE_MARGIN_BYTES = 32 * 1024
        const val MAX_ROOM_EXPORT_OPTIONS = 8
    }

    suspend fun importRemotes(profiles: List<RemoteProfile>, mode: ImportMode): Int =
        importBackup(
            RemoteBackup(remotes = profiles),
            emptyMap(),
            copyAll = mode == ImportMode.COPIES
        )

    fun portablePreferences(): PortablePreferences = PortablePreferenceStore.read(context)

    suspend fun readRecoverySnapshot(): RemoteBackup = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            reconcileRecoverySnapshotLocked(db)
            checkUiText(recoverySnapshot.exists(), R.string.migration_no_snapshot)
            RemoteBackupCodec.decodeRecoverySnapshot(recoverySnapshot.readText(Charsets.UTF_8))
        }
    }

    suspend fun refreshUndoImportStatus(): BackupImportUndoStatus = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            refreshUndoImportStatusLocked(requireDatabase())
        }
    }

    suspend fun prepareUndoLastImport(): BackupImportUndoPreview = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            buildUndoPreviewLocked(requireDatabase())
        }
    }

    suspend fun undoLastImport(
        expectedPreview: BackupImportUndoPreview.Ready? = null
    ): BackupImportUndoResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            val preview = when (val current = buildUndoPreviewLocked(db)) {
                is BackupImportUndoPreview.Ready -> current
                BackupImportUndoPreview.None ->
                    throw UiTextException(UiText.Resource(R.string.backup_undo_unavailable))
                is BackupImportUndoPreview.LegacyUnscoped ->
                    throw UiTextException(UiText.Resource(R.string.backup_undo_legacy_unscoped_error))
                is BackupImportUndoPreview.Corrupted ->
                    throw UiTextException(current.detail)
                BackupImportUndoPreview.UncommittedOrMismatched ->
                    throw UiTextException(UiText.Resource(R.string.backup_undo_snapshot_uncommitted))
            }
            if (expectedPreview != null && !preview.matchesActionScope(expectedPreview)) {
                throw UiTextException(UiText.Resource(R.string.backup_undo_state_changed))
            }
            checkUiText(preview.canCommit, R.string.backup_undo_nothing_safe)
            preview.remotesToRestore.forEach(RemoteBackupCodec::validate)

            val currentPreferences = portablePreferences()
            beforeWriteForTest?.invoke()

            val removedRooms = db.commitBackupImportUndo(context, preview, currentPreferences)
            afterUndoDbCommitForTest?.invoke()

            runCatching { recoverySnapshot.delete() }
            runCatching { stagedRecoverySnapshot.delete() }

            val restoredById = preview.remotesToRestore.associateBy { it.id }
            val removedIds = preview.remotesToRemove.mapTo(HashSet()) { it.id }
            val affectedIds = restoredById.keys + removedIds
            val updatedVersions = _instanceVersions.value.toMutableMap()
            for (id in removedIds) {
                updatedVersions.remove(id)
            }
            for (id in restoredById.keys) {
                updatedVersions[id] = nextInstanceVersion.getAndIncrement()
            }
            _instanceVersions.value = updatedVersions
            val nextRemotes = (_remotes.value.filter { it.id !in affectedIds } + preview.remotesToRestore).sortedRemotes()
            _remotes.value = nextRemotes
            if (nextRemotes.isNotEmpty()) {
                _loadError.value = null
            }
            refreshRoomsLocked(db)
            _undoImportStatus.value = BackupImportUndoStatus.None
            notifyProfilesInvalidated(affectedIds)

            BackupImportUndoResult(
                transactionId = preview.transactionId,
                remotesRestored = preview.remotesToRestore.size,
                addedRemotesRemoved = preview.addedToRemoveCount,
                copiedRemotesRemoved = preview.copiedToRemoveCount,
                roomsRemoved = removedRooms.size,
                preferencesRestored = preview.preferencesToRestore?.hasAny() == true,
                restoredPreferenceFields = preview.restoredPreferenceFields,
                skippedConflicts = preview.conflicts
            )
        }
    }

    private fun replaceSnapshotAtomically(source: File, target: File) {
        if (android.os.Build.VERSION.SDK_INT in 1..25) {
            if (!source.renameTo(target)) {
                AtomicLocalFile.write(target, source.readText(Charsets.UTF_8))
                source.delete()
            }
        } else {
            java.nio.file.Files.move(
                source.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private suspend fun reconcileRecoverySnapshotLocked(db: RimoatDatabase) {
        val metaValue = db.storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
        if (stagedRecoverySnapshot.exists()) {
            val stagedDoc = runCatching {
                RemoteBackupCodec.decodeRecoverySnapshotDocument(stagedRecoverySnapshot.readText(Charsets.UTF_8))
            }.getOrNull()
            val stagedTxId = stagedDoc?.undoRecord?.transactionId
            if (stagedTxId != null && metaValue == stagedTxId) {
                replaceSnapshotAtomically(stagedRecoverySnapshot, recoverySnapshot)
            } else {
                stagedRecoverySnapshot.delete()
            }
        }
        if (recoverySnapshot.exists() && metaValue != null && metaValue.startsWith(UNDONE_TX_PREFIX)) {
            val undoneTxId = metaValue.removePrefix(UNDONE_TX_PREFIX)
            val activeDoc = runCatching {
                RemoteBackupCodec.decodeRecoverySnapshotDocument(recoverySnapshot.readText(Charsets.UTF_8))
            }.getOrNull()
            if (activeDoc?.undoRecord?.transactionId == undoneTxId) {
                recoverySnapshot.delete()
            }
        }
    }

    private suspend fun refreshUndoImportStatusLocked(db: RimoatDatabase): BackupImportUndoStatus {
        reconcileRecoverySnapshotLocked(db)
        if (!recoverySnapshot.exists()) {
            return BackupImportUndoStatus.None.also { _undoImportStatus.value = it }
        }
        val doc = try {
            RemoteBackupCodec.decodeRecoverySnapshotDocument(recoverySnapshot.readText(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return BackupImportUndoStatus.Corrupted.also { _undoImportStatus.value = it }
        }
        val record = doc.undoRecord ?: return BackupImportUndoStatus.LegacyUnscoped(doc.exportedAt).also {
            _undoImportStatus.value = it
        }
        val storedTxId = db.storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
        val status = when (storedTxId) {
            "$UNDONE_TX_PREFIX${record.transactionId}" -> {
                recoverySnapshot.delete()
                BackupImportUndoStatus.None
            }
            record.transactionId -> BackupImportUndoStatus.Available(
                transactionId = record.transactionId,
                committedAt = record.committedAt,
                overwrittenCount = record.overwrittenRemotes.size,
                addedCount = record.addedRemotes.count { !it.wasCopy },
                copiedCount = record.addedRemotes.count { it.wasCopy },
                addedRoomCount = record.addedRooms.size,
                preferencesChanged = record.appliedPreferences?.hasAny() == true
            )
            else -> BackupImportUndoStatus.UncommittedOrMismatched
        }
        _undoImportStatus.value = status
        return status
    }

    private suspend fun buildUndoPreviewLocked(db: RimoatDatabase): BackupImportUndoPreview {
        reconcileRecoverySnapshotLocked(db)
        if (!recoverySnapshot.exists()) {
            _undoImportStatus.value = BackupImportUndoStatus.None
            return BackupImportUndoPreview.None
        }
        val doc = try {
            RemoteBackupCodec.decodeRecoverySnapshotDocument(recoverySnapshot.readText(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _undoImportStatus.value = BackupImportUndoStatus.Corrupted
            return BackupImportUndoPreview.Corrupted(e.uiTextDetail(R.string.backup_undo_snapshot_corrupted))
        }
        val record = doc.undoRecord ?: run {
            _undoImportStatus.value = BackupImportUndoStatus.LegacyUnscoped(doc.exportedAt)
            return BackupImportUndoPreview.LegacyUnscoped(
                snapshotAt = doc.exportedAt,
                snapshotRemoteCount = doc.remotes.size,
                snapshotRoomCount = doc.rooms.size
            )
        }
        val storedTxId = db.storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
        if (storedTxId == "$UNDONE_TX_PREFIX${record.transactionId}") {
            recoverySnapshot.delete()
            _undoImportStatus.value = BackupImportUndoStatus.None
            return BackupImportUndoPreview.None
        }
        if (storedTxId != record.transactionId) {
            _undoImportStatus.value = BackupImportUndoStatus.UncommittedOrMismatched
            return BackupImportUndoPreview.UncommittedOrMismatched
        }

        val currentRows = db.remoteDao().getAllChunkedRows()
        val currentRowsById = currentRows.associateBy { it.id }
        val snapshotRemotesById = doc.remotes.associateBy { it.id }
        val deletedSinceImportIds = db.trashRemoteDao().getAllChunkedRows()
            .filter { it.deletedAt >= record.committedAt }
            .mapTo(HashSet()) { it.remoteId }

        val remotesToRestore = mutableListOf<RemoteProfile>()
        val expectedFingerprints = linkedMapOf<String, String>()
        val conflicts = mutableListOf<BackupImportUndoConflict>()

        for (entry in record.overwrittenRemotes) {
            if (!entry.beforeAvailable) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.OVERWRITTEN_BEFORE_UNAVAILABLE,
                    remoteId = entry.id,
                    displayName = entry.afterName
                )
                continue
            }
            val beforeProfile = snapshotRemotesById[entry.id]
            if (beforeProfile == null) {
                _undoImportStatus.value = BackupImportUndoStatus.Corrupted
                return BackupImportUndoPreview.Corrupted(UiText.Resource(R.string.backup_undo_snapshot_corrupted))
            }
            val currentRow = currentRowsById[entry.id]
            if (currentRow == null) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_DELETED,
                    remoteId = entry.id,
                    displayName = entry.beforeName
                )
                continue
            }
            val currentProfile = try {
                RemoteEntityMapper.toProfile(db.remoteDao().materializeRow(currentRow))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.UNREADABLE_CURRENT_RECORD,
                    remoteId = entry.id,
                    displayName = currentRow.name.ifBlank { entry.afterName }
                )
                continue
            }
            val currentFp = RemoteBackupCodec.profileUndoFingerprint(currentProfile)
            if (currentFp == entry.afterFingerprint) {
                remotesToRestore += beforeProfile
                expectedFingerprints[entry.id] = entry.afterFingerprint
            } else {
                val isCollision = entry.id in deletedSinceImportIds ||
                    (entry.afterCategory != null && currentProfile.category != entry.afterCategory)
                conflicts += BackupImportUndoConflict(
                    kind = if (isCollision) BackupImportUndoConflictKind.ID_COLLISION
                    else BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_EDITED,
                    remoteId = entry.id,
                    displayName = currentProfile.name.ifBlank { entry.afterName }
                )
            }
        }

        val remotesToRemove = mutableListOf<AddedRemoteUndoEntry>()
        for (entry in record.addedRemotes) {
            val currentRow = currentRowsById[entry.id]
            if (currentRow == null) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.ADDED_REMOTE_DELETED,
                    remoteId = entry.id,
                    displayName = entry.name
                )
                continue
            }
            val currentProfile = try {
                RemoteEntityMapper.toProfile(db.remoteDao().materializeRow(currentRow))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.UNREADABLE_CURRENT_RECORD,
                    remoteId = entry.id,
                    displayName = currentRow.name.ifBlank { entry.name }
                )
                continue
            }
            val currentFp = RemoteBackupCodec.profileUndoFingerprint(currentProfile)
            if (currentFp == entry.committedFingerprint) {
                remotesToRemove += entry
                expectedFingerprints[entry.id] = entry.committedFingerprint
            } else {
                val isCollision = entry.id in deletedSinceImportIds ||
                    (entry.category != null && currentProfile.category != entry.category)
                conflicts += BackupImportUndoConflict(
                    kind = if (isCollision) BackupImportUndoConflictKind.ID_COLLISION
                    else BackupImportUndoConflictKind.ADDED_REMOTE_EDITED,
                    remoteId = entry.id,
                    displayName = currentProfile.name.ifBlank { entry.name }
                )
            }
        }

        val restoreById = remotesToRestore.associateBy { it.id }
        val removeIds = remotesToRemove.mapTo(HashSet()) { it.id }
        val roomsStillUsed = HashSet<String>()
        for (row in currentRows) {
            if (row.id in removeIds) continue
            val effectiveRoom = restoreById[row.id]?.room ?: row.room
            if (effectiveRoom.isNotBlank()) roomsStillUsed += effectiveRoom
        }
        val currentDbRooms = db.roomDao().getAllNames().toSet()
        val roomsToRemove = mutableListOf<String>()
        for (roomName in record.addedRooms) {
            when {
                roomName !in currentDbRooms -> conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.ROOM_ALREADY_REMOVED,
                    roomName = roomName
                )
                roomName in roomsStillUsed -> conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.ROOM_IN_USE,
                    roomName = roomName
                )
                else -> roomsToRemove += roomName
            }
        }

        val currentPrefs = portablePreferences()
        val prevPrefs = record.previousPreferences
        val appliedPrefs = record.appliedPreferences
        val restoredFields = mutableListOf<UndoPreferenceField>()
        var restoreDynamic: Boolean? = null
        var restorePureBlack: Boolean? = null
        var restoreVolume: Boolean? = null
        var restoreSubtitle: HomeCardSubtitleMode? = null

        if (prevPrefs != null && appliedPrefs != null) {
            if (appliedPrefs.dynamicColors != null && prevPrefs.dynamicColors != null) {
                if (currentPrefs.dynamicColors == appliedPrefs.dynamicColors) {
                    restoreDynamic = prevPrefs.dynamicColors
                    restoredFields += UndoPreferenceField.DYNAMIC_COLORS
                } else {
                    conflicts += BackupImportUndoConflict(
                        kind = BackupImportUndoConflictKind.PREFERENCE_CHANGED,
                        preferenceField = UndoPreferenceField.DYNAMIC_COLORS
                    )
                }
            }
            if (appliedPrefs.pureBlack != null && prevPrefs.pureBlack != null) {
                if (currentPrefs.pureBlack == appliedPrefs.pureBlack) {
                    restorePureBlack = prevPrefs.pureBlack
                    restoredFields += UndoPreferenceField.PURE_BLACK
                } else {
                    conflicts += BackupImportUndoConflict(
                        kind = BackupImportUndoConflictKind.PREFERENCE_CHANGED,
                        preferenceField = UndoPreferenceField.PURE_BLACK
                    )
                }
            }
            if (appliedPrefs.volumeKeyMapping != null && prevPrefs.volumeKeyMapping != null) {
                if (currentPrefs.volumeKeyMapping == appliedPrefs.volumeKeyMapping) {
                    restoreVolume = prevPrefs.volumeKeyMapping
                    restoredFields += UndoPreferenceField.VOLUME_KEY_MAPPING
                } else {
                    conflicts += BackupImportUndoConflict(
                        kind = BackupImportUndoConflictKind.PREFERENCE_CHANGED,
                        preferenceField = UndoPreferenceField.VOLUME_KEY_MAPPING
                    )
                }
            }
            if (appliedPrefs.homeCardSubtitleMode != null && prevPrefs.homeCardSubtitleMode != null) {
                if (currentPrefs.homeCardSubtitleMode == appliedPrefs.homeCardSubtitleMode) {
                    restoreSubtitle = prevPrefs.homeCardSubtitleMode
                    restoredFields += UndoPreferenceField.HOME_CARD_SUBTITLE_MODE
                } else {
                    conflicts += BackupImportUndoConflict(
                        kind = BackupImportUndoConflictKind.PREFERENCE_CHANGED,
                        preferenceField = UndoPreferenceField.HOME_CARD_SUBTITLE_MODE
                    )
                }
            }
        }
        val prefsToRestore = PortablePreferences(
            dynamicColors = restoreDynamic,
            pureBlack = restorePureBlack,
            volumeKeyMapping = restoreVolume,
            homeCardSubtitleMode = restoreSubtitle
        ).takeIf { it.hasAny() }

        _undoImportStatus.value = BackupImportUndoStatus.Available(
            transactionId = record.transactionId,
            committedAt = record.committedAt,
            overwrittenCount = record.overwrittenRemotes.size,
            addedCount = record.addedRemotes.count { !it.wasCopy },
            copiedCount = record.addedRemotes.count { it.wasCopy },
            addedRoomCount = record.addedRooms.size,
            preferencesChanged = record.appliedPreferences?.hasAny() == true
        )

        return BackupImportUndoPreview.Ready(
            transactionId = record.transactionId,
            committedAt = record.committedAt,
            remotesToRestore = remotesToRestore,
            remotesToRemove = remotesToRemove,
            roomsToRemove = roomsToRemove,
            preferencesToRestore = prefsToRestore,
            restoredPreferenceFields = restoredFields,
            conflicts = conflicts,
            expectedCommittedFingerprints = expectedFingerprints
        )
    }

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
    ): BackupImportResult = withContext(Dispatchers.IO) {
        RemoteBackupCodec.validateBackup(backup)
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            reconcileRecoverySnapshotLocked(db)
            val existing = db.remoteDao().getAllIds().toSet()
            val plan = BackupImportPlan(backup.remotes, existing, choices, copyAll)
            val materialized = plan.materializeDetailed().map { item ->
                val normalized = LegacyRemoteMigration.normalizeKeys(LegacyRemoteMigration.upgradeLegacyAc(item.profile))
                val upgraded = upgradeCatalog?.invoke(normalized) ?: normalized
                check(upgraded.id == item.profile.id)
                item.copy(profile = inferAcProtocol(upgraded, acSignals))
            }
            val planned = materialized.map { it.profile }
            planned.forEach(RemoteBackupCodec::validate)

            val existingDbRooms = db.roomDao().getAllNames().toSet()
            val existingKnownRooms = (existingDbRooms + _remotes.value.map { it.room })
                .filter { it.isNotBlank() }
                .toSet()
            val candidateRooms = (backup.rooms + planned.map { it.room })
                .filter { it.isNotBlank() }
                .distinct()
            val expectedAddedRooms = candidateRooms.filter { it !in existingKnownRooms }
            val hasDbRoomInserts = candidateRooms.any { it !in existingDbRooms }

            val currentPreferences = portablePreferences()
            val selectedPreferences = preferences?.takeIf { it.hasAny() }
            val (previousPrefs, effectivePrefs) = diffPortablePreferences(currentPreferences, selectedPreferences)
            val preferencesApplied = effectivePrefs != null

            // Zero-change imports must not overwrite or discard an existing undo snapshot.
            if (planned.isEmpty() && !hasDbRoomInserts && !preferencesApplied) {
                return@withLock BackupImportResult(plan.summary, roomsAdded = 0, preferencesApplied = false)
            }

            val preImportById = _remotes.value.associateBy { it.id }
            val extraBeforeProfiles = mutableListOf<RemoteProfile>()
            val overwrittenEntries = mutableListOf<OverwrittenRemoteUndoEntry>()
            val addedEntries = mutableListOf<AddedRemoteUndoEntry>()

            for (item in materialized) {
                val afterFingerprint = RemoteBackupCodec.profileUndoFingerprint(item.profile)
                when (item.action) {
                    PlannedImportAction.OVERWRITE -> {
                        val beforeProfile = preImportById[item.profile.id] ?: loadSingleRemoteOrNull(db, item.profile.id)
                            ?.also { extraBeforeProfiles += it }
                        overwrittenEntries += OverwrittenRemoteUndoEntry(
                            id = item.profile.id,
                            beforeName = beforeProfile?.name ?: item.profile.name,
                            beforeFingerprint = beforeProfile?.let(RemoteBackupCodec::profileUndoFingerprint).orEmpty(),
                            afterName = item.profile.name,
                            afterFingerprint = afterFingerprint,
                            beforeAvailable = beforeProfile != null,
                            afterCategory = item.profile.category
                        )
                    }
                    PlannedImportAction.ADD, PlannedImportAction.COPY -> {
                        addedEntries += AddedRemoteUndoEntry(
                            id = item.profile.id,
                            name = item.profile.name,
                            room = item.profile.room,
                            wasCopy = item.action == PlannedImportAction.COPY,
                            committedFingerprint = afterFingerprint,
                            category = item.profile.category
                        )
                    }
                }
            }

            val snapshotRemotes = if (extraBeforeProfiles.isEmpty()) {
                _remotes.value
            } else {
                _remotes.value + extraBeforeProfiles
            }
            val txId = UUID.randomUUID().toString()
            val committedAt = clockForTest?.invoke() ?: System.currentTimeMillis()
            val undoRecord = BackupImportUndoRecord(
                transactionId = txId,
                committedAt = committedAt,
                overwrittenRemotes = overwrittenEntries,
                addedRemotes = addedEntries,
                addedRooms = expectedAddedRooms,
                previousPreferences = previousPrefs,
                appliedPreferences = effectivePrefs,
                keptCount = plan.summary.kept
            )
            val hasScopedChanges = undoRecord.hasRecordedChanges()
            val snapshotDoc = RecoverySnapshotDocument(
                exportedAt = committedAt,
                remotes = snapshotRemotes,
                rooms = _rooms.value,
                preferences = currentPreferences,
                undoRecord = undoRecord.takeIf { hasScopedChanges }
            )
            val snapshotText = RemoteBackupCodec.encodeRecoverySnapshotDocument(snapshotDoc)
            RemoteBackupCodec.decodeRecoverySnapshotDocument(snapshotText)

            beforeWriteForTest?.invoke()

            if (hasScopedChanges) {
                AtomicLocalFile.write(stagedRecoverySnapshot, snapshotText)
            }
            val committed = try {
                db.commitBackupImport(
                    context = context,
                    planned = planned,
                    existingIds = existing,
                    rooms = backup.rooms,
                    preferences = selectedPreferences.takeIf { preferencesApplied },
                    currentPreferences = currentPreferences,
                    transactionId = txId.takeIf { hasScopedChanges }
                )
            } catch (e: Exception) {
                if (hasScopedChanges) stagedRecoverySnapshot.delete()
                throw e
            }

            afterImportDbCommitForTest?.invoke()

            if (hasScopedChanges) {
                val actualScopedRooms = committed.addedRooms.filter { it !in existingKnownRooms }
                if (actualScopedRooms != expectedAddedRooms) {
                    val correctedRecord = undoRecord.copy(addedRooms = actualScopedRooms)
                    val correctedDoc = snapshotDoc.copy(
                        undoRecord = correctedRecord.takeIf { it.hasRecordedChanges() }
                    )
                    val correctedText = RemoteBackupCodec.encodeRecoverySnapshotDocument(correctedDoc)
                    RemoteBackupCodec.decodeRecoverySnapshotDocument(correctedText)
                    AtomicLocalFile.write(stagedRecoverySnapshot, correctedText)
                }
                replaceSnapshotAtomically(stagedRecoverySnapshot, recoverySnapshot)
            }

            val replacements = planned.associateBy { it.id }
            val updatedVersions = _instanceVersions.value.toMutableMap()
            for (id in replacements.keys) {
                updatedVersions[id] = nextInstanceVersion.getAndIncrement()
            }
            _instanceVersions.value = updatedVersions
            val nextRemotes = (_remotes.value.filter { it.id !in replacements } + planned).sortedRemotes()
            _remotes.value = nextRemotes
            if (nextRemotes.isNotEmpty()) {
                _loadError.value = null
            }
            refreshRoomsLocked(db)
            if (hasScopedChanges) {
                val actualScopedRooms = committed.addedRooms.filter { it !in existingKnownRooms }
                _undoImportStatus.value = BackupImportUndoStatus.Available(
                    transactionId = txId,
                    committedAt = committedAt,
                    overwrittenCount = overwrittenEntries.size,
                    addedCount = addedEntries.count { !it.wasCopy },
                    copiedCount = addedEntries.count { it.wasCopy },
                    addedRoomCount = actualScopedRooms.size,
                    preferencesChanged = preferencesApplied
                )
            }
            notifyProfilesInvalidated(replacements.keys)
            BackupImportResult(plan.summary, committed.addedRooms.size, preferencesApplied = preferencesApplied)
        }
    }

    suspend fun editRoom(oldName: String?, newName: String?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            val db = requireDatabase()
            refreshRoomsLocked(db)
            val name = newName?.trim()
            requireUiText(name == null || name.isNotBlank() && name.length <= 60, R.string.msg_room_name_length)
            requireUiText(oldName == null || oldName in _rooms.value, R.string.msg_room_missing)
            requireUiText(
                name == null || _rooms.value.none { it != oldName && it.equals(name, ignoreCase = true) },
                R.string.msg_room_duplicate
            )
            beforeWriteForTest?.invoke()
            db.withTransaction {
                when {
                    oldName == null && name != null -> {
                        db.roomDao().insertIgnore(RoomEntity(name = name))
                    }
                    oldName != null && name == null -> {
                        db.roomDao().deleteByName(oldName)
                        db.remoteDao().renameRoom(oldName, "")
                    }
                    oldName != null && name != null -> {
                        if (oldName != name) {
                            db.roomDao().deleteByName(oldName)
                            db.roomDao().insertIgnore(RoomEntity(name = name))
                            db.remoteDao().renameRoom(oldName, name)
                        } else {
                            db.roomDao().insertIgnore(RoomEntity(name = name))
                        }
                    }
                }
            }
            if (oldName != null) {
                val target = name.orEmpty()
                _remotes.value = _remotes.value.map {
                    if (it.room == oldName) it.copy(room = target) else it
                }
            }
            refreshRoomsLocked(db)
        }
    }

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
