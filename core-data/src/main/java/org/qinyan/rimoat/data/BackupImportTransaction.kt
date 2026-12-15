package org.qinyan.rimoat.data

import android.content.Context
import androidx.room.withTransaction
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.RoomEntity
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.checkUiText

/** Called under the repository write mutex. Publish the new state only after both stores commit. */
internal suspend fun RimoatDatabase.commitBackupImport(
    context: Context,
    planned: List<RemoteProfile>,
    existingIds: Set<String>,
    rooms: List<String>,
    preferences: PortablePreferences?,
    currentPreferences: PortablePreferences
): Int {
    val entities = planned.map(RemoteEntityMapper::toEntity)
    val roomsToInsert = (rooms + planned.map { it.room })
        .filter { it.isNotBlank() }
        .distinct()
        .map { RoomEntity(name = it) }
    var preferencesWritten = false
    try {
        return withTransaction {
            if (entities.isNotEmpty()) {
                // Another writer may have created a destination while the snapshot was prepared.
                val currentIds = remoteDao().getAllIds().toSet()
                checkUiText(entities.all { (it.id in existingIds) == (it.id in currentIds) }, R.string.backup_import_conflict_changed)
                remoteDao().upsertAll(entities)
            }
            val roomsAdded = if (roomsToInsert.isEmpty()) 0 else
                roomDao().insertIgnoreAll(roomsToInsert).count { it != -1L }
            // Commit preferences as the final step so failure rolls back the Room transaction.
            preferences?.let {
                PortablePreferenceStore.write(context, it)
                preferencesWritten = true
            }
            roomsAdded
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
