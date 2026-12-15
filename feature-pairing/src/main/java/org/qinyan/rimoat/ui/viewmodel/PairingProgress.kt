package org.qinyan.rimoat.ui.viewmodel

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.RemoteButton

/** Preserve navigation and completed test observations, never a pending transmission or confirmation action. */
@Serializable
internal data class PairingProgress(
    val categoryId: Int? = null,
    val brandId: Int? = null,
    val step: AddRemoteStep = AddRemoteStep.CATEGORY,
    val query: String = "",
    val brands: Map<String, BrandProgress> = emptyMap(),
    val version: Int = 2
)

@Serializable
internal data class BrandProgress(
    val remoteId: String? = null,
    val name: String = "",
    /** Read old drafts without losing their previously confirmed observations. */
    val verified: Map<String, Map<String, String>> = emptyMap(),
    val observations: Map<String, Map<String, PairingObservation>> = emptyMap()
)

@Serializable
enum class PairingResult { UNTESTED, VALID, INVALID }

@Serializable
data class PairingObservation(
    val fingerprint: String,
    val result: PairingResult = PairingResult.UNTESTED,
    val sent: Boolean = false,
    val simulated: Boolean = false
)

/** Only compare complete, independent static signals for the same unambiguous function. */
internal fun distinguishingPairingKeys(current: List<RemoteButton>, other: List<RemoteButton>): Set<String> {
    val groups = groupPairingSignals(mapOf("current" to current, "other" to other))
    return rankPairingKeys(current, groups.getValue("current")).toSet()
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

internal fun pairingFingerprint(button: RemoteButton): String {
    val digest = java.security.MessageDigest
        .getInstance("SHA-256")
        .digest(Json.encodeToString(button.copy(catalogLabel = null)).toByteArray(Charsets.UTF_8))
    val chars = CharArray(16)
    for (i in 0 until 8) {
        val byte = digest[i].toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[byte ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[byte and 0x0F]
    }
    return String(chars)
}
