package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.ComboRemoteRole
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.ResolvedComboTargets
import org.qinyan.rimoat.data.effectiveApplianceType
import org.qinyan.rimoat.data.effectiveCategory
import org.qinyan.rimoat.ui.components.isPowerKey
import org.qinyan.rimoat.ui.components.remoteButtonNumber

/** Target `(remoteId, button)` resolved for dispatching a panel action under active combo bindings. */
data class ComboDispatchTarget(
    val remoteId: String,
    val button: RemoteButton,
    val isRouted: Boolean,
    val targetRemoteName: String
)

/** Ranked candidate remote for a single [ComboRemoteRole] inside the linking sheet. */
data class ComboRoleCandidate(
    val profile: RemoteProfile,
    val isSameRoom: Boolean,
    val isPreferredType: Boolean,
    val hasRoleSignals: Boolean
)

/** Grouped candidates with same-room compatible devices surfaced first. */
data class ComboCandidateGroups(
    val sameRoom: List<ComboRoleCandidate>,
    val otherRemotes: List<ComboRoleCandidate>
) {
    val isEmpty: Boolean
        get() = sameRoom.isEmpty() && otherRemotes.isEmpty()
}

private val DIGIT_KEYS: List<ButtonKey> = listOf(
    ButtonKey.DIGIT_0,
    ButtonKey.DIGIT_1,
    ButtonKey.DIGIT_2,
    ButtonKey.DIGIT_3,
    ButtonKey.DIGIT_4,
    ButtonKey.DIGIT_5,
    ButtonKey.DIGIT_6,
    ButtonKey.DIGIT_7,
    ButtonKey.DIGIT_8,
    ButtonKey.DIGIT_9
)

private val VOLUME_ROLE_KEYS = setOf(
    ButtonKey.VOLUME_UP,
    ButtonKey.VOLUME_DOWN,
    ButtonKey.MUTE
)

private val NAV_AND_CHANNEL_ROLE_KEYS = setOf(
    ButtonKey.CHANNEL_UP,
    ButtonKey.CHANNEL_DOWN,
    ButtonKey.UP,
    ButtonKey.DOWN,
    ButtonKey.LEFT,
    ButtonKey.RIGHT,
    ButtonKey.OK,
    ButtonKey.BACK,
    ButtonKey.HOME,
    ButtonKey.MENU,
    ButtonKey.EXIT,
    ButtonKey.RECALL,
    ButtonKey.INFO
) + DIGIT_KEYS

private val POWER_KEYS_PRIORITY = listOf(
    ButtonKey.POWER,
    ButtonKey.POWER_ON,
    ButtonKey.POWER_OFF,
    ButtonKey.SECOND_POWER
)

fun digitButtonKey(digit: Int): ButtonKey? = DIGIT_KEYS.getOrNull(digit)

fun buttonKeyDigit(key: ButtonKey?): Int? = key?.let { DIGIT_KEYS.indexOf(it).takeIf { idx -> idx >= 0 } }

/** Resolves a button's semantic [ButtonKey], falling back to digit parsing and legacy IDs when key is null. */
fun effectiveComboButtonKey(button: RemoteButton): ButtonKey? {
    button.key?.let { return it }
    remoteButtonNumber(button)?.let { digit -> return digitButtonKey(digit) }
    val id = button.id.lowercase()
    return when {
        "vol_up" in id || "volume_up" in id -> ButtonKey.VOLUME_UP
        "vol_down" in id || "volume_down" in id -> ButtonKey.VOLUME_DOWN
        "mute" in id -> ButtonKey.MUTE
        "ch_up" in id || "channel_up" in id -> ButtonKey.CHANNEL_UP
        "ch_down" in id || "channel_down" in id -> ButtonKey.CHANNEL_DOWN
        "source" in id || "input" in id -> ButtonKey.SOURCE
        id == "power" || id.endsWith("_power") -> ButtonKey.POWER
        id == "tv_up" || id == "direction_up" || id == "up" -> ButtonKey.UP
        id == "tv_down" || id == "direction_down" || id == "down" -> ButtonKey.DOWN
        id == "tv_left" || id == "direction_left" || id == "left" -> ButtonKey.LEFT
        id == "tv_right" || id == "direction_right" || id == "right" -> ButtonKey.RIGHT
        id == "tv_ok" || id == "direction_ok" || id == "ok" || id == "enter" -> ButtonKey.OK
        "back" in id -> ButtonKey.BACK
        "home" in id -> ButtonKey.HOME
        "menu" in id -> ButtonKey.MENU
        else -> null
    }
}

