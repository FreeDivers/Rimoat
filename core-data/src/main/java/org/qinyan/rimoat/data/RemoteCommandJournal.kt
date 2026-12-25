package org.qinyan.rimoat.data

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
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
    val record: RemoteCommandRecord? = null,
    val gen: Long? = null
)

@Serializable
private data class JournalSnapshotEnvelope(
    val format: Int = SNAPSHOT_FORMAT_V2,
    val gen: Long,
    val records: Map<String, RemoteCommandRecord>
)

private data class DecodedSnapshot(
    val records: Map<String, RemoteCommandRecord>,
    val generation: Long
)

private enum class DeltaApplyStatus {
    APPLIED,
    SKIPPED_STALE,
    MALFORMED
}

private data class DeltaApplyResult(
    val status: DeltaApplyStatus,
    val generation: Long? = null
)

private sealed interface DeltaReplayResult {
    data object Empty : DeltaReplayResult
    data class Oversized(val observedBytes: Long) : DeltaReplayResult
    data class Replayed(
        val replayedCount: Int,
        val skippedStaleCount: Int,
        val bytesRead: Int,
        val maxSeenGeneration: Long,
        val hadMalformedLine: Boolean,
        val missingTrailingNewline: Boolean
    ) : DeltaReplayResult
}

internal fun deltaLogFileFor(targetFile: File): File =
    targetFile.parentFile?.let { File(it, "${targetFile.name}.log") } ?: File("${targetFile.path}.log")

