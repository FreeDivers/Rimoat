package org.qinyan.rimoat.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.db.REMOTE_ID_REGEX
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.RoomEntity
import org.qinyan.rimoat.data.db.insertNewRoomIfAbsent
import org.qinyan.rimoat.data.db.insertRemoteWithButtons
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.requireUiText

internal fun mergeOrderedRoomNames(
    dbRooms: List<RoomEntity>,
    remoteRooms: Iterable<String>
): List<String> {
    val orderByName = LinkedHashMap<String, Int>(dbRooms.size)
    var hasCustomOrder = false
    for (entity in dbRooms) {
        if (entity.name.isNotBlank()) {
            orderByName[entity.name] = entity.sortOrder
            if (entity.sortOrder != 0) {
                hasCustomOrder = true
            }
        }
    }
    val orphanOrder = if (hasCustomOrder) Int.MAX_VALUE else 0
    for (room in remoteRooms) {
        if (room.isNotBlank() && room !in orderByName) {
            orderByName[room] = orphanOrder
        }
    }
    return orderByName.entries
        .sortedWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { it.key }
}

private fun isLabelOnlyButtonChange(before: RemoteButton, after: RemoteButton): Boolean =
    before.id == after.id &&
        before.iconName == after.iconName &&
        before.row == after.row &&
        before.col == after.col &&
        before.spanCol == after.spanCol &&
        before.signalType == after.signalType &&
        before.frequencyHz == after.frequencyHz &&
        before.rawPattern == after.rawPattern &&
        before.necAddress == after.necAddress &&
        before.necCommand == after.necCommand &&
        before.necExtended == after.necExtended &&
        before.sourceSlot == after.sourceSlot &&
        before.alternateRawPattern == after.alternateRawPattern &&
        before.alternateFrequencyHz == after.alternateFrequencyHz &&
        before.isLearned == after.isLearned &&
        before.acAction == after.acAction &&
        before.captureSource == after.captureSource

internal suspend fun RemoteRepository.performUpdateButton(
    remoteId: String,
    updatedButton: RemoteButton,
    invalidateConclusion: Boolean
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

        db.withTransaction {
            val rowsUpdated = db.remoteDao().updateMetadataAfterButtonChange(
                id = updated.id,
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
            applyLocalizedButtonDiffsLocked(db, current.buttons, updated.id, updated.buttons)
        }

        _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
        if (updated.room.isNotBlank() && updated.room !in _rooms.value) {
            refreshRoomsLocked(db)
        }
    }
}

internal suspend fun RemoteRepository.performUpdateButtonMatchConclusion(
    remoteId: String,
    buttonId: String,
    outcome: MatchConclusionOutcome,
    provenance: MatchConclusionProvenance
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

        db.withTransaction {
            val rowsUpdated = db.remoteDao().updateMetadataAfterButtonChange(
                id = updated.id,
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
            val changedIndices = updated.buttons.indices.filter { idx ->
                idx >= current.buttons.size || current.buttons[idx] != updated.buttons[idx]
            }
            if (changedIndices.size == 1 && updated.buttons[changedIndices.single()].id == buttonId) {
                val targetBtn = updated.buttons[changedIndices.single()]
                val priorBtn = current.buttons.getOrNull(changedIndices.single())
                if (priorBtn != null && priorBtn.copy(matchConclusion = targetBtn.matchConclusion) == targetBtn) {
                    val btnUpdated = db.remoteButtonDao().updateMatchConclusion(
                        remoteId = updated.id,
                        buttonId = buttonId,
                        matchConclusionJson = RemoteEntityMapper.encodeMatchConclusion(targetBtn.matchConclusion)
                    )
                    if (btnUpdated == 0) {
                        val order = db.remoteButtonDao().getSortOrder(updated.id, buttonId) ?: changedIndices.single()
                        db.remoteButtonDao().upsert(RemoteEntityMapper.toButtonEntity(updated.id, order, targetBtn))
                    }
                } else {
                    applyLocalizedButtonDiffsLocked(db, current.buttons, updated.id, updated.buttons)
                }
            } else {
                applyLocalizedButtonDiffsLocked(db, current.buttons, updated.id, updated.buttons)
            }
        }
        _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
    }
}

internal suspend fun RemoteRepository.performRepairStaticButtonChecked(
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
            val rowsUpdated = db.remoteDao().updateMetadataAfterButtonChange(
                id = repaired.id,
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
            applyLocalizedButtonDiffsLocked(db, persisted.buttons, repaired.id, repaired.buttons)
            repaired
        }
        _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
        if (updated.room.isNotBlank() && updated.room !in _rooms.value) {
            refreshRoomsLocked(db)
        }
        updated
    }
}