fun comboRoleForKey(key: ButtonKey?): ComboRemoteRole? = when (key) {
    null -> null
    in VOLUME_ROLE_KEYS -> ComboRemoteRole.VOLUME
    in NAV_AND_CHANNEL_ROLE_KEYS -> ComboRemoteRole.NAVIGATION_AND_CHANNEL
    ButtonKey.SOURCE -> ComboRemoteRole.POWER_AND_SOURCE
    else -> null
}

fun findComboAuxiliaryPowerButton(target: RemoteProfile): RemoteButton? {
    for (priorityKey in POWER_KEYS_PRIORITY) {
        target.buttons.firstOrNull { it.hasSignal && it.key == priorityKey }?.let { return it }
    }
    return target.buttons.firstOrNull { it.hasSignal && (it.isPowerKey() || effectiveComboButtonKey(it) == ButtonKey.POWER) }
}

fun findComboAuxiliarySourceButton(target: RemoteProfile): RemoteButton? =
    findMatchingComboButton(target, ButtonKey.SOURCE)

fun findMatchingComboButton(target: RemoteProfile, key: ButtonKey): RemoteButton? {
    val digit = buttonKeyDigit(key)
    if (digit != null) {
        return target.buttons.firstOrNull { it.hasSignal && it.key == key }
            ?: target.buttons.firstOrNull { it.hasSignal && remoteButtonNumber(it) == digit }
    }
    if (key in POWER_KEYS_PRIORITY) {
        return target.buttons.firstOrNull { it.hasSignal && it.key == key }
            ?: findComboAuxiliaryPowerButton(target)
    }
    return target.buttons.firstOrNull { it.hasSignal && it.key == key }
        ?: target.buttons.firstOrNull { it.hasSignal && effectiveComboButtonKey(it) == key }
}

/**
 * Resolves the concrete `(remoteId, button)` to execute for [button] pressed on [primary]
 * under active [targets]. Falls back cleanly to [primary] whenever the linked target is
 * missing, deleted, or lacks a matching signal.
 */
fun resolveComboButtonDispatch(
    primary: RemoteProfile,
    button: RemoteButton,
    targets: ResolvedComboTargets
): ComboDispatchTarget? {
    val key = effectiveComboButtonKey(button)
    val role = comboRoleForKey(key)
    if (role != null && key != null) {
        val linkedTarget = targets.targetFor(role)
        if (linkedTarget != null && linkedTarget.id != primary.id) {
            val matched = findMatchingComboButton(linkedTarget, key)
            if (matched != null) {
                return ComboDispatchTarget(
                    remoteId = linkedTarget.id,
                    button = matched,
                    isRouted = true,
                    targetRemoteName = linkedTarget.name
                )
            }
        }
    }

    val isSyntheticComboButton = button.id.startsWith("combo_")
    val primaryExact = primary.buttons.firstOrNull { it.id == button.id }
    val isComboPatchedDeadStub = primaryExact != null && !primaryExact.hasSignal && !button.isLearned

    if (!isSyntheticComboButton && !isComboPatchedDeadStub && button.hasSignal) {
        return ComboDispatchTarget(
            remoteId = primary.id,
            button = button,
            isRouted = false,
            targetRemoteName = primary.name
        )
    }

    if (primaryExact != null && primaryExact.hasSignal) {
        return ComboDispatchTarget(
            remoteId = primary.id,
            button = primaryExact,
            isRouted = false,
            targetRemoteName = primary.name
        )
    }

    if (key != null) {
        val primaryByKey = findMatchingComboButton(primary, key)
        if (primaryByKey != null) {
            return ComboDispatchTarget(
                remoteId = primary.id,
                button = primaryByKey,
                isRouted = false,
                targetRemoteName = primary.name
            )
        }
        // If primary lacks its own Power signal, allow fallback to linked display Power.
        if (key in POWER_KEYS_PRIORITY) {
            val linkedPowerTarget = targets.powerAndSource?.takeIf { it.id != primary.id }
            val linkedPower = linkedPowerTarget?.let(::findComboAuxiliaryPowerButton)
            if (linkedPower != null) {
                return ComboDispatchTarget(
                    remoteId = linkedPowerTarget.id,
                    button = linkedPower,
                    isRouted = true,
                    targetRemoteName = linkedPowerTarget.name
                )
            }
        }
    }

    return null
}

