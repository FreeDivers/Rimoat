package org.qinyan.rimoat.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
