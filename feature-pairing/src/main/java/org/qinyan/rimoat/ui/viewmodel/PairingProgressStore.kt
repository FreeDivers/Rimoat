package org.qinyan.rimoat.ui.viewmodel

import androidx.lifecycle.SavedStateHandle
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrRemoteModel

@androidx.annotation.VisibleForTesting
data class ProgressCheckpointKey(
    val categoryId: Int?,
    val brandId: Int?,
    val step: AddRemoteStep,
    val query: String,
    val remoteId: String?,
    val customName: String,
    val observations: Map<String, PairingObservation>,
    val activeCandidateIds: Set<String>,
    val candidateStatus: PairingCandidateStatus,
    val canUndoFeedback: Boolean,
    val captureQuery: CaptureQuery? = null
)

@androidx.annotation.VisibleForTesting
data class PairingSessionEvaluation(
    val observations: Map<String, PairingObservation>,
    val verifiedFunctions: Set<String>,
    val distinguishingKeys: List<String>,
    val recommendedKeyId: String?,
    val activeCandidateIds: Set<String>,
    val candidateMatchCounts: Map<String, Int>,
    val candidateMismatchCounts: Map<String, Int>,
    val candidateStatus: PairingCandidateStatus,
    val canUndoFeedback: Boolean,
    val canRestoreCandidates: Boolean
)

@androidx.annotation.VisibleForTesting
fun mergeModelPairingButtons(
    primaryTestKey: RemoteButton?,
    secondaryTestKey: RemoteButton?,
    allPreviewButtons: List<RemoteButton>
): List<RemoteButton> {
    val preferred = listOfNotNull(primaryTestKey, secondaryTestKey).map { test ->
        allPreviewButtons.firstOrNull { it.id == test.id } ?: test
    }
    return (preferred + allPreviewButtons).distinctBy { it.id }
}

@androidx.annotation.VisibleForTesting
class PairingProgressStore(private val savedStateHandle: SavedStateHandle) {
    private val progressJson = Json { ignoreUnknownKeys = true }
    private val savedProgressJson: String? = savedStateHandle["pairing_progress"]
    var progress = decodeProgress(savedProgressJson)
    private var lastPersistedProgress: PairingProgress? = savedProgressJson?.let { progress }
    private val sessionTestedButtons = mutableMapOf<String, MutableMap<String, RemoteButton>>()

    private fun decodeProgress(json: String?): PairingProgress = runCatching {
        json?.let { progressJson.decodeFromString<PairingProgress>(it) }?.takeIf { it.version in 1..2 }
    }.getOrNull() ?: PairingProgress()

    fun checkpoint(state: AddRemoteUiState) {
        progress = progress.copy(
            categoryId = state.selectedCategory?.id,
            brandId = state.selectedBrand?.brandIdx,
            step = state.step,
            query = state.brandSearchQuery,
            captureQuery = state.captureSession?.query
        )
        val category = state.selectedCategory
        val brand = state.selectedBrand
        val model = state.currentRemote
        if (category != null && brand != null && model != null &&
            state.step in listOf(AddRemoteStep.WIZARD, AddRemoteStep.CONFIRM)
        ) {
            val key = sessionKey(category.id, brand.brandIdx, state.isCaptureMatchedSession)
            updateBrandProgress(key) { previous ->
                previous.copy(remoteId = model.remoteId, name = state.customRemoteName)
            }
        }
        persistProgress()
    }

    private fun rawFeedbackHistory(brand: BrandProgress): List<PairingFeedbackRecord> {
        if (brand.feedbackHistory.isNotEmpty() || brand.nextSequence > 1L) {
            return brand.feedbackHistory
        }
        val combinedByRemote = LinkedHashMap<String, MutableMap<String, PairingObservation>>()
        for ((remoteId, legacyMap) in brand.verified) {
            val target = combinedByRemote.getOrPut(remoteId) { LinkedHashMap() }
            for ((buttonId, fp) in legacyMap) {
                target[buttonId] = PairingObservation(fp, PairingResult.VALID, sent = true)
            }
        }
        for ((remoteId, obsMap) in brand.observations) {
            val target = combinedByRemote.getOrPut(remoteId) { LinkedHashMap() }
            for ((buttonId, obs) in obsMap) {
                target[buttonId] = obs
            }
        }
        val migrated = mutableListOf<PairingFeedbackRecord>()
        var seq = 1L
        for ((remoteId, obsMap) in combinedByRemote) {
            for ((buttonId, obs) in obsMap) {
                if (obs.isDirectConfirmation) {
                    migrated += PairingFeedbackRecord(
                        sequence = seq++,
                        remoteId = remoteId,
                        buttonId = buttonId,
                        fingerprint = obs.fingerprint,
                        result = obs.result
                    )
                }
            }
        }
        return migrated
    }

