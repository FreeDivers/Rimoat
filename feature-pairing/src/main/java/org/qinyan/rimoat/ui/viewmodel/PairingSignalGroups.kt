package org.qinyan.rimoat.ui.viewmodel

import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrSignal

/** A test sends one specific signal, so all other known signals form the opposite side. */
internal class PairingSignalGroup(
    val same: Set<String>,
    private val known: Set<String>,
    val unknown: Set<String>,
    val groupCount: Int
) {
    val different: Set<String> get() = known - same
    val separatedPairs = same.size.toLong() * (known.size - same.size)
}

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
    for (groups in functions.values) {
        val known = groups.values.flatMapTo(mutableSetOf()) { it.keys }
        val unknown = candidates.keys - known
        for (members in groups.values) {
            val group = PairingSignalGroup(members.keys, known, unknown, groups.size)
            for ((remoteId, buttonId) in members) result.getValue(remoteId)[buttonId] = group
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
    groups: Map<String, PairingSignalGroup>
): List<String> = buttons
    .filter { (groups[it.id]?.separatedPairs ?: 0L) > 0L }
    .sortedWith(compareByDescending<RemoteButton> { it.key in commonPairingKeys }
        .thenBy { it.label.toIntOrNull() != null }
        .thenByDescending { groups.getValue(it.id).separatedPairs }
        .thenBy { it.key?.name }
        .thenBy { it.id })
    .map { it.id }
