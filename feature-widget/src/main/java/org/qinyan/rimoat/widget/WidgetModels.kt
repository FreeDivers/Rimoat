package org.qinyan.rimoat.widget

import org.qinyan.rimoat.i18n.R
import android.content.Context
import androidx.annotation.StringRes
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.localizedLabel
import org.qinyan.rimoat.i18n.localizedButtonLabel
import org.qinyan.rimoat.i18n.localizedTimerDurationLabel
import org.qinyan.rimoat.ui.components.isPowerKey

import org.qinyan.rimoat.data.*
import kotlinx.serialization.Serializable

@Serializable enum class WidgetKind { SINGLE, PANEL, STATUS }
@Serializable enum class WidgetArrangement { GRID, LIST }

@Serializable
data class WidgetShortcut(
    val remoteId: String,
    val buttonId: String,
    val timerMinutes: Int? = null
)

fun WidgetShortcut.explicitTimerPresetMinutes(): Int? {
    val fromId = WidgetCommands.parseTimerPresetMinutes(buttonId)
    if (WidgetCommands.isTimerPresetIdFormat(buttonId) && fromId == null) return null
    if (timerMinutes != null) {
        if (timerMinutes !in 1..1440) return null
        if (fromId != null && fromId != timerMinutes) return null
        return timerMinutes
    }
    return fromId
}

internal fun WidgetShortcut.hasMalformedTimerBinding(): Boolean {
    if (WidgetCommands.isTimerPresetIdFormat(buttonId) && WidgetCommands.parseTimerPresetMinutes(buttonId) == null) {
        return true
    }
    val explicit = timerMinutes ?: return false
    if (explicit !in 1..1440) return true
    val fromId = WidgetCommands.parseTimerPresetMinutes(buttonId)
    if (fromId != null && fromId != explicit) return true
    if (buttonId.startsWith(WidgetCommands.PREFIX) && buttonId != WidgetCommands.TIMER && fromId == null) {
        return true
    }
    return false
}

internal fun WidgetShortcut.isSyntacticallyValid(): Boolean =
    remoteId.isNotBlank() && buttonId.isNotBlank() && !hasMalformedTimerBinding()

@Serializable
data class WidgetConfiguration(
    val kind: WidgetKind,
    val remoteId: String = "",
    val shortcuts: List<WidgetShortcut> = emptyList(),
    val arrangement: WidgetArrangement = WidgetArrangement.GRID
) {
    fun validate() {
        require(shortcuts.size <= MAX_SHORTCUTS && shortcuts.distinct().size == shortcuts.size) { AppStrings.get(R.string.widget_max_shortcuts, MAX_SHORTCUTS) }
        require(kind != WidgetKind.SINGLE || shortcuts.size <= 1) { AppStrings.get(R.string.widget_single_shortcut_only) }
        require(kind == WidgetKind.PANEL || shortcuts.all { it.remoteId == remoteId }) { AppStrings.get(R.string.widget_wrong_remote) }
        require(shortcuts.all { it.isSyntacticallyValid() }) { AppStrings.get(R.string.widget_invalid_shortcut) }
    }
    companion object { const val MAX_SHORTCUTS = 12 }
}

data class WidgetCommand(
    val id: String,
    val label: String,
    val iconName: String?,
    val timerMinutes: Int? = null
)

sealed interface WidgetShortcutIntent {
    data class TransmitAc(val command: AcStateCommand) : WidgetShortcutIntent
    data class TransmitButton(val buttonId: String) : WidgetShortcutIntent
    data class OpenTimerConfig(val remoteId: String) : WidgetShortcutIntent
    data class Unavailable(@StringRes val reasonRes: Int) : WidgetShortcutIntent
}

internal fun widgetAcActionForId(profile: RemoteProfile?, buttonId: String): AcAction? =
    if (buttonId.startsWith(WidgetCommands.PREFIX)) {
        when {
            buttonId == WidgetCommands.POWER -> AcAction.POWER_ON
            buttonId == WidgetCommands.TIMER || WidgetCommands.isTimerPresetIdFormat(buttonId) -> AcAction.TIMER
            else -> AcAction.entries.firstOrNull { it.name == buttonId.removePrefix(WidgetCommands.PREFIX) }
        }
    } else profile?.buttons?.firstOrNull { it.id == buttonId }?.acAction

