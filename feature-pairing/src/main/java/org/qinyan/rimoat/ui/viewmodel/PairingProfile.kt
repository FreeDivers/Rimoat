package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.ButtonMatchConclusion
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.MatchConclusionOutcome
import org.qinyan.rimoat.data.MatchConclusionProvenance
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrCatalog
import org.qinyan.rimoat.data.isDynamicAcButton
import org.qinyan.rimoat.data.signalVersionFor
import org.qinyan.rimoat.data.verifiedFunctionId
import org.qinyan.rimoat.hardware.CaptureSource

/** Build from the same immutable candidate snapshot used by the confirmation screen. */
internal suspend fun AddRemoteUiState.buildPairedProfile(catalog: IrCatalog, displayedName: String?): RemoteProfile {
    val model = requireNotNull(currentRemote)
    val name = if (defaultRemoteName != null) displayedName else customRemoteName
    val built = LegacyRemoteMigration.normalizeKeys(catalog.buildRemoteProfile(model, name))
    val pairingButtonsById = mergeModelPairingButtons(
        primaryTestKey, secondaryTestKey, allPreviewButtons
    ).associateBy { it.id }
    val buttonsWithConclusions = built.buttons.map { button ->
        val observation = observations[button.id]
        if (observation == null || !observation.isConfirmed) return@map button
        if (button.captureSource == CaptureSource.DEMO) return@map button
        if (!button.hasSignal && !built.isDynamicAcButton(button)) return@map button
        val buttonSignalVersion = built.signalVersionFor(button)
        val pairingSourceButton = pairingButtonsById[button.id]
        val signalMatches = when {
            pairingSourceButton != null ->
                built.signalVersionFor(pairingSourceButton) == buttonSignalVersion
            observation.signalVersion.isNotBlank() ->
                observation.signalVersion == button.signalVersion()
            else ->
                observation.fingerprint == pairingFingerprint(button)
        }
        if (!signalMatches) return@map button
        val outcome = when (observation.result) {
            PairingResult.VALID -> MatchConclusionOutcome.VALID
            PairingResult.INVALID -> MatchConclusionOutcome.INVALID
            PairingResult.UNTESTED -> return@map button
        }
        val provenance = if (observation.isDirectConfirmation) {
            MatchConclusionProvenance.USER_CONFIRMED
        } else {
            MatchConclusionProvenance.ALGORITHM_INFERRED
        }
        button.copy(
            matchConclusion = ButtonMatchConclusion(
                functionId = button.verifiedFunctionId,
                signalVersion = buttonSignalVersion,
                outcome = outcome,
                provenance = provenance
            )
        )
    }
    val verifiedFunctions = buttonsWithConclusions
        .filter { button ->
            val conclusion = button.matchConclusion
            conclusion != null &&
                conclusion.outcome == MatchConclusionOutcome.VALID &&
                conclusion.provenance == MatchConclusionProvenance.USER_CONFIRMED
        }
        .map { it.verifiedFunctionId }
        .distinct()
    val carriedAcSettings = acTrialState
        ?.takeIf { trial ->
            built.category == DeviceCategory.AC &&
                !built.useStaticAcButtons &&
                !trial.simulated &&
                trial.hasRealTestedState
        }
        ?.settings
    return built.copy(
        room = room,
        buttons = buttonsWithConclusions,
        verifiedFunctions = verifiedFunctions,
        acSettings = carriedAcSettings ?: built.acSettings
    )
}
