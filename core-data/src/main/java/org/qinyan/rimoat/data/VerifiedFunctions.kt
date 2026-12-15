package org.qinyan.rimoat.data

import org.qinyan.rimoat.hardware.CaptureSource

/** Custom functions keep their button identity; standard functions use stable enum names. */
val RemoteButton.verifiedFunctionId: String
    get() = acAction?.name ?: key?.name ?: id

/** Effective saved match state for a button, distinguishing user confirmation, inference, and untested. */
enum class ResolvedMatchState {
    USER_VERIFIED,
    USER_INVALID,
    INFERRED_VALID,
    INFERRED_INVALID,
    UNTESTED
}

data class ResolvedButtonConclusion(
    val button: RemoteButton,
    val functionId: String,
    val state: ResolvedMatchState,
    val signalVersion: String? = null,
    val isLegacyPositiveOnly: Boolean = false
) {
    val outcome: MatchConclusionOutcome
        get() = when (state) {
            ResolvedMatchState.USER_VERIFIED, ResolvedMatchState.INFERRED_VALID -> MatchConclusionOutcome.VALID
            ResolvedMatchState.USER_INVALID, ResolvedMatchState.INFERRED_INVALID -> MatchConclusionOutcome.INVALID
            ResolvedMatchState.UNTESTED -> MatchConclusionOutcome.UNTESTED
        }

    val provenance: MatchConclusionProvenance
        get() = when (state) {
            ResolvedMatchState.USER_VERIFIED, ResolvedMatchState.USER_INVALID -> MatchConclusionProvenance.USER_CONFIRMED
            ResolvedMatchState.INFERRED_VALID, ResolvedMatchState.INFERRED_INVALID -> MatchConclusionProvenance.ALGORITHM_INFERRED
            ResolvedMatchState.UNTESTED -> MatchConclusionProvenance.UNVERIFIED
        }

    val isInvalid: Boolean
        get() = state == ResolvedMatchState.USER_INVALID || state == ResolvedMatchState.INFERRED_INVALID

    val isUserConfirmed: Boolean
        get() = provenance == MatchConclusionProvenance.USER_CONFIRMED

    val isAlgorithmInferred: Boolean
        get() = provenance == MatchConclusionProvenance.ALGORITHM_INFERRED
}

data class MatchConclusionSummary(
    val userVerified: List<ResolvedButtonConclusion>,
    val userInvalid: List<ResolvedButtonConclusion>,
    val inferredValid: List<ResolvedButtonConclusion>,
    val inferredInvalid: List<ResolvedButtonConclusion>,
    val untested: List<ResolvedButtonConclusion>
) {
    val totalCount: Int
        get() = userVerified.size + userInvalid.size + inferredValid.size + inferredInvalid.size + untested.size
    val validCount: Int
        get() = userVerified.size + inferredValid.size
    val invalidCount: Int
        get() = userInvalid.size + inferredInvalid.size
    val inferredCount: Int
        get() = inferredValid.size + inferredInvalid.size
    val untestedCount: Int
        get() = untested.size
    val hasAnyRecordedConclusion: Boolean
        get() = userVerified.isNotEmpty() || userInvalid.isNotEmpty() ||
            inferredValid.isNotEmpty() || inferredInvalid.isNotEmpty()
    val allInvalid: List<ResolvedButtonConclusion>
        get() = userInvalid + inferredInvalid
    val allValid: List<ResolvedButtonConclusion>
        get() = userVerified + inferredValid
}

fun RemoteProfile.isDynamicAcButton(button: RemoteButton): Boolean =
    category == DeviceCategory.AC && !useStaticAcButtons && acProtocolId != null && button.acAction != null && !button.isLearned

fun RemoteProfile.signalVersionFor(button: RemoteButton): String =
    button.signalVersion(acProtocolId = acProtocolId, useStaticAcButtons = useStaticAcButtons)

fun RemoteProfile.hasMatchInspectionContext(): Boolean =
    buttons.isNotEmpty() && (
        sourceRemoteId != null ||
            verifiedFunctions.isNotEmpty() ||
            buttons.any { it.matchConclusion != null }
        )