/**
 * Resolves available digit `0..9` dispatch targets, preferring the linked navigation/channel remote
 * when active and falling back per-digit to [primary].
 */
fun resolveComboDigitButtons(
    primary: RemoteProfile,
    targets: ResolvedComboTargets
): Map<Int, ComboDispatchTarget> = buildMap {
    val navTarget = targets.navigationAndChannel?.takeIf { it.id != primary.id }
    for (digit in 0..9) {
        val key = digitButtonKey(digit) ?: continue
        val linkedDigit = navTarget?.let { findMatchingComboButton(it, key) }
        if (linkedDigit != null) {
            put(
                digit,
                ComboDispatchTarget(
                    remoteId = navTarget.id,
                    button = linkedDigit,
                    isRouted = true,
                    targetRemoteName = navTarget.name
                )
            )
            continue
        }
        val primaryDigit = findMatchingComboButton(primary, key)
        if (primaryDigit != null) {
            put(
                digit,
                ComboDispatchTarget(
                    remoteId = primary.id,
                    button = primaryDigit,
                    isRouted = false,
                    targetRemoteName = primary.name
                )
            )
        }
    }
}

/**
 * Produces an ephemeral presentation/volume-key profile that exposes signal-bearing controls
 * supplied by active linked combo targets without mutating saved button records.
 */
fun buildComboEffectiveProfile(
    primary: RemoteProfile,
    targets: ResolvedComboTargets
): RemoteProfile {
    if (!targets.hasAnyActive) return primary
    val buttons = primary.buttons.toMutableList()

    fun augmentKey(key: ButtonKey, sourceProfile: RemoteProfile, syntheticId: String) {
        val matched = findMatchingComboButton(sourceProfile, key) ?: return
        val existingIndex = buttons.indexOfFirst { effectiveComboButtonKey(it) == key }
        if (existingIndex >= 0) {
            val existing = buttons[existingIndex]
            if (!existing.hasSignal) {
                buttons[existingIndex] = existing.copy(
                    key = existing.key ?: key,
                    signalType = matched.signalType,
                    frequencyHz = matched.frequencyHz,
                    rawPattern = matched.rawPattern,
                    necAddress = matched.necAddress,
                    necCommand = matched.necCommand,
                    necExtended = matched.necExtended,
                    alternateRawPattern = matched.alternateRawPattern,
                    alternateFrequencyHz = matched.alternateFrequencyHz
                )
            }
        } else {
            buttons.add(
                matched.copy(
                    id = syntheticId,
                    key = key,
                    matchConclusion = null
                )
            )
        }
    }

    targets.volume?.takeIf { it.id != primary.id }?.let { volumeTarget ->
        augmentKey(ButtonKey.VOLUME_UP, volumeTarget, "combo_vol_up")
        augmentKey(ButtonKey.VOLUME_DOWN, volumeTarget, "combo_vol_down")
        augmentKey(ButtonKey.MUTE, volumeTarget, "combo_mute")
    }

    targets.navigationAndChannel?.takeIf { it.id != primary.id }?.let { navTarget ->
        augmentKey(ButtonKey.UP, navTarget, "combo_dir_up")
        augmentKey(ButtonKey.DOWN, navTarget, "combo_dir_down")
        augmentKey(ButtonKey.LEFT, navTarget, "combo_dir_left")
        augmentKey(ButtonKey.RIGHT, navTarget, "combo_dir_right")
        augmentKey(ButtonKey.OK, navTarget, "combo_dir_ok")
        augmentKey(ButtonKey.BACK, navTarget, "combo_back")
        augmentKey(ButtonKey.HOME, navTarget, "combo_home")
        augmentKey(ButtonKey.MENU, navTarget, "combo_menu")
        if (primary.effectiveCategory() == DeviceCategory.TV) {
            augmentKey(ButtonKey.CHANNEL_UP, navTarget, "combo_ch_up")
            augmentKey(ButtonKey.CHANNEL_DOWN, navTarget, "combo_ch_down")
            for (digit in 0..9) {
                digitButtonKey(digit)?.let { digitKey ->
                    augmentKey(digitKey, navTarget, "num_$digit")
                }
            }
        }
    }

    targets.powerAndSource?.takeIf { it.id != primary.id }?.let { powerTarget ->
        val existingSourceIdx = buttons.indexOfFirst { effectiveComboButtonKey(it) == ButtonKey.SOURCE }
        if (existingSourceIdx >= 0 && !buttons[existingSourceIdx].hasSignal) {
            augmentKey(ButtonKey.SOURCE, powerTarget, "combo_source")
        }
    }

    return primary.copy(buttons = buttons)
}

