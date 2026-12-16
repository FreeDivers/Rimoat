package org.qinyan.rimoat.data

import kotlinx.serialization.Serializable
import org.qinyan.rimoat.i18n.AppError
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
enum class AcSettingProvenance {
    INITIAL_DEFAULT,
    REAL_SENT,
    LOCALLY_CALIBRATED,
    SENT_PENDING_SAVE,
    PENDING_CONFIRMATION,
    SIMULATED
}

data class AcRealSendRecord(
    val settings: AcSettings,
    val sentAtEpochMs: Long
)

@Serializable
data class RemoteCommandRecord(
    val label: String = "",
    val sentAt: Long = 0,
    val simulated: Boolean = false,
    val demoSettings: AcSettings? = null,
    val demoBase: AcSettings? = null,
    val demoBaseStamp: RemoteAcBaseStamp? = null,
    val pendingAcSettings: AcSettings? = null,
    val pendingAcBaseStamp: RemoteAcBaseStamp? = null,
    val acStateUncertain: Boolean = false,
    val uncertainAcBaseStamp: RemoteAcBaseStamp? = null,
    val toggles: Map<String, Int> = emptyMap(),
    val buttonId: String? = null,
    val lastRealAcSettings: AcSettings? = null,
    val lastRealAcSentAt: Long = 0L,
    val lastRealAcIdentity: RemoteAcBaseStamp? = null,
    val demoSentAt: Long = 0L
)

data class PendingAcSave(
    val remoteId: String,
    val settings: AcSettings,
    val baseStamp: RemoteAcBaseStamp,
    val instanceVersion: Long? = null,
    val sequence: Long,
    val error: AppError
)

data class ResolvedAcControlState(
    val settings: AcSettings,
    val realSettings: AcSettings,
    val pendingSave: Boolean,
    val pendingConfirmation: Boolean,
    val provenance: AcSettingProvenance = AcSettingProvenance.INITIAL_DEFAULT,
    val realProvenance: AcSettingProvenance = AcSettingProvenance.INITIAL_DEFAULT,
    val provenanceTimestampEpochMs: Long = 0L,
    val realProvenanceTimestampEpochMs: Long = 0L,
    val lastRealSend: AcRealSendRecord? = null,
    val hasSimulatedChanges: Boolean = false,
    val simulatedSentAtEpochMs: Long = 0L
)

private fun resolvePersistedRealSend(
    profile: RemoteProfile,
    validJournalRealSend: AcRealSendRecord?
): AcRealSendRecord? {
    val persisted = profile.acSettings
    return when (persisted.settingOrigin) {
        AcSettingOrigin.REAL_SEND -> {
            val sentAt = persisted.lastRealSentAtEpochMs.takeIf { it > 0L }
                ?: profile.lastSentAt.takeIf { it > 0L }
                ?: 0L
            if (sentAt > 0L) AcRealSendRecord(persisted, sentAt) else validJournalRealSend
        }
        AcSettingOrigin.LOCAL_CALIBRATION -> validJournalRealSend
        AcSettingOrigin.DEFAULT -> {
            if (profile.lastSentAt > 0L) AcRealSendRecord(persisted, profile.lastSentAt)
            else null
        }
    }
}

