package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.AcAction
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.StaticButtonFunctionIdentity
import org.qinyan.rimoat.data.StaticButtonSignalKey
import org.qinyan.rimoat.data.groupStaticButtonSignals
import org.qinyan.rimoat.data.hasValidStaticSignal
import org.qinyan.rimoat.data.staticFunctionIdentity
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal

/** A test sends one specific signal, so all other known signals form the opposite side. */
@androidx.annotation.VisibleForTesting
class PairingSignalGroup(
    val members: Map<String, String>,
    val knownMembers: Map<String, String>,
    val unknown: Set<String>,
    val groupCount: Int,
    val identity: Any = members
) {
    constructor(
        same: Set<String>,
        known: Set<String>,
        unknown: Set<String>,
        groupCount: Int
    ) : this(
        members = same.associateWith { "" },
        knownMembers = known.associateWith { "" },
        unknown = unknown,
        groupCount = groupCount
    )

    val same: Set<String> get() = members.keys
    private val known: Set<String> get() = knownMembers.keys
    val different: Set<String> get() = known - same
    val separatedPairs = same.size.toLong() * (known.size - same.size)

    fun separatedPairsIn(activeCandidates: Set<String>): Long {
        var sameActive = 0L
        var knownActive = 0L
        for (candidateId in activeCandidates) {
            if (candidateId in knownMembers) {
                knownActive++
                if (candidateId in members) sameActive++
            }
        }
        return sameActive * (knownActive - sameActive)
    }
}

private data class PairingSignalIdentity(
    val function: StaticButtonFunctionIdentity,
    val signal: StaticButtonSignalKey
)

@androidx.annotation.VisibleForTesting
data class AcInitialTrialFrameKey(
    val frequencyHz: Int,
    val pattern: List<Int>
)

@androidx.annotation.VisibleForTesting
data class AcInitialTrialSignalKey(
    val frames: List<AcInitialTrialFrameKey>
) {
    companion object {
        fun fromSignals(signals: List<IrSignal>): AcInitialTrialSignalKey? {
            if (signals.isEmpty()) return null
            val frames = ArrayList<AcInitialTrialFrameKey>(signals.size)
            for (signal in signals) {
                when (signal) {
                    is IrSignal.Raw -> {
                        val pulses = signal.patternMicros
                        if (signal.isDemo || signal.frequencyHz <= 0 || pulses.isEmpty()) return null
                        if (!pulses.all { it != 0 && it != Int.MIN_VALUE }) return null
                        frames += AcInitialTrialFrameKey(signal.frequencyHz, pulses.toList())
                    }
                    is IrSignal.Nec -> {
                        frames += AcInitialTrialFrameKey(
                            frequencyHz = -1,
                            pattern = listOf(if (signal.extended) 1 else 0, signal.address, signal.command)
                        )
                    }
                }
            }
            return AcInitialTrialSignalKey(frames)
        }
    }
}

private data class AcPairingSignalIdentity(
    val action: AcAction,
    val signal: AcInitialTrialSignalKey
)

@androidx.annotation.VisibleForTesting
fun RemoteButton.isAvailableForPairing(): Boolean {
    if (captureSource == CaptureSource.DEMO || !hasSignal) return false
    if (acAction != null) return true
    return hasValidStaticSignal(strictStorageLimits = false)
}

@androidx.annotation.VisibleForTesting
fun RemoteButton.isStaticPairingKey() =
    acAction == null && staticFunctionIdentity() != null && isAvailableForPairing()

internal fun RemoteButton.isAcInitialTrialPairingKey() =
    acAction != null && isAvailableForPairing()

internal fun RemoteButton.isIndexablePairingKey() =
    isStaticPairingKey() || isAcInitialTrialPairingKey()

/** Keys are original remote IDs and original button IDs. Null profiles count as unknown. */
internal fun groupPairingSignals(
    candidates: Map<String, List<RemoteButton>?>
): Map<String, Map<String, PairingSignalGroup>> =
    groupPairingSignals(candidates, acInitialTrialSignals = emptyMap())

/**
 * Combines static per-key signal grouping with initial-trial AC action pulse grouping so
 * redundant AC code sets sharing identical initial waveforms are excluded together.
 */
