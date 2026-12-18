package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable

/**
 * Saved multi-digit favorite channel shortcut (e.g. "CCTV-1" -> "101") that transmits
 * digit signals sequentially at [stepDelayMs] intervals.
 */
@Serializable
data class FavoriteChannelMacro(
    val id: String,
    val name: String,
    val digits: String,
    val stepDelayMs: Int = DEFAULT_STEP_DELAY_MS
) {
    fun sanitized(): FavoriteChannelMacro = copy(
        id = id.trim().take(MAX_ID_LENGTH),
        name = name.trim().take(MAX_NAME_LENGTH),
        digits = digits.filter { it in '0'..'9' }.take(MAX_DIGITS),
        stepDelayMs = stepDelayMs.coerceIn(MIN_STEP_DELAY_MS, MAX_STEP_DELAY_MS)
    )

    val digitValues: List<Int>
        get() = digits.mapNotNull { ch -> if (ch in '0'..'9') ch - '0' else null }

    companion object {
        const val MIN_DIGITS = 1
        const val MAX_DIGITS = 4
        const val MIN_STEP_DELAY_MS = 100
        const val MAX_STEP_DELAY_MS = 1000
        const val FAST_STEP_DELAY_MS = 150
        const val DEFAULT_STEP_DELAY_MS = 220
        const val SLOW_STEP_DELAY_MS = 380
        const val MAX_NAME_LENGTH = 40
        const val MAX_ID_LENGTH = 128
        const val MAX_MACROS_PER_REMOTE = 32

        fun isValidDigits(raw: String): Boolean =
            raw.length in MIN_DIGITS..MAX_DIGITS && raw.all { it in '0'..'9' }
    }
}

private val CHANNEL_MACRO_SUPPORTED_APPLIANCES = setOf(
    ApplianceType.TV,
    ApplianceType.SET_TOP_BOX,
    ApplianceType.IPTV
)

/** True for TV / Set-Top Box / IPTV panels that may display favorite channel digit macros. */
fun RemoteProfile.supportsFavoriteChannelMacros(): Boolean =
    effectiveApplianceType() in CHANNEL_MACRO_SUPPORTED_APPLIANCES
