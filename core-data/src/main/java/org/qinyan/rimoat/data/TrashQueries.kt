package org.qinyan.rimoat.data

import kotlinx.coroutines.CancellationException
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.materializeRow
import org.qinyan.rimoat.data.db.TrashRemoteDao
import org.qinyan.rimoat.data.db.TrashRemoteChunkedRow

data class DeletedRemoteEntry(val entryId: String, val profile: RemoteProfile, val deletedAt: Long)

internal suspend fun TrashRemoteDao.deletedEntries(): List<DeletedRemoteEntry> =
    getAllChunkedRows().mapNotNull { decodeTrashEntry(it) }.sortedByDescending { it.deletedAt }

internal suspend fun TrashRemoteDao.findCandidate(id: String, entryId: String?): DeletedRemoteEntry? {
    if (entryId != null) {
        val row = getChunkedRowByEntryId(entryId) ?: return null
        return decodeTrashEntry(row)?.takeIf { it.profile.id == id }
    }
    for (row in getChunkedRowsByRemoteId(id)) {
        val entry = decodeTrashEntry(row) ?: continue
        if (entry.profile.id == id) return entry
    }
    return null
}

private suspend fun TrashRemoteDao.decodeTrashEntry(row: TrashRemoteChunkedRow): DeletedRemoteEntry? =
    try {
        val entity = materializeRow(row)
        DeletedRemoteEntry(entity.entryId, RemoteEntityMapper.decodeProfile(entity.profileJson), entity.deletedAt)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A damaged entry must not hide the other recoverable remotes.
        null
    }