private fun RemoteProfile.isExplicitValidUserConclusion(button: RemoteButton): Boolean {
    val conclusion = button.matchConclusion ?: return false
    if (button.captureSource == CaptureSource.DEMO) return false
    if (!button.hasSignal && !isDynamicAcButton(button)) return false
    return conclusion.outcome == MatchConclusionOutcome.VALID &&
        conclusion.provenance == MatchConclusionProvenance.USER_CONFIRMED &&
        conclusion.functionId == button.verifiedFunctionId &&
        conclusion.signalVersion.isNotBlank() &&
        conclusion.signalVersion == signalVersionFor(button)
}

fun RemoteProfile.resolveMatchConclusion(button: RemoteButton): ResolvedButtonConclusion {
    val effectiveProfile = if (keySchemaVersion < LegacyRemoteMigration.KEY_SCHEMA_VERSION) {
        LegacyRemoteMigration.normalizeKeys(this)
    } else {
        this
    }
    val effectiveButton = effectiveProfile.buttons.firstOrNull { it.id == button.id } ?: button
    val fnId = effectiveButton.verifiedFunctionId
    if (effectiveButton.captureSource == CaptureSource.DEMO ||
        (!effectiveButton.hasSignal && !effectiveProfile.isDynamicAcButton(effectiveButton))
    ) {
        return ResolvedButtonConclusion(effectiveButton, fnId, ResolvedMatchState.UNTESTED)
    }
    val expectedVersion = effectiveProfile.signalVersionFor(effectiveButton)
    val stored = effectiveButton.matchConclusion
    if (stored != null) {
        val matchesIdentity = stored.functionId == fnId
        val matchesVersion = stored.signalVersion.isNotBlank() && stored.signalVersion == expectedVersion
        if (!matchesIdentity || !matchesVersion) {
            return ResolvedButtonConclusion(effectiveButton, fnId, ResolvedMatchState.UNTESTED)
        }
        val state = when (stored.provenance) {
            MatchConclusionProvenance.USER_CONFIRMED -> when (stored.outcome) {
                MatchConclusionOutcome.VALID -> ResolvedMatchState.USER_VERIFIED
                MatchConclusionOutcome.INVALID -> ResolvedMatchState.USER_INVALID
                MatchConclusionOutcome.UNTESTED -> ResolvedMatchState.UNTESTED
            }
            MatchConclusionProvenance.ALGORITHM_INFERRED -> when (stored.outcome) {
                MatchConclusionOutcome.VALID -> ResolvedMatchState.INFERRED_VALID
                MatchConclusionOutcome.INVALID -> ResolvedMatchState.INFERRED_INVALID
                MatchConclusionOutcome.UNTESTED -> ResolvedMatchState.UNTESTED
            }
            MatchConclusionProvenance.UNVERIFIED -> ResolvedMatchState.UNTESTED
        }
        return ResolvedButtonConclusion(
            button = effectiveButton,
            functionId = fnId,
            state = state,
            signalVersion = if (state == ResolvedMatchState.UNTESTED) null else stored.signalVersion,
            isLegacyPositiveOnly = false
        )
    }

    // Legacy positive-only fallback: only when no other button already holds an explicit
    // user-confirmed valid conclusion for the same function identity.
    val hasExplicitOwner = effectiveProfile.buttons.any { other ->
        other.id != effectiveButton.id &&
            other.verifiedFunctionId == fnId &&
            effectiveProfile.isExplicitValidUserConclusion(other)
    }
    if (!hasExplicitOwner && fnId in effectiveProfile.verifiedFunctions) {
        return ResolvedButtonConclusion(
            button = effectiveButton,
            functionId = fnId,
            state = ResolvedMatchState.USER_VERIFIED,
            signalVersion = null,
            isLegacyPositiveOnly = true
        )
    }
    return ResolvedButtonConclusion(effectiveButton, fnId, ResolvedMatchState.UNTESTED)
}

