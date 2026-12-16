package org.qinyan.rimoat.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
    val distinguishingKeys = rankPairingKeys(allPreviewButtons, signalGroups)
}

@androidx.annotation.VisibleForTesting
class PairingModelCache(private val irDbRepository: IrCatalog) {
    private val preparedModels = mutableMapOf<String, PreparedModelData>()
    private val profileButtonsCache = mutableMapOf<String, List<RemoteButton>?>()
    private val acInitialTrialSignalsCache = mutableMapOf<String, Map<String, AcInitialTrialSignalKey>>()
    private var signalGroups: Map<String, Map<String, PairingSignalGroup>> = emptyMap()

    val allSignalGroups: Map<String, Map<String, PairingSignalGroup>>
        get() = signalGroups

    val loadedButtons: Map<String, List<RemoteButton>?>
        get() = profileButtonsCache

    fun initialAcTrialSignalKey(remoteId: String, buttonId: String): AcInitialTrialSignalKey? =
        acInitialTrialSignalsCache[remoteId]?.get(buttonId)

    operator fun get(remoteId: String) = preparedModels[remoteId]

    suspend fun prepare(model: IrRemoteModel, remotes: List<IrRemoteModel>): PreparedModelData {
        preparedModels[model.remoteId]?.let { return it }
        val (primary, secondary) = irDbRepository.getTestKeysForRemote(model.remoteId)
        currentCoroutineContext().ensureActive()
        val cached = profileButtonsCache[model.remoteId]
        val keys = cached ?: irDbRepository.buildRemoteProfile(model).buttons
        currentCoroutineContext().ensureActive()
        if (remotes.size > 1 && (signalGroups.isEmpty() || cached == null) && keys.any { it.isIndexablePairingKey() }) {
            indexSignals(remotes, model.remoteId, keys)
        } else {
            profileButtonsCache[model.remoteId] = keys
        }
        val groups = signalGroups[model.remoteId].orEmpty()
        return PreparedModelData(primary, secondary, keys, groups).also { preparedModels[model.remoteId] = it }
    }

    fun clear() {
        preparedModels.clear()
        profileButtonsCache.clear()
        acInitialTrialSignalsCache.clear()
        signalGroups = emptyMap()
    }

    private suspend fun collectAcInitialTrialSignals(
        remote: IrRemoteModel,
        buttons: List<RemoteButton>
    ): Map<String, AcInitialTrialSignalKey> {
        val acButtons = buttons.filter { it.isAcInitialTrialPairingKey() }
        if (acButtons.isEmpty()) return emptyMap()
        val initialSettings = try {
            irDbRepository.initialAcTrialSettings(remote)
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
                    when (val step = irDbRepository.prepareAcTrialStep(remote, button, initialSettings)) {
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

    private suspend fun indexSignals(remotes: List<IrRemoteModel>, selected: String, keys: List<RemoteButton>) {
        // Work on an isolated snapshot. A cancelled brand load must never populate its successor.
        val loaded = profileButtonsCache.toMutableMap()
        val acSignals = acInitialTrialSignalsCache.toMutableMap()
        loaded[selected] = keys
        val groups = withContext(Dispatchers.Default) {
            for (remote in remotes) {
                ensureActive()
                val buttons = if (remote.remoteId in loaded) {
                    loaded[remote.remoteId]
                } else {
                    try {
                        irDbRepository.buildRemoteProfile(remote).buttons
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The selected profile can still be tested if another candidate failed to load.
                        null
                    }.also { loaded[remote.remoteId] = it }
                }
                if (buttons != null && remote.remoteId !in acSignals && buttons.any { it.isAcInitialTrialPairingKey() }) {
                    acSignals[remote.remoteId] = collectAcInitialTrialSignals(remote, buttons)
                }
            }
            ensureActive()
            groupPairingSignals(loaded, acSignals)
        }
        profileButtonsCache.putAll(loaded)
        acInitialTrialSignalsCache.putAll(acSignals)
        signalGroups = groups
        preparedModels.clear()
    }
}