    private fun normalizeBrandHistory(brand: BrandProgress): BrandProgress {
        if (brand.feedbackHistory.isNotEmpty() || brand.nextSequence > 1L) return brand
        val history = rawFeedbackHistory(brand)
        val nextSeq = (history.maxOfOrNull { it.sequence } ?: 0L) + 1L
        val unconfirmedOnly = brand.observations
            .mapValues { (_, records) -> records.filterValues { !it.isConfirmed } }
            .filterValues { it.isNotEmpty() }
        return brand.copy(
            verified = emptyMap(),
            observations = unconfirmedOnly,
            feedbackHistory = history,
            nextSequence = nextSeq
        )
    }

    private fun resolveButtonsMap(
        brandKey: String,
        currentRemoteId: String,
        currentButtons: List<RemoteButton>,
        loadedButtonsByRemote: Map<String, List<RemoteButton>?>
    ): Map<String, Map<String, RemoteButton>?> {
        val result = LinkedHashMap<String, Map<String, RemoteButton>?>()
        for ((remoteId, list) in loadedButtonsByRemote) {
            result[remoteId] = list?.let { buttons ->
                val byId = buttons.distinctBy { it.id }.associateByTo(LinkedHashMap()) { it.id }
                sessionTestedButtons["$brandKey:$remoteId"]?.forEach { (id, btn) ->
                    if (id !in byId) byId[id] = btn
                }
                byId
            }
        }
        val currentById = currentButtons.distinctBy { it.id }.associateByTo(LinkedHashMap()) { it.id }
        sessionTestedButtons["$brandKey:$currentRemoteId"]?.forEach { (id, btn) ->
            if (id !in currentById) currentById[id] = btn
        }
        result[currentRemoteId] = currentById
        return result
    }

    // Older catalog trials were recorded before semantic keys were filled in for the preview.
    private fun RemoteButton.matchesDraft(fingerprint: String): Boolean =
        pairingFingerprint(this) == fingerprint ||
            (key != null && sourceKeyType != null && pairingFingerprint(copy(key = null)) == fingerprint)

    private fun validFeedbackRecords(
        brandKey: String,
        brand: BrandProgress,
        buttonsByRemote: Map<String, Map<String, RemoteButton>?>
    ): List<PairingFeedbackRecord> = rawFeedbackHistory(brand).filter { record ->
        if (record.result != PairingResult.VALID && record.result != PairingResult.INVALID) return@filter false
        if (!buttonsByRemote.containsKey(record.remoteId)) {
            // Keep non-indexed candidate history intact until that candidate's profile is loaded and checked.
            true
        } else {
            val buttons = buttonsByRemote[record.remoteId] ?: return@filter false
            val actual = buttons[record.buttonId]
                ?: sessionTestedButtons["$brandKey:${record.remoteId}"]?.get(record.buttonId)
                ?: return@filter false
            actual.matchesDraft(record.fingerprint)
        }
    }

