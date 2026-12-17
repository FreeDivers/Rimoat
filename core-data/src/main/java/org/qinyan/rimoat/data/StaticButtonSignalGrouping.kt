package org.qinyan.rimoat.data

import kotlin.math.abs
import org.qinyan.rimoat.hardware.CaptureSource

/** Unambiguous static button function identity used for pairing signal grouping. */
data class StaticButtonFunctionIdentity(
    val key: ButtonKey? = null,
    val sourceKeyType: Int? = null,
    val sourceLabel: String? = null
)

/** Full static IR signal equivalence key covering carrier, raw pattern, NEC params, and alternate raw pattern. */
sealed interface StaticButtonSignalKey {
    data class Nec(
        val address: Int,
        val command: Int,
        val extended: Boolean
    ) : StaticButtonSignalKey

    data class Raw(
        val frequencyHz: Int,
        val rawPattern: List<Int>,
        val alternateFrequencyHz: Int = 0,
        val alternateRawPattern: List<Int> = emptyList()
    ) : StaticButtonSignalKey
}

fun RemoteButton.staticFunctionIdentity(): StaticButtonFunctionIdentity? {
    key?.let { return StaticButtonFunctionIdentity(key = it) }
    // Negative catalog types describe appearance. A label alone cannot identify a function.
    val type = sourceKeyType?.takeIf { it >= 0 } ?: return null
    if (label.isBlank()) return null
    return StaticButtonFunctionIdentity(sourceKeyType = type, sourceLabel = label)
}

fun RemoteButton.hasValidStaticSignal(strictStorageLimits: Boolean = false): Boolean {
    if (captureSource == CaptureSource.DEMO || !hasSignal) return false
    return when (signalType) {
        SignalType.NEC -> necAddress in 0..0xffff && necCommand in 0..0xff
        SignalType.RAW -> {
            val freqOk = if (strictStorageLimits) frequencyHz in 1000..1_000_000 else frequencyHz > 0
            if (!freqOk) return false
            if (strictStorageLimits) {
                if (rawPattern.size > 20000) return false
                if (rawPattern.sumOf { abs(it.toLong()) } > 2_000_000L) return false
            }
            if (alternateRawPattern.isEmpty()) return true
            val altFreqOk = if (strictStorageLimits) {
                alternateFrequencyHz in 1000..1_000_000
            } else {
                alternateFrequencyHz > 0
            }
            if (!altFreqOk) return false
            if (strictStorageLimits) {
                alternateRawPattern.size <= 20000 &&
                    alternateRawPattern.all { it > 0 } &&
                    alternateRawPattern.sumOf { it.toLong() } <= 2_000_000L
            } else {
                alternateRawPattern.all { it != 0 && it != Int.MIN_VALUE }
            }
        }
    }
}

fun RemoteButton.staticSignalKey(strictStorageLimits: Boolean = false): StaticButtonSignalKey? {
    if (!hasValidStaticSignal(strictStorageLimits = strictStorageLimits)) return null
    return when (signalType) {
        SignalType.NEC -> StaticButtonSignalKey.Nec(
            address = necAddress ?: return null,
            command = necCommand ?: return null,
            extended = necExtended
        )
        SignalType.RAW -> StaticButtonSignalKey.Raw(
            frequencyHz = frequencyHz,
            rawPattern = rawPattern.toList(),
            alternateFrequencyHz = if (alternateRawPattern.isEmpty()) 0 else alternateFrequencyHz,
            alternateRawPattern = alternateRawPattern.toList()
        )
    }
}

/**
 * Groups static buttons by unambiguous function identity and full signal equivalence.
 * Ambiguous labels, duplicate function identities, duplicate IDs, and invalid or stateful AC buttons are excluded.
 */
fun groupStaticButtonSignals(
    candidates: Map<String, List<RemoteButton>?>,
    strictStorageLimits: Boolean = false
): Map<StaticButtonFunctionIdentity, Map<StaticButtonSignalKey, Map<String, RemoteButton>>> {
    val functions = LinkedHashMap<StaticButtonFunctionIdentity, LinkedHashMap<StaticButtonSignalKey, LinkedHashMap<String, RemoteButton>>>()
    for ((remoteId, buttons) in candidates) {
        if (buttons == null) continue
        val labels = buttons.groupingBy { it.label.trim() }.eachCount()
        val ids = buttons.groupingBy { it.id }.eachCount()
        for ((function, matches) in buttons.groupBy { it.staticFunctionIdentity() }) {
            if (function == null) continue
            val button = matches.singleOrNull() ?: continue
            if (button.acAction != null) continue
            if (button.label.isBlank() || labels[button.label.trim()] != 1 || ids[button.id] != 1) continue
            val signal = button.staticSignalKey(strictStorageLimits = strictStorageLimits) ?: continue
            val groups = functions.getOrPut(function) { LinkedHashMap() }
            groups.getOrPut(signal) { LinkedHashMap() }[remoteId] = button
        }
    }
    return functions
}
