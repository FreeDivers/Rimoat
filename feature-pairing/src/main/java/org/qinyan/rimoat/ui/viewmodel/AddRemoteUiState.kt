package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.displayText
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.data.db.IrSignalMatchCandidate
import org.qinyan.rimoat.hardware.learning.LearnerType
import org.qinyan.rimoat.ui.screens.BrandIndexGroup

enum class AcTrialStatus {
    INITIAL,
    SENT_UNCONFIRMED,
    CONFIRMED_EFFECTIVE,
    NO_RESPONSE,
    SIMULATED
}

data class AcTrialDisplayState(
    val settings: AcSettings,
    val status: AcTrialStatus = AcTrialStatus.INITIAL,
    val simulated: Boolean = false,
    val lastAction: AcAction? = null,
    val lastTargetSettings: AcSettings? = null,
    val hasRealTestedState: Boolean = false
)

enum class BrandKindFilter {
    ALL,
    BROADCAST_OPERATOR,
    HARDWARE_MANUFACTURER
}

data class PairingAutoAdvanceNotice(
    val fromSchemeNumber: Int,
    val eliminatedCount: Int
)

data class CaptureSession(
    val query: CaptureQuery,
    val matches: List<IrSignalMatchCandidate>,
    val brandsById: Map<Int, IrBrand> = emptyMap(),
    val suggestedKeyTypes: List<Int> = emptyList(),
    val previous: CaptureSession? = null
) {
    val models = matches.map { it.model }

    // An unlabelled first press can correspond to different functions across brands.
    fun suggestionsFor(remoteId: String?): List<Int> {
        val first = generateSequence(this) { it.previous }.last()
        val matched = first.matches.firstOrNull { it.model.remoteId == remoteId }?.matchedKeyType
        return suggestedKeyTypes.filterNot { it == matched }
    }

    fun brandFor(model: IrRemoteModel): IrBrand = brandsById[model.brandIdx] ?: model.toCatalogBrand()

    fun categoryFor(model: IrRemoteModel, categories: List<IrCategory>): IrCategory =
        categories.firstOrNull { it.id == model.categoryId }
            ?: IrCategory(model.categoryId, model.categoryName, model.categoryName, model.resolvedApplianceType().catalogCode)
}

sealed interface CaptureMatchState {
    data object Idle : CaptureMatchState
    data class Listening(
        val remainingSeconds: Int = 15,
        val totalSeconds: Int = 15
    ) : CaptureMatchState
    data object Searching : CaptureMatchState
    data object NoMatch : CaptureMatchState
    data object Timeout : CaptureMatchState
    data class Error(val message: UiText) : CaptureMatchState
}

internal val PHYSICAL_LEARNER_TYPES = setOf(
    LearnerType.USB_TIQIAA,
    LearnerType.USB_ELKSMART,
    LearnerType.USB_SERIAL,
    LearnerType.HUAWEI_OEM
)

internal fun isPhysicalReceiverReady(
    learnerType: LearnerType,
    isAvailable: Boolean,
    forceMockMode: Boolean
): Boolean = !forceMockMode && isAvailable && learnerType in PHYSICAL_LEARNER_TYPES

internal fun IrCategory?.supportsBrandKindFilter(): Boolean {
    val type = ApplianceType.fromCatalogCode(this?.code)
    return type == ApplianceType.SET_TOP_BOX || type == ApplianceType.IPTV
}

private val corePairingVerificationKeys = setOf(
    ButtonKey.POWER,
    ButtonKey.POWER_ON,
    ButtonKey.POWER_OFF,
    ButtonKey.SOURCE,
    ButtonKey.OK,
    ButtonKey.VOLUME_UP,
    ButtonKey.VOLUME_DOWN,
    ButtonKey.MUTE,
    ButtonKey.CHANNEL_UP,
    ButtonKey.CHANNEL_DOWN,
    ButtonKey.TEMPERATURE_UP,
    ButtonKey.TEMPERATURE_DOWN,
    ButtonKey.MODE,
    ButtonKey.FAN_SPEED,
    ButtonKey.HOME,
    ButtonKey.MENU,
    ButtonKey.BACK
)