    fun evaluateSession(
        categoryId: Int?,
        brandIdx: Int?,
        remotes: List<IrRemoteModel>,
        currentRemoteId: String,
        currentButtons: List<RemoteButton>,
        loadedButtonsByRemote: Map<String, List<RemoteButton>?> = emptyMap(),
        signalGroupsByRemote: Map<String, Map<String, PairingSignalGroup>> = emptyMap(),
        captured: Boolean = false
    ): PairingSessionEvaluation {
        val allCandidateIds = remotes.map { it.remoteId }
        val fallbackActive = allCandidateIds.toSet()
        if (categoryId == null || brandIdx == null) {
            val groups = signalGroupsByRemote[currentRemoteId].orEmpty()
            val ranked = rankPairingKeys(currentButtons, groups)
            val nextKey = selectRecommendedNextKey(currentButtons, ranked, emptyMap(), groups)
            return PairingSessionEvaluation(
                observations = emptyMap(),
                verifiedFunctions = emptySet(),
                distinguishingKeys = ranked,
                recommendedKeyId = nextKey,
                activeCandidateIds = fallbackActive,
                candidateMatchCounts = allCandidateIds.associateWith { 0 },
                candidateMismatchCounts = allCandidateIds.associateWith { 0 },
                candidateStatus = PairingCandidateStatus.INITIAL,
                canUndoFeedback = false,
                canRestoreCandidates = false
            )
        }

        val key = sessionKey(categoryId, brandIdx, captured)
        val brand = progress.brands[key] ?: BrandProgress()
        val buttonsByRemote = resolveButtonsMap(key, currentRemoteId, currentButtons, loadedButtonsByRemote)
        val validRecords = validFeedbackRecords(key, brand, buttonsByRemote)
        val currentMap = buttonsByRemote[currentRemoteId].orEmpty()

        // Start with unconfirmed transmission metadata (sent / simulated) for the current model.
        val resolvedObservations = LinkedHashMap<String, PairingObservation>()
        val storedCurrent = brand.observations[currentRemoteId].orEmpty()
        for ((buttonId, button) in currentMap) {
            val stored = storedCurrent[buttonId] ?: continue
            if (!stored.isConfirmed && button.matchesDraft(stored.fingerprint)) {
                resolvedObservations[buttonId] = stored
            }
        }

        // Apply valid confirmed records in chronological sequence, reusing identical static signal groups.
        for (record in validRecords) {
            if (record.remoteId == currentRemoteId) {
                val button = currentMap[record.buttonId] ?: continue
                val fp = pairingFingerprint(button)
                resolvedObservations[record.buttonId] = PairingObservation(
                    fingerprint = fp,
                    result = record.result,
                    sent = true,
                    simulated = false,
                    derivedFrom = null,
                    sequence = record.sequence,
                    signalVersion = button.signalVersion()
                )
            } else if (record.matchesInitialAcGroup) {
                val group = signalGroupsByRemote[record.remoteId]?.get(record.buttonId) ?: continue
                val targetButtonId = group.members[currentRemoteId] ?: continue
                val targetButton = currentMap[targetButtonId] ?: continue
                if (!targetButton.isIndexablePairingKey()) continue
                val priorSent = resolvedObservations[targetButtonId]?.sent ?: false
                resolvedObservations[targetButtonId] = PairingObservation(
                    fingerprint = pairingFingerprint(targetButton),
                    result = record.result,
                    sent = priorSent,
                    simulated = false,
                    derivedFrom = PairingObservationOrigin(
                        remoteId = record.remoteId,
                        buttonId = record.buttonId,
                        fingerprint = record.fingerprint,
                        sequence = record.sequence
                    ),
                    sequence = record.sequence,
                    signalVersion = targetButton.signalVersion()
                )
            }
        }

        val verifiedIds = currentMap.keys.filterTo(LinkedHashSet()) { id ->
            resolvedObservations[id]?.result == PairingResult.VALID
        }

        // Evaluate candidate compatibility from feedback after the latest candidate-restore point.
        val filteringRecords = validRecords.filter { it.sequence > brand.candidatesRestoredAtSequence }
        val latestBySignal = LinkedHashMap<Any, PairingFeedbackRecord>()
        for (record in filteringRecords) {
            val group = if (record.matchesInitialAcGroup) {
                signalGroupsByRemote[record.remoteId]?.get(record.buttonId)
            } else {
                null
            }
            val equivalenceKey: Any = group?.identity
                ?: "direct:${record.remoteId}:${record.buttonId}"
            latestBySignal[equivalenceKey] = record
        }

        val matchCounts = allCandidateIds.associateWithTo(LinkedHashMap()) { 0 }
        val mismatchCounts = allCandidateIds.associateWithTo(LinkedHashMap()) { 0 }
        for (record in latestBySignal.values) {
            val group = if (record.matchesInitialAcGroup) {
                signalGroupsByRemote[record.remoteId]?.get(record.buttonId)
            } else {
                null
            }
            if (group != null) {
                when (record.result) {
                    PairingResult.VALID -> {
                        for (candidateId in allCandidateIds) {
                            when (candidateId) {
                                in group.same -> matchCounts[candidateId] = matchCounts.getValue(candidateId) + 1
                                in group.different -> mismatchCounts[candidateId] = mismatchCounts.getValue(candidateId) + 1
                            }
                        }
                    }
                    PairingResult.INVALID -> {
                        for (candidateId in allCandidateIds) {
                            if (candidateId in group.same) {
                                mismatchCounts[candidateId] = mismatchCounts.getValue(candidateId) + 1
                            }
                        }
                    }
                    PairingResult.UNTESTED -> Unit
                }
            } else if (record.remoteId in matchCounts) {
                when (record.result) {
                    PairingResult.VALID -> matchCounts[record.remoteId] = matchCounts.getValue(record.remoteId) + 1
                    PairingResult.INVALID -> mismatchCounts[record.remoteId] = mismatchCounts.getValue(record.remoteId) + 1
                    PairingResult.UNTESTED -> Unit
                }
            }
        }

        val activeIds: List<String>
        val status: PairingCandidateStatus
        if (allCandidateIds.isEmpty() || latestBySignal.isEmpty()) {
            activeIds = allCandidateIds
            status = if (brand.candidatesRestoredAtSequence > 0L && validRecords.isNotEmpty()) {
                PairingCandidateStatus.RESTORED
            } else {
                PairingCandidateStatus.INITIAL
            }
        } else {
            val compatible = allCandidateIds.filter { mismatchCounts.getValue(it) == 0 }
            if (compatible.isNotEmpty()) {
                activeIds = compatible
                status = if (compatible.size < allCandidateIds.size) {
                    PairingCandidateStatus.NARROWED
                } else {
                    PairingCandidateStatus.INITIAL
                }
            } else {
                val anyValid = latestBySignal.values.any { it.result == PairingResult.VALID }
                if (!anyValid) {
                    status = PairingCandidateStatus.ALL_NO_RESPONSE
                    val minMismatch = allCandidateIds.minOf { mismatchCounts.getValue(it) }
                    activeIds = allCandidateIds.filter { mismatchCounts.getValue(it) == minMismatch }
                } else {
                    status = PairingCandidateStatus.CONTRADICTORY
                    val bestNet = allCandidateIds.maxOf { matchCounts.getValue(it) - mismatchCounts.getValue(it) }
                    val topNet = allCandidateIds.filter { matchCounts.getValue(it) - mismatchCounts.getValue(it) == bestNet }
                    val bestValid = topNet.maxOf { matchCounts.getValue(it) }
                    activeIds = topNet.filter { matchCounts.getValue(it) == bestValid }
                }
            }
        }

        val activeSet = activeIds.toSet()
        val currentGroups = signalGroupsByRemote[currentRemoteId].orEmpty()
        val confirmedButtonIds = resolvedObservations.filterValues { it.isConfirmed }.keys
        val rankedDistinguishing = rankPairingKeys(
            buttons = currentButtons,
            groups = currentGroups,
            activeCandidates = activeSet.takeIf { allCandidateIds.isNotEmpty() },
            confirmedButtonIds = confirmedButtonIds
        )
        val recommendedNext = selectRecommendedNextKey(
            buttons = currentButtons,
            distinguishingKeys = rankedDistinguishing,
            observations = resolvedObservations,
            groups = currentGroups
        )
        val canRestore = remotes.size > 1 && (
            activeSet.size < remotes.size ||
                status == PairingCandidateStatus.ALL_NO_RESPONSE ||
                status == PairingCandidateStatus.CONTRADICTORY
            )

        return PairingSessionEvaluation(
            observations = resolvedObservations,
            verifiedFunctions = verifiedIds,
            distinguishingKeys = rankedDistinguishing,
            recommendedKeyId = recommendedNext,
            activeCandidateIds = activeSet,
            candidateMatchCounts = matchCounts,
            candidateMismatchCounts = mismatchCounts,
            candidateStatus = status,
            canUndoFeedback = validRecords.isNotEmpty(),
            canRestoreCandidates = canRestore
        )
    }