internal fun groupPairingSignals(
    candidates: Map<String, List<RemoteButton>?>,
    acInitialTrialSignals: Map<String, Map<String, AcInitialTrialSignalKey>>
): Map<String, Map<String, PairingSignalGroup>> {
    val functions = groupStaticButtonSignals(candidates, strictStorageLimits = false)
    val result = candidates.keys.associateWith { mutableMapOf<String, PairingSignalGroup>() }
    for ((function, groups) in functions) {
        val knownMembers = LinkedHashMap<String, String>()
        for (members in groups.values) {
            for ((remoteId, button) in members) {
                knownMembers[remoteId] = button.id
            }
        }
        val immutableKnown = knownMembers.toMap()
        val unknown = candidates.keys - immutableKnown.keys
        for ((signal, members) in groups) {
            val immutableMembers = members.mapValues { (_, button) -> button.id }
            val group = PairingSignalGroup(
                members = immutableMembers,
                knownMembers = immutableKnown,
                unknown = unknown,
                groupCount = groups.size,
                identity = PairingSignalIdentity(function, signal)
            )
            for ((remoteId, buttonId) in immutableMembers) result.getValue(remoteId)[buttonId] = group
        }
    }

    if (acInitialTrialSignals.isNotEmpty()) {
        val acFunctions = LinkedHashMap<AcAction, LinkedHashMap<AcInitialTrialSignalKey, LinkedHashMap<String, RemoteButton>>>()
        for ((remoteId, buttons) in candidates) {
            if (buttons == null) continue
            val perRemoteSignals = acInitialTrialSignals[remoteId] ?: continue
            for ((action, matches) in buttons.groupBy { it.acAction }) {
                if (action == null) continue
                val button = matches.singleOrNull() ?: continue
                if (!button.isAcInitialTrialPairingKey()) continue
                val signalKey = perRemoteSignals[button.id] ?: continue
                val groups = acFunctions.getOrPut(action) { LinkedHashMap() }
                groups.getOrPut(signalKey) { LinkedHashMap() }[remoteId] = button
            }
        }
        for ((action, groups) in acFunctions) {
            val knownMembers = LinkedHashMap<String, String>()
            for (members in groups.values) {
                for ((remoteId, button) in members) {
                    knownMembers[remoteId] = button.id
                }
            }
            val immutableKnown = knownMembers.toMap()
            val unknown = candidates.keys - immutableKnown.keys
            for ((signal, members) in groups) {
                val immutableMembers = members.mapValues { (_, button) -> button.id }
                val group = PairingSignalGroup(
                    members = immutableMembers,
                    knownMembers = immutableKnown,
                    unknown = unknown,
                    groupCount = groups.size,
                    identity = AcPairingSignalIdentity(action, signal)
                )
                for ((remoteId, buttonId) in immutableMembers) result.getValue(remoteId)[buttonId] = group
            }
        }
    }

    return result
}

private val commonPairingKeys = setOf(
    ButtonKey.POWER, ButtonKey.POWER_ON, ButtonKey.POWER_OFF, ButtonKey.SOURCE, ButtonKey.OK,
    ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.MUTE, ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN,
    ButtonKey.TEMPERATURE_UP, ButtonKey.TEMPERATURE_DOWN,
    ButtonKey.HOME, ButtonKey.MENU, ButtonKey.BACK, ButtonKey.MODE, ButtonKey.FAN_SPEED
)

private fun acPairingPriority(action: AcAction): Int = when (action) {
    AcAction.POWER_ON -> 0
    AcAction.TEMP_UP -> 1
    AcAction.POWER_OFF -> 2
    AcAction.TEMP_DOWN -> 3
    AcAction.MODE -> 4
    AcAction.FAN -> 5
    AcAction.SWING -> 6
    else -> 10 + action.ordinal
}

internal fun rankPairingKeys(
    buttons: List<RemoteButton>,
    groups: Map<String, PairingSignalGroup>,
    activeCandidates: Set<String>? = null,
    confirmedButtonIds: Set<String> = emptySet()
): List<String> {
    fun separated(button: RemoteButton): Long {
        val group = groups[button.id] ?: return 0L
        return if (activeCandidates == null) group.separatedPairs else group.separatedPairsIn(activeCandidates)
    }
    return buttons
        .filter { it.id !in confirmedButtonIds && separated(it) > 0L }
        .sortedWith(
            compareByDescending<RemoteButton> { it.key in commonPairingKeys }
                .thenBy { it.label.toIntOrNull() != null }
                .thenByDescending { separated(it) }
                .thenBy { it.acAction?.let(::acPairingPriority) ?: Int.MAX_VALUE }
                .thenBy { it.key?.name }
                .thenBy { it.id }
        )
        .map { it.id }
}

@androidx.annotation.VisibleForTesting
fun selectRecommendedNextKey(
    buttons: List<RemoteButton>,
    distinguishingKeys: List<String>,
    observations: Map<String, PairingObservation>,
    groups: Map<String, PairingSignalGroup> = emptyMap()
): String? {
    val available = buttons.filter { it.isAvailableForPairing() }
    val untested = available.filter { observations[it.id]?.isConfirmed != true }
    if (untested.isEmpty()) return null
    val untestedIds = untested.mapTo(mutableSetOf()) { it.id }
    distinguishingKeys.firstOrNull { it in untestedIds }?.let { return it }
    if (groups.isNotEmpty()) {
        val confirmedIds = observations.filterValues { it.isConfirmed }.keys
        rankPairingKeys(available, groups, activeCandidates = null, confirmedButtonIds = confirmedIds)
            .firstOrNull { it in untestedIds }
            ?.let { return it }
    }
    untested.firstOrNull { it.key in commonPairingKeys && it.label.toIntOrNull() == null }?.let { return it.id }
    untested.firstOrNull { it.label.toIntOrNull() == null }?.let { return it.id }
    return untested.first().id
}