@kotlinx.serialization.Serializable
enum class AddRemoteStep {
    CATEGORY,
    BRAND,
    WIZARD,
    CONFIRM
}

data class AddRemoteUiState(
    val step: AddRemoteStep = AddRemoteStep.CATEGORY,
    val categories: List<IrCategory> = emptyList(),
    val selectedCategory: IrCategory? = null,
    val brands: List<IrBrand> = emptyList(),
    val brandGroupsCn: List<BrandIndexGroup>? = null,
    val brandGroupsEn: List<BrandIndexGroup>? = null,
    val brandKindFilter: BrandKindFilter = BrandKindFilter.ALL,
    val selectedBrand: IrBrand? = null,
    val lockedBrand: IrBrand? = null,
    val brandSearchQuery: String = "",
    val matchingModels: List<IrRemoteModel> = emptyList(),
    val remotes: List<IrRemoteModel> = emptyList(),
    val currentRemoteId: String? = remotes.firstOrNull()?.remoteId,
    val primaryTestKey: RemoteButton? = null,
    val secondaryTestKey: RemoteButton? = null,
    val allPreviewButtons: List<RemoteButton> = emptyList(),
    val isSendingTest: Boolean = false,
    val customRemoteName: String = "",
    val room: String = "",
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val error: UiText? = null,
    val errorAction: ErrorAction? = null,
    val testedButton: RemoteButton? = null,
    val canConfirmTest: Boolean = false,
    val verifiedFunctions: Set<String> = emptySet(),
    val observations: Map<String, PairingObservation> = emptyMap(),
    val distinguishingKeys: Set<String> = emptySet(),
    val recommendedKeyId: String? = null,
    val activeCandidateIds: Set<String> = emptySet(),
    val candidateMatchCounts: Map<String, Int> = emptyMap(),
    val candidateMismatchCounts: Map<String, Int> = emptyMap(),
    val candidateStatus: PairingCandidateStatus = PairingCandidateStatus.INITIAL,
    val pendingNoResponseButton: RemoteButton? = null,
    val autoAdvanceNotice: PairingAutoAdvanceNotice? = null,
    val canUndoFeedback: Boolean = false,
    val canRestoreCandidates: Boolean = false,
    val acTrialState: AcTrialDisplayState? = null,
    val captureMatchState: CaptureMatchState = CaptureMatchState.Idle,
    val captureSession: CaptureSession? = null,
    val requestedCaptureKey: Int? = null,
    val focusedKeyId: String? = null,
    val showAllNoResponseDialog: Boolean = false,
    val isAutoSweeping: Boolean = false,
    val autoSweepEmitSeq: Int = 0,
    val canReturnToPreviousGroup: Boolean = false,
    val hasSweepHistory: Boolean = false,
    val autoSweepComplete: Boolean = false,
    val nextSweepKey: RemoteButton? = null,
    val sessionRevision: Int = 0
) {
    val isCaptureMatchedSession: Boolean get() = captureSession != null
    val captureMatchReturnStep: AddRemoteStep? = captureSession?.query?.returnStep

    val verifiedCount: Int
        get() = observations.values.count { it.result == PairingResult.VALID }

    // A reordered list may move the selection. Never reinterpret a missing ID as another candidate.
    val currentRemoteIndex: Int = if (remotes.isEmpty()) 0 else remotes.indexOfFirst { it.remoteId == currentRemoteId }
    val currentRemote: IrRemoteModel? = remotes.getOrNull(currentRemoteIndex)

    val defaultRemoteName: UiText?
        get() {
            if (customRemoteName.isNotBlank()) return null
            val model = currentRemote ?: return null
            val brand = selectedBrand ?: return null
            val suffix = model.realModelName?.let { UiText.Dynamic(it) } ?: selectedCategory?.displayText ?: return null
            return UiText.resource(R.string.screen_default_remote_name, brand.displayText, suffix)
        }

    internal fun withEvaluation(eval: PairingSessionEvaluation) = copy(
        verifiedFunctions = eval.verifiedFunctions,
        observations = eval.observations,
        distinguishingKeys = eval.distinguishingKeys.toSet(),
        recommendedKeyId = eval.recommendedKeyId,
        activeCandidateIds = eval.activeCandidateIds,
        candidateMatchCounts = eval.candidateMatchCounts,
        candidateMismatchCounts = eval.candidateMismatchCounts,
        candidateStatus = eval.candidateStatus,
        canUndoFeedback = eval.canUndoFeedback,
        canRestoreCandidates = eval.canRestoreCandidates
    )

    fun activeCandidateIndices(): List<Int> {
        if (remotes.isEmpty()) return emptyList()
        if (activeCandidateIds.isEmpty()) return remotes.indices.toList()
        return remotes.indices.filter { remotes[it].remoteId in activeCandidateIds }
            .ifEmpty { remotes.indices.toList() }
    }

    fun nextActiveCandidateIndex(baseIndex: Int = currentRemoteIndex): Int? {
        val active = activeCandidateIndices()
        if (active.isEmpty()) return null
        val after = active.firstOrNull { it > baseIndex }
        if (after != null) return after
        val first = active.first()
        return first.takeIf { it != baseIndex }
    }

    fun prevActiveCandidateIndex(baseIndex: Int = currentRemoteIndex): Int? {
        val active = activeCandidateIndices()
        if (active.isEmpty()) return null
        val before = active.lastOrNull { it < baseIndex }
        if (before != null) return before
        val last = active.last()
        return last.takeIf { it != baseIndex }
    }

    val isConvergedReadyToSave: Boolean
        get() {
            val current = currentRemote ?: return false
            if (remotes.size <= 1) return false
            if (candidateStatus != PairingCandidateStatus.NARROWED) return false
            if (activeCandidateIds.size != 1 || current.remoteId !in activeCandidateIds) return false
            val keys = mergeModelPairingButtons(primaryTestKey, secondaryTestKey, allPreviewButtons)
            return keys.any { button ->
                observations[button.id]?.result == PairingResult.VALID && (
                    button.acAction != null ||
                        button.key in corePairingVerificationKeys ||
                        button.id == primaryTestKey?.id ||
                        button.id == secondaryTestKey?.id
                    )
            }
        }

    fun pairingSaveSummary(): PairingSaveSummary {
        val keys = mergeModelPairingButtons(primaryTestKey, secondaryTestKey, allPreviewButtons)
            .filter { it.isAvailableForPairing() }
        if (keys.isEmpty()) return PairingSaveSummary()
        val userVerified = mutableListOf<RemoteButton>()
        val userInvalid = mutableListOf<RemoteButton>()
        val inferredValid = mutableListOf<RemoteButton>()
        val inferredInvalid = mutableListOf<RemoteButton>()
        val untested = mutableListOf<RemoteButton>()
        for (button in keys) {
            val obs = observations[button.id]
            val matches = obs != null && obs.isConfirmed && (
                (obs.signalVersion.isNotBlank() && obs.signalVersion == button.signalVersion()) ||
                    obs.fingerprint == pairingFingerprint(button)
                )
            if (!matches) {
                untested += button
                continue
            }
            when {
                obs.isDirectConfirmation && obs.result == PairingResult.VALID -> userVerified += button
                obs.isDirectConfirmation && obs.result == PairingResult.INVALID -> userInvalid += button
                obs.isDerived && obs.result == PairingResult.VALID -> inferredValid += button
                obs.isDerived && obs.result == PairingResult.INVALID -> inferredInvalid += button
                else -> untested += button
            }
        }
        return PairingSaveSummary(
            userVerified = userVerified,
            userInvalid = userInvalid,
            inferredValid = inferredValid,
            inferredInvalid = inferredInvalid,
            untested = untested
        )
    }
}

