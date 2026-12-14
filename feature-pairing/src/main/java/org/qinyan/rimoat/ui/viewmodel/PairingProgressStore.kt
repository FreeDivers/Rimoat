package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.update
import org.qinyan.rimoat.data.RemoteButton

internal data class ProgressCheckpointKey(
    val categoryId: Int?,
    val brandId: Int?,
    val step: AddRemoteStep,
    val query: String,
    val remoteId: String?,
    val customName: String,
    val observations: Map<String, PairingObservation>
)

internal class PairingProgressStore(private val savedStateHandle: SavedStateHandle) {
    private val progressJson = Json { ignoreUnknownKeys = true }
    private val savedProgressJson: String? = savedStateHandle["pairing_progress"]
    var progress = decodeProgress(savedProgressJson)
    private var lastPersistedProgress: PairingProgress? = savedProgressJson?.let { progress }
    private fun decodeProgress(json: String?): PairingProgress = runCatching {
        json?.let { progressJson.decodeFromString<PairingProgress>(it) }?.takeIf { it.version in 1..2 }
    }.getOrNull() ?: PairingProgress()
    fun checkpoint(state: AddRemoteUiState) {
        progress = progress.copy(categoryId = state.selectedCategory?.id, brandId = state.selectedBrand?.brandIdx,
            step = state.step, query = state.brandSearchQuery)
        val category = state.selectedCategory
        val brand = state.selectedBrand
        val model = state.currentRemote
        if (category != null && brand != null && model != null && state.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)) {
            val key = brandKey(category.id, brand.brandIdx)
            updateBrandProgress(key) { previous ->
                previous.copy(remoteId = model.remoteId, name = state.customRemoteName)
            }
        }
        persistProgress()
    }

    fun observationsFor(
        state: AddRemoteUiState,
        remoteId: String,
        buttons: List<RemoteButton>,
        brandIdx: Int? = state.selectedBrand?.brandIdx
    ): Map<String, PairingObservation> {
        val key = brandKey(state.selectedCategory?.id ?: return emptyMap(), brandIdx ?: return emptyMap())
        val brand = progress.brands[key] ?: return emptyMap()
        val legacy = brand.verified[remoteId].orEmpty().mapValues { PairingObservation(it.value, PairingResult.VALID, sent = true) }
        val records = legacy + brand.observations[remoteId].orEmpty()
        return buttons.distinctBy { it.id }.mapNotNull { button ->
            records[button.id]?.takeIf { it.fingerprint == pairingFingerprint(button) }?.let { button.id to it }
        }.toMap()
    }
    fun verifiedFor(
        state: AddRemoteUiState,
        remoteId: String,
        buttons: List<RemoteButton>,
        brandIdx: Int? = state.selectedBrand?.brandIdx
    ): Set<String> {
        val records = observationsFor(state, remoteId, buttons, brandIdx)
        return buttons.filter { records[it.id]?.result == PairingResult.VALID }.map { it.id }.toSet()
    }
    fun recordObservation(state: AddRemoteUiState, button: RemoteButton, observation: PairingObservation) {
        val key = brandKey(state.selectedCategory?.id ?: return, state.selectedBrand?.brandIdx ?: return)
        val model = state.currentRemote?.remoteId ?: return
        updateBrandProgress(key) { brand ->
            brand.copy(
                observations = brand.observations + (model to (brand.observations[model].orEmpty() + (button.id to observation))),
                verified = brand.verified + (model to (brand.verified[model].orEmpty() - button.id))
            )
        }
        persistProgress()
    }

    fun brandKey(category: Int, brand: Int) = "$category:$brand"
    fun updateBrandProgress(key: String, update: (BrandProgress) -> BrandProgress) {
        val updated = update(progress.brands[key] ?: BrandProgress())
        val reordered = (progress.brands - key) + (key to updated)
        val bounded = if (reordered.size <= MAX_SAVED_BRANDS) {
            reordered
        } else {
            reordered.entries.drop(reordered.size - MAX_SAVED_BRANDS).associate { it.key to it.value }
        }
        progress = progress.copy(brands = bounded)
    }
    fun persistProgress() {
        if (progress == lastPersistedProgress) return
        if (progress == PairingProgress()) {
            savedStateHandle.remove<String>("pairing_progress")
            lastPersistedProgress = progress
            return
        }
        val serialized = progressJson.encodeToString(progress)
        if (savedStateHandle.get<String>("pairing_progress") != serialized) {
            savedStateHandle["pairing_progress"] = serialized
        }
        lastPersistedProgress = progress
    }
    fun clear() {
        progress = PairingProgress()
        lastPersistedProgress = null
        savedStateHandle.remove<String>("pairing_progress")
    }

    private companion object {
        private const val MAX_SAVED_BRANDS = 5
    }
}