fun RemoteProfile.matchConclusionSummary(): MatchConclusionSummary {
    val effective = if (keySchemaVersion < LegacyRemoteMigration.KEY_SCHEMA_VERSION) {
        LegacyRemoteMigration.normalizeKeys(this)
    } else {
        this
    }
    val userVerified = mutableListOf<ResolvedButtonConclusion>()
    val userInvalid = mutableListOf<ResolvedButtonConclusion>()
    val inferredValid = mutableListOf<ResolvedButtonConclusion>()
    val inferredInvalid = mutableListOf<ResolvedButtonConclusion>()
    val untested = mutableListOf<ResolvedButtonConclusion>()
    for (button in effective.buttons.distinctBy { it.id }) {
        val resolved = effective.resolveMatchConclusion(button)
        when (resolved.state) {
            ResolvedMatchState.USER_VERIFIED -> userVerified += resolved
            ResolvedMatchState.USER_INVALID -> userInvalid += resolved
            ResolvedMatchState.INFERRED_VALID -> inferredValid += resolved
            ResolvedMatchState.INFERRED_INVALID -> inferredInvalid += resolved
            ResolvedMatchState.UNTESTED -> untested += resolved
        }
    }
    return MatchConclusionSummary(
        userVerified = userVerified,
        userInvalid = userInvalid,
        inferredValid = inferredValid,
        inferredInvalid = inferredInvalid,
        untested = untested
    )
}

internal fun reconcileVerifiedFunctions(
    profile: RemoteProfile,
    updatedButtons: List<RemoteButton>,
    changedFunctionIds: Set<String>
): List<String> {
    val probe = profile.copy(buttons = updatedButtons)
    val base = profile.verifiedFunctions.filterNot { it in changedFunctionIds }
    val explicitValid = updatedButtons
        .filter { probe.isExplicitValidUserConclusion(it) }
        .map { it.verifiedFunctionId }
    return (base + explicitValid).distinct()
}

/** Update a single button's match conclusion while keeping verifiedFunctions synchronized. */
fun RemoteProfile.withUpdatedButtonConclusion(
    buttonId: String,
    outcome: MatchConclusionOutcome,
    provenance: MatchConclusionProvenance = MatchConclusionProvenance.USER_CONFIRMED
): RemoteProfile {
    val normalized = LegacyRemoteMigration.normalizeKeys(this)
    val index = normalized.buttons.indexOfFirst { it.id == buttonId }
    if (index < 0) return normalized
    val target = normalized.buttons[index]
    val canRecord = target.captureSource != CaptureSource.DEMO &&
        (target.hasSignal || normalized.isDynamicAcButton(target))
    val newConclusion = if (
        canRecord &&
        outcome != MatchConclusionOutcome.UNTESTED &&
        provenance != MatchConclusionProvenance.UNVERIFIED
    ) {
        ButtonMatchConclusion(
            functionId = target.verifiedFunctionId,
            signalVersion = normalized.signalVersionFor(target),
            outcome = outcome,
            provenance = provenance
        )
    } else {
        null
    }
    val updatedButtons = normalized.buttons.toMutableList()
    updatedButtons[index] = target.copy(matchConclusion = newConclusion)
    val updatedVerified = reconcileVerifiedFunctions(
        profile = normalized,
        updatedButtons = updatedButtons,
        changedFunctionIds = setOf(target.verifiedFunctionId)
    )
    return normalized.copy(
        buttons = updatedButtons,
        verifiedFunctions = updatedVerified
    )
}

