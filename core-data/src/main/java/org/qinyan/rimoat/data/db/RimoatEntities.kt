package org.qinyan.rimoat.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "remotes",
    indices = [
        Index(value = ["room"]),
        Index(value = ["isFavorite", "updatedAt"])
    ]
)
data class RemoteEntity(
    @PrimaryKey val id: String,
    val name: String,
    val brand: String,
    val category: String,
    val room: String,
    val isFavorite: Boolean,
    val updatedAt: Long,
    val lastUsedAt: Long,
    val lastSentAt: Long,
    val sourceRemoteId: String?,
    val acProtocolId: Int?,
    val acSettingsJson: String,
    val useStaticAcButtons: Boolean,
    val verifiedFunctionsJson: String,
    val catalogVersion: Int,
    val panelLayoutJson: String,
    val applianceType: String?,
    val keySchemaVersion: Int,
    val brandIdx: Int?,
    val buttonsJson: String
)

/** Projection keeping each cursor row well under Android's 2 MiB CursorWindow limit. */
data class RemoteChunkedRow(
    val id: String,
    val name: String,
    val brand: String,
    val category: String,
    val room: String,
    val isFavorite: Boolean,
    val updatedAt: Long,
    val lastUsedAt: Long,
    val lastSentAt: Long,
    val sourceRemoteId: String?,
    val acProtocolId: Int?,
    val acSettingsJson: String,
    val useStaticAcButtons: Boolean,
    val verifiedFunctionsJson: String,
    val catalogVersion: Int,
    val panelLayoutJson: String,
    val applianceType: String?,
    val keySchemaVersion: Int,
    val brandIdx: Int?,
    val buttonsJsonChunk: String?,
    val buttonsByteLength: Int
)

@Entity(
    tableName = "trash_remotes",
    indices = [
        Index(value = ["remoteId"]),
        Index(value = ["deletedAt"])
    ]
)
data class TrashRemoteEntity(
    @PrimaryKey val entryId: String,
    val remoteId: String,
    val profileJson: String,
    val deletedAt: Long
)

/** Projection for byte-chunked reading of large deleted remote snapshots. */
data class TrashRemoteChunkedRow(
    val entryId: String,
    val remoteId: String,
    val profileJsonChunk: String?,
    val profileByteLength: Int,
    val deletedAt: Long
)

@Entity(tableName = "rooms")
data class RoomEntity(
    @PrimaryKey val name: String,
    @ColumnInfo(defaultValue = "0") val sortOrder: Int = 0
)

@Entity(tableName = "storage_meta")
data class StorageMetaEntity(
    @PrimaryKey val key: String,
    val value: String
)