internal fun widgetAcAction(profile: RemoteProfile?, command: WidgetCommand): AcAction? =
    widgetAcActionForId(profile, command.id)

@Suppress("UNUSED_PARAMETER")
@androidx.annotation.VisibleForTesting
fun WidgetCommand.isPower(profile: RemoteProfile?, context: Context? = null): Boolean =
    if (id.startsWith(WidgetCommands.PREFIX)) {
        widgetAcAction(profile, this) in setOf(AcAction.POWER_ON, AcAction.POWER_OFF)
    } else profile?.buttons?.firstOrNull { it.id == id }?.isPowerKey() == true

/** Translate built-in labels only at presentation; persisted user names stay untouched. */
fun WidgetCommand.displayLabel(profile: RemoteProfile?, context: Context? = null): String = when {
    id == WidgetCommands.POWER -> widgetString(context, R.string.widget_power)
    timerMinutes != null -> widgetString(
        context,
        R.string.widget_timer_preset_label,
        localizedTimerDurationLabel(timerMinutes, context)
    )
    id.startsWith(WidgetCommands.PREFIX) -> widgetAcActionForId(profile, id)
        ?.let { localizedLabel(it, context) } ?: label
    else -> profile?.buttons?.firstOrNull { it.id == id }?.let {
        if (profile.isWidgetDynamicAc)
            org.qinyan.rimoat.i18n.localizedAcRawButtonLabel(it, context)
        else localizedButtonLabel(it, context)
    } ?: label
}

internal fun WidgetCommand.panelGridLabel(profile: RemoteProfile?, context: Context? = null): String =
    timerMinutes?.let { localizedTimerDurationLabel(it, context) } ?: displayLabel(profile, context)

internal fun WidgetCommand.pickerHint(profile: RemoteProfile?, context: Context? = null): String? {
    if (profile?.isWidgetDynamicAc != true) return null
    val action = widgetAcAction(profile, this) ?: return null
    if (action != AcAction.TIMER) return null
    val button = profile.buttons.firstOrNull { it.id == id }
    if (button?.isLearned == true) return null
    return if (timerMinutes != null) {
        null
    } else {
        widgetString(context, R.string.widget_timer_open_app_hint)
    }
}

internal val RemoteProfile.isWidgetDynamicAc: Boolean
    get() = category == DeviceCategory.AC && acProtocolId != null && !useStaticAcButtons

/** Adjacent temperature controls stay on the same row whenever two columns fit. */
internal fun widgetCommandRows(shortcuts: List<WidgetShortcut>, columns: Int,
                               commands: Map<String, List<WidgetCommand>>,
                               profiles: List<RemoteProfile>): List<List<WidgetShortcut>> {
    val rows = mutableListOf<List<WidgetShortcut>>()
    var row = mutableListOf<WidgetShortcut>()
    var index = 0
    fun action(key: WidgetShortcut): AcAction? {
        val profile = profiles.firstOrNull { it.id == key.remoteId }
        return WidgetCommands.resolveCommand(profile, commands[key.remoteId].orEmpty(), key)
            ?.let { widgetAcAction(profile, it) }
    }
    while (index < shortcuts.size) {
        val key = shortcuts[index]
        val next = shortcuts.getOrNull(index + 1)
        val pair = columns >= 2 && next?.remoteId == key.remoteId &&
            setOf(action(key), next?.let(::action)) == setOf(AcAction.TEMP_DOWN, AcAction.TEMP_UP)
        val count = if (pair) 2 else 1
        if (row.size + count > columns) { rows += row; row = mutableListOf() }
        repeat(count) { row += shortcuts[index++] }
    }
    if (row.isNotEmpty()) rows += row
    return rows
}

object WidgetCommands {
    const val POWER = "@ac:power"
    const val PREFIX = "@ac:"
    const val TIMER = "@ac:TIMER"
    const val TIMER_PRESET_PREFIX = "@ac:TIMER:"

    fun timerPresetId(minutes: Int): String {
        require(minutes in 1..1440) { "Timer preset minutes must be in 1..1440" }
        return "$TIMER_PRESET_PREFIX$minutes"
    }

    fun parseTimerPresetMinutes(buttonId: String): Int? {
        if (!buttonId.startsWith(TIMER_PRESET_PREFIX)) return null
        val raw = buttonId.removePrefix(TIMER_PRESET_PREFIX)
        val parsed = raw.toIntOrNull() ?: return null
        return parsed.takeIf { it in 1..1440 && raw == parsed.toString() }
    }