/**
 * Ranks all other saved remotes for [role], prioritizing same-room compatible devices first
 * while keeping every other saved remote selectable.
 */
fun rankComboCandidates(
    primary: RemoteProfile,
    allRemotes: List<RemoteProfile>,
    role: ComboRemoteRole
): ComboCandidateGroups {
    val primaryRoom = primary.room.trim()
    val ranked = allRemotes
        .asSequence()
        .filter { it.id != primary.id }
        .map { candidate ->
            val sameRoom = primaryRoom.isNotEmpty() &&
                candidate.room.trim().equals(primaryRoom, ignoreCase = true)
            val preferredType = isPreferredApplianceForRole(candidate.effectiveApplianceType(), role)
            val hasSignals = hasSignalsForComboRole(candidate, role)
            ComboRoleCandidate(
                profile = candidate,
                isSameRoom = sameRoom,
                isPreferredType = preferredType,
                hasRoleSignals = hasSignals
            )
        }
        .sortedWith(
            compareByDescending<ComboRoleCandidate> { it.isSameRoom }
                .thenByDescending { it.isPreferredType && it.hasRoleSignals }
                .thenByDescending { it.hasRoleSignals }
                .thenByDescending { it.isPreferredType }
                .thenBy { it.profile.effectiveCategory() == DeviceCategory.AC }
                .thenByDescending { it.profile.isFavorite }
                .thenByDescending { it.profile.updatedAt }
                .thenBy { it.profile.name.lowercase() }
        )
        .toList()

    val sameRoom = ranked.filter { it.isSameRoom }
    val others = ranked.filterNot { it.isSameRoom }
    return ComboCandidateGroups(sameRoom = sameRoom, otherRemotes = others)
}

private fun isPreferredApplianceForRole(type: ApplianceType, role: ComboRemoteRole): Boolean = when (role) {
    ComboRemoteRole.POWER_AND_SOURCE -> type in setOf(
        ApplianceType.TV,
        ApplianceType.PROJECTOR
    )
    ComboRemoteRole.NAVIGATION_AND_CHANNEL -> type in setOf(
        ApplianceType.SET_TOP_BOX,
        ApplianceType.IPTV,
        ApplianceType.STREAMING_BOX,
        ApplianceType.TV,
        ApplianceType.DVD
    )
    ComboRemoteRole.VOLUME -> type in setOf(
        ApplianceType.AUDIO,
        ApplianceType.TV,
        ApplianceType.DVD,
        ApplianceType.PROJECTOR
    )
}

private fun hasSignalsForComboRole(profile: RemoteProfile, role: ComboRemoteRole): Boolean = when (role) {
    ComboRemoteRole.POWER_AND_SOURCE ->
        findComboAuxiliaryPowerButton(profile) != null || findComboAuxiliarySourceButton(profile) != null
    ComboRemoteRole.NAVIGATION_AND_CHANNEL ->
        profile.buttons.any { btn ->
            btn.hasSignal && effectiveComboButtonKey(btn) in NAV_AND_CHANNEL_ROLE_KEYS
        }
    ComboRemoteRole.VOLUME ->
        profile.buttons.any { btn ->
            btn.hasSignal && effectiveComboButtonKey(btn) in VOLUME_ROLE_KEYS
        }
}
