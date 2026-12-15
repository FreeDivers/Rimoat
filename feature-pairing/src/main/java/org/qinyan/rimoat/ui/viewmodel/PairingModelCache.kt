package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrRemoteModel

internal data class PreparedModelData(
    val primaryTestKey: RemoteButton?,
    val secondaryTestKey: RemoteButton?,
    val allPreviewButtons: List<RemoteButton>,
    val signalGroups: Map<String, PairingSignalGroup>
) {
    val distinguishingKeys = rankPairingKeys(allPreviewButtons, signalGroups)
}

internal class PairingModelCache(private val irDbRepository: IrCatalog) {
    private val preparedModels = mutableMapOf<String, PreparedModelData>()
    private val profileButtonsCache = mutableMapOf<String, List<RemoteButton>?>()
    private var signalGroups: Map<String, Map<String, PairingSignalGroup>> = emptyMap()

    val allSignalGroups: Map<String, Map<String, PairingSignalGroup>>
        get() = signalGroups

    val loadedButtons: Map<String, List<RemoteButton>?>
        get() = profileButtonsCache

    operator fun get(remoteId: String) = preparedModels[remoteId]

    suspend fun prepare(model: IrRemoteModel, remotes: List<IrRemoteModel>): PreparedModelData {
        preparedModels[model.remoteId]?.let { return it }
        val (primary, secondary) = irDbRepository.getTestKeysForRemote(model.remoteId)
        currentCoroutineContext().ensureActive()
        val cached = profileButtonsCache[model.remoteId]
        val keys = cached ?: irDbRepository.buildRemoteProfile(model).buttons
        currentCoroutineContext().ensureActive()
        if (remotes.size > 1 && (signalGroups.isEmpty() || cached == null) && keys.any { it.isStaticPairingKey() }) {
            indexSignals(remotes, model.remoteId, keys)
        } else profileButtonsCache[model.remoteId] = keys
        val groups = signalGroups[model.remoteId].orEmpty()
        return PreparedModelData(primary, secondary, keys, groups).also { preparedModels[model.remoteId] = it }
    }

    fun clear() {
        preparedModels.clear()
        profileButtonsCache.clear()
        signalGroups = emptyMap()
    }

    private suspend fun indexSignals(remotes: List<IrRemoteModel>, selected: String, keys: List<RemoteButton>) {
        // Work on an isolated snapshot. A cancelled brand load must never populate its successor.
        val loaded = profileButtonsCache.toMutableMap()
        loaded[selected] = keys
        val groups = withContext(Dispatchers.Default) {
            for (remote in remotes) {
                ensureActive()
                if (remote.remoteId in loaded) continue
                loaded[remote.remoteId] = try {
                    irDbRepository.buildRemoteProfile(remote).buttons
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The selected profile can still be tested if another candidate failed to load.
                    null
                }
            }
            ensureActive()
            groupPairingSignals(loaded)
        }
        profileButtonsCache.putAll(loaded)
        signalGroups = groups
        preparedModels.clear()
    }
}