    fun isTimerPresetIdFormat(buttonId: String): Boolean =
        buttonId.startsWith(TIMER_PRESET_PREFIX)

    fun supportedTimerOptions(protocol: Int): List<Int> =
        (AcTimerOptions.forProtocol(protocol, powerOn = true) +
            AcTimerOptions.forProtocol(protocol, powerOn = false))
            .filter { it > 0 }
            .distinct()
            .sorted()

    fun timerPresetsForProtocol(protocol: Int): List<Int> {
        val preferredPool = AcTimerOptions.forProtocol(protocol, powerOn = true)
            .ifEmpty { AcTimerOptions.forProtocol(protocol, powerOn = false) }
        return listOf(30, 60, 120, 240, 480).filter { it in preferredPool }.take(4)
    }

    fun choices(profile: RemoteProfile, actions: Set<AcAction> = AcAction.entries.toSet()): List<WidgetCommand> {
        val dynamic = profile.isWidgetDynamicAc
        val protocol = profile.acProtocolId
        val timerSupported = dynamic && protocol != null &&
            AcAction.TIMER in actions && supportedTimerOptions(protocol).isNotEmpty()
        val commands = profile.buttons.filter { button ->
            when {
                button.hasSignal -> true
                !dynamic -> false
                button.acAction == AcAction.TIMER -> timerSupported
                else -> button.acAction?.let { action -> action in actions } == true
            }
        }.map { WidgetCommand(it.id, it.label, it.iconName) }
        if (!dynamic) return commands
        val preferred = buildList {
            if (AcAction.POWER_ON in actions && AcAction.POWER_OFF in actions) add(WidgetCommand(POWER, POWER, "power"))
            for ((action, icon) in listOf(AcAction.MODE to "mode", AcAction.TEMP_DOWN to "remove", AcAction.TEMP_UP to "add",
                AcAction.FAN to "fan", AcAction.SWING to "swing")) {
                if (action in actions) add(WidgetCommand(PREFIX + action.name, action.label, icon))
            }
            if (timerSupported && protocol != null) {
                add(WidgetCommand(TIMER, AcAction.TIMER.label, "timer"))
                for (minutes in timerPresetsForProtocol(protocol)) {
                    add(WidgetCommand(timerPresetId(minutes), AcAction.TIMER.label, "timer", timerMinutes = minutes))
                }
            }
        }
        return preferred + commands
    }

    fun resolveCommand(
        profile: RemoteProfile?,
        choices: List<WidgetCommand>,
        shortcut: WidgetShortcut
    ): WidgetCommand? {
        if (profile == null || !shortcut.isSyntacticallyValid()) return null
        val explicitPreset = shortcut.explicitTimerPresetMinutes()
        val direct = choices.firstOrNull { it.id == shortcut.buttonId }
        if (direct != null) {
            val action = widgetAcAction(profile, direct)
            if (shortcut.timerMinutes != null) {
                val protocol = profile.acProtocolId ?: return null
                val button = profile.buttons.firstOrNull { it.id == direct.id }
                val isDynamicTimer = profile.isWidgetDynamicAc && action == AcAction.TIMER && button?.isLearned != true
                if (!isDynamicTimer || explicitPreset == null) return null
                if (explicitPreset !in supportedTimerOptions(protocol)) return null
                return direct.copy(timerMinutes = explicitPreset)
            }
            return direct
        }
        if (explicitPreset != null && profile.isWidgetDynamicAc) {
            val protocol = profile.acProtocolId ?: return null
            val timerAvailable = choices.any { it.id == TIMER }
            if (timerAvailable && explicitPreset in supportedTimerOptions(protocol)) {
                return WidgetCommand(shortcut.buttonId, AcAction.TIMER.label, "timer", timerMinutes = explicitPreset)
            }
        }
        return null
    }

