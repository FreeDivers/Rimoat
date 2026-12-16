package org.qinyan.rimoat.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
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
import org.qinyan.rimoat.i18n.AppStrings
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

internal enum class CommandJournalPersistenceMode {
    /** Appends single-record NDJSON deltas to a sidecar log and periodically compacts to the snapshot file. */
    APPEND_LOG_WITH_COMPACTION,
    /** Rewrites the entire snapshot file atomically on every mutation. */
    FULL_SNAPSHOT_REWRITE
}

internal data class CommandJournalWriteSample(
    val serializeNanos: Long,
    val flushNanos: Long,
    val payloadBytes: Int,
    val compacted: Boolean
)

internal interface CommandJournalFileIo {
    fun writeSnapshot(target: File, text: String)
    fun appendDelta(logFile: File, lineWithNewline: String)
    fun deleteDeltaLog(logFile: File): Boolean

    companion object {
        val Default: CommandJournalFileIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) {
                AtomicLocalFile.write(target, text)
            }

            override fun appendDelta(logFile: File, lineWithNewline: String) {
                val parent = logFile.parentFile
                    ?: throw IOException(AppStrings.get(R.string.msg_directory_missing))
                if (!parent.exists() && !parent.mkdirs()) {
                    throw IOException(AppStrings.get(R.string.msg_directory_create_failed))
                }
                FileOutputStream(logFile, true).use { output ->
                    output.write(lineWithNewline.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            }

            override fun deleteDeltaLog(logFile: File): Boolean {
                if (!logFile.exists()) return true
                if (logFile.delete()) return true
                return runCatching {
                    FileOutputStream(logFile, false).use { output ->
                        output.fd.sync()
                    }
                    true
                }.getOrDefault(false)
            }
        }
    }
}

@Serializable
private data class JournalDeltaEntry(
    val op: String,
    val id: String,
    val record: RemoteCommandRecord? = null
)

internal fun deltaLogFileFor(targetFile: File): File =
    targetFile.parentFile?.let { File(it, "${targetFile.name}.log") } ?: File("${targetFile.path}.log")

private const val DELTA_OP_PUT = "put"
private const val DELTA_OP_REMOVE = "remove"

private fun utf8ByteLength(text: CharSequence): Int {
    var bytes = 0
    var i = 0
    while (i < text.length) {
        val c = text[i].code
        when {
            c < 0x80 -> bytes += 1
            c < 0x800 -> bytes += 2
            c in 0xD800..0xDBFF && i + 1 < text.length && text[i + 1].code in 0xDC00..0xDFFF -> {
                bytes += 4
                i++
            }
            else -> bytes += 3
        }
        i++
    }
    return bytes
}