    fun observationsFor(
        state: AddRemoteUiState,
        remoteId: String,
        buttons: List<RemoteButton>,
        brandIdx: Int? = state.selectedBrand?.brandIdx,
        loadedButtonsByRemote: Map<String, List<RemoteButton>?> = emptyMap(),
        signalGroupsByRemote: Map<String, Map<String, PairingSignalGroup>> = emptyMap()
    ): Map<String, PairingObservation> = evaluateSession(
        categoryId = state.selectedCategory?.id,
        brandIdx = brandIdx,
        remotes = state.remotes,
        currentRemoteId = remoteId,
        currentButtons = buttons,
        loadedButtonsByRemote = loadedButtonsByRemote,
        signalGroupsByRemote = signalGroupsByRemote,
        captured = state.isCaptureMatchedSession
    ).observations

    fun verifiedFor(
        state: AddRemoteUiState,
        remoteId: String,
        buttons: List<RemoteButton>,
        brandIdx: Int? = state.selectedBrand?.brandIdx,
        loadedButtonsByRemote: Map<String, List<RemoteButton>?> = emptyMap(),
        signalGroupsByRemote: Map<String, Map<String, PairingSignalGroup>> = emptyMap()
    ): Set<String> = evaluateSession(
        categoryId = state.selectedCategory?.id,
        brandIdx = brandIdx,
        remotes = state.remotes,
        currentRemoteId = remoteId,
        currentButtons = buttons,
        loadedButtonsByRemote = loadedButtonsByRemote,
        signalGroupsByRemote = signalGroupsByRemote,
        captured = state.isCaptureMatchedSession
    ).verifiedFunctions

