package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrRemoteModel
import kotlinx.coroutines.CancellationException

internal data class PreparedModelData(
    val primaryTestKey: RemoteButton?,
    val secondaryTestKey: RemoteButton?,
    val allPreviewButtons: List<RemoteButton>,
    val distinguishingKeys: Set<String>
)

internal class PairingModelCache(private val irDbRepository: IrCatalog) {
    private val preparedModels = mutableMapOf<String, PreparedModelData>()
    private val profileButtonsCache = mutableMapOf<String, List<RemoteButton>>()

    operator fun get(remoteId: String) = preparedModels[remoteId]
    operator fun set(remoteId: String, data: PreparedModelData) { preparedModels[remoteId] = data }

    suspend fun prepare(model: IrRemoteModel, remotes: List<IrRemoteModel>): PreparedModelData {
        val (primary, secondary) = irDbRepository.getTestKeysForRemote(model.remoteId)
        val keys = cachedProfileButtons(model)
        return PreparedModelData(primary, secondary, keys, differences(model, remotes, keys))
    }

    fun clear() {
        preparedModels.clear()
        profileButtonsCache.clear()
    }

    private suspend fun cachedProfileButtons(model: IrRemoteModel): List<RemoteButton> {
        profileButtonsCache[model.remoteId]?.let { return it }
        return irDbRepository.buildRemoteProfile(model).buttons.also {
            profileButtonsCache[model.remoteId] = it
        }
    }

    private suspend fun differences(model: IrRemoteModel, remotes: List<IrRemoteModel>, keys: List<RemoteButton>): Set<String> {
        if (keys.none { it.acAction == null && it.hasSignal }) return emptySet()
        val neighbour = remotes.firstOrNull { it.remoteId != model.remoteId } ?: return emptySet()
        return runCatching { distinguishingPairingKeys(keys, cachedProfileButtons(neighbour)) }
            .getOrElse { if (it is CancellationException) throw it else emptySet() }
    }

}
