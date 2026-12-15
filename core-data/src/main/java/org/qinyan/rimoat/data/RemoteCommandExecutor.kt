package org.qinyan.rimoat.data

import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.labelRes
import org.qinyan.rimoat.i18n.toAppError
import org.qinyan.rimoat.i18n.wrapped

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
    val pendingAcSettings: AcSettings? = null,
    val pendingAcBaseStamp: RemoteAcBaseStamp? = null,
    val acStateUncertain: Boolean = false,
    val uncertainAcBaseStamp: RemoteAcBaseStamp? = null,
    val toggles: Map<String, Int> = emptyMap(),
    val buttonId: String? = null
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
    val pendingConfirmation: Boolean
)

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
            pendingConfirmation = false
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
    val uncertain = !simulated &&
        !hasPendingSave &&
        !profile.useStaticAcButtons &&
        profile.acProtocolId != null &&
        record?.acStateUncertain == true &&
        (record.uncertainAcBaseStamp == null || record.uncertainAcBaseStamp.matches(profile))
    val effectiveSettings = if (simulated) {
        val demoValid = record?.demoSettings != null &&
            record.demoBase == realSettings &&
            (record.demoBaseStamp == null || record.demoBaseStamp.matchesIdentity(profile))
        if (demoValid) record?.demoSettings ?: realSettings else realSettings
    } else {
        realSettings
    }
    return ResolvedAcControlState(
        settings = effectiveSettings,
        realSettings = realSettings,
        pendingSave = hasPendingSave,
        pendingConfirmation = uncertain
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
        if (base.temperatureBoundaryReason(command.action) != null) null
        else base.apply(command.action) to command.action
    }
    is AcStateCommand.PerformAction -> {
        when (val action = command.action) {
            AcAction.TEMP_UP, AcAction.TEMP_DOWN -> {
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

/** Local operation receipts, separate from authoritative remote profiles. No scheduled sends. */
class RemoteCommandJournal(private val file: File? = null) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _records = MutableStateFlow<Map<String, RemoteCommandRecord>>(emptyMap())
    val records = _records.asStateFlow()
    @Volatile private var loaded = file == null
    private val mutex = Mutex()

    suspend fun load() {
        if (loaded) return
        val targetFile = file ?: return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                loadLocked(targetFile)
            }
        }
    }

    private fun loadLocked(targetFile: File) {
        if (!loaded) {
            _records.value = if (targetFile.exists()) {
                val content = targetFile.readText()
                try {
                    json.decodeFromString<Map<String, RemoteCommandRecord>>(content)
                } catch (e: IllegalArgumentException) {
                    // Invalid map entries can throw IllegalArgumentException instead of SerializationException.
                    val backup = File(
                        targetFile.parentFile,
                        "remote-commands-corrupt-${System.currentTimeMillis()}-${UUID.randomUUID()}.json"
                    )
                    AtomicLocalFile.write(backup, content)
                    val recovered = emptyMap<String, RemoteCommandRecord>()
                    AtomicLocalFile.write(targetFile, json.encodeToString(recovered))
                    recovered
                }
            } else emptyMap()
            loaded = true
        }
    }

    suspend fun record(id: String, value: RemoteCommandRecord) {
        val targetFile = file
        if (targetFile == null) {
            mutex.withLock {
                _records.value = _records.value + (id to value)
            }
            return
        }
        withContext(Dispatchers.IO) {
            mutex.withLock {
                loadLocked(targetFile)
                val next = _records.value + (id to value)
                AtomicLocalFile.write(targetFile, json.encodeToString(next))
                _records.value = next
            }
        }
    }

    suspend fun remove(id: String) {
        val targetFile = file
        if (targetFile == null) {
            mutex.withLock {
                _records.value = _records.value - id
            }
            return
        }
        withContext(Dispatchers.IO) {
            mutex.withLock {
                loadLocked(targetFile)
                val next = _records.value - id
                AtomicLocalFile.write(targetFile, json.encodeToString(next))
                _records.value = next
            }
        }
    }
}

data class RemoteCommandResult(
    val simulated: Boolean,
    val label: String,
    val settings: AcSettings? = null,
    val warning: UiText? = null,
    val persistenceError: AppError? = null,
    val saveSequence: Long? = null
)

