package org.qinyan.rimoat.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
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
    val brandIdx: Int?
)

@Entity(
    tableName = "remote_buttons",
    primaryKeys = ["remoteId", "buttonId"],
    foreignKeys = [
        ForeignKey(
            entity = RemoteEntity::class,
            parentColumns = ["id"],
            childColumns = ["remoteId"],
            onUpdate = ForeignKey.CASCADE,
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["remoteId"]),
        Index(value = ["remoteId", "sortOrder"])
    ]
)
data class RemoteButtonEntity(
    val remoteId: String,
    val buttonId: String,
    val sortOrder: Int,
    val label: String,
    val iconName: String?,
    val row: Int,
    val col: Int,
    val spanCol: Int,
    val signalType: String,
    val frequencyHz: Int,
    val rawPatternJson: String,
    val necAddress: Int?,
    val necCommand: Int?,
    val necExtended: Boolean,
    val sourceKeyType: Int?,
    val sourceSlot: String?,
    val alternateRawPatternJson: String,
    val alternateFrequencyHz: Int,
    val isLearned: Boolean,
    val acAction: String?,
    val builtinLabel: String?,
    val buttonKey: String?,
    val catalogLabelJson: String?,
    val captureSource: String?,
    val matchConclusionJson: String?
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