    fun resolveExecutionIntent(
        shortcut: WidgetShortcut,
        profile: RemoteProfile?,
        choices: List<WidgetCommand>,
        settings: AcSettings? = null
    ): WidgetShortcutIntent {
        if (profile == null) return WidgetShortcutIntent.Unavailable(R.string.widget_remote_removed)
        val command = resolveCommand(profile, choices, shortcut)
            ?: return WidgetShortcutIntent.Unavailable(R.string.widget_button_unavailable)
        val action = widgetAcAction(profile, command)
        if (shortcut.buttonId.startsWith(PREFIX)) {
            if (!profile.isWidgetDynamicAc) {
                return WidgetShortcutIntent.Unavailable(R.string.widget_button_unavailable)
            }
            if (shortcut.buttonId == POWER) {
                return WidgetShortcutIntent.TransmitAc(AcStateCommand.TogglePower)
            }
            if (action == null) {
                return WidgetShortcutIntent.Unavailable(R.string.widget_button_unavailable)
            }
            if (action == AcAction.TIMER) {
                val presetMinutes = command.timerMinutes
                    ?: return WidgetShortcutIntent.OpenTimerConfig(profile.id)
                val protocol = profile.acProtocolId
                    ?: return WidgetShortcutIntent.Unavailable(R.string.widget_button_unavailable)
                if (settings != null && !AcTimerOptions.supports(protocol, settings.apply(AcAction.TIMER, presetMinutes))) {
                    return WidgetShortcutIntent.Unavailable(R.string.msg_timer_unsupported)
                }
                return WidgetShortcutIntent.TransmitAc(
                    AcStateCommand.PerformAction(AcAction.TIMER, timerMinutes = presetMinutes)
                )
            }
            return WidgetShortcutIntent.TransmitAc(
                if (action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) {
                    AcStateCommand.StepTemperature(action)
                } else {
                    AcStateCommand.PerformAction(action)
                }
            )
        }
        val button = profile.buttons.firstOrNull { it.id == shortcut.buttonId }
            ?: return WidgetShortcutIntent.Unavailable(R.string.widget_button_unavailable)
        if (profile.isWidgetDynamicAc && !button.isLearned && button.acAction == AcAction.TIMER) {
            val presetMinutes = command.timerMinutes
                ?: return WidgetShortcutIntent.OpenTimerConfig(profile.id)
            val protocol = profile.acProtocolId
                ?: return WidgetShortcutIntent.Unavailable(R.string.widget_button_unavailable)
            if (settings != null && !AcTimerOptions.supports(protocol, settings.apply(AcAction.TIMER, presetMinutes))) {
                return WidgetShortcutIntent.Unavailable(R.string.msg_timer_unsupported)
            }
            return WidgetShortcutIntent.TransmitAc(
                AcStateCommand.PerformAction(AcAction.TIMER, timerMinutes = presetMinutes)
            )
        }
        return WidgetShortcutIntent.TransmitButton(shortcut.buttonId)
    }

    fun default(profile: RemoteProfile, choices: List<WidgetCommand> = choices(profile), context: Context? = null): WidgetShortcut? {
        val command = choices.firstOrNull { it.isPower(profile) }
            ?: choices.firstOrNull { it.timerMinutes == null }
            ?: choices.firstOrNull()
            ?: return null
        return WidgetShortcut(profile.id, command.id)
    }
}

fun DeviceCategory.widgetLabel(context: Context? = null): String = when (this) {
    DeviceCategory.AC -> widgetString(context, R.string.widget_category_ac)
    DeviceCategory.TV -> widgetString(context, R.string.widget_category_tv)
    DeviceCategory.FAN -> widgetString(context, R.string.widget_category_fan)
    DeviceCategory.AUDIO -> widgetString(context, R.string.widget_category_audio)
    DeviceCategory.PROJECTOR -> widgetString(context, R.string.widget_category_projector)
    DeviceCategory.CUSTOM -> widgetString(context, R.string.widget_category_remote)
}

fun widgetAcResolution(
    profile: RemoteProfile,
    record: RemoteCommandRecord?,
    simulated: Boolean,
    pendingSave: PendingAcSave? = null,
    instanceVersion: Long? = null
): ResolvedAcControlState = resolveAcControlState(
    profile = profile,
    simulated = simulated,
    record = record,
    pendingSave = pendingSave,
    instanceVersion = instanceVersion
)

fun widgetAcSettings(
    profile: RemoteProfile,
    record: RemoteCommandRecord?,
    simulated: Boolean,
    pendingSave: PendingAcSave? = null,
    instanceVersion: Long? = null
): AcSettings = widgetAcResolution(profile, record, simulated, pendingSave, instanceVersion).settings