    fun recordTransmission(state: AddRemoteUiState, button: RemoteButton, simulated: Boolean) {
        val categoryId = state.selectedCategory?.id ?: return
        val brandIdx = state.selectedBrand?.brandIdx ?: return
        val modelId = state.currentRemote?.remoteId ?: return
        val key = sessionKey(categoryId, brandIdx, state.isCaptureMatchedSession)
        sessionTestedButtons.getOrPut("$key:$modelId") { LinkedHashMap() }[button.id] = button
        val transmitted = PairingObservation(
            fingerprint = pairingFingerprint(button),
            result = PairingResult.UNTESTED,
            sent = true,
            simulated = simulated,
            signalVersion = button.signalVersion()
        )
        updateBrandProgress(key) { brand ->
            val modelObservations = brand.observations[modelId].orEmpty()
            val existing = modelObservations[button.id]
            val updatedObs = if (existing != null && existing.isDirectConfirmation && existing.fingerprint == transmitted.fingerprint) {
                existing.copy(sent = true)
            } else {
                transmitted
            }
            brand.copy(
                observations = brand.observations + (modelId to (modelObservations + (button.id to updatedObs)))
            )
        }
        persistProgress()
    }

    fun recordConfirmedFeedback(
        state: AddRemoteUiState,
        button: RemoteButton,
        result: PairingResult,
        matchesInitialAcGroup: Boolean = true
    ) {
        if (result != PairingResult.VALID && result != PairingResult.INVALID) return
        val categoryId = state.selectedCategory?.id ?: return
        val brandIdx = state.selectedBrand?.brandIdx ?: return
        val modelId = state.currentRemote?.remoteId ?: return
        val key = sessionKey(categoryId, brandIdx, state.isCaptureMatchedSession)
        sessionTestedButtons.getOrPut("$key:$modelId") { LinkedHashMap() }[button.id] = button
        val fp = pairingFingerprint(button)
        updateBrandProgress(key) { rawBrand ->
            val normalized = normalizeBrandHistory(rawBrand)
            val seq = normalized.nextSequence
            val record = PairingFeedbackRecord(
                sequence = seq,
                remoteId = modelId,
                buttonId = button.id,
                fingerprint = fp,
                result = result,
                matchesInitialAcGroup = matchesInitialAcGroup
            )
            val unconfirmedTransmission = PairingObservation(
                fingerprint = fp,
                result = PairingResult.UNTESTED,
                sent = true,
                simulated = false,
                signalVersion = button.signalVersion()
            )
            val modelObservations = normalized.observations[modelId].orEmpty() + (button.id to unconfirmedTransmission)
            normalized.copy(
                observations = normalized.observations + (modelId to modelObservations),
                feedbackHistory = normalized.feedbackHistory + record,
                nextSequence = seq + 1L
            )
        }
        persistProgress()
    }

