package org.qinyan.rimoat.data

import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.TransmissionReceipt
import org.qinyan.rimoat.hardware.TransmitterType
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.i18n.labelRes

data class RemoteCommandResult(
    val simulated: Boolean,
    val label: String,
    val settings: AcSettings? = null,
    val warning: UiText? = null,
    val persistenceFailed: Boolean = false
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
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()

    suspend fun invalidateRemotes(ids: Set<String>) {
        if (ids.isEmpty()) return
        locked(rejectIfBusy = false) {
            try {
                journal.load()
                for (id in ids) {
                    val existing = journal.records.value[id] ?: continue
                    val cleaned = existing.copy(
                        demoSettings = null,
                        demoBase = null,
                        demoBaseStamp = null
                    )
                    if (cleaned != existing) {
                        if (cleaned.buttonId == null && cleaned.toggles.isEmpty()) {
                            journal.remove(id)
                        } else {
                            journal.record(id, cleaned)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Non-fatal demo cache cleanup.
            }
        }
    }

    suspend fun executeButton(
        remoteId: String,
        buttonId: String,
        owner: String? = null,
        rejectIfBusy: Boolean = false,
        beforeTransmission: suspend () -> Unit = {},
        isRepeat: Boolean = false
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
            val storedNextToggle = old.toggles[key]
            // Auto-repeat frames keep the toggle parity selected by the initial press;
            // distinct new presses advance to the opposite toggle phase.
            val index = if (isRepeat) {
                storedNextToggle?.let { (it + 1) and 1 } ?: 0
            } else {
                storedNextToggle ?: 0
            }
            val nextToggles = if (isRepeat) {
                old.toggles
            } else {
                old.toggles + (key to ((index + 1) and 1))
            }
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
                            toggles = nextToggles
                        )
                    )
                } catch (_: Exception) {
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
        label: String? = null,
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
        label: String? = null,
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
        label: String?,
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
        val resolved = resolveAcControlState(
            profile = profile,
            simulated = isMockRoute,
            record = oldRecord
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

        val receipt = transmit(signals, owner, selectedRoute) {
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
        }

        val sentAtEpochMs = nowMillis()
        val committed = commitAcTimerRecord(
            previous = resolved.settings,
            encoded = next.copy(counter = (next.counter + signals.size) and 1),
            protocol = protocol,
            action = action,
            sentAtEpochMs = sentAtEpochMs
        )
        var warning: UiText? = null
        var persistenceFailed = false
        val recordLabel = label?.takeIf { it.isNotBlank() } ?: action.label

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
                            demoBaseStamp = persistedBaseStamp
                        )
                    )
                } catch (_: Exception) {
                    warning = UiText.Resource(R.string.msg_sent_record_failed)
                }
            } else {
                try {
                    commitAuthoritativeSettings(profile.id, committed, initialVersion, persistedBaseStamp.acSettings)
                } catch (_: Exception) {
                    persistenceFailed = true
                    warning = UiText.Resource(R.string.msg_sent_settings_failed)
                }
                val baseRecord = oldRecord ?: RemoteCommandRecord()
                val updatedRecord = baseRecord.copy(
                    label = recordLabel,
                    sentAt = sentAtEpochMs,
                    simulated = false,
                    buttonId = null,
                    demoSettings = null,
                    demoBase = null,
                    demoBaseStamp = null
                )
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
            persistenceFailed = persistenceFailed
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
                nowMillis = nowMillis
            )
            repository.addProfileInvalidationListener { ids ->
                invalidationScope?.launch { executor.invalidateRemotes(ids) }
            }
            return executor
        }
    }
}