/** Validate stored per-button conclusions against current signals without altering legacy positive-only profiles. */
internal fun normalizeProfileMatchConclusions(profile: RemoteProfile): RemoteProfile {
    if (profile.buttons.none { it.matchConclusion != null }) return profile
    val invalidatedTokens = mutableSetOf<String>()
    var buttonsChanged = false
    val normalizedButtons = profile.buttons.map { button ->
        val stored = button.matchConclusion ?: return@map button
        val fnId = button.verifiedFunctionId
        val canHoldConclusion = button.captureSource != CaptureSource.DEMO &&
            (button.hasSignal || profile.isDynamicAcButton(button))
        val expectedVersion = profile.signalVersionFor(button)
        val valid = canHoldConclusion &&
            stored.outcome != MatchConclusionOutcome.UNTESTED &&
            stored.provenance != MatchConclusionProvenance.UNVERIFIED &&
            stored.signalVersion.isNotBlank() &&
            stored.signalVersion == expectedVersion
        if (!valid) {
            buttonsChanged = true
            invalidatedTokens += fnId
            if (stored.functionId.isNotBlank()) invalidatedTokens += stored.functionId
            button.copy(matchConclusion = null)
        } else {
            if (stored.outcome != MatchConclusionOutcome.VALID ||
                stored.provenance != MatchConclusionProvenance.USER_CONFIRMED
            ) {
                invalidatedTokens += fnId
            }
            if (stored.functionId != fnId) {
                buttonsChanged = true
                button.copy(matchConclusion = stored.copy(functionId = fnId))
            } else {
                button
            }
        }
    }
    val updatedVerified = if (invalidatedTokens.isEmpty() && !buttonsChanged) {
        profile.verifiedFunctions
    } else {
        reconcileVerifiedFunctions(profile, normalizedButtons, invalidatedTokens)
    }
    if (!buttonsChanged && updatedVerified == profile.verifiedFunctions) return profile
    return profile.copy(
        buttons = normalizedButtons,
        verifiedFunctions = updatedVerified
    )
}

/** Invalidate by identity after learning or replacing a signal, even after a rename. */
fun RemoteProfile.withoutVerifiedButtons(changed: Collection<RemoteButton>): RemoteProfile {
    val normalized = LegacyRemoteMigration.normalizeKeys(this)
    val ids = changed.map { it.id }.toSet()
    val tokens = (normalized.buttons.filter { it.id in ids } + changed).map { it.verifiedFunctionId }.toSet()
    var buttonsChanged = false
    val updatedButtons = normalized.buttons.map { button ->
        if (button.id in ids && button.matchConclusion != null) {
            buttonsChanged = true
            button.copy(matchConclusion = null)
        } else {
            button
        }
    }
    val updatedVerified = reconcileVerifiedFunctions(
        profile = normalized,
        updatedButtons = updatedButtons,
        changedFunctionIds = tokens
    )
    return if (!buttonsChanged) {
        normalized.copy(verifiedFunctions = updatedVerified)
    } else {
        normalized.copy(
            buttons = updatedButtons,
            verifiedFunctions = updatedVerified
        )
    }
}

val AcAction.buttonKey: ButtonKey
    get() = when (this) {
        AcAction.POWER_ON -> ButtonKey.POWER_ON
        AcAction.POWER_OFF -> ButtonKey.POWER_OFF
        AcAction.TEMP_UP -> ButtonKey.TEMPERATURE_UP
        AcAction.TEMP_DOWN -> ButtonKey.TEMPERATURE_DOWN
        AcAction.MODE -> ButtonKey.MODE
        AcAction.FAN -> ButtonKey.FAN_SPEED
        AcAction.SWING -> ButtonKey.VERTICAL_SWING
        AcAction.HORIZONTAL_SWING -> ButtonKey.HORIZONTAL_SWING
        AcAction.WIND_DIRECTION -> ButtonKey.WIND_DIRECTION
        AcAction.LIGHT -> ButtonKey.LIGHT
        AcAction.TURBO -> ButtonKey.TURBO
        AcAction.SLEEP -> ButtonKey.SLEEP
        AcAction.VENTILATION -> ButtonKey.VENTILATION
        AcAction.AUXILIARY_HEAT -> ButtonKey.AUXILIARY_HEAT
        AcAction.TIMER -> ButtonKey.TIMER
        AcAction.DRY -> ButtonKey.DRY
        AcAction.ION -> ButtonKey.ION
        AcAction.ECO -> ButtonKey.ECO
        AcAction.COMFORT -> ButtonKey.COMFORT
        AcAction.TEMPERATURE_DISPLAY -> ButtonKey.TEMPERATURE_DISPLAY
        AcAction.QUICK_COOL -> ButtonKey.QUICK_COOL
        AcAction.QUICK_HEAT -> ButtonKey.QUICK_HEAT
        AcAction.QUIET -> ButtonKey.MUTE
        AcAction.CLEAN -> ButtonKey.CLEAN
    }
