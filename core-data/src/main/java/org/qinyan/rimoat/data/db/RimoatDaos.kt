package org.qinyan.rimoat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import java.io.IOException

internal const val BLOB_CHUNK_BYTES = 1_048_576
internal const val SQLITE_IN_CLAUSE_CHUNK_SIZE = 500

@Dao
interface RemoteDao {
    @Query(
        """
        SELECT id, name, brand, category, room, isFavorite, updatedAt, lastUsedAt, lastSentAt,
               sourceRemoteId, acProtocolId, acSettingsJson, useStaticAcButtons,
               verifiedFunctionsJson, catalogVersion, panelLayoutJson, applianceType,
               keySchemaVersion, brandIdx,
               CASE WHEN length(CAST(buttonsJson AS BLOB)) <= 1048576 THEN buttonsJson ELSE NULL END AS buttonsJsonChunk,
               length(CAST(buttonsJson AS BLOB)) AS buttonsByteLength
        FROM remotes
        ORDER BY isFavorite DESC, updatedAt DESC
        """
    )
    suspend fun getAllChunkedRows(): List<RemoteChunkedRow>

    @Query(
        """
        SELECT id, name, brand, category, room, isFavorite, updatedAt, lastUsedAt, lastSentAt,
               sourceRemoteId, acProtocolId, acSettingsJson, useStaticAcButtons,
               verifiedFunctionsJson, catalogVersion, panelLayoutJson, applianceType,
               keySchemaVersion, brandIdx,
               CASE WHEN length(CAST(buttonsJson AS BLOB)) <= 1048576 THEN buttonsJson ELSE NULL END AS buttonsJsonChunk,
               length(CAST(buttonsJson AS BLOB)) AS buttonsByteLength
        FROM remotes
        WHERE id = :id
        LIMIT 1
        """
    )
    suspend fun getChunkedRowById(id: String): RemoteChunkedRow?

    @Query(
        "SELECT substr(CAST(buttonsJson AS BLOB), :startOneBased, :chunkSize) FROM remotes WHERE id = :id"
    )
    suspend fun getButtonsBlobChunk(id: String, startOneBased: Int, chunkSize: Int): ByteArray?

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
        SET buttonsJson = :buttonsJson,
            verifiedFunctionsJson = :verifiedFunctionsJson,
            keySchemaVersion = :keySchemaVersion,
            panelLayoutJson = :panelLayoutJson,
            applianceType = :applianceType,
            brandIdx = :brandIdx,
            updatedAt = :ts
        WHERE id = :id
        """
    )
    suspend fun updateButtonsAndMetadata(
        id: String,
        buttonsJson: String,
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

    @Query("SELECT COUNT(*) FROM trash_remotes WHERE entryId IN (:entryIds)")
    suspend fun countByEntryIdsChunk(entryIds: List<String>): Int

    @Query("UPDATE trash_remotes SET deletedAt = :deletedAt WHERE entryId = :entryId")
    suspend fun updateDeletedAt(entryId: String, deletedAt: Long): Int
}

@Dao
interface RoomDao {
    @Query("SELECT name FROM rooms ORDER BY name ASC")
    suspend fun getAllNames(): List<String>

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

internal suspend fun RemoteDao.materializeRow(row: RemoteChunkedRow): RemoteEntity {
    val buttonsJson = assembleChunkedUtf8(row.buttonsJsonChunk, row.buttonsByteLength) { start, size ->
        getButtonsBlobChunk(row.id, start, size)
    }
    return RemoteEntity(
        id = row.id,
        name = row.name,
        brand = row.brand,
        category = row.category,
        room = row.room,
        isFavorite = row.isFavorite,
        updatedAt = row.updatedAt,
        lastUsedAt = row.lastUsedAt,
        lastSentAt = row.lastSentAt,
        sourceRemoteId = row.sourceRemoteId,
        acProtocolId = row.acProtocolId,
        acSettingsJson = row.acSettingsJson,
        useStaticAcButtons = row.useStaticAcButtons,
        verifiedFunctionsJson = row.verifiedFunctionsJson,
        catalogVersion = row.catalogVersion,
        panelLayoutJson = row.panelLayoutJson,
        applianceType = row.applianceType,
        keySchemaVersion = row.keySchemaVersion,
        brandIdx = row.brandIdx,
        buttonsJson = buttonsJson
    )
}

internal suspend fun RemoteDao.getByIdChunked(id: String): RemoteEntity? =
    getChunkedRowById(id)?.let { materializeRow(it) }

internal suspend fun RemoteDao.countByIds(ids: Collection<String>): Int {
    if (ids.isEmpty()) return 0
    return ids.distinct().chunked(SQLITE_IN_CLAUSE_CHUNK_SIZE).sumOf { countByIdsChunk(it) }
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
