package org.qinyan.rimoat.data

import android.content.Context
import androidx.room.withTransaction
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.StorageMetaEntity
import org.qinyan.rimoat.data.db.insertNewRoomsIfAbsent
import org.qinyan.rimoat.data.db.loadProfileById
import org.qinyan.rimoat.data.db.upsertAllRemotesWithButtons
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.checkUiText

internal const val LAST_IMPORT_UNDO_META_KEY = "last_import_undo_tx_v1"
internal const val UNDONE_TX_PREFIX = "undone:"

internal data class CommittedBackupImport(
    val addedRooms: List<String>
)

/** Called under the repository write mutex. Publish the new state only after both stores commit. */
internal suspend fun RimoatDatabase.commitBackupImport(
    context: Context,
    planned: List<RemoteProfile>,
    existingIds: Set<String>,
    rooms: List<String>,
    preferences: PortablePreferences?,
    currentPreferences: PortablePreferences,
    transactionId: String? = null
): CommittedBackupImport {
    val roomsToInsert = (rooms + planned.map { it.room })
        .filter { it.isNotBlank() }
        .distinct()
    var preferencesWritten = false
    try {
        return withTransaction {
            if (planned.isNotEmpty()) {
                // Another writer may have created a destination while the snapshot was prepared.
                val currentIds = remoteDao().getAllIds().toSet()
                checkUiText(
                    planned.all { (it.id in existingIds) == (it.id in currentIds) },
                    R.string.backup_import_conflict_changed
                )
                upsertAllRemotesWithButtons(planned)
            }
            val addedRooms = roomDao().insertNewRoomsIfAbsent(roomsToInsert)
            if (transactionId != null && (planned.isNotEmpty() || addedRooms.isNotEmpty() || preferences != null)) {
                storageMetaDao().put(
                    StorageMetaEntity(
                        key = LAST_IMPORT_UNDO_META_KEY,
                        value = transactionId
                    )
                )
            }
            // Commit preferences as the final step so failure rolls back the Room transaction.
            preferences?.let {
                PortablePreferenceStore.write(context, it)
                preferencesWritten = true
            }
            CommittedBackupImport(addedRooms = addedRooms)
        }
    } catch (e: Exception) {
        if (preferencesWritten && preferences != null) {
            try {
                PortablePreferenceStore.write(context, currentPreferences)
            } catch (rollback: Exception) {
                e.addSuppressed(rollback)
            }
        }
        throw e
    }
}

/**
 * Surgically reverts the untouched portion of the last committed import inside a single Room
 * transaction, protecting post-import edits, deletions, ID collisions, and newly created data.
 */
internal suspend fun RimoatDatabase.commitBackupImportUndo(
    context: Context,
    plan: BackupImportUndoPreview.Ready,
    currentPreferences: PortablePreferences
): List<String> {
    val restoredRooms = plan.remotesToRestore
        .map { it.room }
        .filter { it.isNotBlank() }
        .distinct()
    val prefsToRestore = plan.preferencesToRestore?.takeIf { it.hasAny() }
    var preferencesWritten = false
    try {
        return withTransaction {
            val storedTxId = storageMetaDao().getValue(LAST_IMPORT_UNDO_META_KEY)
            checkUiText(
                storedTxId == plan.transactionId,
                R.string.backup_undo_already_applied_or_changed
            )

            // Re-verify every affected remote against the committed post-import fingerprint before mutating.
            for (restoreProfile in plan.remotesToRestore) {
                val expectedFp = plan.expectedCommittedFingerprints[restoreProfile.id]
                val currentProfile = loadProfileById(restoreProfile.id)
                checkUiText(currentProfile != null && expectedFp != null, R.string.backup_undo_state_changed)
                checkUiText(
                    RemoteBackupCodec.profileUndoFingerprint(checkNotNull(currentProfile)) == expectedFp,
                    R.string.backup_undo_state_changed
                )
            }
            for (addedEntry in plan.remotesToRemove) {
                val currentProfile = loadProfileById(addedEntry.id)
                checkUiText(currentProfile != null, R.string.backup_undo_state_changed)
                checkUiText(
                    RemoteBackupCodec.profileUndoFingerprint(checkNotNull(currentProfile)) == addedEntry.committedFingerprint,
                    R.string.backup_undo_state_changed
                )
            }

            if (plan.remotesToRestore.isNotEmpty()) {
                upsertAllRemotesWithButtons(plan.remotesToRestore)
            }
            if (restoredRooms.isNotEmpty()) {
                roomDao().insertNewRoomsIfAbsent(restoredRooms)
            }
            for (addedEntry in plan.remotesToRemove) {
                val deleted = remoteDao().deleteById(addedEntry.id)
                checkUiText(deleted == 1, R.string.backup_undo_state_changed)
            }

            val removedRooms = mutableListOf<String>()
            if (plan.roomsToRemove.isNotEmpty()) {
                val stillUsedRooms = remoteDao().getAll()
                    .mapNotNull { it.room.takeIf(String::isNotBlank) }
                    .toSet()
                for (roomName in plan.roomsToRemove) {
                    if (roomName !in stillUsedRooms && roomDao().deleteByName(roomName) > 0) {
                        removedRooms += roomName
                    }
                }
            }

            // Record undone marker inside the transaction so duplicate undo is impossible even across crashes.
            storageMetaDao().put(
                StorageMetaEntity(
                    key = LAST_IMPORT_UNDO_META_KEY,
                    value = "$UNDONE_TX_PREFIX${plan.transactionId}"
                )
            )

            // Restore preferences as the final step so any failure rolls back Room atomically.
            if (prefsToRestore != null) {
                PortablePreferenceStore.write(context, prefsToRestore)
                preferencesWritten = true
            }
            removedRooms
        }
    } catch (e: Exception) {
        if (preferencesWritten && prefsToRestore != null) {
            try {
                PortablePreferenceStore.write(context, currentPreferences)
            } catch (rollback: Exception) {
                e.addSuppressed(rollback)
            }
        }
        throw e
    }
}
