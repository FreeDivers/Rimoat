package org.qinyan.rimoat.data

import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.db.RemoteButtonEntity
import org.qinyan.rimoat.data.db.RemoteEntity
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.getByRemoteIdsGroupedSafely
import org.qinyan.rimoat.data.db.inferAcProtocol
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.uiTextDetail

internal class RemoteBackupExporter(
    private val repository: RemoteRepository
) {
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

    suspend fun prepareBackupExport(
        scope: BackupExportScope,
        preferences: PortablePreferences?,
        widgetBindings: List<WidgetBindingSnapshot>
    ): BackupExportPreflight = withContext(Dispatchers.IO) {
        repository.mutex.withLock {
            repository.ensureMigratedLocked()
            val db = repository.requireDatabase()
            val exportedPreferences = preferences
                ?: if (scope.includePreferences) repository.portablePreferences() else null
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

    suspend fun exportFlipperIr(id: String): String = withContext(Dispatchers.IO) {
        repository.mutex.withLock {
            repository.ensureMigratedLocked()
            val db = repository.requireDatabase()
            val entity = db.remoteDao().getById(id)
                ?: throw UiTextException(UiText.Resource(R.string.msg_no_remotes_export))
            val profile = try {
                val buttons = db.remoteButtonDao().getByRemoteId(id)
                materializeExportProfileLocked(entity, buttons)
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

    private suspend fun materializeExportProfileLocked(
        entity: RemoteEntity,
        buttons: List<RemoteButtonEntity>
    ): RemoteProfile {
        val loaded = RemoteEntityMapper.toProfile(entity, buttons)
        var normalized = LegacyRemoteMigration.normalizeKeys(LegacyRemoteMigration.upgradeLegacyAc(loaded))
        RemoteBackupCodec.validate(normalized)
        normalized = inferAcProtocol(normalized, repository.acSignals)
        RemoteBackupCodec.validate(normalized)
        return normalized
    }

    private suspend fun readStorageForExportLocked(db: RimoatDatabase): StorageExportSnapshot {
        val entities = db.remoteDao().getAll()
        val buttonLoad = db.remoteButtonDao().getByRemoteIdsGroupedSafely(entities.map { it.id })
        val buttonsByRemoteId = buttonLoad.buttonsByRemoteId
        val readable = mutableListOf<RemoteProfile>()
        val unreadable = mutableListOf<UnreadableRemoteRecord>()
        for (entity in entities) {
            try {
                if (entity.id in buttonLoad.failedRemoteIds) {
                    throw IllegalStateException("Unreadable buttons for remote ${entity.id}")
                }
                readable += materializeExportProfileLocked(entity, buttonsByRemoteId[entity.id].orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unreadable += UnreadableRemoteRecord(
                    id = entity.id,
                    displayName = entity.name.takeIf { it.isNotBlank() },
                    source = UnreadableRecordSource.DATABASE
                )
            }
        }
        val legacyRemotesDir = File(repository.context.filesDir, "remotes")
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
        val mergedRooms = mergeOrderedRoomNames(
            dbRooms = db.roomDao().getAllOrdered(),
            remoteRooms = sortedReadable.map { it.room }
        )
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
        val entity = db.remoteDao().getById(scope.remoteId)
            ?: throw UiTextException(UiText.Resource(R.string.msg_no_remotes_export))
        val profile = try {
            val buttons = db.remoteButtonDao().getByRemoteId(scope.remoteId)
            materializeExportProfileLocked(entity, buttons)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            val record = UnreadableRemoteRecord(
                id = entity.id,
                displayName = entity.name.takeIf { it.isNotBlank() },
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
        val validAllRooms = allRooms.filter { it.isNotBlank() && it.length <= 60 }.distinct()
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
            val mergedRooms = (existing.rooms + candidateExtra).distinct()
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
                    val attemptRooms = (existing.rooms + candidateExtra.subList(0, mid)).distinct()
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

    private companion object {
        const val BATCH_SIZE_MARGIN_BYTES = 32 * 1024
        const val MAX_ROOM_EXPORT_OPTIONS = 8
    }
}
