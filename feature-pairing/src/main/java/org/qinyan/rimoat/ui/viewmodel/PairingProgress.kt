package org.qinyan.rimoat.ui.viewmodel

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.hardware.IrSignal

/** Replay the local lookup on restoration without capturing again or saving thousands of models. */
@Serializable
data class CaptureQuery(
    val signal: IrSignal.Raw,
    val categoryId: Int?,
    val brandIdx: Int?,
    val returnStep: AddRemoteStep,
    val additionalKeys: List<CapturedKey> = emptyList(),
    val skipped: Boolean = false
)

@Serializable
data class CapturedKey(
    val keyType: Int,
    val signal: IrSignal.Raw,
    val previousRemoteId: String
)

/** Preserve navigation and completed test observations, never a pending transmission or confirmation action. */
@Serializable
@androidx.annotation.VisibleForTesting
data class PairingProgress(
    val categoryId: Int? = null,
    val brandId: Int? = null,
    val step: AddRemoteStep = AddRemoteStep.CATEGORY,
    val query: String = "",
    val brands: Map<String, BrandProgress> = emptyMap(),
    val version: Int = 2,
    val captureQuery: CaptureQuery? = null
)

@Serializable
@androidx.annotation.VisibleForTesting
data class BrandProgress(
    val remoteId: String? = null,
    val name: String = "",
    /** Read old drafts without losing their previously confirmed observations. */
    val verified: Map<String, Map<String, String>> = emptyMap(),
    val observations: Map<String, Map<String, PairingObservation>> = emptyMap(),
    val feedbackHistory: List<PairingFeedbackRecord> = emptyList(),
    val candidatesRestoredAtSequence: Long = 0L,
    val nextSequence: Long = 1L
)

enum class PairingCandidateStatus {
    INITIAL,
    NARROWED,
    RESTORED,
    ALL_NO_RESPONSE,
    CONTRADICTORY
}

@Serializable
enum class PairingResult { UNTESTED, VALID, INVALID }

@Serializable
data class PairingObservationOrigin(
    val remoteId: String,
    val buttonId: String,
    val fingerprint: String,
    val sequence: Long = 0L
)

@Serializable
data class PairingObservation(
    val fingerprint: String,
    val result: PairingResult = PairingResult.UNTESTED,
    val sent: Boolean = false,
    val simulated: Boolean = false,
    val derivedFrom: PairingObservationOrigin? = null,
    val sequence: Long = 0L,
    val signalVersion: String = ""
) {
    val isConfirmed: Boolean
        get() = !simulated && (result == PairingResult.VALID || result == PairingResult.INVALID)

    val isDerived: Boolean
        get() = derivedFrom != null

    val isDirectConfirmation: Boolean
        get() = isConfirmed && derivedFrom == null
}

@Serializable
@androidx.annotation.VisibleForTesting
data class PairingFeedbackRecord(
    val sequence: Long,
    val remoteId: String,
    val buttonId: String,
    val fingerprint: String,
    val result: PairingResult,
    val matchesInitialAcGroup: Boolean = true
)

/** Only compare complete, independent static signals for the same unambiguous function. */
internal fun distinguishingPairingKeys(current: List<RemoteButton>, other: List<RemoteButton>): Set<String> {
    val groups = groupPairingSignals(mapOf("current" to current, "other" to other))
    return rankPairingKeys(current, groups.getValue("current")).toSet()
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

@androidx.annotation.VisibleForTesting
fun pairingFingerprint(button: RemoteButton): String {
    val digest = java.security.MessageDigest
        .getInstance("SHA-256")
        .digest(Json.encodeToString(button.copy(catalogLabel = null, matchConclusion = null)).toByteArray(Charsets.UTF_8))
    val chars = CharArray(16)
    for (i in 0 until 8) {
        val byte = digest[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[byte ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[byte and 0x0F]
    }
    return String(chars)
}