/** Shared effective AC state resolution for the command executor, foreground panel, and widgets. */
fun resolveAcControlState(
    profile: RemoteProfile?,
    simulated: Boolean,
    record: RemoteCommandRecord? = null,
    pendingSave: PendingAcSave? = null,
    instanceVersion: Long? = null
): ResolvedAcControlState {
    if (profile == null) {
        return ResolvedAcControlState(
            settings = AcSettings(),
            realSettings = AcSettings(),
            pendingSave = false,
            pendingConfirmation = false,
            provenance = if (simulated) AcSettingProvenance.SIMULATED else AcSettingProvenance.INITIAL_DEFAULT,
            realProvenance = AcSettingProvenance.INITIAL_DEFAULT
        )
    }
    val validInMemoryPending = pendingSave?.takeIf { pending ->
        pending.remoteId == profile.id &&
            pending.baseStamp.matches(profile) &&
            (pending.instanceVersion == null || instanceVersion == null || pending.instanceVersion == instanceVersion)
    }
    val validJournalPending = if (validInMemoryPending == null) {
        record?.pendingAcSettings?.takeIf {
            record.pendingAcBaseStamp?.matches(profile) == true
        }
    } else null
    val realSettings = validInMemoryPending?.settings ?: validJournalPending ?: profile.acSettings
    val hasPendingSave = validInMemoryPending != null || validJournalPending != null
    val isStatefulAc = !profile.useStaticAcButtons && profile.acProtocolId != null
    val uncertain = !simulated &&
        !hasPendingSave &&
        isStatefulAc &&
        record?.acStateUncertain == true &&
        (record.uncertainAcBaseStamp == null || record.uncertainAcBaseStamp.matches(profile))

    // Read reliable stateful AC send snapshots only; never substitute unrelated static button sentAt.
    val validJournalRealSend = if (isStatefulAc &&
        record?.lastRealAcSettings != null &&
        record.lastRealAcSentAt > 0L &&
        (record.lastRealAcIdentity == null || record.lastRealAcIdentity.matchesIdentity(profile))
    ) {
        AcRealSendRecord(
            settings = record.lastRealAcSettings,
            sentAtEpochMs = record.lastRealAcSentAt
        )
    } else null

    val realProvenance: AcSettingProvenance
    val realTimestamp: Long
    val lastRealSend: AcRealSendRecord?

    when {
        !isStatefulAc -> {
            realProvenance = AcSettingProvenance.INITIAL_DEFAULT
            realTimestamp = 0L
            lastRealSend = null
        }
        hasPendingSave -> {
            realProvenance = AcSettingProvenance.SENT_PENDING_SAVE
            realTimestamp = realSettings.lastRealSentAtEpochMs.takeIf { it > 0L }
                ?: validJournalRealSend?.sentAtEpochMs
                ?: 0L
            lastRealSend = if (realTimestamp > 0L) {
                AcRealSendRecord(settings = realSettings, sentAtEpochMs = realTimestamp)
            } else {
                validJournalRealSend
            }
        }
        uncertain -> {
            realProvenance = AcSettingProvenance.PENDING_CONFIRMATION
            val priorReal = resolvePersistedRealSend(profile, validJournalRealSend)
            realTimestamp = priorReal?.sentAtEpochMs
                ?: profile.acSettings.calibratedAtEpochMs.takeIf {
                    profile.acSettings.settingOrigin == AcSettingOrigin.LOCAL_CALIBRATION && it > 0L
                }
                ?: 0L
            lastRealSend = priorReal
        }
        realSettings.settingOrigin == AcSettingOrigin.LOCAL_CALIBRATION -> {
            realProvenance = AcSettingProvenance.LOCALLY_CALIBRATED
            realTimestamp = realSettings.calibratedAtEpochMs.takeIf { it > 0L } ?: 0L
            lastRealSend = validJournalRealSend
        }
        realSettings.settingOrigin == AcSettingOrigin.REAL_SEND -> {
            realProvenance = AcSettingProvenance.REAL_SENT
            val sentAt = realSettings.lastRealSentAtEpochMs.takeIf { it > 0L }
                ?: profile.lastSentAt.takeIf { it > 0L }
                ?: 0L
            realTimestamp = sentAt
            lastRealSend = if (sentAt > 0L) AcRealSendRecord(settings = realSettings, sentAtEpochMs = sentAt) else null
        }
        profile.lastSentAt > 0L -> {
            // Backward compatibility with profiles persisted before AcSettingOrigin existed.
            realProvenance = AcSettingProvenance.REAL_SENT
            realTimestamp = profile.lastSentAt
            lastRealSend = AcRealSendRecord(settings = realSettings, sentAtEpochMs = profile.lastSentAt)
        }
        else -> {
            realProvenance = AcSettingProvenance.INITIAL_DEFAULT
            realTimestamp = 0L
            lastRealSend = null
        }
    }

    val demoValid = simulated &&
        record?.demoSettings != null &&
        record.demoBase == realSettings &&
        (record.demoBaseStamp == null || record.demoBaseStamp.matchesIdentity(profile))
    val effectiveSettings = if (demoValid) record!!.demoSettings!! else realSettings
    val demoSentAt = if (demoValid) record!!.demoSentAt.takeIf { it > 0L } ?: 0L else 0L

    val topProvenance = if (simulated) AcSettingProvenance.SIMULATED else realProvenance
    val topTimestamp = if (simulated) demoSentAt else realTimestamp

    return ResolvedAcControlState(
        settings = effectiveSettings,
        realSettings = realSettings,
        pendingSave = hasPendingSave,
        pendingConfirmation = uncertain,
        provenance = topProvenance,
        realProvenance = realProvenance,
        provenanceTimestampEpochMs = topTimestamp,
        realProvenanceTimestampEpochMs = realTimestamp,
        lastRealSend = lastRealSend,
        hasSimulatedChanges = demoValid,
        simulatedSentAtEpochMs = demoSentAt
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
    data class ApplyTarget(val settings: AcSettings) : AcStateCommand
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
    is AcStateCommand.ApplyTarget -> {
        if (command.settings.powerOn && command.settings.mode !in encoder.supportedModes(protocol)) {
            throw UiTextException(UiText.Resource(R.string.msg_mode_unsupported))
        }
        val available = encoder.availableActions(protocol)
        val action = if (command.settings.powerOn) {
            when {
                AcAction.POWER_ON in available -> AcAction.POWER_ON
                AcAction.MODE in available -> AcAction.MODE
                AcAction.TEMP_UP in available -> AcAction.TEMP_UP
                else -> AcAction.POWER_ON
            }
        } else {
            AcAction.POWER_OFF
        }
        command.settings.copy(counter = base.counter) to action
    }
}
