package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.AcTrialStepResult
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.hasValidStaticSignal

@androidx.annotation.VisibleForTesting
data class PreparedModelData(
    val primaryTestKey: RemoteButton?,
    val secondaryTestKey: RemoteButton?,
    val allPreviewButtons: List<RemoteButton>,
    val signalGroups: Map<String, PairingSignalGroup>
) {
    val pairingButtons = mergeModelPairingButtons(primaryTestKey, secondaryTestKey, allPreviewButtons)
    val distinguishingKeys = rankPairingKeys(allPreviewButtons, signalGroups)
}

@androidx.annotation.VisibleForTesting
class PairingModelCache(private val irDbRepository: IrCatalog) {
    private val preparedModels = mutableMapOf<String, PreparedModelData>()
    private val profileButtonsCache = mutableMapOf<String, List<RemoteButton>?>()
    private val acInitialTrialSignalsCache = mutableMapOf<String, Map<String, AcInitialTrialSignalKey>>()
    private val inFlightRemoteIds = mutableSetOf<String>()
    private var trackedRemoteIds: List<String> = emptyList()
    private var hasIndexableSignals = false
    private var signalGroups: Map<String, Map<String, PairingSignalGroup>> = emptyMap()
    private var signalGroupsDirty = false
    private var generation = 0L

    val allSignalGroups: Map<String, Map<String, PairingSignalGroup>>
        get() {
            if (signalGroupsDirty) {
                signalGroups = buildSignalGroupsSnapshot(trackedRemoteIds, profileButtonsCache, acInitialTrialSignalsCache)
                signalGroupsDirty = false
            }
            return signalGroups
        }

    val loadedButtons: Map<String, List<RemoteButton>?>
        get() = profileButtonsCache

    fun initialAcTrialSignalKey(remoteId: String, buttonId: String): AcInitialTrialSignalKey? =
        acInitialTrialSignalsCache[remoteId]?.get(buttonId)

    operator fun get(remoteId: String) = preparedModels[remoteId]

    fun hasUnindexedCandidates(remotes: List<IrRemoteModel>): Boolean =
        hasIndexableSignals &&
            remotes.size > EAGER_INDEX_THRESHOLD &&
            remotes.any { it.remoteId !in profileButtonsCache }

    suspend fun prepare(
        model: IrRemoteModel,
        remotes: List<IrRemoteModel>,
        eagerIndex: Boolean = true
    ): PreparedModelData {
        preparedModels[model.remoteId]?.let { return it }
        val startGen = generation
        val (primary, secondary) = irDbRepository.getTestKeysForRemote(model.remoteId)
        currentCoroutineContext().ensureActive()
        val cached = profileButtonsCache[model.remoteId]
        val keys = if (cached != null) {
            cached
        } else {
            inFlightRemoteIds += model.remoteId
            try {
                irDbRepository.buildRemoteProfile(model).buttons
            } finally {
                if (startGen == generation) inFlightRemoteIds -= model.remoteId
            }
        }
        currentCoroutineContext().ensureActive()
        if (startGen != generation) {
            return PreparedModelData(primary, secondary, keys, emptyMap())
        }

        val remoteIds = remotes.map { it.remoteId }
        if (trackedRemoteIds != remoteIds) {
            trackedRemoteIds = remoteIds
            signalGroupsDirty = true
        }
        val hasIndexableKeys = keys.any { it.isIndexablePairingKey() }
        if (hasIndexableKeys) {
            hasIndexableSignals = true
        }

        if (eagerIndex && remotes.size in 2..EAGER_INDEX_THRESHOLD && (signalGroups.isEmpty() || cached == null) && hasIndexableKeys) {
            indexCandidates(
                remotes = remotes,
                batch = remotes,
                selectedId = model.remoteId,
                selectedKeys = keys,
                expectedGen = startGen
            )
        } else {
            val newlyLoaded = cached == null
            profileButtonsCache[model.remoteId] = keys
            if (remotes.size > 1 && hasIndexableKeys) {
                if (model.remoteId !in acInitialTrialSignalsCache && keys.any { it.isAcInitialTrialPairingKey() }) {
                    val acMap = withContext(Dispatchers.Default) {
                        collectAcInitialTrialSignals(model, keys)
                    }
                    currentCoroutineContext().ensureActive()
                    if (startGen != generation) {
                        return PreparedModelData(primary, secondary, keys, emptyMap())
                    }
                    acInitialTrialSignalsCache[model.remoteId] = acMap
                }
                if (newlyLoaded || signalGroups.isEmpty()) {
                    signalGroupsDirty = true
                    refreshPreparedModelGroups(allSignalGroups)
                }
            }
        }

        val groups = if (remotes.size > 1 && hasIndexableKeys) {
            allSignalGroups[model.remoteId].orEmpty()
        } else {
            emptyMap()
        }
        return PreparedModelData(primary, secondary, keys, groups).also {
            if (startGen == generation) {
                preparedModels[model.remoteId] = it
            }
        }
    }