/** Shared by foreground controls and widgets. The lock covers read, encode, send AND commit. */
class RemoteCommandExecutor(
    private val readProfile: suspend (String) -> RemoteProfile?,
    private val commitSettings: suspend (String, AcSettings) -> Unit,
    private val encoder: AcSignalEncoder?,
    private val route: suspend () -> TransmitterType,
    private val transmit: suspend (List<IrSignal>, String?, TransmitterType, suspend () -> Unit) -> TransmissionReceipt,
    val journal: RemoteCommandJournal = RemoteCommandJournal(),
    private val readInstanceVersion: suspend (String) -> Long? = { null },
    private val commitCheckedSettings: (suspend (String, AcSettings, Long?, AcSettings?) -> Unit)? = null
) {
    private val mutex = Mutex()
    private val nextSaveSequence = AtomicLong(0L)
    private val _pendingAcSaves = MutableStateFlow<Map<String, PendingAcSave>>(emptyMap())
    val pendingAcSaves: StateFlow<Map<String, PendingAcSave>> = _pendingAcSaves.asStateFlow()

    fun dropInMemoryPendingSaves(ids: Set<String>) {
        if (ids.isEmpty()) return
        _pendingAcSaves.update { current -> current - ids }
    }

    suspend fun invalidateRemotes(ids: Set<String>) {
        if (ids.isEmpty()) return
        dropInMemoryPendingSaves(ids)
        locked(rejectIfBusy = false) {
            dropInMemoryPendingSaves(ids)
            runCatching {
                journal.load()
                for (id in ids) {
                    val existing = journal.records.value[id] ?: continue
                    val cleaned = existing.copy(
                        demoSettings = null,
                        demoBase = null,
                        demoBaseStamp = null,
                        pendingAcSettings = null,
                        pendingAcBaseStamp = null,
                        acStateUncertain = false,
                        uncertainAcBaseStamp = null
                    )
                    if (cleaned != existing) {
                        if (cleaned.buttonId == null && cleaned.toggles.isEmpty()) {
                            journal.remove(id)
                        } else {
                            journal.record(id, cleaned)
                        }
                    }
                }
            }
        }
    }

    /** Persist the latest already-transmitted AC settings without emitting any IR signal. */
    suspend fun retryPendingAcSave(remoteId: String, expectedSequence: Long? = null): Boolean =
        locked(rejectIfBusy = false) {
            journal.load()
            val latest = readProfile(remoteId)
            val latestVersion = readInstanceVersion(remoteId)
            val inMemoryPending = _pendingAcSaves.value[remoteId]
            val record = journal.records.value[remoteId]

            if (latest == null) {
                dropInMemoryPendingSaves(setOf(remoteId))
                clearJournalPendingLocked(remoteId, record)
                return@locked false
            }

            val targetSettings: AcSettings
            val targetVersion: Long?
            val targetBaseSettings: AcSettings

            if (inMemoryPending != null) {
                if (expectedSequence != null && inMemoryPending.sequence != expectedSequence) {
                    return@locked false
                }
                val versionMatches = inMemoryPending.instanceVersion == null ||
                    latestVersion == null ||
                    inMemoryPending.instanceVersion == latestVersion
                if (!inMemoryPending.baseStamp.matches(latest) || !versionMatches) {
                    dropInMemoryPendingSaves(setOf(remoteId))
                    clearJournalPendingLocked(remoteId, record)
                    return@locked false
                }
                targetSettings = inMemoryPending.settings
                targetVersion = inMemoryPending.instanceVersion ?: latestVersion
                targetBaseSettings = inMemoryPending.baseStamp.acSettings
            } else if (expectedSequence == null && record?.pendingAcSettings != null) {
                if (record.pendingAcBaseStamp?.matches(latest) != true) {
                    clearJournalPendingLocked(remoteId, record)
                    return@locked false
                }
                targetSettings = record.pendingAcSettings
                targetVersion = latestVersion
                targetBaseSettings = latest.acSettings
            } else {
                return@locked false
            }

            withContext(NonCancellable) {
                try {
                    commitAuthoritativeSettings(remoteId, targetSettings, targetVersion, targetBaseSettings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val refreshed = readProfile(remoteId)
                    val refreshedVersion = readInstanceVersion(remoteId)
                    val identityStillMatches = refreshed != null &&
                        refreshed.acSettings == targetBaseSettings &&
                        (targetVersion == null || refreshedVersion == null || refreshedVersion == targetVersion)
                    if (!identityStillMatches) {
                        dropInMemoryPendingSaves(setOf(remoteId))
                        clearJournalPendingLocked(remoteId, journal.records.value[remoteId])
                        return@withContext false
                    }
                    throw e
                }
                dropInMemoryPendingSaves(setOf(remoteId))
                clearJournalPendingLocked(remoteId, journal.records.value[remoteId])
                true
            }
        }

    suspend fun executeButton(
        remoteId: String,
        buttonId: String,
        owner: String? = null,
        rejectIfBusy: Boolean = false,
        beforeTransmission: suspend () -> Unit = {}
    ): RemoteCommandResult? = locked(rejectIfBusy) {
        journal.load()
        val profile = readProfile(remoteId) ?: failWith(R.string.msg_remote_removed)
        val button = profile.buttons.firstOrNull { it.id == buttonId } ?: failWith(R.string.msg_button_removed)
        val action = button.acAction
        if (action != null && !button.isLearned && !profile.useStaticAcButtons) {
            val activeEncoder = requireEncoder()
            val command = if (action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) {
                AcStateCommand.StepTemperature(action)
            } else {
                AcStateCommand.PerformAction(action)
            }
            changeAcLocked(profile, button.label, owner, {
                requireState(
                    readProfile(remoteId)?.buttons?.firstOrNull { it.id == buttonId } == button,
                    R.string.msg_button_changed
                )
                beforeTransmission()
            }) { state, protocol ->
                advanceAcState(state, protocol, command, activeEncoder)
            }
        } else {
            requireState(button.hasSignal, R.string.msg_button_no_signal)
            val selectedRoute = route()
            val old = journal.records.value[remoteId] ?: RemoteCommandRecord()
            val key = "${selectedRoute == TransmitterType.MOCK}:${button.id}"
            val index = old.toggles[key] ?: 0
            val receipt = transmit(listOf(button.toIrSignal(index)), owner, selectedRoute) {
                val latest = readProfile(remoteId)
                requireState(
                    latest != null &&
                        latest.buttons.firstOrNull { it.id == buttonId } == button &&
                        latest.useStaticAcButtons == profile.useStaticAcButtons &&
                        route() == selectedRoute,
                    R.string.msg_remote_changed
                )
                beforeTransmission()
            }
            var warning: UiText? = null
            withContext(NonCancellable) {
                try {
                    journal.record(
                        remoteId,
                        old.copy(
                            label = button.label,
                            sentAt = System.currentTimeMillis(),
                            simulated = receipt.simulated,
                            buttonId = button.id,
                            toggles = old.toggles + (key to ((index + 1) and 1))
                        )
                    )
                } catch (e: Exception) {
                    warning = UiText.Resource(R.string.msg_sent_record_failed)
                }
            }
            RemoteCommandResult(receipt.simulated, button.label, warning = warning)
        }
    }

    suspend fun executeAcCommand(
        remoteId: String,
        command: AcStateCommand,
        label: String = "状态",
        owner: String? = null,
        rejectIfBusy: Boolean = false,
        beforeTransmission: suspend () -> Unit = {}
    ): RemoteCommandResult? = changeAc(
        remoteId = remoteId,
        label = label,
        owner = owner,
        rejectIfBusy = rejectIfBusy,
        beforeTransmission = beforeTransmission
    ) { state, protocol ->
        advanceAcState(state, protocol, command, requireEncoder())
    }

    suspend fun changeAc(
        remoteId: String,
        label: String = "状态",
        owner: String? = null,
        rejectIfBusy: Boolean = false,
        beforeTransmission: suspend () -> Unit = {},
        transform: suspend (AcSettings, Int) -> Pair<AcSettings, AcAction>?
    ): RemoteCommandResult? = locked(rejectIfBusy) {
        journal.load()
        val profile = readProfile(remoteId) ?: failWith(R.string.msg_remote_removed)
        changeAcLocked(profile, label, owner, beforeTransmission, transform)
    }

    private suspend fun changeAcLocked(
        profile: RemoteProfile,
        label: String,
        owner: String?,
        beforeTransmission: suspend () -> Unit,
        transform: suspend (AcSettings, Int) -> Pair<AcSettings, AcAction>?
    ): RemoteCommandResult? {
        requireState(!profile.useStaticAcButtons, R.string.msg_use_learned_buttons)
        val protocol = profile.acProtocolId ?: failWith(R.string.msg_remote_no_state_control)
        val activeEncoder = requireEncoder()
        val selectedRoute = route()
        val isMockRoute = selectedRoute == TransmitterType.MOCK
        val initialVersion = readInstanceVersion(profile.id)
        val persistedBaseStamp = RemoteAcBaseStamp.from(profile)
        val oldRecord = journal.records.value[profile.id]
        val existingPending = _pendingAcSaves.value[profile.id]
        if (existingPending != null) {
            val stillValid = existingPending.baseStamp.matches(profile) &&
                (existingPending.instanceVersion == null || initialVersion == null || existingPending.instanceVersion == initialVersion)
            if (!stillValid) {
                dropInMemoryPendingSaves(setOf(profile.id))
            }
        }
        val resolved = resolveAcControlState(
            profile = profile,
            simulated = isMockRoute,
            record = oldRecord,
            pendingSave = _pendingAcSaves.value[profile.id],
            instanceVersion = initialVersion
        )
        val (transformed, action) = transform(resolved.settings, protocol) ?: return null
        val next = if (action == AcAction.TIMER) transformed else transformed.copy(timerMinutes = 0)
        requireState(
            action != AcAction.TIMER || AcTimerOptions.supports(protocol, next),
            R.string.msg_timer_unsupported
        )
        if (next.powerOn) {
            requireState(next.mode in activeEncoder.supportedModes(protocol), R.string.msg_mode_unsupported)
        }
        if (!activeEncoder.supportsAction(protocol, next, action)) {
            throw UiTextException(
                if (action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) {
                    UiText.resource(R.string.msg_mode_no_temperature, UiText.Resource(next.mode.labelRes))
                } else {
                    UiText.Resource(R.string.msg_action_unsupported)
                }
            )
        }
        val signals = activeEncoder.encode(protocol, next, action)
        requireState(signals.isNotEmpty(), R.string.msg_ac_no_signals)

        var preSendJournalMarked = false
        val receipt = try {
            transmit(signals, owner, selectedRoute) {
                val latest = readProfile(profile.id)
                val latestVersion = readInstanceVersion(profile.id)
                requireState(
                    latest != null &&
                        persistedBaseStamp.matches(latest) &&
                        latestVersion == initialVersion &&
                        route() == selectedRoute,
                    R.string.msg_remote_changed
                )
                beforeTransmission()
                if (!isMockRoute) {
                    try {
                        val marker = (oldRecord ?: RemoteCommandRecord()).copy(
                            acStateUncertain = true,
                            uncertainAcBaseStamp = persistedBaseStamp,
                            pendingAcSettings = null,
                            pendingAcBaseStamp = null
                        )
                        journal.record(profile.id, marker)
                        preSendJournalMarked = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // A failing receipt journal must not block hardware transmission.
                    }
                }
            }
        } catch (t: Throwable) {
            if (preSendJournalMarked) {
                withContext(NonCancellable) {
                    runCatching {
                        if (oldRecord == null) journal.remove(profile.id)
                        else journal.record(profile.id, oldRecord)
                    }
                }
            }
            throw t
        }

        val committed = next.copy(counter = (next.counter + signals.size) and 1)
        var warning: UiText? = null
        var persistenceError: AppError? = null
        var saveSequence: Long? = null
        val recordLabel = if (label == "状态") action.label else label

        withContext(NonCancellable) {
            if (receipt.simulated) {
                val baseRecord = oldRecord ?: RemoteCommandRecord()
                try {
                    journal.record(
                        profile.id,
                        baseRecord.copy(
                            label = recordLabel,
                            sentAt = System.currentTimeMillis(),
                            simulated = true,
                            buttonId = null,
                            demoSettings = committed,
                            demoBase = resolved.realSettings,
                            demoBaseStamp = persistedBaseStamp
                        )
                    )
                } catch (_: Exception) {
                    warning = UiText.Resource(R.string.msg_sent_record_failed)
                }
            } else {
                try {
                    commitAuthoritativeSettings(profile.id, committed, initialVersion, persistedBaseStamp.acSettings)
                    dropInMemoryPendingSaves(setOf(profile.id))
                } catch (e: Exception) {
                    val seq = nextSaveSequence.incrementAndGet()
                    saveSequence = seq
                    val appError = e.toAppError(R.string.msg_storage_unavailable, ErrorAction.Retry)
                        .wrapped(R.string.msg_sent_settings_save_failed, ErrorAction.Retry)
                    persistenceError = appError
                    warning = UiText.Resource(R.string.msg_sent_settings_failed)
                    _pendingAcSaves.update { current ->
                        current + (
                            profile.id to PendingAcSave(
                                remoteId = profile.id,
                                settings = committed,
                                baseStamp = persistedBaseStamp,
                                instanceVersion = initialVersion,
                                sequence = seq,
                                error = appError
                            )
                        )
                    }
                }
                val baseRecord = oldRecord ?: RemoteCommandRecord()
                val updatedRecord = if (persistenceError == null) {
                    baseRecord.copy(
                        label = recordLabel,
                        sentAt = System.currentTimeMillis(),
                        simulated = false,
                        buttonId = null,
                        demoSettings = null,
                        demoBase = null,
                        demoBaseStamp = null,
                        pendingAcSettings = null,
                        pendingAcBaseStamp = null,
                        acStateUncertain = false,
                        uncertainAcBaseStamp = null
                    )
                } else {
                    baseRecord.copy(
                        label = recordLabel,
                        sentAt = System.currentTimeMillis(),
                        simulated = false,
                        buttonId = null,
                        demoSettings = null,
                        demoBase = null,
                        demoBaseStamp = null,
                        pendingAcSettings = committed,
                        pendingAcBaseStamp = persistedBaseStamp,
                        acStateUncertain = false,
                        uncertainAcBaseStamp = null
                    )
                }
                try {
                    journal.record(profile.id, updatedRecord)
                } catch (_: Exception) {
                    warning = warning ?: UiText.Resource(R.string.msg_sent_record_failed)
                }
            }
        }
        return RemoteCommandResult(
            simulated = receipt.simulated,
            label = action.label,
            settings = committed,
            warning = warning,
            persistenceError = persistenceError,
            saveSequence = saveSequence
        )
    }

    private suspend fun commitAuthoritativeSettings(
        remoteId: String,
        settings: AcSettings,
        expectedInstanceVersion: Long?,
        expectedBaseSettings: AcSettings
    ) {
        val checkedCommit = commitCheckedSettings
        if (checkedCommit != null) {
            checkedCommit(remoteId, settings, expectedInstanceVersion, expectedBaseSettings)
            return
        }
        val latest = readProfile(remoteId) ?: failWith(R.string.msg_remote_removed)
        val latestVersion = readInstanceVersion(remoteId)
        val versionMatches = expectedInstanceVersion == null || latestVersion == null || latestVersion == expectedInstanceVersion
        requireState(versionMatches && latest.acSettings == expectedBaseSettings, R.string.msg_remote_changed)
        commitSettings(remoteId, settings)
    }

    private suspend fun clearJournalPendingLocked(remoteId: String, record: RemoteCommandRecord?) {
        val existing = record ?: return
        val cleaned = existing.copy(
            pendingAcSettings = null,
            pendingAcBaseStamp = null,
            acStateUncertain = false,
            uncertainAcBaseStamp = null
        )
        if (cleaned != existing) {
            runCatching { journal.record(remoteId, cleaned) }
        }
    }

    private fun requireEncoder(): AcSignalEncoder =
        encoder ?: throw UiTextException(
            UiText.Resource(R.string.msg_ac_state_library_unavailable),
            action = ErrorAction.Reload
        )

    private suspend fun <T> locked(rejectIfBusy: Boolean, block: suspend () -> T): T {
        if (rejectIfBusy) requireState(mutex.tryLock(), R.string.msg_sending_busy) else mutex.lock()
        return try {
            block()
        } finally {
            mutex.unlock()
        }
    }

    private fun failWith(@androidx.annotation.StringRes messageRes: Int): Nothing =
        throw UiTextException(UiText.Resource(messageRes))

    private fun requireState(condition: Boolean, @androidx.annotation.StringRes messageRes: Int) {
        if (!condition) failWith(messageRes)
    }

    companion object {
        fun create(
            repository: RemoteRepository,
            encoder: AcSignalEncoder?,
            transmitterManager: IrTransmitterManager?,
            journal: RemoteCommandJournal = RemoteCommandJournal(),
            invalidationScope: CoroutineScope? = null,
            onTransmitSignal: ((IrSignal) -> Unit)? = null
        ): RemoteCommandExecutor {
            val executor = RemoteCommandExecutor(
                readProfile = { id -> repository.awaitLoaded(); repository.getRemote(id) },
                commitSettings = repository::updateAcSettings,
                encoder = encoder,
                route = {
                    transmitterManager?.currentTransmitterTypeAfterCheck() ?: TransmitterType.NONE
                },
                transmit = { signals, owner, selectedRoute, before ->
                    if (transmitterManager != null) {
                        transmitterManager.transmitWithReceipt(signals, owner, selectedRoute, before).getOrThrow()
                    } else {
                        before()
                        signals.forEach { onTransmitSignal?.invoke(it) }
                        TransmissionReceipt(simulated = false)
                    }
                },
                journal = journal,
                readInstanceVersion = { id -> repository.awaitLoaded(); repository.remoteInstanceVersion(id) },
                commitCheckedSettings = repository::updateAcSettingsChecked
            )
            repository.addProfileInvalidationListener { ids ->
                executor.dropInMemoryPendingSaves(ids)
                invalidationScope?.launch { executor.invalidateRemotes(ids) }
            }
            return executor
        }
    }
}