    fun undoLastFeedback(
        state: AddRemoteUiState,
        loadedButtonsByRemote: Map<String, List<RemoteButton>?> = emptyMap()
    ): PairingFeedbackRecord? {
        val categoryId = state.selectedCategory?.id ?: return null
        val brandIdx = state.selectedBrand?.brandIdx ?: return null
        val currentRemoteId = state.currentRemote?.remoteId ?: return null
        val key = sessionKey(categoryId, brandIdx, state.isCaptureMatchedSession)
        val existingBrand = progress.brands[key] ?: return null
        val normalized = normalizeBrandHistory(existingBrand)
        val currentButtons = mergeModelPairingButtons(
            state.primaryTestKey,
            state.secondaryTestKey,
            state.allPreviewButtons
        )
        val buttonsByRemote = resolveButtonsMap(key, currentRemoteId, currentButtons, loadedButtonsByRemote)
        val valid = validFeedbackRecords(key, normalized, buttonsByRemote)
        val target = valid.lastOrNull() ?: return null
        val remaining = normalized.feedbackHistory.filter { it.sequence < target.sequence }
        val maxRemainingSeq = remaining.maxOfOrNull { it.sequence } ?: 0L
        updateBrandProgress(key) {
            normalized.copy(
                feedbackHistory = remaining,
                candidatesRestoredAtSequence = normalized.candidatesRestoredAtSequence.coerceAtMost(maxRemainingSeq)
            )
        }
        persistProgress()
        return target
    }

    fun restoreAllCandidates(
        state: AddRemoteUiState,
        loadedButtonsByRemote: Map<String, List<RemoteButton>?> = emptyMap()
    ): Boolean {
        val categoryId = state.selectedCategory?.id ?: return false
        val brandIdx = state.selectedBrand?.brandIdx ?: return false
        val currentRemoteId = state.currentRemote?.remoteId ?: return false
        val key = sessionKey(categoryId, brandIdx, state.isCaptureMatchedSession)
        val existingBrand = progress.brands[key] ?: return false
        val normalized = normalizeBrandHistory(existingBrand)
        val currentButtons = mergeModelPairingButtons(
            state.primaryTestKey,
            state.secondaryTestKey,
            state.allPreviewButtons
        )
        val buttonsByRemote = resolveButtonsMap(key, currentRemoteId, currentButtons, loadedButtonsByRemote)
        val latestSeq = validFeedbackRecords(key, normalized, buttonsByRemote).maxOfOrNull { it.sequence } ?: 0L
        if (latestSeq == 0L) return false
        updateBrandProgress(key) {
            normalized.copy(candidatesRestoredAtSequence = latestSeq)
        }
        persistProgress()
        return true
    }

    fun clearBrandSession(categoryId: Int, brandIdx: Int) = clearSession(brandKey(categoryId, brandIdx))

    internal fun clearSession(key: String) {
        val prefix = "$key:"
        sessionTestedButtons.keys.removeAll { it.startsWith(prefix) }
    }

    // A single recording may match many brands. Keep its feedback together and separate from brand drafts.
    internal fun sessionKey(category: Int, brand: Int, captured: Boolean) =
        if (captured) CAPTURE_KEY else brandKey(category, brand)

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
        sessionTestedButtons.clear()
        savedStateHandle.remove<String>("pairing_progress")
    }

    companion object {
        internal const val CAPTURE_KEY = "capture"
        private const val MAX_SAVED_BRANDS = 5
    }
}
