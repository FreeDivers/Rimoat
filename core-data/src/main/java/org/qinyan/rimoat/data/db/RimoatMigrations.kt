package org.qinyan.rimoat.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import java.io.IOException

private const val V1_MIGRATION_BLOB_CHUNK_BYTES = 1_048_576

internal val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val startedTransaction = !db.inTransaction()
        if (startedTransaction) {
            db.beginTransaction()
        }
        try {
            migrateV1ToV2InTransaction(db)
            if (startedTransaction) {
                db.setTransactionSuccessful()
            }
        } finally {
            if (startedTransaction) {
                db.endTransaction()
            }
        }
    }
}

private fun migrateV1ToV2InTransaction(db: SupportSQLiteDatabase) {
    db.execSQL("DROP INDEX IF EXISTS `index_remotes_room`")
    db.execSQL("DROP INDEX IF EXISTS `index_remotes_isFavorite_updatedAt`")
    db.execSQL("ALTER TABLE `remotes` RENAME TO `remotes_v1_legacy`")

    db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `remotes` (
            `id` TEXT NOT NULL,
            `name` TEXT NOT NULL,
            `brand` TEXT NOT NULL,
            `category` TEXT NOT NULL,
            `room` TEXT NOT NULL,
            `isFavorite` INTEGER NOT NULL,
            `updatedAt` INTEGER NOT NULL,
            `lastUsedAt` INTEGER NOT NULL,
            `lastSentAt` INTEGER NOT NULL,
            `sourceRemoteId` TEXT,
            `acProtocolId` INTEGER,
            `acSettingsJson` TEXT NOT NULL,
            `useStaticAcButtons` INTEGER NOT NULL,
            `verifiedFunctionsJson` TEXT NOT NULL,
            `catalogVersion` INTEGER NOT NULL,
            `panelLayoutJson` TEXT NOT NULL,
            `applianceType` TEXT,
            `keySchemaVersion` INTEGER NOT NULL,
            `brandIdx` INTEGER,
            PRIMARY KEY(`id`)
        )
        """.trimIndent()
    )

    db.execSQL(
        """
        INSERT INTO `remotes` (
            `id`, `name`, `brand`, `category`, `room`, `isFavorite`,
            `updatedAt`, `lastUsedAt`, `lastSentAt`, `sourceRemoteId`,
            `acProtocolId`, `acSettingsJson`, `useStaticAcButtons`,
            `verifiedFunctionsJson`, `catalogVersion`, `panelLayoutJson`,
            `applianceType`, `keySchemaVersion`, `brandIdx`
        )
        SELECT
            `id`, `name`, `brand`, `category`, `room`, `isFavorite`,
            `updatedAt`, `lastUsedAt`, `lastSentAt`, `sourceRemoteId`,
            `acProtocolId`, `acSettingsJson`, `useStaticAcButtons`,
            `verifiedFunctionsJson`, `catalogVersion`, `panelLayoutJson`,
            `applianceType`, `keySchemaVersion`, `brandIdx`
        FROM `remotes_v1_legacy`
        """.trimIndent()
    )

    db.execSQL("CREATE INDEX IF NOT EXISTS `index_remotes_room` ON `remotes` (`room`)")
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_remotes_isFavorite_updatedAt` ON `remotes` (`isFavorite`, `updatedAt`)"
    )

    db.execSQL(
        """
        CREATE TABLE IF NOT EXISTS `remote_buttons` (
            `remoteId` TEXT NOT NULL,
            `buttonId` TEXT NOT NULL,
            `sortOrder` INTEGER NOT NULL,
            `label` TEXT NOT NULL,
            `iconName` TEXT,
            `row` INTEGER NOT NULL,
            `col` INTEGER NOT NULL,
            `spanCol` INTEGER NOT NULL,
            `signalType` TEXT NOT NULL,
            `frequencyHz` INTEGER NOT NULL,
            `rawPatternJson` TEXT NOT NULL,
            `necAddress` INTEGER,
            `necCommand` INTEGER,
            `necExtended` INTEGER NOT NULL,
            `sourceKeyType` INTEGER,
            `sourceSlot` TEXT,
            `alternateRawPatternJson` TEXT NOT NULL,
            `alternateFrequencyHz` INTEGER NOT NULL,
            `isLearned` INTEGER NOT NULL,
            `acAction` TEXT,
            `builtinLabel` TEXT,
            `buttonKey` TEXT,
            `catalogLabelJson` TEXT,
            `captureSource` TEXT,
            `matchConclusionJson` TEXT,
            PRIMARY KEY(`remoteId`, `buttonId`),
            FOREIGN KEY(`remoteId`) REFERENCES `remotes`(`id`) ON UPDATE CASCADE ON DELETE CASCADE
        )
        """.trimIndent()
    )
    db.execSQL("CREATE INDEX IF NOT EXISTS `index_remote_buttons_remoteId` ON `remote_buttons` (`remoteId`)")
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_remote_buttons_remoteId_sortOrder` ON `remote_buttons` (`remoteId`, `sortOrder`)"
    )

    // Query only (id, byteLength) first so oversized buttonsJson columns never enter a multi-column CursorWindow.
    val legacyHeaders = ArrayList<Pair<String, Int>>()
    db.query("SELECT `id`, length(CAST(`buttonsJson` AS BLOB)) FROM `remotes_v1_legacy`").use { cursor ->
        while (cursor.moveToNext()) {
            legacyHeaders.add(cursor.getString(0) to cursor.getInt(1))
        }
    }

    if (legacyHeaders.isNotEmpty()) {
        db.compileStatement(
            """
            INSERT OR REPLACE INTO `remote_buttons` (
                `remoteId`, `buttonId`, `sortOrder`, `label`, `iconName`,
                `row`, `col`, `spanCol`, `signalType`, `frequencyHz`,
                `rawPatternJson`, `necAddress`, `necCommand`, `necExtended`,
                `sourceKeyType`, `sourceSlot`, `alternateRawPatternJson`,
                `alternateFrequencyHz`, `isLearned`, `acAction`, `builtinLabel`,
                `buttonKey`, `catalogLabelJson`, `captureSource`, `matchConclusionJson`
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        ).use { insertStmt ->
            for ((remoteId, totalBytes) in legacyHeaders) {
                val buttonsJson = readV1ButtonsJsonChunked(db, remoteId, totalBytes)
                if (buttonsJson.isBlank()) continue
                val buttons = RemoteEntityMapper.decodeButtonsJson(buttonsJson)
                for ((index, button) in buttons.withIndex()) {
                    val entity = RemoteEntityMapper.toButtonEntity(
                        remoteId = remoteId,
                        sortOrder = index,
                        button = button
                    )
                    bindRemoteButtonStatement(insertStmt, entity)
                    insertStmt.executeInsert()
                }
            }
        }
    }

    db.execSQL("DROP TABLE `remotes_v1_legacy`")
}