    /**
     * Loads up to [batchSize] unindexed candidates on [Dispatchers.Default] and refreshes
     * signal groups incrementally. Returns true if any candidate was indexed in this pass.
     */
    suspend fun indexNextBatch(
        remotes: List<IrRemoteModel>,
        batchSize: Int = PROGRESSIVE_BATCH_SIZE
    ): Boolean {
        if (remotes.size <= 1 || batchSize <= 0) return false
        val startGen = generation
        val pending = remotes
            .filter { it.remoteId !in profileButtonsCache && it.remoteId !in inFlightRemoteIds }
            .take(batchSize)
        if (pending.isEmpty()) return false
        return indexCandidates(
            remotes = remotes,
            batch = pending,
            selectedId = null,
            selectedKeys = null,
            expectedGen = startGen
        )
    }

    /** Progressively indexes all remaining candidates in small batches, yielding between batches. */
    suspend fun indexRemaining(
        remotes: List<IrRemoteModel>,
        batchSize: Int = PROGRESSIVE_BATCH_SIZE,
        onBatchIndexed: (suspend () -> Unit)? = null
    ) {
        if (remotes.size <= 1) return
        val startGen = generation
        while (startGen == generation) {
            currentCoroutineContext().ensureActive()
            val progressed = indexNextBatch(remotes, batchSize)
            if (!progressed || startGen != generation) break
            onBatchIndexed?.invoke()
            yield()
        }
    }

    fun clear() {
        generation++
        preparedModels.clear()
        profileButtonsCache.clear()
        acInitialTrialSignalsCache.clear()
        inFlightRemoteIds.clear()
        trackedRemoteIds = emptyList()
        hasIndexableSignals = false
        signalGroups = emptyMap()
        signalGroupsDirty = false
    }

    private fun refreshPreparedModelGroups(updated: Map<String, Map<String, PairingSignalGroup>>) {
        for (id in preparedModels.keys.toList()) {
            val existing = preparedModels[id] ?: continue
            val refreshedGroups = updated[id].orEmpty()
            if (existing.signalGroups != refreshedGroups) {
                preparedModels[id] = existing.copy(signalGroups = refreshedGroups)
            }
        }
    }