data class PairingSaveSummary(
    val userVerified: List<RemoteButton> = emptyList(),
    val userInvalid: List<RemoteButton> = emptyList(),
    val inferredValid: List<RemoteButton> = emptyList(),
    val inferredInvalid: List<RemoteButton> = emptyList(),
    val untested: List<RemoteButton> = emptyList()
) {
    val totalCount: Int
        get() = userVerified.size + userInvalid.size + inferredValid.size + inferredInvalid.size + untested.size
    val userVerifiedCount: Int get() = userVerified.size
    val userInvalidCount: Int get() = userInvalid.size
    val inferredValidCount: Int get() = inferredValid.size
    val inferredInvalidCount: Int get() = inferredInvalid.size
    val inferredCount: Int get() = inferredValid.size + inferredInvalid.size
    val invalidCount: Int get() = userInvalid.size + inferredInvalid.size
    val untestedCount: Int get() = untested.size
    val allInvalid: List<RemoteButton> get() = userInvalid + inferredInvalid
}

internal fun prioritizedPairingStageKeys(state: AddRemoteUiState): List<RemoteButton> {
    val available = mergeModelPairingButtons(
        state.primaryTestKey,
        state.secondaryTestKey,
        state.allPreviewButtons
    ).filter { it.isAvailableForPairing() }
    if (available.isEmpty()) return emptyList()
    val acSettings = state.acTrialState?.settings
    val actionable = available.filter { btn ->
        val action = btn.acAction
        action == null || acSettings?.temperatureBoundaryReason(action) == null
    }.ifEmpty { available }

    val byId = actionable.associateBy { it.id }
    val untested = actionable.filter { state.observations[it.id]?.isConfirmed != true }
    val valid = actionable.filter { state.observations[it.id]?.result == PairingResult.VALID }
    val invalid = actionable.filter { state.observations[it.id]?.result == PairingResult.INVALID }

    return buildList {
        state.recommendedKeyId?.let { id ->
            byId[id]?.takeIf { state.observations[id]?.isConfirmed != true }?.let(::add)
        }
        state.distinguishingKeys.forEach { id ->
            byId[id]?.takeIf { state.observations[id]?.isConfirmed != true }?.let(::add)
        }
        addAll(untested.filter { it.key in corePairingVerificationKeys && it.label.toIntOrNull() == null })
        addAll(untested.filter { it.label.toIntOrNull() == null })
        addAll(untested)
        addAll(valid.filter { it.key in corePairingVerificationKeys && it.label.toIntOrNull() == null })
        addAll(valid.filter { it.label.toIntOrNull() == null })
        addAll(valid)
        addAll(invalid.filter { it.label.toIntOrNull() == null })
        addAll(invalid)
        addAll(available)
    }.distinctBy { it.id }
}

