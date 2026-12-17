package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable

/** Roles that can be delegated from one AV remote panel to other saved remotes. */
enum class ComboRemoteRole {
    POWER_AND_SOURCE,
    NAVIGATION_AND_CHANNEL,
    VOLUME
}

/**
 * Optional per-role remote IDs linked from an AV/entertainment panel so users can control
 * display power/input, tuner/box navigation, and audio volume from a single screen.
 */
@Serializable
data class ComboRemoteBindings(
    val powerAndSourceRemoteId: String? = null,
    val navigationAndChannelRemoteId: String? = null,
    val volumeRemoteId: String? = null
) {
    val hasAnyBinding: Boolean
        get() = !powerAndSourceRemoteId.isNullOrBlank() ||
            !navigationAndChannelRemoteId.isNullOrBlank() ||
            !volumeRemoteId.isNullOrBlank()

    fun remoteIdFor(role: ComboRemoteRole): String? = when (role) {
        ComboRemoteRole.POWER_AND_SOURCE -> powerAndSourceRemoteId
        ComboRemoteRole.NAVIGATION_AND_CHANNEL -> navigationAndChannelRemoteId
        ComboRemoteRole.VOLUME -> volumeRemoteId
    }

    fun withRole(role: ComboRemoteRole, remoteId: String?): ComboRemoteBindings {
        val cleaned = remoteId?.trim()?.takeIf { it.isNotEmpty() }
        return when (role) {
            ComboRemoteRole.POWER_AND_SOURCE -> copy(powerAndSourceRemoteId = cleaned)
            ComboRemoteRole.NAVIGATION_AND_CHANNEL -> copy(navigationAndChannelRemoteId = cleaned)
            ComboRemoteRole.VOLUME -> copy(volumeRemoteId = cleaned)
        }
    }

    /** Strips blank IDs and prevents self-referencing loops back to [primaryRemoteId]. */
    fun sanitizedFor(primaryRemoteId: String): ComboRemoteBindings {
        fun clean(target: String?): String? =
            target?.trim()?.takeIf { it.isNotEmpty() && it != primaryRemoteId }
        return ComboRemoteBindings(
            powerAndSourceRemoteId = clean(powerAndSourceRemoteId),
            navigationAndChannelRemoteId = clean(navigationAndChannelRemoteId),
            volumeRemoteId = clean(volumeRemoteId)
        )
    }

    /** Resolves currently active target profiles; deleted or trashed targets resolve to null. */
    fun resolveActiveTargets(
        primaryRemoteId: String,
        availableRemotes: Map<String, RemoteProfile>
    ): ResolvedComboTargets {
        val sanitized = sanitizedFor(primaryRemoteId)
        return ResolvedComboTargets(
            powerAndSource = sanitized.powerAndSourceRemoteId?.let(availableRemotes::get),
            navigationAndChannel = sanitized.navigationAndChannelRemoteId?.let(availableRemotes::get),
            volume = sanitized.volumeRemoteId?.let(availableRemotes::get),
            missingPowerAndSourceId = sanitized.powerAndSourceRemoteId?.takeIf { it !in availableRemotes },
            missingNavigationAndChannelId = sanitized.navigationAndChannelRemoteId?.takeIf { it !in availableRemotes },
            missingVolumeId = sanitized.volumeRemoteId?.takeIf { it !in availableRemotes }
        )
    }
}

/** Active linked profiles resolved against the live repository list. */
data class ResolvedComboTargets(
    val powerAndSource: RemoteProfile? = null,
    val navigationAndChannel: RemoteProfile? = null,
    val volume: RemoteProfile? = null,
    val missingPowerAndSourceId: String? = null,
    val missingNavigationAndChannelId: String? = null,
    val missingVolumeId: String? = null
) {
    val hasAnyActive: Boolean
        get() = powerAndSource != null || navigationAndChannel != null || volume != null

    val activeCount: Int
        get() = listOfNotNull(powerAndSource, navigationAndChannel, volume).size

    fun targetFor(role: ComboRemoteRole): RemoteProfile? = when (role) {
        ComboRemoteRole.POWER_AND_SOURCE -> powerAndSource
        ComboRemoteRole.NAVIGATION_AND_CHANNEL -> navigationAndChannel
        ComboRemoteRole.VOLUME -> volume
    }

    fun isMissing(role: ComboRemoteRole): Boolean = when (role) {
        ComboRemoteRole.POWER_AND_SOURCE -> missingPowerAndSourceId != null
        ComboRemoteRole.NAVIGATION_AND_CHANNEL -> missingNavigationAndChannelId != null
        ComboRemoteRole.VOLUME -> missingVolumeId != null
    }
}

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

private val COMBO_SUPPORTED_APPLIANCES = setOf(
    ApplianceType.TV,
    ApplianceType.SET_TOP_BOX,
    ApplianceType.IPTV,
    ApplianceType.STREAMING_BOX,
    ApplianceType.AUDIO,
    ApplianceType.DVD
)

private val CHANNEL_MACRO_SUPPORTED_APPLIANCES = setOf(
    ApplianceType.TV,
    ApplianceType.SET_TOP_BOX,
    ApplianceType.IPTV
)

/** True for AV/entertainment remote panels that expose virtual combo remote linking. */
fun RemoteProfile.supportsComboRemoteLinking(): Boolean =
    effectiveApplianceType() in COMBO_SUPPORTED_APPLIANCES

/** True for TV / Set-Top Box / IPTV panels that may display favorite channel digit macros. */
fun RemoteProfile.supportsFavoriteChannelMacros(): Boolean =
    effectiveApplianceType() in CHANNEL_MACRO_SUPPORTED_APPLIANCES