    private suspend fun collectAcInitialTrialSignals(
        remote: IrRemoteModel,
        buttons: List<RemoteButton>
    ): Map<String, AcInitialTrialSignalKey> {
        val acButtons = buttons.filter { it.isAcInitialTrialPairingKey() }
        if (acButtons.isEmpty()) return emptyMap()
        val initialSettings = try {
            withContext(Dispatchers.IO) { irDbRepository.initialAcTrialSettings(remote) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val perButton = LinkedHashMap<String, AcInitialTrialSignalKey>(acButtons.size)
        for (button in acButtons) {
            currentCoroutineContext().ensureActive()
            val signalKey = if (initialSettings != null) {
                try {
                    when (val step = withContext(Dispatchers.IO) {
                        irDbRepository.prepareAcTrialStep(remote, button, initialSettings)
                    }) {
                        is AcTrialStepResult.Ready -> AcInitialTrialSignalKey.fromSignals(step.signals)
                        is AcTrialStepResult.Blocked -> null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else if (button.hasValidStaticSignal(strictStorageLimits = false)) {
                AcInitialTrialSignalKey.fromSignals(listOf(button.toIrSignal()))
            } else {
                null
            }
            if (signalKey != null) {
                perButton[button.id] = signalKey
            }
        }
        return perButton
    }

    private fun buildSignalGroupsSnapshot(
        remoteIds: List<String>,
        loaded: Map<String, List<RemoteButton>?>,
        acSignals: Map<String, Map<String, AcInitialTrialSignalKey>>
    ): Map<String, Map<String, PairingSignalGroup>> {
        if (remoteIds.size <= 1) return emptyMap()
        val candidates = LinkedHashMap<String, List<RemoteButton>?>(remoteIds.size)
        for (id in remoteIds) {
            candidates[id] = loaded[id]
        }
        return groupPairingSignals(candidates, acSignals)
    }

    private suspend fun indexCandidates(
        remotes: List<IrRemoteModel>,
        batch: List<IrRemoteModel>,
        selectedId: String?,
        selectedKeys: List<RemoteButton>?,
        expectedGen: Long
    ): Boolean {
        // Work on isolated snapshots. A cancelled or superseded brand load must never populate its successor.
        val existingLoaded = profileButtonsCache.toMutableMap()
        val existingAc = acInitialTrialSignalsCache.toMutableMap()
        if (selectedId != null && selectedKeys != null) {
            existingLoaded[selectedId] = selectedKeys
        }
        val remoteIds = remotes.map { it.remoteId }
        val newlyLoadedButtons = LinkedHashMap<String, List<RemoteButton>?>()
        val newlyLoadedAc = LinkedHashMap<String, Map<String, AcInitialTrialSignalKey>>()

        val computedGroups = withContext(Dispatchers.Default) {
            for (remote in batch) {
                ensureActive()
                val buttons = if (remote.remoteId in existingLoaded) {
                    existingLoaded[remote.remoteId]
                } else {
                    try {
                        withContext(Dispatchers.IO) { irDbRepository.buildRemoteProfile(remote).buttons }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The selected profile can still be tested if another candidate failed to load.
                        null
                    }.also {
                        existingLoaded[remote.remoteId] = it
                        newlyLoadedButtons[remote.remoteId] = it
                    }
                }
                if (buttons != null && remote.remoteId !in existingAc && buttons.any { it.isAcInitialTrialPairingKey() }) {
                    val acMap = collectAcInitialTrialSignals(remote, buttons)
                    existingAc[remote.remoteId] = acMap
                    newlyLoadedAc[remote.remoteId] = acMap
                }
            }
            ensureActive()
            buildSignalGroupsSnapshot(remoteIds, existingLoaded, existingAc)
        }

        if (expectedGen != generation) return false

        trackedRemoteIds = remoteIds
        if (selectedId != null && selectedKeys != null) {
            profileButtonsCache[selectedId] = selectedKeys
        }
        for ((id, buttons) in newlyLoadedButtons) {
            if (profileButtonsCache[id] == null) {
                profileButtonsCache[id] = buttons
            }
        }
        acInitialTrialSignalsCache.putAll(newlyLoadedAc)
        // Recompute only if an on-demand prepare concurrently added a profile while this batch was suspended.
        signalGroups = if (profileButtonsCache.keys != existingLoaded.keys ||
            profileButtonsCache.any { (id, btns) -> btns != null && existingLoaded[id] == null }
        ) {
            buildSignalGroupsSnapshot(remoteIds, profileButtonsCache, acInitialTrialSignalsCache)
        } else {
            computedGroups
        }
        signalGroupsDirty = false
        refreshPreparedModelGroups(signalGroups)
        return true
    }

    companion object {
        /** Brands at or below this count index synchronously; larger brands load on demand and index progressively. */
        const val EAGER_INDEX_THRESHOLD = 12
        const val PROGRESSIVE_BATCH_SIZE = 12
    }
}