internal fun switchablePairingStageKeys(state: AddRemoteUiState): List<RemoteButton> {
    val prioritized = prioritizedPairingStageKeys(state)
    val acSettings = state.acTrialState?.settings ?: return prioritized
    return prioritized.filter { btn ->
        val action = btn.acAction
        action == null || acSettings.temperatureBoundaryReason(action) == null
    }.ifEmpty { prioritized }
}

@androidx.annotation.VisibleForTesting
fun activePairingStageButton(state: AddRemoteUiState): RemoteButton? {
    val available = mergeModelPairingButtons(
        state.primaryTestKey,
        state.secondaryTestKey,
        state.allPreviewButtons
    ).filter { it.isAvailableForPairing() }
    if (available.isEmpty()) return null

    if ((state.isSendingTest || state.canConfirmTest) && state.testedButton != null) {
        available.firstOrNull { it.id == state.testedButton.id }?.let { return it }
        if (state.testedButton.isAvailableForPairing()) return state.testedButton
    }

    val switchable = switchablePairingStageKeys(state)
    state.focusedKeyId?.let { targetId ->
        switchable.firstOrNull { it.id == targetId }?.let { return it }
    }
    return switchable.firstOrNull()
}

internal fun preferredAutoSweepKey(state: AddRemoteUiState): RemoteButton? {
    val acSettings = state.acTrialState?.settings
    fun RemoteButton.canAutoSweep(): Boolean {
        if (!isAvailableForPairing()) return false
        val action = acAction
        return action == null || acSettings?.temperatureBoundaryReason(action) == null
    }
    val primary = state.primaryTestKey?.let { candidate ->
        state.allPreviewButtons.firstOrNull { it.id == candidate.id } ?: candidate
    }
    return primary?.takeIf { it.canAutoSweep() }
        ?: activePairingStageButton(state)?.takeIf { it.canAutoSweep() }
}