internal suspend fun RemoteRepository.performDeleteButton(
    remoteId: String,
    buttonId: String,
    cleanedLayout: RemotePanelLayout?
) = withContext(Dispatchers.IO) {
    mutex.withLock {
        ensureMigratedLocked()
        val db = requireDatabase()
        val current = _remotes.value.find { it.id == remoteId }
            ?: loadSingleRemoteOrNull(db, remoteId)
            ?: throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
        val removed = current.buttons.firstOrNull { it.id == buttonId } ?: return@withLock
        val remaining = current.buttons.filterNot { it.id == buttonId }
        val stillHasFunction = remaining.any { it.verifiedFunctionId == removed.verifiedFunctionId }
        val updatedVerified = if (stillHasFunction) {
            current.verifiedFunctions
        } else {
            current.verifiedFunctions.filterNot { it == removed.verifiedFunctionId }
        }
        val resolvedLayout = cleanedLayout ?: current.panelLayout
        val ts = System.currentTimeMillis()
        val updated = current.copy(
            buttons = remaining,
            panelLayout = resolvedLayout,
            verifiedFunctions = updatedVerified,
            updatedAt = ts
        )
        RemoteBackupCodec.validate(updated)
        beforeWriteForTest?.invoke()

        db.withTransaction {
            val rowsUpdated = db.remoteDao().updateMetadataAfterButtonChange(
                id = updated.id,
                verifiedFunctionsJson = RemoteEntityMapper.encodeVerifiedFunctions(updated.verifiedFunctions),
                keySchemaVersion = updated.keySchemaVersion,
                panelLayoutJson = RemoteEntityMapper.encodePanelLayout(updated.panelLayout),
                applianceType = updated.applianceType?.name,
                brandIdx = updated.brandIdx,
                ts = ts
            )
            if (rowsUpdated == 0) {
                throw UiTextException(UiText.Resource(R.string.msg_remote_missing))
            }
            db.remoteButtonDao().deleteById(updated.id, buttonId)
        }

        _instanceVersions.value = _instanceVersions.value + (updated.id to nextInstanceVersion.getAndIncrement())
        _remotes.value = (_remotes.value.filter { it.id != updated.id } + updated).sortedRemotes()
        notifyProfilesInvalidated(setOf(updated.id))
    }
}

private suspend fun applyLocalizedButtonDiffsLocked(
    db: RimoatDatabase,
    previousButtons: List<RemoteButton>,
    remoteId: String,
    nextButtons: List<RemoteButton>
) {
    val previousById = previousButtons.associateBy { it.id }
    var nextNewOrder: Int? = null
    for ((idx, nextBtn) in nextButtons.withIndex()) {
        val prevBtn = previousById[nextBtn.id]
        if (prevBtn == nextBtn) continue
        if (prevBtn == null) {
            val assignedOrder = nextNewOrder ?: ((db.remoteButtonDao().getMaxSortOrder(remoteId) ?: -1) + 1)
            nextNewOrder = assignedOrder + 1
            db.remoteButtonDao().upsert(
                RemoteEntityMapper.toButtonEntity(
                    remoteId = remoteId,
                    sortOrder = assignedOrder,
                    button = nextBtn
                )
            )
        } else if (isLabelOnlyButtonChange(prevBtn, nextBtn)) {
            val count = db.remoteButtonDao().updateLabelAndMetadata(
                remoteId = remoteId,
                buttonId = nextBtn.id,
                label = nextBtn.label,
                builtinLabel = nextBtn.builtinLabel,
                catalogLabelJson = RemoteEntityMapper.encodeCatalogLabel(nextBtn.catalogLabel),
                sourceKeyType = nextBtn.sourceKeyType,
                buttonKey = nextBtn.key?.name,
                matchConclusionJson = RemoteEntityMapper.encodeMatchConclusion(nextBtn.matchConclusion)
            )
            if (count == 0) {
                db.remoteButtonDao().upsert(RemoteEntityMapper.toButtonEntity(remoteId, idx, nextBtn))
            }
        } else {
            val persistedOrder = db.remoteButtonDao().getSortOrder(remoteId, nextBtn.id) ?: idx
            db.remoteButtonDao().upsert(
                RemoteEntityMapper.toButtonEntity(
                    remoteId = remoteId,
                    sortOrder = persistedOrder,
                    button = nextBtn
                )
            )
        }
    }
}

internal suspend fun RemoteRepository.performEditRoom(
    oldName: String?,
    newName: String?
) = withContext(Dispatchers.IO) {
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
                    db.roomDao().insertNewRoomIfAbsent(name)
                }
                oldName != null && name == null -> {
                    db.roomDao().deleteByName(oldName)
                    db.remoteDao().renameRoom(oldName, "")
                }
                oldName != null && name != null -> {
                    if (oldName != name) {
                        val preservedOrder = db.roomDao().getSortOrder(oldName) ?: 0
                        db.roomDao().deleteByName(oldName)
                        db.roomDao().insertIgnore(RoomEntity(name = name, sortOrder = preservedOrder))
                        db.remoteDao().renameRoom(oldName, name)
                    } else {
                        db.roomDao().insertNewRoomIfAbsent(name)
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

internal suspend fun RemoteRepository.performReorderRooms(
    orderedNames: List<String>
) = withContext(Dispatchers.IO) {
    mutex.withLock {
        ensureMigratedLocked()
        val db = requireDatabase()
        val currentOrdered = refreshRoomsLocked(db)
        if (currentOrdered.isEmpty()) return@withLock
        val cleaned = orderedNames.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        requireUiText(cleaned.all { it in currentOrdered }, R.string.msg_room_missing)
        val finalOrder = cleaned + currentOrdered.filter { it !in cleaned }
        beforeWriteForTest?.invoke()
        db.withTransaction {
            val entities = finalOrder.mapIndexed { index, roomName ->
                RoomEntity(name = roomName, sortOrder = index + 1)
            }
            db.roomDao().upsertAll(entities)
        }
        refreshRoomsLocked(db)
    }
}

internal suspend fun RemoteRepository.performDeletedEntries(): List<DeletedRemoteEntry> =
    withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureMigratedLocked()
            requireDatabase().trashRemoteDao().deletedEntries()
        }
    }

internal suspend fun RemoteRepository.performEmptyTrash() = withContext(Dispatchers.IO) {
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

internal suspend fun RemoteRepository.performPermanentlyDelete(entryId: String) =
    withContext(Dispatchers.IO) {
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

internal suspend fun RemoteRepository.performRestoreDeleted(
    id: String,
    entryId: String?
) = withContext(Dispatchers.IO) {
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
            db.insertRemoteWithButtons(normalized)
            if (normalized.room.isNotBlank()) {
                db.roomDao().insertNewRoomIfAbsent(normalized.room)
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
