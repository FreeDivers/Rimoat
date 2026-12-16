package org.qinyan.rimoat.data

import androidx.annotation.StringRes
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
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
    private val commitCheckedSettings: (suspend (String, AcSettings, Long?, AcSettings?) -> Unit)? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val commitCalibratedSettings: (suspend (String, AcSettings, Long?, AcSettings?) -> Unit)? = null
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
                        demoSentAt = 0L,
                        pendingAcSettings = null,
                        pendingAcBaseStamp = null,
                        acStateUncertain = false,
                        uncertainAcBaseStamp = null,
                        lastRealAcSettings = null,
                        lastRealAcSentAt = 0L,
                        lastRealAcIdentity = null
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

    /**
     * Updates local AC settings to match the physical appliance state without emitting any IR signal
     * and without fabricating a new real-transmission timestamp.
     */
    suspend fun calibrateAcLocally(
        remoteId: String,
        targetSettings: AcSettings
    ): AcSettings = locked(rejectIfBusy = false) {
        journal.load()
        val profile = readProfile(remoteId) ?: failWith(R.string.msg_remote_removed)
        requireState(!profile.useStaticAcButtons, R.string.msg_use_learned_buttons)
        val protocol = profile.acProtocolId ?: failWith(R.string.msg_remote_no_state_control)
        if (targetSettings.powerOn && encoder != null) {
            requireState(targetSettings.mode in encoder.supportedModes(protocol), R.string.msg_mode_unsupported)
        }
        val initialVersion = readInstanceVersion(profile.id)
        val persistedBaseStamp = RemoteAcBaseStamp.from(profile)
        val oldRecord = journal.records.value[profile.id]
        val resolvedBefore = resolveAcControlState(
            profile = profile,
            simulated = false,
            record = oldRecord,
            pendingSave = _pendingAcSaves.value[profile.id],
            instanceVersion = initialVersion
        )
        val calibratedAtEpochMs = nowMillis()
        val calibrated = targetSettings.copy(
            counter = resolvedBefore.realSettings.counter,
            timerMinutes = 0,
            timerSentAtEpochMs = 0L,
            timerTargetPowerOn = null,
            timerStateUncertain = false,
            settingOrigin = AcSettingOrigin.LOCAL_CALIBRATION,
            lastRealSentAtEpochMs = 0L,
            calibratedAtEpochMs = calibratedAtEpochMs
        )

        withContext(NonCancellable) {
            commitCalibratedAuthoritativeSettings(
                remoteId = profile.id,
                settings = calibrated,
                expectedInstanceVersion = initialVersion,
                expectedBaseSettings = persistedBaseStamp.acSettings
            )
            dropInMemoryPendingSaves(setOf(profile.id))

            val preservedRealSend = resolvedBefore.lastRealSend
            val baseRecord = oldRecord ?: RemoteCommandRecord()
            val updatedRecord = baseRecord.copy(
                demoSettings = null,
                demoBase = null,
                demoBaseStamp = null,
                demoSentAt = 0L,
                pendingAcSettings = null,
                pendingAcBaseStamp = null,
                acStateUncertain = false,
                uncertainAcBaseStamp = null,
                lastRealAcSettings = preservedRealSend?.settings ?: baseRecord.lastRealAcSettings,
                lastRealAcSentAt = preservedRealSend?.sentAtEpochMs ?: baseRecord.lastRealAcSentAt,
                lastRealAcIdentity = if (preservedRealSend != null) persistedBaseStamp else baseRecord.lastRealAcIdentity
            )
            if (updatedRecord != oldRecord) {
                runCatching {
                    val hasRetainedData = updatedRecord.buttonId != null ||
                        updatedRecord.toggles.isNotEmpty() ||
                        updatedRecord.lastRealAcSettings != null ||
                        updatedRecord.lastRealAcSentAt > 0L
                    if (hasRetainedData) {
                        journal.record(profile.id, updatedRecord)
                    } else if (oldRecord != null) {
                        journal.remove(profile.id)
                    }
                }
            }
        }
        calibrated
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
                            sentAt = nowMillis(),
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

    /** Sends temporary trial signals under the shared transmitter lock without mutating repository or journal state. */
    suspend fun transmitEphemeralSignals(
        signals: List<IrSignal>,
        owner: String? = null,
        rejectIfBusy: Boolean = false,
        beforeTransmission: suspend () -> Unit = {}
    ): TransmissionReceipt = locked(rejectIfBusy) {
        requireState(signals.isNotEmpty(), R.string.msg_no_signals)
        val selectedRoute = route()
        transmit(signals, owner, selectedRoute) {
            requireState(route() == selectedRoute, R.string.msg_transmitter_changed)
            beforeTransmission()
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
        val encodeNowEpochMs = nowMillis()
        val preservedTimerMinutes = resolvePreservedTimerMinutes(
            protocol = protocol,
            previous = resolved.settings,
            nextPowerOn = transformed.powerOn,
            action = action,
            nowEpochMs = encodeNowEpochMs
        )
        val strippedNext = transformed.forProtocolEncoding(action)
        val candidateWithTimer = if (preservedTimerMinutes != null && preservedTimerMinutes > 0) {
            transformed.forProtocolEncoding(action, preservedTimerMinutes = preservedTimerMinutes)
        } else {
            null
        }
        requireState(
            action != AcAction.TIMER || AcTimerOptions.supports(protocol, strippedNext),
            R.string.msg_timer_unsupported
        )
        if (strippedNext.powerOn) {
            requireState(strippedNext.mode in activeEncoder.supportedModes(protocol), R.string.msg_mode_unsupported)
        }
        val availableActions = activeEncoder.availableActions(protocol)
        val next = when {
            action !in availableActions -> null
            candidateWithTimer != null && activeEncoder.supportsAction(protocol, candidateWithTimer, action) ->
                candidateWithTimer
            activeEncoder.supportsAction(protocol, strippedNext, action) ->
                strippedNext
            else -> null
        }
        if (next == null) {
            throw UiTextException(
                if (action == AcAction.TEMP_UP || action == AcAction.TEMP_DOWN) {
                    UiText.resource(R.string.msg_mode_no_temperature, UiText.Resource(strippedNext.mode.labelRes))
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

        val sentAtEpochMs = nowMillis()
        val baseCommitted = commitAcTimerRecord(
            previous = resolved.settings,
            encoded = next.copy(counter = (next.counter + signals.size) and 1),
            protocol = protocol,
            action = action,
            sentAtEpochMs = sentAtEpochMs
        )
        val committed = if (receipt.simulated) {
            baseCommitted.copy(
                settingOrigin = AcSettingOrigin.DEFAULT,
                lastRealSentAtEpochMs = 0L,
                calibratedAtEpochMs = 0L
            )
        } else {
            baseCommitted.copy(
                settingOrigin = AcSettingOrigin.REAL_SEND,
                lastRealSentAtEpochMs = sentAtEpochMs,
                calibratedAtEpochMs = 0L
            )
        }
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
                            sentAt = sentAtEpochMs,
                            simulated = true,
                            buttonId = null,
                            demoSettings = committed,
                            demoBase = resolved.realSettings,
                            demoBaseStamp = persistedBaseStamp,
                            demoSentAt = sentAtEpochMs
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
                        sentAt = sentAtEpochMs,
                        simulated = false,
                        buttonId = null,
                        demoSettings = null,
                        demoBase = null,
                        demoBaseStamp = null,
                        demoSentAt = 0L,
                        pendingAcSettings = null,
                        pendingAcBaseStamp = null,
                        acStateUncertain = false,
                        uncertainAcBaseStamp = null,
                        lastRealAcSettings = committed,
                        lastRealAcSentAt = sentAtEpochMs,
                        lastRealAcIdentity = persistedBaseStamp
                    )
                } else {
                    baseRecord.copy(
                        label = recordLabel,
                        sentAt = sentAtEpochMs,
                        simulated = false,
                        buttonId = null,
                        demoSettings = null,
                        demoBase = null,
                        demoBaseStamp = null,
                        demoSentAt = 0L,
                        pendingAcSettings = committed,
                        pendingAcBaseStamp = persistedBaseStamp,
                        acStateUncertain = false,
                        uncertainAcBaseStamp = null,
                        lastRealAcSettings = committed,
                        lastRealAcSentAt = sentAtEpochMs,
                        lastRealAcIdentity = persistedBaseStamp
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

    private suspend fun commitCalibratedAuthoritativeSettings(
        remoteId: String,
        settings: AcSettings,
        expectedInstanceVersion: Long?,
        expectedBaseSettings: AcSettings
    ) {
        val calibrationCommit = commitCalibratedSettings
            ?: failWith(R.string.msg_storage_unavailable)
        calibrationCommit(remoteId, settings, expectedInstanceVersion, expectedBaseSettings)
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

    private fun failWith(@StringRes messageRes: Int): Nothing =
        throw UiTextException(UiText.Resource(messageRes))

    private fun requireState(condition: Boolean, @StringRes messageRes: Int) {
        if (!condition) failWith(messageRes)
    }

    companion object {
        fun create(
            repository: RemoteRepository,
            encoder: AcSignalEncoder?,
            transmitterManager: IrTransmitterManager?,
            journal: RemoteCommandJournal = RemoteCommandJournal(),
            invalidationScope: CoroutineScope? = null,
            onTransmitSignal: ((IrSignal) -> Unit)? = null,
            nowMillis: () -> Long = System::currentTimeMillis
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
                commitCheckedSettings = repository::updateAcSettingsChecked,
                nowMillis = nowMillis,
                commitCalibratedSettings = repository::calibrateAcSettingsChecked
            )
            repository.addProfileInvalidationListener { ids ->
                executor.dropInMemoryPendingSaves(ids)
                invalidationScope?.launch { executor.invalidateRemotes(ids) }
            }
            return executor
        }
    }
}
