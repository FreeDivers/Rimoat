package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.AcSettings
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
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
    val lastTargetSettings: AcSettings? = null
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
    val selectedBrand: IrBrand? = null,
    val lockedBrand: IrBrand? = null,
    val brandSearchQuery: String = "",
    val remotes: List<IrRemoteModel> = emptyList(),
    val currentRemoteIndex: Int = 0,
    val primaryTestKey: RemoteButton? = null,
    val secondaryTestKey: RemoteButton? = null,
    val allPreviewButtons: List<RemoteButton> = emptyList(),
    val isSendingTest: Boolean = false,
    val customRemoteName: String = "",
    val room: String = "",
    val defaultRemoteName: UiText? = null,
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
    val canUndoFeedback: Boolean = false,
    val canRestoreCandidates: Boolean = false,
    val acTrialState: AcTrialDisplayState? = null,
    val sessionRevision: Int = 0
) {
    val verifiedCount: Int
        get() = observations.values.count { it.result == PairingResult.VALID }

    val currentRemote: IrRemoteModel?
        get() = remotes.getOrNull(currentRemoteIndex)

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