private const val LOG_TAG = "RemoteCommandJournal"
private const val DELTA_OP_PUT = "put"
private const val DELTA_OP_REMOVE = "remove"
private const val SNAPSHOT_FORMAT_V2 = 2
private const val SNAPSHOT_FIELD_FORMAT = "format"
private const val SNAPSHOT_FIELD_GEN = "gen"
private const val SNAPSHOT_FIELD_RECORDS = "records"
private const val STREAM_CHUNK_BYTES = 8 * 1024
private const val INITIAL_LINE_BUFFER_BYTES = 256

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
    private val syncDebounceMs: Long = DEFAULT_SYNC_DEBOUNCE_MS,
    private val maxDeltaLogBytes: Int = DEFAULT_MAX_DELTA_LOG_BYTES,
    private val maxSnapshotBytes: Int = DEFAULT_MAX_SNAPSHOT_BYTES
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
        syncDebounceMs = syncDebounceMs,
        maxDeltaLogBytes = DEFAULT_MAX_DELTA_LOG_BYTES,
        maxSnapshotBytes = DEFAULT_MAX_SNAPSHOT_BYTES
    )

    init {
        require(compactionEntryThreshold > 0) { "compactionEntryThreshold must be positive" }
        require(compactionByteThreshold > 0) { "compactionByteThreshold must be positive" }
        require(syncDebounceMs >= 0L) { "syncDebounceMs must be non-negative" }
        require(maxDeltaLogBytes > 0) { "maxDeltaLogBytes must be positive" }
        require(maxSnapshotBytes > 0) { "maxSnapshotBytes must be positive" }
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
    private var preserveOversizedDeltaLog = false
    internal var hasUnflushedDelta = false
        private set
    private var snapshotGen = 0L
    private var writeGen = 1L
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
        var snapshotWasCorrupt = false
        val decodedSnapshot = if (targetFile.exists()) {
            val observedLength = targetFile.length()
            val content = readSnapshotBounded(targetFile)
            if (content == null) {
                val backup = File(
                    targetFile.parentFile,
                    "remote-commands-corrupt-${System.currentTimeMillis()}-${UUID.randomUUID()}.json"
                )
                val renamed = runCatching { targetFile.renameTo(backup) }.getOrDefault(false)
                snapshotWasCorrupt = true
                Log.w(
                    LOG_TAG,
                    "Oversized command journal snapshot ($observedLength bytes > limit $maxSnapshotBytes bytes)" +
                        if (renamed) "; moved to ${backup.name}" else "; preserving delta log for recovery"
                )
                if (!deltaLog.exists()) {
                    val recovered = emptyMap<String, RemoteCommandRecord>()
                    fileIo.writeSnapshot(targetFile, encodeSnapshot(0L, recovered))
                    snapshotGen = 0L
                    writeGen = 1L
                    deltaEntryCount = 0
                    deltaByteCount = 0
                    prependNewlineBeforeNextAppend = false
                    forceCompactAfterNextAppend = false
                    preserveOversizedDeltaLog = false
                    _records.value = recovered
                    loaded = true
                    return
                }
                DecodedSnapshot(records = emptyMap(), generation = 0L)
            } else {
                try {
                    decodeSnapshot(content)
                } catch (e: IllegalArgumentException) {
                    // Invalid map entries can throw IllegalArgumentException instead of SerializationException.
                    val backup = File(
                        targetFile.parentFile,
                        "remote-commands-corrupt-${System.currentTimeMillis()}-${UUID.randomUUID()}.json"
                    )
                    fileIo.writeSnapshot(backup, content)
                    snapshotWasCorrupt = true
                    Log.w(
                        LOG_TAG,
                        "Corrupt command journal snapshot backed up to ${backup.name}; preserving delta log for recovery",
                        e
                    )
                    if (!deltaLog.exists()) {
                        val recovered = emptyMap<String, RemoteCommandRecord>()
                        fileIo.writeSnapshot(targetFile, encodeSnapshot(0L, recovered))
                        snapshotGen = 0L
                        writeGen = 1L
                        deltaEntryCount = 0
                        deltaByteCount = 0
                        prependNewlineBeforeNextAppend = false
                        forceCompactAfterNextAppend = false
                        preserveOversizedDeltaLog = false
                        _records.value = recovered
                        loaded = true
                        return
                    }
                    DecodedSnapshot(records = emptyMap(), generation = 0L)
                }
            }
        } else {
            DecodedSnapshot(records = emptyMap(), generation = 0L)
        }

        val base = decodedSnapshot.records
        val baseSnapshotGen = decodedSnapshot.generation

        if (!deltaLog.exists()) {
            snapshotGen = baseSnapshotGen
            writeGen = nextGeneration(baseSnapshotGen)
            _records.value = base
            deltaEntryCount = 0
            deltaByteCount = 0
            prependNewlineBeforeNextAppend = false
            forceCompactAfterNextAppend = false
            loaded = true
            return
        }

        val merged = LinkedHashMap<String, RemoteCommandRecord>(base)
        when (val replay = replayDeltaLogBounded(deltaLog, baseSnapshotGen, merged)) {
            DeltaReplayResult.Empty -> {
                snapshotGen = baseSnapshotGen
                writeGen = nextGeneration(baseSnapshotGen)
                _records.value = base
                deltaEntryCount = 0
                deltaByteCount = 0
                prependNewlineBeforeNextAppend = false
                forceCompactAfterNextAppend = snapshotWasCorrupt
                if (snapshotWasCorrupt) {
                    runCatching {
                        fileIo.writeSnapshot(targetFile, encodeSnapshot(0L, base))
                    }.onFailure { err ->
                        Log.w(LOG_TAG, "Failed to rewrite corrupt command journal snapshot", err)
                    }
                }
                loaded = true
            }
            is DeltaReplayResult.Oversized -> {
                Log.w(
                    LOG_TAG,
                    "Skipping oversized command journal delta log (${replay.observedBytes} bytes > limit $maxDeltaLogBytes bytes)"
                )
                snapshotGen = baseSnapshotGen
                writeGen = nextGeneration(baseSnapshotGen)
                _records.value = base
                deltaEntryCount = 0
                deltaByteCount = maxDeltaLogBytes
                prependNewlineBeforeNextAppend = true
                forceCompactAfterNextAppend = true
                preserveOversizedDeltaLog = snapshotWasCorrupt
                if (snapshotWasCorrupt) {
                    // Preserve the sidecar log instead of deleting it when the snapshot was corrupt.
                    runCatching {
                        fileIo.writeSnapshot(targetFile, encodeSnapshot(0L, base))
                    }.onFailure { err ->
                        Log.w(LOG_TAG, "Failed to rewrite corrupt command journal snapshot", err)
                    }
                }
                loaded = true
            }
            is DeltaReplayResult.Replayed -> {
                val recovered = merged.toMap()
                val highestSeenGen = maxOf(baseSnapshotGen, replay.maxSeenGeneration)
                snapshotGen = baseSnapshotGen
                writeGen = nextGeneration(highestSeenGen)
                _records.value = recovered
                deltaEntryCount = replay.replayedCount
                deltaByteCount = replay.bytesRead
                prependNewlineBeforeNextAppend = replay.missingTrailingNewline
                forceCompactAfterNextAppend = snapshotWasCorrupt ||
                    replay.hadMalformedLine ||
                    replay.missingTrailingNewline ||
                    replay.skippedStaleCount > 0

                if (snapshotWasCorrupt) {
                    // Rewrite the corrupt snapshot with recovered records while preserving the delta log.
                    runCatching {
                        fileIo.writeSnapshot(targetFile, encodeSnapshot(0L, recovered))
                    }.onFailure { err ->
                        Log.w(LOG_TAG, "Failed to rewrite corrupt command journal snapshot after delta replay", err)
                    }
                } else if (replay.hadMalformedLine || replay.missingTrailingNewline) {
                    // Compact away truncated or malformed delta lines so subsequent appends stay well-formed.
                    runCatching {
                        val targetSnapshotGen = nextSnapshotGeneration()
                        fileIo.writeSnapshot(targetFile, encodeSnapshot(targetSnapshotGen, recovered))
                        snapshotGen = targetSnapshotGen
                        writeGen = nextGeneration(targetSnapshotGen)
                        if (fileIo.deleteDeltaLog(deltaLog)) {
                            deltaEntryCount = 0
                            deltaByteCount = 0
                            prependNewlineBeforeNextAppend = false
                            forceCompactAfterNextAppend = false
                        } else {
                            forceCompactAfterNextAppend = true
                            Log.w(LOG_TAG, "Failed to delete delta log after healing compaction: ${deltaLog.name}")
                        }
                    }.onFailure { err ->
                        Log.w(LOG_TAG, "Failed to compact command journal during healing load", err)
                    }
                }
                loaded = true
            }
        }
    }

    private fun readSnapshotBounded(targetFile: File): String? {
        if (targetFile.isFile && targetFile.length() > maxSnapshotBytes.toLong()) {
            return null
        }
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(STREAM_CHUNK_BYTES)
        var total = 0L
        FileInputStream(targetFile).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxSnapshotBytes.toLong()) {
                    return null
                }
                output.write(buffer, 0, read)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun releaseDeltaLogAfterCompaction(deltaLog: File): Boolean {
        if (preserveOversizedDeltaLog && deltaLog.exists()) {
            val backupLog = File(
                deltaLog.parentFile,
                "${deltaLog.name}.corrupt-${System.currentTimeMillis()}-${UUID.randomUUID()}"
            )
            if (deltaLog.renameTo(backupLog)) {
                Log.w(LOG_TAG, "Preserved oversized command journal delta log as ${backupLog.name}")
                preserveOversizedDeltaLog = false
                return true
            }
            Log.w(LOG_TAG, "Failed to archive oversized delta log before compaction: ${deltaLog.name}")
            return false
        }
        return fileIo.deleteDeltaLog(deltaLog)
    }

    private fun decodeSnapshot(content: String): DecodedSnapshot {
        val element = json.parseToJsonElement(content)
        if (element !is JsonObject) {
            throw IllegalArgumentException("Command journal snapshot root must be a JSON object")
        }
        val formatPrimitive = element[SNAPSHOT_FIELD_FORMAT] as? JsonPrimitive
        if (
            formatPrimitive != null &&
            !formatPrimitive.isString &&
            formatPrimitive.intOrNull == SNAPSHOT_FORMAT_V2 &&
            element.containsKey(SNAPSHOT_FIELD_GEN) &&
            element.containsKey(SNAPSHOT_FIELD_RECORDS)
        ) {
            val envelope = json.decodeFromJsonElement<JournalSnapshotEnvelope>(element)
            if (envelope.gen < 0L || envelope.gen >= Long.MAX_VALUE) {
                throw IllegalArgumentException("Invalid command journal snapshot generation: ${envelope.gen}")
            }
            return DecodedSnapshot(records = envelope.records, generation = envelope.gen)
        }
        return DecodedSnapshot(
            records = json.decodeFromJsonElement<Map<String, RemoteCommandRecord>>(element),
            generation = 0L
        )
    }

    private fun encodeSnapshot(generation: Long, records: Map<String, RemoteCommandRecord>): String =
        json.encodeToString(JournalSnapshotEnvelope(gen = generation, records = records))

    private fun nextGeneration(current: Long): Long =
        if (current < Long.MAX_VALUE - 1L) current + 1L else current

    private fun nextSnapshotGeneration(): Long =
        maxOf(writeGen, nextGeneration(snapshotGen))

    private fun replayDeltaLogBounded(
        deltaLog: File,
        baseSnapshotGen: Long,
        target: MutableMap<String, RemoteCommandRecord>
    ): DeltaReplayResult {
        val reportedLength = deltaLog.length()
        if (reportedLength > maxDeltaLogBytes.toLong()) {
            return DeltaReplayResult.Oversized(reportedLength)
        }

        val chunk = ByteArray(STREAM_CHUNK_BYTES)
        var lineBuffer = ByteArray(INITIAL_LINE_BUFFER_BYTES)
        var lineLength = 0
        var totalBytesRead = 0L
        var lastByte = -1
        var replayedCount = 0
        var skippedStaleCount = 0
        var maxSeenGeneration = 0L
        var hadMalformedLine = false

        FileInputStream(deltaLog).use { input ->
            while (true) {
                val read = input.read(chunk)
                if (read <= 0) break
                totalBytesRead += read
                if (totalBytesRead > maxDeltaLogBytes.toLong()) {
                    return DeltaReplayResult.Oversized(totalBytesRead)
                }
                for (i in 0 until read) {
                    val b = chunk[i]
                    lastByte = b.toInt() and 0xFF
                    if (b == '\n'.code.toByte()) {
                        val effectiveEnd = if (lineLength > 0 && lineBuffer[lineLength - 1] == '\r'.code.toByte()) {
                            lineLength - 1
                        } else {
                            lineLength
                        }
                        if (effectiveEnd > 0) {
                            val result = tryApplyDeltaLine(lineBuffer, 0, effectiveEnd, baseSnapshotGen, target)
                            when (result.status) {
                                DeltaApplyStatus.APPLIED -> {
                                    replayedCount++
                                    result.generation?.let { gen ->
                                        if (gen > maxSeenGeneration) maxSeenGeneration = gen
                                    }
                                }
                                DeltaApplyStatus.SKIPPED_STALE -> skippedStaleCount++
                                DeltaApplyStatus.MALFORMED -> hadMalformedLine = true
                            }
                        }
                        lineLength = 0
                    } else {
                        if (lineLength == lineBuffer.size) {
                            val nextSize = (lineBuffer.size * 2).coerceAtMost(maxDeltaLogBytes)
                            lineBuffer = lineBuffer.copyOf(nextSize)
                        }
                        lineBuffer[lineLength++] = b
                    }
                }
            }
        }

        if (totalBytesRead == 0L) {
            return DeltaReplayResult.Empty
        }

        if (lineLength > 0) {
            val effectiveEnd = if (lineBuffer[lineLength - 1] == '\r'.code.toByte()) {
                lineLength - 1
            } else {
                lineLength
            }
            if (effectiveEnd > 0) {
                val result = tryApplyDeltaLine(lineBuffer, 0, effectiveEnd, baseSnapshotGen, target)
                when (result.status) {
                    DeltaApplyStatus.APPLIED -> {
                        replayedCount++
                        result.generation?.let { gen ->
                            if (gen > maxSeenGeneration) maxSeenGeneration = gen
                        }
                    }
                    DeltaApplyStatus.SKIPPED_STALE -> skippedStaleCount++
                    DeltaApplyStatus.MALFORMED -> hadMalformedLine = true
                }
            } else {
                hadMalformedLine = true
            }
        }

        return DeltaReplayResult.Replayed(
            replayedCount = replayedCount,
            skippedStaleCount = skippedStaleCount,
            bytesRead = totalBytesRead.toInt(),
            maxSeenGeneration = maxSeenGeneration,
            hadMalformedLine = hadMalformedLine,
            missingTrailingNewline = lastByte != '\n'.code
        )
    }

    private fun tryApplyDeltaLine(
        rawBytes: ByteArray,
        start: Int,
        end: Int,
        baseSnapshotGen: Long,
        target: MutableMap<String, RemoteCommandRecord>
    ): DeltaApplyResult {
        val line = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(rawBytes, start, end - start))
                .toString()
        } catch (_: CharacterCodingException) {
            return DeltaApplyResult(DeltaApplyStatus.MALFORMED)
        }
        val entry = try {
            deltaJson.decodeFromString<JournalDeltaEntry>(line)
        } catch (_: IllegalArgumentException) {
            return DeltaApplyResult(DeltaApplyStatus.MALFORMED)
        }
        val entryGen = entry.gen
        if (entryGen != null && (entryGen <= 0L || entryGen >= Long.MAX_VALUE)) {
            return DeltaApplyResult(DeltaApplyStatus.MALFORMED)
        }
        if (baseSnapshotGen > 0L && (entryGen == null || entryGen <= baseSnapshotGen)) {
            return DeltaApplyResult(DeltaApplyStatus.SKIPPED_STALE)
        }
        return when (entry.op) {
            DELTA_OP_PUT -> {
                val record = entry.record ?: return DeltaApplyResult(DeltaApplyStatus.MALFORMED)
                target[entry.id] = record
                DeltaApplyResult(DeltaApplyStatus.APPLIED, entryGen)
            }
            DELTA_OP_REMOVE -> {
                target.remove(entry.id)
                DeltaApplyResult(DeltaApplyStatus.APPLIED, entryGen)
            }
            else -> DeltaApplyResult(DeltaApplyStatus.MALFORMED)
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
                        val targetSnapshotGen = nextSnapshotGeneration()
                        val snapshot = encodeSnapshot(targetSnapshotGen, _records.value)
                        fileIo.writeSnapshot(targetFile, snapshot)
                        snapshotGen = targetSnapshotGen
                        writeGen = nextGeneration(targetSnapshotGen)
                        val cleared = releaseDeltaLogAfterCompaction(deltaLog)
                        if (cleared) {
                            deltaEntryCount = 0
                            deltaByteCount = 0
                            prependNewlineBeforeNextAppend = false
                            forceCompactAfterNextAppend = false
                            hasUnflushedDelta = false
                        } else {
                            forceCompactAfterNextAppend = true
                            Log.w(LOG_TAG, "Failed to delete delta log after flush compaction: ${deltaLog.name}")
                            // Keep hasUnflushedDelta intact until the sidecar delta log is confirmed removed.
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
                    if (!forceCompactAfterNextAppend) {
                        hasUnflushedDelta = false
                    }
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
        val targetSnapshotGen = nextSnapshotGeneration()
        val snapshot = encodeSnapshot(targetSnapshotGen, next)
        val serializeNanos = System.nanoTime() - serializeStart

        val flushStart = System.nanoTime()
        fileIo.writeSnapshot(targetFile, snapshot)
        snapshotGen = targetSnapshotGen
        writeGen = nextGeneration(targetSnapshotGen)
        val cleared = releaseDeltaLogAfterCompaction(deltaLog)
        val flushNanos = System.nanoTime() - flushStart

        _records.value = next
        if (cleared) {
            deltaEntryCount = 0
            deltaByteCount = 0
            prependNewlineBeforeNextAppend = false
            forceCompactAfterNextAppend = false
            hasUnflushedDelta = false
        } else {
            Log.w(LOG_TAG, "Failed to delete delta log after removeRemotes: ${deltaLog.name}")
            // Generation bump prevents pre-snapshot delta lines from resurrecting removed IDs;
            // still append remove tombstones when possible as defense-in-depth.
            for (removedId in removedIds) {
                val tombstone = deltaJson.encodeToString(
                    JournalDeltaEntry(op = DELTA_OP_REMOVE, id = removedId, gen = writeGen)
                )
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
            val targetSnapshotGen = nextSnapshotGeneration()
            val payload = encodeSnapshot(targetSnapshotGen, next)
            val serializeNanos = System.nanoTime() - serializeStart

            val flushStart = System.nanoTime()
            fileIo.writeSnapshot(targetFile, payload)
            snapshotGen = targetSnapshotGen
            writeGen = nextGeneration(targetSnapshotGen)
            val needsDelete = deltaEntryCount > 0 || deltaLog.exists()
            val cleared = if (needsDelete) fileIo.deleteDeltaLog(deltaLog) else true
            if (needsDelete) {
                if (cleared) {
                    deltaEntryCount = 0
                    deltaByteCount = 0
                    prependNewlineBeforeNextAppend = false
                    forceCompactAfterNextAppend = false
                } else {
                    forceCompactAfterNextAppend = true
                    Log.w(LOG_TAG, "Failed to delete delta log after full snapshot write: ${deltaLog.name}")
                }
            }
            val flushNanos = System.nanoTime() - flushStart

            if (cleared) {
                hasUnflushedDelta = false
            }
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
            JournalDeltaEntry(op = DELTA_OP_PUT, id = id, record = value, gen = writeGen)
        } else {
            JournalDeltaEntry(op = DELTA_OP_REMOVE, id = id, gen = writeGen)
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
                val targetSnapshotGen = nextSnapshotGeneration()
                val snapshot = encodeSnapshot(targetSnapshotGen, next)
                totalSerializeNanos += System.nanoTime() - compactSerializeStart
                if (onWriteSample != null) {
                    totalPayloadBytes += utf8ByteLength(snapshot)
                }

                val compactFlushStart = System.nanoTime()
                fileIo.writeSnapshot(targetFile, snapshot)
                snapshotGen = targetSnapshotGen
                writeGen = nextGeneration(targetSnapshotGen)
                val cleared = releaseDeltaLogAfterCompaction(deltaLog)
                totalFlushNanos += System.nanoTime() - compactFlushStart

                if (cleared) {
                    deltaEntryCount = 0
                    deltaByteCount = 0
                    forceCompactAfterNextAppend = false
                    hasUnflushedDelta = false
                } else {
                    forceCompactAfterNextAppend = true
                    Log.w(LOG_TAG, "Failed to delete delta log after compaction: ${deltaLog.name}")
                    // Keep hasUnflushedDelta true until the sidecar delta log is confirmed removed.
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
        const val DEFAULT_MAX_DELTA_LOG_BYTES = 8 * 1024 * 1024
        const val DEFAULT_MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024
        const val DEFAULT_SYNC_DEBOUNCE_MS = 1_500L

        fun create(
            file: File? = null,
            persistenceMode: CommandJournalPersistenceMode = CommandJournalPersistenceMode.APPEND_LOG_WITH_COMPACTION,
            compactionEntryThreshold: Int = DEFAULT_COMPACTION_ENTRY_THRESHOLD,
            compactionByteThreshold: Int = DEFAULT_COMPACTION_BYTE_THRESHOLD,
            fileIo: CommandJournalFileIo = CommandJournalFileIo.Default,
            onWriteSample: ((CommandJournalWriteSample) -> Unit)? = null,
            syncScope: CoroutineScope? = null,
            syncDebounceMs: Long = DEFAULT_SYNC_DEBOUNCE_MS,
            maxDeltaLogBytes: Int = DEFAULT_MAX_DELTA_LOG_BYTES,
            maxSnapshotBytes: Int = DEFAULT_MAX_SNAPSHOT_BYTES
        ): RemoteCommandJournal = RemoteCommandJournal(
            file = file,
            persistenceMode = persistenceMode,
            compactionEntryThreshold = compactionEntryThreshold,
            compactionByteThreshold = compactionByteThreshold,
            fileIo = fileIo,
            onWriteSample = onWriteSample,
            syncScope = syncScope,
            syncDebounceMs = syncDebounceMs,
            maxDeltaLogBytes = maxDeltaLogBytes,
            maxSnapshotBytes = maxSnapshotBytes
        )
    }
}
