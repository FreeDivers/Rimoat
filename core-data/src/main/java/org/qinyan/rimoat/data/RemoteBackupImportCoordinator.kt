package org.qinyan.rimoat.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.getByRemoteIdsGroupedSafely
import org.qinyan.rimoat.data.db.inferAcProtocol
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.uiTextDetail

internal class RemoteBackupImportCoordinator(
    private val repository: RemoteRepository
) {
    suspend fun readRecoverySnapshot(): RemoteBackup = withContext(Dispatchers.IO) {
        repository.mutex.withLock {
            repository.ensureMigratedLocked()
            val db = repository.requireDatabase()
            reconcileRecoverySnapshotLocked(db)
            checkUiText(repository.recoverySnapshot.exists(), R.string.migration_no_snapshot)
            RemoteBackupCodec.decodeRecoverySnapshot(repository.recoverySnapshot.readText(Charsets.UTF_8))
        }
    }

    suspend fun refreshUndoImportStatus(): BackupImportUndoStatus = withContext(Dispatchers.IO) {
        repository.mutex.withLock {
            repository.ensureMigratedLocked()
            refreshUndoImportStatusLocked(repository.requireDatabase())
        }
    }

    suspend fun prepareUndoLastImport(): BackupImportUndoPreview = withContext(Dispatchers.IO) {
        repository.mutex.withLock {
            repository.ensureMigratedLocked()
            buildUndoPreviewLocked(repository.requireDatabase())
        }
    }

    suspend fun undoLastImport(
        expectedPreview: BackupImportUndoPreview.Ready?
    ): BackupImportUndoResult = withContext(Dispatchers.IO) {
        val (result, permanentlyRemovedIds) = repository.mutex.withLock {
            repository.ensureMigratedLocked()
            val db = repository.requireDatabase()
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

            repository.beforeWriteForTest?.invoke()

            val removedRooms = db.commitBackupImportUndo(
                context = repository.context,
                plan = preview,
                afterPreferencesWriteForTest = repository.afterUndoPreferencesWriteForTest
            )
            repository.afterUndoDbCommitForTest?.invoke()

            runCatching { repository.recoverySnapshot.delete() }
            runCatching { repository.stagedRecoverySnapshot.delete() }

            val restoredById = preview.remotesToRestore.associateBy { it.id }
            val removedIds = preview.remotesToRemove.mapTo(HashSet()) { it.id }
            val permanentlyRemoved = if (removedIds.isEmpty()) {
                emptySet()
            } else {
                removedIds.filterTo(LinkedHashSet()) { !db.trashRemoteDao().existsByRemoteId(it) }
            }
            val affectedIds = restoredById.keys + removedIds
            val updatedVersions = repository._instanceVersions.value.toMutableMap()
            for (id in removedIds) {
                updatedVersions.remove(id)
            }
            for (id in restoredById.keys) {
                updatedVersions[id] = repository.nextInstanceVersion.getAndIncrement()
            }
            repository._instanceVersions.value = updatedVersions
            val nextRemotes = (repository._remotes.value.filter { it.id !in affectedIds } + preview.remotesToRestore)
                .sortedRemotes()
            repository._remotes.value = nextRemotes
            if (nextRemotes.isNotEmpty()) {
                repository._loadError.value = null
            }
            repository.refreshRoomsLocked(db)
            repository._undoImportStatus.value = BackupImportUndoStatus.None
            repository.notifyProfilesInvalidated(affectedIds)

            BackupImportUndoResult(
                transactionId = preview.transactionId,
                remotesRestored = preview.remotesToRestore.size,
                addedRemotesRemoved = preview.addedToRemoveCount,
                copiedRemotesRemoved = preview.copiedToRemoveCount,
                roomsRemoved = removedRooms.size,
                preferencesRestored = preview.restoredPreferenceFields.isNotEmpty() ||
                    preview.preferencesToRestore?.hasAny() == true,
                restoredPreferenceFields = preview.restoredPreferenceFields,
                skippedConflicts = preview.conflicts
            ) to permanentlyRemoved
        }
        repository.notifyProfilesPermanentlyDeleted(permanentlyRemovedIds)
        result
    }

    suspend fun importBackupWithResult(
        backup: RemoteBackup,
        choices: Map<String, ConflictChoice>,
        preferences: PortablePreferences?,
        copyAll: Boolean
    ): BackupImportResult = withContext(Dispatchers.IO) {
        RemoteBackupCodec.validateBackup(backup)
        repository.mutex.withLock {
            repository.ensureMigratedLocked()
            val db = repository.requireDatabase()
            reconcileRecoverySnapshotLocked(db)
            val existing = db.remoteDao().getAllIds().toSet()
            val plan = BackupImportPlan(backup.remotes, existing, choices, copyAll)
            val materialized = plan.materializeDetailed().map { item ->
                val normalized = LegacyRemoteMigration.normalizeKeys(LegacyRemoteMigration.upgradeLegacyAc(item.profile))
                val upgraded = repository.upgradeCatalog?.invoke(normalized) ?: normalized
                check(upgraded.id == item.profile.id)
                item.copy(profile = inferAcProtocol(upgraded, repository.acSignals))
            }
            val planned = materialized.map { it.profile }
            planned.forEach(RemoteBackupCodec::validate)

            val existingDbRooms = db.roomDao().getAllNames().toSet()
            val existingKnownRooms = (existingDbRooms + repository._remotes.value.map { it.room })
                .filter { it.isNotBlank() }
                .toSet()
            val candidateRooms = (backup.rooms + planned.map { it.room })
                .filter { it.isNotBlank() }
                .distinct()
            val expectedAddedRooms = candidateRooms.filter { it !in existingKnownRooms }
            val hasDbRoomInserts = candidateRooms.any { it !in existingDbRooms }

            val currentPreferences = repository.portablePreferences()
            val importedRemoteIdMap = buildImportedRemoteIdMap(materialized)
            val resolvedPreferences = resolveIncomingPreferences(
                selected = preferences,
                existingIds = existing,
                plan = plan,
                importedRemoteIdMap = importedRemoteIdMap
            )
            val prefDiff = diffPortablePreferences(currentPreferences, resolvedPreferences)
            val preferencesApplied = prefDiff != null

            // Zero-change imports must not overwrite or discard an existing undo snapshot.
            if (planned.isEmpty() && !hasDbRoomInserts && !preferencesApplied) {
                return@withLock BackupImportResult(plan.summary, roomsAdded = 0, preferencesApplied = false)
            }

            val preImportById = repository._remotes.value.associateBy { it.id }
            val extraBeforeProfiles = mutableListOf<RemoteProfile>()
            val overwrittenEntries = mutableListOf<OverwrittenRemoteUndoEntry>()
            val addedEntries = mutableListOf<AddedRemoteUndoEntry>()

            for (item in materialized) {
                val afterFingerprint = RemoteBackupCodec.profileUndoFingerprint(item.profile)
                when (item.action) {
                    PlannedImportAction.OVERWRITE -> {
                        val beforeProfile = preImportById[item.profile.id]
                            ?: repository.loadSingleRemoteOrNull(db, item.profile.id)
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
                repository._remotes.value
            } else {
                repository._remotes.value + extraBeforeProfiles
            }
            val txId = UUID.randomUUID().toString()
            val committedAt = repository.clockForTest?.invoke() ?: System.currentTimeMillis()
            val undoRecord = BackupImportUndoRecord(
                transactionId = txId,
                committedAt = committedAt,
                overwrittenRemotes = overwrittenEntries,
                addedRemotes = addedEntries,
                addedRooms = expectedAddedRooms,
                previousPreferences = prefDiff?.previous,
                appliedPreferences = prefDiff?.applied,
                keptCount = plan.summary.kept,
                touchpadPreferencesChanged = prefDiff?.touchpadChanged == true
            )
            val hasScopedChanges = undoRecord.hasRecordedChanges()
            val snapshotDoc = RecoverySnapshotDocument(
                exportedAt = committedAt,
                remotes = snapshotRemotes,
                rooms = repository._rooms.value,
                preferences = currentPreferences,
                undoRecord = undoRecord.takeIf { hasScopedChanges }
            )
            RemoteBackupCodec.validateRecoverySnapshotDocument(snapshotDoc)
            val snapshotText = if (hasScopedChanges) {
                RemoteBackupCodec.encodeRecoverySnapshotDocument(snapshotDoc)
            } else {
                null
            }

            repository.beforeWriteForTest?.invoke()

            if (snapshotText != null) {
                AtomicLocalFile.write(repository.stagedRecoverySnapshot, snapshotText)
            }
            val committed = try {
                db.commitBackupImport(
                    context = repository.context,
                    planned = planned,
                    existingIds = existing,
                    rooms = backup.rooms,
                    preferencePatch = prefDiff?.appliedPatch,
                    transactionId = txId.takeIf { hasScopedChanges },
                    afterPreferencesWriteForTest = repository.afterImportPreferencesWriteForTest
                )
            } catch (e: Exception) {
                if (hasScopedChanges) repository.stagedRecoverySnapshot.delete()
                throw e
            }

            repository.afterImportDbCommitForTest?.invoke()

            if (hasScopedChanges) {
                val actualScopedRooms = committed.addedRooms.filter { it !in existingKnownRooms }
                if (actualScopedRooms != expectedAddedRooms) {
                    val correctedRecord = undoRecord.copy(addedRooms = actualScopedRooms)
                    val correctedDoc = snapshotDoc.copy(
                        undoRecord = correctedRecord.takeIf { it.hasRecordedChanges() }
                    )
                    RemoteBackupCodec.validateRecoverySnapshotDocument(correctedDoc)
                    val correctedText = RemoteBackupCodec.encodeRecoverySnapshotDocument(correctedDoc)
                    AtomicLocalFile.write(repository.stagedRecoverySnapshot, correctedText)
                }
                replaceSnapshotAtomically(repository.stagedRecoverySnapshot, repository.recoverySnapshot)
            }

            val replacements = planned.associateBy { it.id }
            val updatedVersions = repository._instanceVersions.value.toMutableMap()
            for (id in replacements.keys) {
                updatedVersions[id] = repository.nextInstanceVersion.getAndIncrement()
            }
            repository._instanceVersions.value = updatedVersions
            val nextRemotes = (repository._remotes.value.filter { it.id !in replacements } + planned).sortedRemotes()
            repository._remotes.value = nextRemotes
            if (nextRemotes.isNotEmpty()) {
                repository._loadError.value = null
            }
            repository.refreshRoomsLocked(db)
            if (hasScopedChanges) {
                val actualScopedRooms = committed.addedRooms.filter { it !in existingKnownRooms }
                repository._undoImportStatus.value = BackupImportUndoStatus.Available(
                    transactionId = txId,
                    committedAt = committedAt,
                    overwrittenCount = overwrittenEntries.size,
                    addedCount = addedEntries.count { !it.wasCopy },
                    copiedCount = addedEntries.count { it.wasCopy },
                    addedRoomCount = actualScopedRooms.size,
                    preferencesChanged = preferencesApplied
                )
            }
            repository.notifyProfilesInvalidated(replacements.keys)
            BackupImportResult(
                summary = plan.summary,
                roomsAdded = committed.addedRooms.size,
                preferencesApplied = preferencesApplied,
                importedRemoteIdMap = importedRemoteIdMap
            )
        }
    }

    internal suspend fun refreshUndoImportStatusLocked(db: RimoatDatabase): BackupImportUndoStatus {
        reconcileRecoverySnapshotLocked(db)
        if (!repository.recoverySnapshot.exists()) {
            return BackupImportUndoStatus.None.also { repository._undoImportStatus.value = it }
        }
        val doc = try {
            RemoteBackupCodec.decodeRecoverySnapshotDocument(repository.recoverySnapshot.readText(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return BackupImportUndoStatus.Corrupted.also { repository._undoImportStatus.value = it }
        }
        val record = doc.undoRecord ?: return BackupImportUndoStatus.LegacyUnscoped(doc.exportedAt).also {
            repository._undoImportStatus.value = it
        }
        val storedTxId = db.storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
        val status = when (storedTxId) {
            "$UNDONE_TX_PREFIX${record.transactionId}" -> {
                repository.recoverySnapshot.delete()
                BackupImportUndoStatus.None
            }
            record.transactionId -> BackupImportUndoStatus.Available(
                transactionId = record.transactionId,
                committedAt = record.committedAt,
                overwrittenCount = record.overwrittenRemotes.size,
                addedCount = record.addedRemotes.count { !it.wasCopy },
                copiedCount = record.addedRemotes.count { it.wasCopy },
                addedRoomCount = record.addedRooms.size,
                preferencesChanged = record.hasPreferenceChanges()
            )
            else -> BackupImportUndoStatus.UncommittedOrMismatched
        }
        repository._undoImportStatus.value = status
        return status
    }

    private fun replaceSnapshotAtomically(source: File, target: File) {
        if (android.os.Build.VERSION.SDK_INT in 1..25) {
            if (!source.renameTo(target)) {
                AtomicLocalFile.write(target, source.readText(Charsets.UTF_8))
                source.delete()
            }
        } else {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    private suspend fun reconcileRecoverySnapshotLocked(db: RimoatDatabase) {
        val metaValue = db.storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
        if (repository.stagedRecoverySnapshot.exists()) {
            val stagedDoc = runCatching {
                RemoteBackupCodec.decodeRecoverySnapshotDocument(
                    repository.stagedRecoverySnapshot.readText(Charsets.UTF_8)
                )
            }.getOrNull()
            val stagedTxId = stagedDoc?.undoRecord?.transactionId
            if (stagedTxId != null && metaValue == stagedTxId) {
                replaceSnapshotAtomically(repository.stagedRecoverySnapshot, repository.recoverySnapshot)
            } else {
                repository.stagedRecoverySnapshot.delete()
            }
        }
        if (repository.recoverySnapshot.exists() && metaValue != null && metaValue.startsWith(UNDONE_TX_PREFIX)) {
            val undoneTxId = metaValue.removePrefix(UNDONE_TX_PREFIX)
            val activeDoc = runCatching {
                RemoteBackupCodec.decodeRecoverySnapshotDocument(repository.recoverySnapshot.readText(Charsets.UTF_8))
            }.getOrNull()
            if (activeDoc?.undoRecord?.transactionId == undoneTxId) {
                repository.recoverySnapshot.delete()
            }
        }
    }

    private suspend fun buildUndoPreviewLocked(db: RimoatDatabase): BackupImportUndoPreview {
        reconcileRecoverySnapshotLocked(db)
        if (!repository.recoverySnapshot.exists()) {
            repository._undoImportStatus.value = BackupImportUndoStatus.None
            return BackupImportUndoPreview.None
        }
        val doc = try {
            RemoteBackupCodec.decodeRecoverySnapshotDocument(repository.recoverySnapshot.readText(Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repository._undoImportStatus.value = BackupImportUndoStatus.Corrupted
            return BackupImportUndoPreview.Corrupted(e.uiTextDetail(R.string.backup_undo_snapshot_corrupted))
        }
        val record = doc.undoRecord ?: run {
            repository._undoImportStatus.value = BackupImportUndoStatus.LegacyUnscoped(doc.exportedAt)
            return BackupImportUndoPreview.LegacyUnscoped(
                snapshotAt = doc.exportedAt,
                snapshotRemoteCount = doc.remotes.size,
                snapshotRoomCount = doc.rooms.size
            )
        }
        val storedTxId = db.storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
        if (storedTxId == "$UNDONE_TX_PREFIX${record.transactionId}") {
            repository.recoverySnapshot.delete()
            repository._undoImportStatus.value = BackupImportUndoStatus.None
            return BackupImportUndoPreview.None
        }
        if (storedTxId != record.transactionId) {
            repository._undoImportStatus.value = BackupImportUndoStatus.UncommittedOrMismatched
            return BackupImportUndoPreview.UncommittedOrMismatched
        }

        val currentEntities = db.remoteDao().getAll()
        val currentEntitiesById = currentEntities.associateBy { it.id }
        val targetRemoteIds = (record.overwrittenRemotes.map { it.id } + record.addedRemotes.map { it.id }).distinct()
        val buttonLoad = db.remoteButtonDao().getByRemoteIdsGroupedSafely(targetRemoteIds)
        val buttonsByRemoteId = buttonLoad.buttonsByRemoteId
        val snapshotRemotesById = doc.remotes.associateBy { it.id }
        val deletedSinceImportIds = db.trashRemoteDao()
            .getRemoteIdsDeletedSince(record.committedAt)
            .toHashSet()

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
                repository._undoImportStatus.value = BackupImportUndoStatus.Corrupted
                return BackupImportUndoPreview.Corrupted(UiText.Resource(R.string.backup_undo_snapshot_corrupted))
            }
            val currentEntity = currentEntitiesById[entry.id]
            if (currentEntity == null) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_DELETED,
                    remoteId = entry.id,
                    displayName = entry.beforeName
                )
                continue
            }
            val currentProfile = try {
                if (entry.id in buttonLoad.failedRemoteIds) {
                    throw IllegalStateException("Unreadable buttons for remote ${entry.id}")
                }
                RemoteEntityMapper.toProfile(currentEntity, buttonsByRemoteId[entry.id].orEmpty())
                    .also(RemoteBackupCodec::validate)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.UNREADABLE_CURRENT_RECORD,
                    remoteId = entry.id,
                    displayName = currentEntity.name.ifBlank { entry.afterName }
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
            val currentEntity = currentEntitiesById[entry.id]
            if (currentEntity == null) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.ADDED_REMOTE_DELETED,
                    remoteId = entry.id,
                    displayName = entry.name
                )
                continue
            }
            val currentProfile = try {
                if (entry.id in buttonLoad.failedRemoteIds) {
                    throw IllegalStateException("Unreadable buttons for remote ${entry.id}")
                }
                RemoteEntityMapper.toProfile(currentEntity, buttonsByRemoteId[entry.id].orEmpty())
                    .also(RemoteBackupCodec::validate)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                conflicts += BackupImportUndoConflict(
                    kind = BackupImportUndoConflictKind.UNREADABLE_CURRENT_RECORD,
                    remoteId = entry.id,
                    displayName = currentEntity.name.ifBlank { entry.name }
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
        for (entity in currentEntities) {
            if (entity.id in removeIds) continue
            val effectiveRoom = restoreById[entity.id]?.room ?: entity.room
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

        val currentPrefs = repository.portablePreferences()
        val prevPrefs = record.previousPreferences
        val appliedPrefs = record.appliedPreferences
        val restoredFields = mutableListOf<UndoPreferenceField>()
        var restoreDynamic: Boolean? = null
        var restorePureBlack: Boolean? = null
        var restoreVolume: Boolean? = null
        var restoreSubtitle: HomeCardSubtitleMode? = null
        var restoreTouchpad: Set<String>? = null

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
            if (record.includesTouchpadPreferences()) {
                if (currentPrefs.touchpadEnabledRemoteIds == appliedPrefs.touchpadEnabledRemoteIds) {
                    restoreTouchpad = prevPrefs.touchpadEnabledRemoteIds
                    restoredFields += UndoPreferenceField.TOUCHPAD_ENABLED_REMOTE_IDS
                } else {
                    conflicts += BackupImportUndoConflict(
                        kind = BackupImportUndoConflictKind.PREFERENCE_CHANGED,
                        preferenceField = UndoPreferenceField.TOUCHPAD_ENABLED_REMOTE_IDS
                    )
                }
            }
        }
        val prefsToRestore = PortablePreferences(
            dynamicColors = restoreDynamic,
            pureBlack = restorePureBlack,
            volumeKeyMapping = restoreVolume,
            homeCardSubtitleMode = restoreSubtitle,
            touchpadEnabledRemoteIds = restoreTouchpad ?: emptySet()
        ).takeIf { restoredFields.isNotEmpty() }

        repository._undoImportStatus.value = BackupImportUndoStatus.Available(
            transactionId = record.transactionId,
            committedAt = record.committedAt,
            overwrittenCount = record.overwrittenRemotes.size,
            addedCount = record.addedRemotes.count { !it.wasCopy },
            copiedCount = record.addedRemotes.count { it.wasCopy },
            addedRoomCount = record.addedRooms.size,
            preferencesChanged = record.hasPreferenceChanges()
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

    private fun resolveIncomingPreferences(
        selected: PortablePreferences?,
        existingIds: Set<String>,
        plan: BackupImportPlan,
        importedRemoteIdMap: Map<String, String>
    ): PortablePreferences? {
        if (selected == null || !selected.hasAny()) return null
        if (selected.touchpadEnabledRemoteIds.isEmpty()) return selected
        val keptSourceIds = plan.keptSourceIds()
        val validPostImportIds = existingIds + importedRemoteIdMap.values
        val resolvedTouchpadIds = linkedSetOf<String>()
        for (rawId in selected.touchpadEnabledRemoteIds) {
            if (!RemoteBackupCodec.isValidRemoteId(rawId)) continue
            val importedTargetId = importedRemoteIdMap[rawId]
            when {
                importedTargetId != null -> resolvedTouchpadIds += importedTargetId
                rawId in keptSourceIds -> Unit
                rawId in validPostImportIds -> resolvedTouchpadIds += rawId
            }
        }
        return selected.copy(touchpadEnabledRemoteIds = resolvedTouchpadIds).takeIf { it.hasAny() }
    }
}
