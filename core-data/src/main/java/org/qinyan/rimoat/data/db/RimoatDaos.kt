package org.qinyan.rimoat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.qinyan.rimoat.data.RemoteProfile

internal const val BLOB_CHUNK_BYTES = 1_048_576
internal const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 500
private const val BUTTON_QUERY_REMOTE_ID_CHUNK_SIZE = 100

@Dao
interface RemoteDao {
    @Query("SELECT * FROM remotes ORDER BY isFavorite DESC, updatedAt DESC")
    suspend fun getAll(): List<RemoteEntity>

    @Query("SELECT * FROM remotes WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RemoteEntity?

    @Query("SELECT id FROM remotes")
    suspend fun getAllIds(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM remotes WHERE id = :id)")
    suspend fun existsById(id: String): Boolean

    @Query("SELECT COUNT(*) FROM remotes WHERE id IN (:ids)")
    suspend fun countByIdsChunk(ids: List<String>): Int

    @Upsert
    suspend fun upsert(entity: RemoteEntity)

    @Upsert
    suspend fun upsertAll(entities: List<RemoteEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: RemoteEntity)

    @Query("DELETE FROM remotes WHERE id = :id")
    suspend fun deleteById(id: String): Int

    @Query("UPDATE remotes SET lastUsedAt = :ts WHERE id = :id")
    suspend fun updateLastUsedAt(id: String, ts: Long): Int

    @Query("UPDATE remotes SET acSettingsJson = :acSettingsJson, lastSentAt = :ts WHERE id = :id")
    suspend fun updateAcSettings(id: String, acSettingsJson: String, ts: Long): Int

    @Query("UPDATE remotes SET acSettingsJson = :acSettingsJson WHERE id = :id")
    suspend fun updateAcSettingsOnly(id: String, acSettingsJson: String): Int

    @Query("UPDATE remotes SET isFavorite = :isFavorite, updatedAt = :ts WHERE id = :id")
    suspend fun updateFavorite(id: String, isFavorite: Boolean, ts: Long): Int

    @Query("UPDATE remotes SET name = :name, room = :room, updatedAt = :ts WHERE id = :id")
    suspend fun updateDetails(id: String, name: String, room: String, ts: Long): Int

    @Query("UPDATE remotes SET name = :name, updatedAt = :ts WHERE id = :id")
    suspend fun updateName(id: String, name: String, ts: Long): Int

    @Query("UPDATE remotes SET room = :room, updatedAt = :ts WHERE id = :id")
    suspend fun updateRoom(id: String, room: String, ts: Long): Int

    @Query("UPDATE remotes SET brand = :brand, brandIdx = :brandIdx, updatedAt = :ts WHERE id = :id")
    suspend fun updateBrand(id: String, brand: String, brandIdx: Int?, ts: Long): Int

    @Query("UPDATE remotes SET applianceType = :applianceType, category = :category, updatedAt = :ts WHERE id = :id")
    suspend fun updateApplianceType(id: String, applianceType: String, category: String, ts: Long): Int

    @Query("UPDATE remotes SET panelLayoutJson = :panelLayoutJson, updatedAt = :ts WHERE id = :id")
    suspend fun updatePanelLayout(id: String, panelLayoutJson: String, ts: Long): Int

    @Query("UPDATE remotes SET room = :targetRoom WHERE room = :oldRoom")
    suspend fun renameRoom(oldRoom: String, targetRoom: String): Int

    @Query(
        """
        UPDATE remotes
        SET verifiedFunctionsJson = :verifiedFunctionsJson,
            keySchemaVersion = :keySchemaVersion,
            panelLayoutJson = :panelLayoutJson,
            applianceType = :applianceType,
            brandIdx = :brandIdx,
            updatedAt = :ts
        WHERE id = :id
        """
    )
    suspend fun updateMetadataAfterButtonChange(
        id: String,
        verifiedFunctionsJson: String,
        keySchemaVersion: Int,
        panelLayoutJson: String,
        applianceType: String?,
        brandIdx: Int?,
        ts: Long
    ): Int

    @Query("UPDATE remotes SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateUpdatedAt(id: String, updatedAt: Long): Int
}

@Dao
interface RemoteButtonDao {
    @Query("SELECT * FROM remote_buttons WHERE remoteId = :remoteId ORDER BY sortOrder ASC")
    suspend fun getByRemoteId(remoteId: String): List<RemoteButtonEntity>

    @Query("SELECT * FROM remote_buttons WHERE remoteId IN (:remoteIds) ORDER BY remoteId ASC, sortOrder ASC")
    suspend fun getByRemoteIdsChunk(remoteIds: List<String>): List<RemoteButtonEntity>

    @Query("SELECT MAX(sortOrder) FROM remote_buttons WHERE remoteId = :remoteId")
    suspend fun getMaxSortOrder(remoteId: String): Int?

    @Query("SELECT sortOrder FROM remote_buttons WHERE remoteId = :remoteId AND buttonId = :buttonId LIMIT 1")
    suspend fun getSortOrder(remoteId: String, buttonId: String): Int?

    @Upsert
    suspend fun upsert(entity: RemoteButtonEntity)

    @Upsert
    suspend fun upsertAll(entities: List<RemoteButtonEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<RemoteButtonEntity>)

    @Query(
        """
        UPDATE remote_buttons
        SET label = :label,
            builtinLabel = :builtinLabel,
            catalogLabelJson = :catalogLabelJson,
            sourceKeyType = :sourceKeyType,
            buttonKey = :buttonKey,
            matchConclusionJson = :matchConclusionJson
        WHERE remoteId = :remoteId AND buttonId = :buttonId
        """
    )
    suspend fun updateLabelAndMetadata(
        remoteId: String,
        buttonId: String,
        label: String,
        builtinLabel: String?,
        catalogLabelJson: String?,
        sourceKeyType: Int?,
        buttonKey: String?,
        matchConclusionJson: String?
    ): Int

    @Query(
        """
        UPDATE remote_buttons
        SET matchConclusionJson = :matchConclusionJson
        WHERE remoteId = :remoteId AND buttonId = :buttonId
        """
    )
    suspend fun updateMatchConclusion(
        remoteId: String,
        buttonId: String,
        matchConclusionJson: String?
    ): Int

    @Query("DELETE FROM remote_buttons WHERE remoteId = :remoteId AND buttonId = :buttonId")
    suspend fun deleteById(remoteId: String, buttonId: String): Int

    @Query("DELETE FROM remote_buttons WHERE remoteId = :remoteId")
    suspend fun deleteByRemoteId(remoteId: String): Int

    @Query("DELETE FROM remote_buttons WHERE remoteId IN (:remoteIds)")
    suspend fun deleteByRemoteIdsChunk(remoteIds: List<String>): Int
}

@Dao
interface TrashRemoteDao {
    @Query(
        """
        SELECT entryId, remoteId,
               CASE WHEN length(CAST(profileJson AS BLOB)) <= 1048576 THEN profileJson ELSE NULL END AS profileJsonChunk,
               length(CAST(profileJson AS BLOB)) AS profileByteLength,
               deletedAt
        FROM trash_remotes
        ORDER BY deletedAt DESC
        """
    )
    suspend fun getAllChunkedRows(): List<TrashRemoteChunkedRow>

    @Query(
        """
        SELECT entryId, remoteId,
               CASE WHEN length(CAST(profileJson AS BLOB)) <= 1048576 THEN profileJson ELSE NULL END AS profileJsonChunk,
               length(CAST(profileJson AS BLOB)) AS profileByteLength,
               deletedAt
        FROM trash_remotes
        WHERE entryId = :entryId
        LIMIT 1
        """
    )
    suspend fun getChunkedRowByEntryId(entryId: String): TrashRemoteChunkedRow?

    @Query(
        """
        SELECT entryId, remoteId,
               CASE WHEN length(CAST(profileJson AS BLOB)) <= 1048576 THEN profileJson ELSE NULL END AS profileJsonChunk,
               length(CAST(profileJson AS BLOB)) AS profileByteLength,
               deletedAt
        FROM trash_remotes
        WHERE remoteId = :remoteId
        ORDER BY deletedAt DESC
        """
    )
    suspend fun getChunkedRowsByRemoteId(remoteId: String): List<TrashRemoteChunkedRow>

    @Query(
        "SELECT substr(CAST(profileJson AS BLOB), :startOneBased, :chunkSize) FROM trash_remotes WHERE entryId = :entryId"
    )
    suspend fun getProfileBlobChunk(entryId: String, startOneBased: Int, chunkSize: Int): ByteArray?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAll(entities: List<TrashRemoteEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: TrashRemoteEntity)

    @Query("DELETE FROM trash_remotes WHERE entryId = :entryId")
    suspend fun deleteByEntryId(entryId: String): Int

    @Query("DELETE FROM trash_remotes")
    suspend fun deleteAll(): Int

    @Query("SELECT EXISTS(SELECT 1 FROM trash_remotes WHERE entryId = :entryId)")
    suspend fun existsByEntryId(entryId: String): Boolean

    @Query("SELECT remoteId FROM trash_remotes WHERE entryId = :entryId LIMIT 1")
    suspend fun getRemoteIdByEntryId(entryId: String): String?

    @Query("SELECT EXISTS(SELECT 1 FROM trash_remotes WHERE remoteId = :remoteId)")
    suspend fun existsByRemoteId(remoteId: String): Boolean

    @Query("SELECT DISTINCT remoteId FROM trash_remotes")
    suspend fun getAllDistinctRemoteIds(): List<String>

    @Query("SELECT remoteId FROM trash_remotes WHERE deletedAt >= :since")
    suspend fun getRemoteIdsDeletedSince(since: Long): List<String>

    @Query("SELECT COUNT(*) FROM trash_remotes WHERE entryId IN (:entryIds)")
    suspend fun countByEntryIdsChunk(entryIds: List<String>): Int

    @Query("UPDATE trash_remotes SET deletedAt = :deletedAt WHERE entryId = :entryId")
    suspend fun updateDeletedAt(entryId: String, deletedAt: Long): Int
}

@Dao
interface RoomDao {
    @Query("SELECT * FROM rooms ORDER BY sortOrder ASC, name ASC")
    suspend fun getAllOrdered(): List<RoomEntity>

    @Query("SELECT name FROM rooms ORDER BY sortOrder ASC, name ASC")
    suspend fun getAllNames(): List<String>

    @Query("SELECT sortOrder FROM rooms WHERE name = :name LIMIT 1")
    suspend fun getSortOrder(name: String): Int?

    @Query("SELECT COALESCE(MAX(sortOrder), 0) FROM rooms")
    suspend fun getMaxSortOrder(): Int

    @Query("UPDATE rooms SET sortOrder = :sortOrder WHERE name = :name")
    suspend fun updateSortOrder(name: String, sortOrder: Int): Int

    @Upsert
    suspend fun upsertAll(entities: List<RoomEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: RoomEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreAll(entities: List<RoomEntity>): List<Long>

    @Query("DELETE FROM rooms WHERE name = :name")
    suspend fun deleteByName(name: String): Int

    @Query("SELECT COUNT(*) FROM rooms WHERE name IN (:names)")
    suspend fun countByNamesChunk(names: List<String>): Int
}

@Dao
interface StorageMetaDao {
    @Query("SELECT value FROM storage_meta WHERE `key` = :key LIMIT 1")
    suspend fun getValue(key: String): String?

    @Upsert
    suspend fun put(entity: StorageMetaEntity)

    @Query("DELETE FROM storage_meta WHERE `key` = :key")
    suspend fun delete(key: String): Int
}

internal suspend fun assembleChunkedUtf8(
    inlineChunk: String?,
    totalBytes: Int,
    fetchChunk: suspend (startOneBased: Int, chunkSize: Int) -> ByteArray?
): String {
    if (inlineChunk != null) return inlineChunk
    if (totalBytes <= 0) return ""
    val bytes = ByteArray(totalBytes)
    var offset = 0
    while (offset < totalBytes) {
        val chunkSize = minOf(BLOB_CHUNK_BYTES, totalBytes - offset)
        val chunk = fetchChunk(offset + 1, chunkSize)
            ?: throw IOException("Missing SQLite blob chunk at byte offset $offset")
        if (chunk.isEmpty()) {
            throw IOException("Empty SQLite blob chunk at byte offset $offset of $totalBytes")
        }
        val toCopy = minOf(chunk.size, totalBytes - offset)
        System.arraycopy(chunk, 0, bytes, offset, toCopy)
        offset += toCopy
    }
    return String(bytes, Charsets.UTF_8)
}

internal suspend fun RemoteDao.countByIds(ids: Collection<String>): Int {
    if (ids.isEmpty()) return 0
    return ids.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).sumOf { countByIdsChunk(it) }
}

internal data class GroupedRemoteButtons(
    val buttonsByRemoteId: Map<String, List<RemoteButtonEntity>>,
    val failedRemoteIds: Set<String>
)

internal suspend fun RemoteButtonDao.getByRemoteIdsGroupedSafely(
    remoteIds: Collection<String>
): GroupedRemoteButtons {
    if (remoteIds.isEmpty()) return GroupedRemoteButtons(emptyMap(), emptySet())
    val grouped = LinkedHashMap<String, MutableList<RemoteButtonEntity>>(remoteIds.size)
    val failed = LinkedHashSet<String>()
    for (chunk in remoteIds.distinct().chunked(BUTTON_QUERY_REMOTE_ID_CHUNK_SIZE)) {
        try {
            for (button in getByRemoteIdsChunk(chunk)) {
                grouped.getOrPut(button.remoteId) { ArrayList() }.add(button)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Fall back to per-remote queries so one oversized or corrupt row never blocks healthy remotes.
            for (remoteId in chunk) {
                try {
                    val buttons = getByRemoteId(remoteId)
                    if (buttons.isNotEmpty()) {
                        grouped[remoteId] = buttons.toMutableList()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed += remoteId
                }
            }
        }
    }
    return GroupedRemoteButtons(grouped, failed)
}

internal suspend fun RemoteButtonDao.deleteByRemoteIds(remoteIds: Collection<String>) {
    if (remoteIds.isEmpty()) return
    for (chunk in remoteIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE)) {
        deleteByRemoteIdsChunk(chunk)
    }
}

internal suspend fun RimoatDatabase.loadProfileById(id: String): RemoteProfile? {
    val entity = remoteDao().getById(id) ?: return null
    val buttons = remoteButtonDao().getByRemoteId(id)
    return RemoteEntityMapper.toProfile(entity, buttons)
}

internal suspend fun RimoatDatabase.upsertRemoteWithButtons(profile: RemoteProfile) {
    remoteDao().upsert(RemoteEntityMapper.toEntity(profile))
    remoteButtonDao().deleteByRemoteId(profile.id)
    val buttonEntities = RemoteEntityMapper.toButtonEntities(profile)
    if (buttonEntities.isNotEmpty()) {
        remoteButtonDao().insertAll(buttonEntities)
    }
}

internal suspend fun RimoatDatabase.upsertAllRemotesWithButtons(profiles: List<RemoteProfile>) {
    if (profiles.isEmpty()) return
    remoteDao().upsertAll(profiles.map(RemoteEntityMapper::toEntity))
    remoteButtonDao().deleteByRemoteIds(profiles.map { it.id })
    val allButtons = profiles.flatMap(RemoteEntityMapper::toButtonEntities)
    if (allButtons.isNotEmpty()) {
        remoteButtonDao().insertAll(allButtons)
    }
}

internal suspend fun RimoatDatabase.insertRemoteWithButtons(profile: RemoteProfile) {
    remoteDao().insert(RemoteEntityMapper.toEntity(profile))
    val buttonEntities = RemoteEntityMapper.toButtonEntities(profile)
    if (buttonEntities.isNotEmpty()) {
        remoteButtonDao().insertAll(buttonEntities)
    }
}

internal suspend fun RoomDao.nextSortOrderForInsert(): Int {
    val maxOrder = getMaxSortOrder()
    return if (maxOrder > 0) maxOrder + 1 else 0
}

internal suspend fun RoomDao.insertNewRoomIfAbsent(name: String): Long {
    if (name.isBlank()) return -1L
    return insertIgnore(RoomEntity(name = name, sortOrder = nextSortOrderForInsert()))
}

internal suspend fun RoomDao.insertNewRoomsIfAbsent(names: Collection<String>): List<String> {
    val distinctNames = names.filter { it.isNotBlank() }.distinct()
    if (distinctNames.isEmpty()) return emptyList()
    var nextOrder = nextSortOrderForInsert()
    val hasCustomOrder = nextOrder > 0
    val added = mutableListOf<String>()
    for (name in distinctNames) {
        val assignedOrder = if (hasCustomOrder) nextOrder else 0
        val rowId = insertIgnore(RoomEntity(name = name, sortOrder = assignedOrder))
        if (rowId != -1L) {
            added += name
            if (hasCustomOrder) nextOrder++
        }
    }
    return added
}

internal suspend fun TrashRemoteDao.materializeRow(row: TrashRemoteChunkedRow): TrashRemoteEntity {
    val profileJson = assembleChunkedUtf8(row.profileJsonChunk, row.profileByteLength) { start, size ->
        getProfileBlobChunk(row.entryId, start, size)
    }
    return TrashRemoteEntity(
        entryId = row.entryId,
        remoteId = row.remoteId,
        profileJson = profileJson,
        deletedAt = row.deletedAt
    )
}

internal suspend fun TrashRemoteDao.countByEntryIds(entryIds: Collection<String>): Int {
    if (entryIds.isEmpty()) return 0
    return entryIds.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).sumOf { countByEntryIdsChunk(it) }
}

internal suspend fun RoomDao.countByNames(names: Collection<String>): Int {
    if (names.isEmpty()) return 0
    return names.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).sumOf { countByNamesChunk(it) }
}