/** Local operation receipts, separate from authoritative remote profiles. No scheduled sends. */
class RemoteCommandJournal internal constructor(
    private val file: File?,
    private val persistenceMode: CommandJournalPersistenceMode,
    private val compactionEntryThreshold: Int,
    private val compactionByteThreshold: Int,
    private val fileIo: CommandJournalFileIo,
    private val onWriteSample: ((CommandJournalWriteSample) -> Unit)?
) {
    constructor(file: File? = null) : this(
        file = file,
        persistenceMode = CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION,
        compactionEntryThreshold = DEFAULT_COMPACTION_ENTRY_THRESHOLD,
        compactionByteThreshold = DEFAULT_COMPACTION_BYTE_THRESHOLD,
        fileIo = CommandJournalFileIo.Default,
        onWriteSample = null
    )

    init {
        require(compactionEntryThreshold > 0) { "compactionEntryThreshold must be positive" }
        require(compactionByteThreshold > 0) { "compactionByteThreshold must be positive" }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val deltaJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val _records = MutableStateFlow<Map<String, RemoteCommandRecord>>(emptyMap())
    val records = _records.asStateFlow()
    @Volatile private var loaded = file == null
    private val mutex = Mutex()
    private var deltaEntryCount = 0
    private var deltaByteCount = 0
    private var prependNewlineBeforeNextAppend = false
    private var forceCompactAfterNextAppend = false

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
        if (loaded) return
        val deltaLog = deltaLogFileFor(targetFile)
        val base = if (targetFile.exists()) {
            val content = targetFile.readText()
            try {
                json.decodeFromString<Map<String, RemoteCommandRecord>>(content)
            } catch (e: IllegalArgumentException) {
                // Invalid map entries can throw IllegalArgumentException instead of SerializationException.
                val backup = File(
                    targetFile.parentFile,
                    "remote-commands-corrupt-${System.currentTimeMillis()}-${UUID.randomUUID()}.json"
                )
                fileIo.writeSnapshot(backup, content)
                val recovered = emptyMap<String, RemoteCommandRecord>()
                fileIo.writeSnapshot(targetFile, json.encodeToString(recovered))
                fileIo.deleteDeltaLog(deltaLog)
                deltaEntryCount = 0
                deltaByteCount = 0
                prependNewlineBeforeNextAppend = false
                forceCompactAfterNextAppend = false
                _records.value = recovered
                loaded = true
                return
            }
        } else {
            emptyMap()
        }

        if (!deltaLog.exists()) {
            _records.value = base
            deltaEntryCount = 0
            deltaByteCount = 0
            prependNewlineBeforeNextAppend = false
            forceCompactAfterNextAppend = false
            loaded = true
            return
        }

        val rawBytes = deltaLog.readBytes()
        if (rawBytes.isEmpty()) {
            _records.value = base
            deltaEntryCount = 0
            deltaByteCount = 0
            prependNewlineBeforeNextAppend = false
            forceCompactAfterNextAppend = false
            loaded = true
            return
        }

        val merged = LinkedHashMap<String, RemoteCommandRecord>(base)
        var replayedCount = 0
        var hadMalformedLine = false
        var lineStart = 0
        while (lineStart < rawBytes.size) {
            var lineEnd = lineStart
            while (lineEnd < rawBytes.size && rawBytes[lineEnd] != '\n'.code.toByte()) {
                lineEnd++
            }
            val terminatedByNewline = lineEnd < rawBytes.size
            val effectiveEnd = if (lineEnd > lineStart && rawBytes[lineEnd - 1] == '\r'.code.toByte()) {
                lineEnd - 1
            } else {
                lineEnd
            }
            if (effectiveEnd > lineStart) {
                if (tryApplyDeltaLine(rawBytes, lineStart, effectiveEnd, merged)) {
                    replayedCount++
                } else {
                    hadMalformedLine = true
                }
            } else if (!terminatedByNewline) {
                hadMalformedLine = true
            }
            lineStart = lineEnd + 1
        }

        val missingTrailingNewline = rawBytes.last() != '\n'.code.toByte()
        val recovered = merged.toMap()
        _records.value = recovered
        deltaEntryCount = replayedCount
        deltaByteCount = rawBytes.size
        prependNewlineBeforeNextAppend = missingTrailingNewline
        forceCompactAfterNextAppend = hadMalformedLine || missingTrailingNewline

        if (hadMalformedLine || missingTrailingNewline) {
            // Compact away truncated or malformed delta lines so subsequent appends stay well-formed.
            runCatching {
                fileIo.writeSnapshot(targetFile, json.encodeToString(recovered))
                if (fileIo.deleteDeltaLog(deltaLog)) {
                    deltaEntryCount = 0
                    deltaByteCount = 0
                    prependNewlineBeforeNextAppend = false
                    forceCompactAfterNextAppend = false
                }
            }
        }
        loaded = true
    }

    private fun tryApplyDeltaLine(
        rawBytes: ByteArray,
        start: Int,
        end: Int,
        target: MutableMap<String, RemoteCommandRecord>
    ): Boolean {
        val line = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(rawBytes, start, end - start))
                .toString()
        } catch (_: CharacterCodingException) {
            return false
        }
        val entry = try {
            deltaJson.decodeFromString<JournalDeltaEntry>(line)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return when (entry.op) {
            DELTA_OP_PUT -> {
                val record = entry.record ?: return false
                target[entry.id] = record
                true
            }
            DELTA_OP_REMOVE -> {
                target.remove(entry.id)
                true
            }
            else -> false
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
                mutateLocked(targetFile, id, value)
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
                mutateLocked(targetFile, id, value = null)
            }
        }
    }

    private fun mutateLocked(
        targetFile: File,
        id: String,
        value: RemoteCommandRecord?
    ) {
        loadLocked(targetFile)
        if (targetFile.isDirectory) {
            throw IOException(AppStrings.get(R.string.msg_remote_file_replace_failed))
        }
        val current = _records.value
        if (value == null && id !in current) {
            return
        }
        val next = if (value != null) current + (id to value) else current - id
        val deltaLog = deltaLogFileFor(targetFile)

        if (persistenceMode == CommandJournalPersistenceMode.FULL_SNAPSHOT_REWRITE) {
            val serializeStart = System.nanoTime()
            val payload = json.encodeToString(next)
            val serializeNanos = System.nanoTime() - serializeStart

            val flushStart = System.nanoTime()
            fileIo.writeSnapshot(targetFile, payload)
            if (deltaEntryCount > 0 || deltaLog.exists()) {
                if (fileIo.deleteDeltaLog(deltaLog)) {
                    deltaEntryCount = 0
                    deltaByteCount = 0
                    prependNewlineBeforeNextAppend = false
                    forceCompactAfterNextAppend = false
                }
            }
            val flushNanos = System.nanoTime() - flushStart

            _records.value = next
            onWriteSample?.invoke(
                CommandJournalWriteSample(
                    serializeNanos = serializeNanos,
                    flushNanos = flushNanos,
                    payloadBytes = utf8ByteLength(payload),
                    compacted = true
                )
            )
            return
        }

        val entry = if (value != null) {
            JournalDeltaEntry(op = DELTA_OP_PUT, id = id, record = value)
        } else {
            JournalDeltaEntry(op = DELTA_OP_REMOVE, id = id)
        }
        val serializeStart = System.nanoTime()
        val encodedDelta = deltaJson.encodeToString(entry)
        var totalSerializeNanos = System.nanoTime() - serializeStart

        val lineWithNewline = if (prependNewlineBeforeNextAppend) "\n$encodedDelta\n" else "$encodedDelta\n"
        val deltaBytes = utf8ByteLength(lineWithNewline)

        val flushStart = System.nanoTime()
        fileIo.appendDelta(deltaLog, lineWithNewline)
        var totalFlushNanos = System.nanoTime() - flushStart

        _records.value = next
        prependNewlineBeforeNextAppend = false
        deltaEntryCount += 1
        deltaByteCount += deltaBytes

        var totalPayloadBytes = deltaBytes
        var compacted = false
        val shouldCompact = forceCompactAfterNextAppend ||
            deltaEntryCount >= compactionEntryThreshold ||
            deltaByteCount >= compactionByteThreshold
        if (shouldCompact) {
            // Delta is already durably appended above, so replaying the log on top of the new snapshot is idempotent.
            try {
                val compactSerializeStart = System.nanoTime()
                val snapshot = json.encodeToString(next)
                totalSerializeNanos += System.nanoTime() - compactSerializeStart
                if (onWriteSample != null) {
                    totalPayloadBytes += utf8ByteLength(snapshot)
                }

                val compactFlushStart = System.nanoTime()
                fileIo.writeSnapshot(targetFile, snapshot)
                val cleared = fileIo.deleteDeltaLog(deltaLog)
                totalFlushNanos += System.nanoTime() - compactFlushStart

                if (cleared) {
                    deltaEntryCount = 0
                    deltaByteCount = 0
                    forceCompactAfterNextAppend = false
                } else {
                    forceCompactAfterNextAppend = true
                }
                compacted = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                forceCompactAfterNextAppend = true
            }
        }

        onWriteSample?.invoke(
            CommandJournalWriteSample(
                serializeNanos = totalSerializeNanos,
                flushNanos = totalFlushNanos,
                payloadBytes = totalPayloadBytes,
                compacted = compacted
            )
        )
    }

    internal companion object {
        const val DEFAULT_COMPACTION_ENTRY_THRESHOLD = 128
        const val DEFAULT_COMPACTION_BYTE_THRESHOLD = 64 * 1024

        fun create(
            file: File? = null,
            persistenceMode: CommandJournalPersistenceMode = CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION,
            compactionEntryThreshold: Int = DEFAULT_COMPACTION_ENTRY_THRESHOLD,
            compactionByteThreshold: Int = DEFAULT_COMPACTION_BYTE_THRESHOLD,
            fileIo: CommandJournalFileIo = CommandJournalFileIo.Default,
            onWriteSample: ((CommandJournalWriteSample) -> Unit)? = null
        ): RemoteCommandJournal = RemoteCommandJournal(
            file = file,
            persistenceMode = persistenceMode,
            compactionEntryThreshold = compactionEntryThreshold,
            compactionByteThreshold = compactionByteThreshold,
            fileIo = fileIo,
            onWriteSample = onWriteSample
        )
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
