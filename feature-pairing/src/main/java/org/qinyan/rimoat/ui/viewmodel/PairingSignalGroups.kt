package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal

/** A test sends one specific signal, so all other known signals form the opposite side. */
internal class PairingSignalGroup(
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
    val function: PairingFunction,
    val signal: PressCycle
)

private data class PairingFunction(
    val key: ButtonKey? = null,
    val sourceKeyType: Int? = null,
    val sourceLabel: String? = null
)

private fun RemoteButton.function(): PairingFunction? {
    key?.let { return PairingFunction(key = it) }
    // Negative catalog types describe appearance. A label alone cannot identify a function.
    val type = sourceKeyType?.takeIf { it >= 0 } ?: return null
    return PairingFunction(sourceKeyType = type, sourceLabel = label)
}

internal fun RemoteButton.isAvailableForPairing(): Boolean {
    if (captureSource == CaptureSource.DEMO || !hasSignal) return false
    if (acAction != null) return true
    return when (signalType) {
        SignalType.NEC -> necAddress in 0..0xffff && necCommand in 0..0xff
        SignalType.RAW -> frequencyHz > 0 && (alternateRawPattern.isEmpty() ||
            (alternateFrequencyHz > 0 && alternateRawPattern.all { it != 0 && it != Int.MIN_VALUE }))
    }
}

internal fun RemoteButton.isStaticPairingKey() =
    acAction == null && function() != null && isAvailableForPairing()

/** The same ordered press cycle can belong to unrelated slots, models or draft records. */
private data class PressCycle(val first: IrSignal, val alternate: IrSignal?)

private fun RemoteButton.pressCycle(): PressCycle? {
    if (!isStaticPairingKey()) return null
    if (signalType == SignalType.NEC) return PressCycle(toIrSignal(), null)
    val alternate = if (alternateRawPattern.isEmpty()) null else {
        IrSignal.Raw(alternateFrequencyHz, alternateRawPattern.toIntArray())
    }
    return PressCycle(IrSignal.Raw(frequencyHz, rawPattern.toIntArray()), alternate)
}

/** Keys are original remote IDs and original button IDs. Null profiles count as unknown. */
internal fun groupPairingSignals(
    candidates: Map<String, List<RemoteButton>?>
): Map<String, Map<String, PairingSignalGroup>> {
    val functions = mutableMapOf<PairingFunction, MutableMap<PressCycle, MutableMap<String, String>>>()
    for ((remoteId, buttons) in candidates) {
        if (buttons == null) continue
        val labels = buttons.groupingBy { it.label.trim() }.eachCount()
        val ids = buttons.groupingBy { it.id }.eachCount()
        for ((function, matches) in buttons.groupBy { it.function() }) {
            if (function == null) continue
            val button = matches.singleOrNull() ?: continue
            if (button.label.isBlank() || labels[button.label.trim()] != 1 || ids[button.id] != 1) continue
            val signal = button.pressCycle() ?: continue
            val groups = functions.getOrPut(function) { mutableMapOf() }
            groups.getOrPut(signal) { mutableMapOf() }[remoteId] = button.id
        }
    }
    val result = candidates.keys.associateWith { mutableMapOf<String, PairingSignalGroup>() }
    for ((function, groups) in functions) {
        val knownMembers = LinkedHashMap<String, String>()
        for (members in groups.values) {
            knownMembers.putAll(members)
        }
        val immutableKnown = knownMembers.toMap()
        val unknown = candidates.keys - immutableKnown.keys
        for ((signal, members) in groups) {
            val immutableMembers = members.toMap()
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
    return result
}

private val commonPairingKeys = setOf(
    ButtonKey.POWER, ButtonKey.POWER_ON, ButtonKey.POWER_OFF, ButtonKey.SOURCE, ButtonKey.OK,
    ButtonKey.VOLUME_UP, ButtonKey.VOLUME_DOWN, ButtonKey.MUTE, ButtonKey.CHANNEL_UP, ButtonKey.CHANNEL_DOWN,
    ButtonKey.HOME, ButtonKey.MENU, ButtonKey.BACK, ButtonKey.MODE, ButtonKey.FAN_SPEED
)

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
                .thenBy { it.key?.name }
                .thenBy { it.id }
        )
        .map { it.id }
}

internal fun selectRecommendedNextKey(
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