private fun readV1ButtonsJsonChunked(
    db: SupportSQLiteDatabase,
    remoteId: String,
    totalBytes: Int
): String {
    if (totalBytes <= 0) return ""
    val bytes = ByteArray(totalBytes)
    var offset = 0
    while (offset < totalBytes) {
        val chunkSize = minOf(V1_MIGRATION_BLOB_CHUNK_BYTES, totalBytes - offset)
        val chunk = db.query(
            "SELECT substr(CAST(`buttonsJson` AS BLOB), ?, ?) FROM `remotes_v1_legacy` WHERE `id` = ?",
            arrayOf<Any>(offset + 1, chunkSize, remoteId)
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getBlob(0) else null
        } ?: throw IOException("Missing v1 buttonsJson blob chunk at byte offset $offset for remote $remoteId")
        if (chunk.isEmpty()) {
            throw IOException("Empty v1 buttonsJson blob chunk at byte offset $offset of $totalBytes for remote $remoteId")
        }
        val toCopy = minOf(chunk.size, totalBytes - offset)
        System.arraycopy(chunk, 0, bytes, offset, toCopy)
        offset += toCopy
    }
    return String(bytes, Charsets.UTF_8)
}

private fun bindRemoteButtonStatement(
    stmt: SupportSQLiteStatement,
    entity: RemoteButtonEntity
) {
    stmt.clearBindings()
    stmt.bindString(1, entity.remoteId)
    stmt.bindString(2, entity.buttonId)
    stmt.bindLong(3, entity.sortOrder.toLong())
    stmt.bindString(4, entity.label)
    stmt.bindNullableString(5, entity.iconName)
    stmt.bindLong(6, entity.row.toLong())
    stmt.bindLong(7, entity.col.toLong())
    stmt.bindLong(8, entity.spanCol.toLong())
    stmt.bindString(9, entity.signalType)
    stmt.bindLong(10, entity.frequencyHz.toLong())
    stmt.bindString(11, entity.rawPatternJson)
    stmt.bindNullableInt(12, entity.necAddress)
    stmt.bindNullableInt(13, entity.necCommand)
    stmt.bindLong(14, if (entity.necExtended) 1L else 0L)
    stmt.bindNullableInt(15, entity.sourceKeyType)
    stmt.bindNullableString(16, entity.sourceSlot)
    stmt.bindString(17, entity.alternateRawPatternJson)
    stmt.bindLong(18, entity.alternateFrequencyHz.toLong())
    stmt.bindLong(19, if (entity.isLearned) 1L else 0L)
    stmt.bindNullableString(20, entity.acAction)
    stmt.bindNullableString(21, entity.builtinLabel)
    stmt.bindNullableString(22, entity.buttonKey)
    stmt.bindNullableString(23, entity.catalogLabelJson)
    stmt.bindNullableString(24, entity.captureSource)
    stmt.bindNullableString(25, entity.matchConclusionJson)
}

private fun SupportSQLiteStatement.bindNullableString(index: Int, value: String?) {
    if (value == null) bindNull(index) else bindString(index, value)
}

private fun SupportSQLiteStatement.bindNullableInt(index: Int, value: Int?) {
    if (value == null) bindNull(index) else bindLong(index, value.toLong())
}
