package org.qinyan.rimoat.data

import android.content.Context
import androidx.room.withTransaction
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.data.db.RoomEntity

/** Called under the repository write mutex. Publish the new state only after both stores commit. */
internal suspend fun RimoatDatabase.commitBackupImport(
    context: Context,
    planned: List<RemoteProfile>,
    rooms: List<String>,
    preferences: PortablePreferences?,
    currentPreferences: PortablePreferences
) {
    val entities = planned.map(RemoteEntityMapper::toEntity)
    val roomsToInsert = (rooms + planned.map { it.room })
        .filter { it.isNotBlank() }
        .distinct()
        .map { RoomEntity(name = it) }
    var preferencesWritten = false
    try {
        withTransaction {
            if (entities.isNotEmpty()) {
                remoteDao().upsertAll(entities)
            }
            if (roomsToInsert.isNotEmpty()) {
                roomDao().insertIgnoreAll(roomsToInsert)
            }
            // Commit preferences as the final step so failure rolls back the Room transaction.
            preferences?.let {
                PortablePreferenceStore.write(context, it)
                preferencesWritten = true
            }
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
