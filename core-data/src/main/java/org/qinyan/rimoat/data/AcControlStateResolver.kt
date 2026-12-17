package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException

@Serializable
data class RemoteAcBaseStamp(
    val id: String = "",
    val category: DeviceCategory = DeviceCategory.AC,
    val acProtocolId: Int? = null,
    val useStaticAcButtons: Boolean = false,
    val sourceRemoteId: String? = null,
    val acSettings: AcSettings = AcSettings(),
    val lastSentAt: Long = 0L
) {
    fun matchesIdentity(profile: RemoteProfile): Boolean =
        id == profile.id &&
            category == profile.category &&
            acProtocolId == profile.acProtocolId &&
            useStaticAcButtons == profile.useStaticAcButtons &&
            sourceRemoteId == profile.sourceRemoteId

    fun matches(profile: RemoteProfile): Boolean =
        matchesIdentity(profile) &&
            acSettings == profile.acSettings &&
            lastSentAt == profile.lastSentAt

    companion object {
        fun from(profile: RemoteProfile): RemoteAcBaseStamp = RemoteAcBaseStamp(
            id = profile.id,
            category = profile.category,
            acProtocolId = profile.acProtocolId,
            useStaticAcButtons = profile.useStaticAcButtons,
            sourceRemoteId = profile.sourceRemoteId,
            acSettings = profile.acSettings,
            lastSentAt = profile.lastSentAt
        )
    }
}

@Serializable
data class RemoteCommandRecord(
    val label: String = "",
    val sentAt: Long = 0,
    val simulated: Boolean = false,
    val demoSettings: AcSettings? = null,
    val demoBase: AcSettings? = null,
    val demoBaseStamp: RemoteAcBaseStamp? = null,
    val toggles: Map<String, Int> = emptyMap(),
    val buttonId: String? = null
)

data class ResolvedAcControlState(
    val settings: AcSettings,
    val realSettings: AcSettings
)

/** Shared effective AC state resolution for the command executor, foreground panel, and widgets. */
fun resolveAcControlState(
    profile: RemoteProfile?,
    simulated: Boolean,
    record: RemoteCommandRecord? = null
): ResolvedAcControlState {
    if (profile == null) {
        return ResolvedAcControlState(
            settings = AcSettings(),
            realSettings = AcSettings()
        )
    }
    val realSettings = profile.acSettings
    val demoValid = simulated &&
        record?.demoSettings != null &&
        record.demoBase == realSettings &&
        (record.demoBaseStamp == null || record.demoBaseStamp.matchesIdentity(profile))
    val effectiveSettings = if (demoValid) record!!.demoSettings!! else realSettings
    return ResolvedAcControlState(
        settings = effectiveSettings,
        realSettings = realSettings
    )
}

sealed interface AcStateCommand {
    data object TogglePower : AcStateCommand
    data object Resend : AcStateCommand
    data class StepTemperature(val action: AcAction) : AcStateCommand {
        init {
            require(action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN)
        }
    }
    data class PerformAction(val action: AcAction, val timerMinutes: Int = 0) : AcStateCommand
    data class SelectChoice(val choice: AcStateChoice) : AcStateCommand
    data class ApplyPreset(val settings: AcSettings) : AcStateCommand
}

/** Shared state transition rules for foreground controls, widgets, and tests. */
suspend fun advanceAcState(
    base: AcSettings,
    protocol: Int,
    command: AcStateCommand,
    encoder: AcSignalEncoder
): Pair<AcSettings, AcAction>? = when (command) {
    AcStateCommand.TogglePower -> {
        val action = if (base.powerOn) AcAction.POWER_OFF else AcAction.POWER_ON
        base.apply(action) to action
    }
    AcStateCommand.Resend -> {
        base to if (base.powerOn) AcAction.POWER_ON else AcAction.POWER_OFF
    }
    is AcStateCommand.StepTemperature -> {
        if (base.powerOffRestrictionReason(command.action) != null) {
            throw UiTextException(UiText.Resource(R.string.msg_ac_power_off_temperature))
        }
        if (base.temperatureBoundaryReason(command.action) != null) null
        else base.apply(command.action) to command.action
    }
    is AcStateCommand.PerformAction -> {
        when (val action = command.action) {
            AcAction.TEMP_UP, AcAction.TEMP_DOWN -> {
                if (base.powerOffRestrictionReason(action) != null) {
                    throw UiTextException(UiText.Resource(R.string.msg_ac_power_off_temperature))
                }
                if (base.temperatureBoundaryReason(action) != null) null
                else base.apply(action) to action
            }
            AcAction.MODE -> {
                val modes = encoder.supportedModes(protocol)
                if (modes.isEmpty()) throw UiTextException(UiText.Resource(R.string.msg_no_modes))
                val nextMode = modes[(modes.indexOf(base.mode) + 1) % modes.size]
                base.copy(mode = nextMode, powerOn = true, timerMinutes = 0) to AcAction.MODE
            }
            else -> {
                val next = base.apply(action, command.timerMinutes)
                if (action == AcAction.TIMER && !AcTimerOptions.supports(protocol, next)) {
                    throw UiTextException(UiText.Resource(R.string.msg_timer_unsupported))
                }
                if ((action == AcAction.QUICK_COOL || action == AcAction.QUICK_HEAT) &&
                    next.mode !in encoder.supportedModes(protocol)
                ) {
                    throw UiTextException(UiText.Resource(R.string.msg_mode_unsupported))
                }
                next to action
            }
        }
    }
    is AcStateCommand.SelectChoice -> {
        val target = command.choice.applyTo(base)
        if (command.choice.action == AcAction.MODE && target.mode !in encoder.supportedModes(protocol)) {
            throw UiTextException(UiText.Resource(R.string.msg_mode_unsupported))
        }
        target to command.choice.action
    }
    is AcStateCommand.ApplyPreset -> {
        if (command.settings.powerOn && command.settings.mode !in encoder.supportedModes(protocol)) {
            throw UiTextException(UiText.Resource(R.string.msg_mode_unsupported))
        }
        val action = if (command.settings.powerOn) AcAction.POWER_ON else AcAction.POWER_OFF
        command.settings.copy(counter = base.counter) to action
    }
}