fun widgetAcSettings(profile: RemoteProfile, snapshot: WidgetSnapshot): AcSettings =
    widgetAcSettings(
        profile = profile,
        record = snapshot.records[profile.id],
        simulated = snapshot.simulated,
        pendingSave = snapshot.pendingAcSaves[profile.id],
        instanceVersion = snapshot.profileVersions[profile.id]
    )

fun widgetAcPendingConfirmation(profile: RemoteProfile, snapshot: WidgetSnapshot): Boolean =
    widgetAcResolution(
        profile = profile,
        record = snapshot.records[profile.id],
        simulated = snapshot.simulated,
        pendingSave = snapshot.pendingAcSaves[profile.id],
        instanceVersion = snapshot.profileVersions[profile.id]
    ).pendingConfirmation

fun widgetCommandEnabled(
    shortcut: WidgetShortcut,
    profile: RemoteProfile?,
    record: RemoteCommandRecord?,
    simulated: Boolean,
    pendingSave: PendingAcSave? = null,
    instanceVersion: Long? = null
): Boolean {
    if (profile == null || !shortcut.isSyntacticallyValid()) return false
    if (!profile.isWidgetDynamicAc) {
        return shortcut.timerMinutes == null && !shortcut.buttonId.startsWith(WidgetCommands.PREFIX)
    }
    val button = profile.buttons.firstOrNull { it.id == shortcut.buttonId }
    val action = widgetAcActionForId(profile, shortcut.buttonId)
    if (action == AcAction.TIMER && button?.isLearned != true) {
        val protocol = profile.acProtocolId ?: return false
        val presetMinutes = shortcut.explicitTimerPresetMinutes()
        return if (presetMinutes != null) {
            val settings = widgetAcSettings(profile, record, simulated, pendingSave, instanceVersion)
            AcTimerOptions.supports(protocol, settings.apply(AcAction.TIMER, presetMinutes))
        } else {
            WidgetCommands.supportedTimerOptions(protocol).isNotEmpty()
        }
    }
    if (shortcut.timerMinutes != null) return false
    return action == null || widgetAcSettings(profile, record, simulated, pendingSave, instanceVersion).temperatureBoundaryReason(action) == null
}

fun widgetCommandEnabled(shortcut: WidgetShortcut, profile: RemoteProfile?, snapshot: WidgetSnapshot): Boolean =
    widgetCommandEnabled(
        shortcut = shortcut,
        profile = profile,
        record = snapshot.records[shortcut.remoteId],
        simulated = snapshot.simulated,
        pendingSave = snapshot.pendingAcSaves[shortcut.remoteId],
        instanceVersion = snapshot.profileVersions[shortcut.remoteId]
    )

fun lastCommand(profile: RemoteProfile, record: RemoteCommandRecord?, simulated: Boolean): WidgetCommand? {
    // Independent IR codes do not report volume, fan speed or appliance power. Show the actual command.
    val receipt = record?.takeIf { it.simulated == simulated }
    // New receipts use stable IDs; older local receipts resolve only an unambiguous label.
    // Deleted commands and records from the other transmitter mode must not imply a device state.
    val button = receipt?.let {
        if (it.buttonId != null) profile.buttons.firstOrNull { button -> button.id == it.buttonId }
        else profile.buttons.singleOrNull { button -> button.label == it.label }
    }?.takeIf { it.hasSignal }
    return button?.let { WidgetCommand(it.id, it.label, it.iconName) }
}

private fun widgetString(context: Context?, @StringRes id: Int, vararg args: Any): String =
    context?.getString(id, *args) ?: AppStrings.get(id, *args)

@androidx.annotation.VisibleForTesting
fun widgetShortcutDescription(
    context: Context,
    profile: RemoteProfile?,
    command: String,
    state: String?,
    failure: String?
): String {
    val room = profile?.room?.takeIf { it.isNotBlank() }
    val description = when {
        profile == null -> if (state == null) command
            else context.getString(R.string.widget_control_state_description, command, state)
        room != null && state != null -> context.getString(
            R.string.widget_shortcut_room_state_description, profile.name, room, command, state)
        room != null -> context.getString(R.string.widget_shortcut_room_description, profile.name, room, command)
        state != null -> context.getString(R.string.widget_shortcut_state_description, profile.name, command, state)
        else -> context.getString(R.string.widget_shortcut_description, profile.name, command)
    }
    return if (failure == null) description
        else context.getString(R.string.widget_shortcut_failure_description, description, failure)
}
