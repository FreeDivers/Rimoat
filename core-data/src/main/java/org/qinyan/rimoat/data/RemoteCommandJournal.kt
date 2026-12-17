package org.qinyan.rimoat.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R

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
    fun syncDeltaLog(logFile: File) {}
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
                // Flush to OS page cache without per-press fsync so rapid bursts stay responsive
                // while same-process readers immediately observe appended NDJSON lines.
                FileOutputStream(logFile, true).use { output ->
                    output.write(lineWithNewline.toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            }

            override fun syncDeltaLog(logFile: File) {
                if (!logFile.exists()) return
                FileOutputStream(logFile, true).use { output ->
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
    private val onWriteSample: ((CommandJournalWriteSample) -> Unit)?,
    private val syncScope: CoroutineScope? = null,
    private val syncDebounceMs: Long = DEFAULT_SYNC_DEBOUNCE_MS
) {
    constructor(
        file: File? = null,
        syncScope: CoroutineScope? = null,
        syncDebounceMs: Long = DEFAULT_SYNC_DEBOUNCE_MS
    ) : this(
        file = file,
        persistenceMode = CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION,
        compactionEntryThreshold = DEFAULT_COMPACTION_ENTRY_THRESHOLD,
        compactionByteThreshold = DEFAULT_COMPACTION_BYTE_THRESHOLD,
        fileIo = CommandJournalFileIo.Default,
        onWriteSample = null,
        syncScope = syncScope,
        syncDebounceMs = syncDebounceMs
    )

    init {
        require(compactionEntryThreshold > 0) { "compactionEntryThreshold must be positive" }
        require(compactionByteThreshold > 0) { "compactionByteThreshold must be positive" }
        require(syncDebounceMs >= 0L) { "syncDebounceMs must be non-negative" }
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
    private var hasUnflushedDelta = false
    private var syncGeneration = 0L
    private var pendingSyncJob: Job? = null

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

    /** Removes any journal record for [remoteId] and rewrites the compacted snapshot on disk. */
    suspend fun removeRemote(remoteId: String) {
        removeRemotes(listOf(remoteId))
    }

    /**
     * Atomically removes all journal records matching [remoteIds] from memory and rewrites the
     * compacted snapshot on disk so permanently deleted remotes leave no orphaned journal entries.
     */
    suspend fun removeRemotes(remoteIds: Collection<String>) {
        val idsToRemove = remoteIds.toSet()
        if (idsToRemove.isEmpty()) return
        val targetFile = file
        if (targetFile == null) {
            mutex.withLock {
                val current = _records.value
                val next = current - idsToRemove
                if (next.size != current.size) {
                    _records.value = next
                }
            }
            return
        }
        withContext(Dispatchers.IO) {
            mutex.withLock {
                removeRemotesLocked(targetFile, idsToRemove)
            }
        }
    }

    /**
     * Deterministically syncs buffered delta writes to disk, or compacts the delta log into an
     * atomic snapshot when [compact] is true or compaction is already pending.
     */
    suspend fun flush(compact: Boolean = false) {
        val targetFile = file ?: return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                loadLocked(targetFile)
                cancelPendingSyncLocked()
                val deltaLog = deltaLogFileFor(targetFile)
                if (compact || forceCompactAfterNextAppend) {
                    if (deltaEntryCount > 0 || forceCompactAfterNextAppend || deltaLog.exists()) {
                        if (targetFile.isDirectory) {
                            throw IOException(AppStrings.get(R.string.msg_remote_file_replace_failed))
                        }
                        val snapshot = json.encodeToString(_records.value)
                        fileIo.writeSnapshot(targetFile, snapshot)
                        val cleared = fileIo.deleteDeltaLog(deltaLog)
                        if (cleared) {
                            deltaEntryCount = 0
                            deltaByteCount = 0
                            prependNewlineBeforeNextAppend = false
                            forceCompactAfterNextAppend = false
                            hasUnflushedDelta = false
                        } else {
                            forceCompactAfterNextAppend = true
                            hasUnflushedDelta = false
                        }
                    }
                    return@withLock
                }
                if (hasUnflushedDelta && deltaLog.exists()) {
                    fileIo.syncDeltaLog(deltaLog)
                }
                hasUnflushedDelta = false
            }
        }
    }

    /** Compacts any pending delta log into an atomic snapshot file and removes the sidecar log. */
    suspend fun compact() {
        flush(compact = true)
    }

    private fun cancelPendingSyncLocked() {
        syncGeneration++
        pendingSyncJob?.cancel()
        pendingSyncJob = null
    }

    private fun scheduleCoalescedSyncLocked(targetFile: File) {
        val scope = syncScope ?: return
        val generation = syncGeneration
        pendingSyncJob?.cancel()
        pendingSyncJob = scope.launch(Dispatchers.IO) {
            if (syncDebounceMs > 0L) {
                delay(syncDebounceMs)
            }
            syncPendingDelta(targetFile, generation)
        }
    }

    private suspend fun syncPendingDelta(targetFile: File, expectedGeneration: Long) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (expectedGeneration != syncGeneration || !hasUnflushedDelta) return@withLock
                val deltaLog = deltaLogFileFor(targetFile)
                try {
                    if (deltaLog.exists()) {
                        fileIo.syncDeltaLog(deltaLog)
                    }
                    hasUnflushedDelta = false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Retain dirty flag so a subsequent flush or compaction retries durability.
                } finally {
                    if (expectedGeneration == syncGeneration) {
                        pendingSyncJob = null
                    }
                }
            }
        }
    }

    private fun removeRemotesLocked(targetFile: File, idsToRemove: Set<String>) {
        loadLocked(targetFile)
        val current = _records.value
        val removedIds = idsToRemove.filter { it in current }
        val deltaLog = deltaLogFileFor(targetFile)
        if (removedIds.isEmpty() && !deltaLog.exists()) {
            return
        }
        if (targetFile.isDirectory) {
            throw IOException(AppStrings.get(R.string.msg_remote_file_replace_failed))
        }

        val next = if (removedIds.isEmpty()) current else current - idsToRemove
        cancelPendingSyncLocked()

        val serializeStart = System.nanoTime()
        val snapshot = json.encodeToString(next)
        val serializeNanos = System.nanoTime() - serializeStart

        val flushStart = System.nanoTime()
        fileIo.writeSnapshot(targetFile, snapshot)
        val cleared = fileIo.deleteDeltaLog(deltaLog)
        val flushNanos = System.nanoTime() - flushStart

        _records.value = next
        if (cleared) {
            deltaEntryCount = 0
            deltaByteCount = 0
            prependNewlineBeforeNextAppend = false
            forceCompactAfterNextAppend = false
            hasUnflushedDelta = false
        } else {
            hasUnflushedDelta = false
            // If the delta log could not be deleted or truncated, append remove tombstones so a
            // cold reload replaying the remaining log cannot resurrect deleted remote IDs.
            for (removedId in removedIds) {
                val tombstone = deltaJson.encodeToString(JournalDeltaEntry(op = DELTA_OP_REMOVE, id = removedId))
                val line = if (prependNewlineBeforeNextAppend) "\n$tombstone\n" else "$tombstone\n"
                runCatching {
                    fileIo.appendDelta(deltaLog, line)
                    prependNewlineBeforeNextAppend = false
                    deltaEntryCount += 1
                    deltaByteCount += utf8ByteLength(line)
                    hasUnflushedDelta = true
                }
            }
            forceCompactAfterNextAppend = true
            if (hasUnflushedDelta) {
                scheduleCoalescedSyncLocked(targetFile)
            }
        }

        onWriteSample?.invoke(
            CommandJournalWriteSample(
                serializeNanos = serializeNanos,
                flushNanos = flushNanos,
                payloadBytes = utf8ByteLength(snapshot),
                compacted = true
            )
        )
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
            cancelPendingSyncLocked()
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

            hasUnflushedDelta = false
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
        hasUnflushedDelta = true
        syncGeneration++

        var totalPayloadBytes = deltaBytes
        var compacted = false
        val shouldCompact = forceCompactAfterNextAppend ||
            deltaEntryCount >= compactionEntryThreshold ||
            deltaByteCount >= compactionByteThreshold
        if (shouldCompact) {
            cancelPendingSyncLocked()
            // Delta is already appended above, so replaying the log on top of the new snapshot is idempotent.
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
                    hasUnflushedDelta = false
                } else {
                    forceCompactAfterNextAppend = true
                    hasUnflushedDelta = false
                }
                compacted = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                forceCompactAfterNextAppend = true
                scheduleCoalescedSyncLocked(targetFile)
            }
        } else {
            scheduleCoalescedSyncLocked(targetFile)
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
        const val DEFAULT_SYNC_DEBOUNCE_MS = 1_500L

        fun create(
            file: File? = null,
            persistenceMode: CommandJournalPersistenceMode = CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION,
            compactionEntryThreshold: Int = DEFAULT_COMPACTION_ENTRY_THRESHOLD,
            compactionByteThreshold: Int = DEFAULT_COMPACTION_BYTE_THRESHOLD,
            fileIo: CommandJournalFileIo = CommandJournalFileIo.Default,
            onWriteSample: ((CommandJournalWriteSample) -> Unit)? = null,
            syncScope: CoroutineScope? = null,
            syncDebounceMs: Long = DEFAULT_SYNC_DEBOUNCE_MS
        ): RemoteCommandJournal = RemoteCommandJournal(
            file = file,
            persistenceMode = persistenceMode,
            compactionEntryThreshold = compactionEntryThreshold,
            compactionByteThreshold = compactionByteThreshold,
            fileIo = fileIo,
            onWriteSample = onWriteSample,
            syncScope = syncScope,
            syncDebounceMs = syncDebounceMs
        )
    }
}
