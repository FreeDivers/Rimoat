package org.qinyan.rimoat.data

import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.ErrorAction
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextArgumentException
import org.qinyan.rimoat.i18n.UiTextCarryable
import org.qinyan.rimoat.i18n.requireUiText
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.util.UUID

/** Portable widget shortcut reference inside backup snapshots (independent of Android AppWidget IDs). */
@Serializable
data class WidgetShortcutSnapshot(
    val remoteId: String,
    val buttonId: String,
    val timerMinutes: Int? = null
)

/** Portable desktop widget binding snapshot stored optionally in v2 backups for cross-device transfer. */
@Serializable
data class WidgetBindingSnapshot(
    val kind: String,
    val remoteId: String = "",
    val shortcuts: List<WidgetShortcutSnapshot> = emptyList(),
    val arrangement: String = "GRID"
)

@Serializable
data class RemoteBackup(
    val format: String = "rimoat.backup",
    // Version 2 remains readable by older releases; additive fields are optional with defaults.
    val version: Int = 2,
    val exportedAt: Long = System.currentTimeMillis(),
    val remotes: List<RemoteProfile>,
    val rooms: List<String> = emptyList(),
    val preferences: PortablePreferences? = null,
    val widgetBindings: List<WidgetBindingSnapshot> = emptyList()
)

/** Only portable appearance and control choices; never device bindings, authorizations or Android AppWidget IDs. */
@Serializable
data class PortablePreferences(
    val dynamicColors: Boolean? = null,
    val pureBlack: Boolean? = null,
    val volumeKeyMapping: Boolean? = null,
    val homeCardSubtitleMode: HomeCardSubtitleMode? = null,
    val touchpadEnabledRemoteIds: Set<String> = emptySet()
) {
    fun hasAny(): Boolean =
        dynamicColors != null ||
            pureBlack != null ||
            volumeKeyMapping != null ||
            homeCardSubtitleMode != null ||
            touchpadEnabledRemoteIds.isNotEmpty()
}

enum class ImportMode { MERGE, COPIES }
enum class ConflictChoice { KEEP, OVERWRITE, COPY }
data class ImportDocument(
    val backup: RemoteBackup,
    val skippedSignals: List<SkippedIrSignal> = emptyList(),
    val suggestedApplianceType: ApplianceType? = null
) {
    /** Returns a copy of this import document with all profiles reassigned to [applianceType]. */
    fun withApplianceType(applianceType: ApplianceType): ImportDocument = copy(
        backup = backup.copy(
            remotes = backup.remotes.map { profile ->
                profile.copy(
                    applianceType = applianceType,
                    category = applianceType.category,
                    useStaticAcButtons = if (profile.acProtocolId == null) {
                        applianceType == ApplianceType.AC
                    } else {
                        profile.useStaticAcButtons
                    }
                )
            }
        )
    )
}
data class SkippedIrSignal(val name: String, val protocol: String)
/** Added includes copies. Skipped counts only local remotes kept during conflict resolution. */
data class ImportSummary(
    val added: Int,
    val conflicts: Int,
    val skipped: Int,
    val overwritten: Int,
    val copied: Int = conflicts - skipped - overwritten
) {
    val newRemotes: Int get() = added - copied
    val kept: Int get() = skipped
    val written: Int get() = added + overwritten
}

data class BackupImportResult(
    val summary: ImportSummary,
    val roomsAdded: Int,
    val preferencesApplied: Boolean,
    val importedRemoteIdMap: Map<String, String> = emptyMap()
)

/** Self-contained import completion snapshot for restoring portable widget bindings without retaining full IR payloads. */
data class CompletedBackupImport(
    val sequence: Long,
    val widgetBindings: List<WidgetBindingSnapshot>,
    val importedRemoteIdMap: Map<String, String>
)

fun importSummary(backup: RemoteBackup, existing: Set<String>, choices: Map<String, ConflictChoice>): ImportSummary =
    BackupImportPlan(backup.remotes, existing, choices).summary

internal enum class PlannedImportAction { ADD, COPY, OVERWRITE }

internal data class MaterializedImportItem(
    val profile: RemoteProfile,
    val action: PlannedImportAction,
    val sourceId: String = profile.id
)

/** Preview and persistence share decisions. Only a write allocates IDs or localizes copy names. */
internal class BackupImportPlan(
    profiles: List<RemoteProfile>,
    existingIds: Set<String>,
    choices: Map<String, ConflictChoice>,
    private val copyAll: Boolean = false
) {
    private enum class Action { ADD, COPY, KEEP, OVERWRITE }

    private val steps = profiles.map { profile ->
        val action = when {
            copyAll -> Action.COPY
            profile.id !in existingIds -> Action.ADD
            else -> when (choices[profile.id] ?: ConflictChoice.KEEP) {
                ConflictChoice.KEEP -> Action.KEEP
                ConflictChoice.COPY -> Action.COPY
                ConflictChoice.OVERWRITE -> Action.OVERWRITE
            }
        }
        profile to action
    }

    val summary = ImportSummary(
        added = steps.count { it.second == Action.ADD || it.second == Action.COPY },
        conflicts = profiles.count { it.id in existingIds },
        skipped = steps.count { it.second == Action.KEEP },
        overwritten = steps.count { it.second == Action.OVERWRITE },
        copied = steps.count { it.second == Action.COPY }
    )

    fun keptSourceIds(): Set<String> =
        steps.filter { it.second == Action.KEEP }.mapTo(HashSet()) { it.first.id }

    fun materializeDetailed(): List<MaterializedImportItem> = steps.mapNotNull { (profile, action) ->
        when (action) {
            Action.KEEP -> null
            Action.ADD -> MaterializedImportItem(profile, PlannedImportAction.ADD, sourceId = profile.id)
            Action.OVERWRITE -> MaterializedImportItem(profile, PlannedImportAction.OVERWRITE, sourceId = profile.id)
            Action.COPY -> {
                val suffix = AppStrings.get(R.string.msg_copy_suffix)
                val limit = if (copyAll) minOf(95, 100 - suffix.length) else 100 - suffix.length
                val copied = profile.copy(
                    id = UUID.randomUUID().toString(),
                    name = profile.name.take(limit) + suffix,
                    lastUsedAt = 0
                )
                MaterializedImportItem(copied, PlannedImportAction.COPY, sourceId = profile.id)
            }
        }
    }

    fun materialize(): List<RemoteProfile> = materializeDetailed().map { it.profile }
}

/**
 * Maps each imported source remote ID to its committed target remote ID.
 * ADD and OVERWRITE map to themselves, COPY (including copyAll) maps to the new UUID,
 * and KEEP entries are omitted because they were not materialized.
 */
internal fun buildImportedRemoteIdMap(
    materialized: List<MaterializedImportItem>
): Map<String, String> = buildMap {
    for (item in materialized) {
        if (!RemoteBackupCodec.isValidRemoteId(item.sourceId)) continue
        if (!RemoteBackupCodec.isValidRemoteId(item.profile.id)) continue
        put(item.sourceId, item.profile.id)
    }
}

internal data class PortablePreferenceDiff(
    val previous: PortablePreferences,
    val applied: PortablePreferences,
    val appliedPatch: PortablePreferencePatch,
    val touchpadChanged: Boolean
)

/**
 * Computes only the preference fields that actually differ from [current].
 * Incoming non-empty touchpad IDs are merged with [current] rather than replacing local bindings.
 */
internal fun diffPortablePreferences(
    current: PortablePreferences,
    selected: PortablePreferences?
): PortablePreferenceDiff? {
    if (selected == null || !selected.hasAny()) return null
    val dynamicChanged = selected.dynamicColors != null && selected.dynamicColors != current.dynamicColors
    val pureBlackChanged = selected.pureBlack != null && selected.pureBlack != current.pureBlack
    val volumeChanged = selected.volumeKeyMapping != null && selected.volumeKeyMapping != current.volumeKeyMapping
    val subtitleChanged = selected.homeCardSubtitleMode != null &&
        selected.homeCardSubtitleMode != current.homeCardSubtitleMode
    val mergedTouchpad = if (selected.touchpadEnabledRemoteIds.isNotEmpty()) {
        (current.touchpadEnabledRemoteIds + selected.touchpadEnabledRemoteIds).toSet()
    } else {
        current.touchpadEnabledRemoteIds
    }
    val touchpadChanged = selected.touchpadEnabledRemoteIds.isNotEmpty() &&
        mergedTouchpad != current.touchpadEnabledRemoteIds
    if (!dynamicChanged && !pureBlackChanged && !volumeChanged && !subtitleChanged && !touchpadChanged) {
        return null
    }
    val previous = PortablePreferences(
        dynamicColors = if (dynamicChanged) current.dynamicColors else null,
        pureBlack = if (pureBlackChanged) current.pureBlack else null,
        volumeKeyMapping = if (volumeChanged) current.volumeKeyMapping else null,
        homeCardSubtitleMode = if (subtitleChanged) current.homeCardSubtitleMode else null,
        touchpadEnabledRemoteIds = if (touchpadChanged) current.touchpadEnabledRemoteIds else emptySet()
    )
    val applied = PortablePreferences(
        dynamicColors = if (dynamicChanged) selected.dynamicColors else null,
        pureBlack = if (pureBlackChanged) selected.pureBlack else null,
        volumeKeyMapping = if (volumeChanged) selected.volumeKeyMapping else null,
        homeCardSubtitleMode = if (subtitleChanged) selected.homeCardSubtitleMode else null,
        touchpadEnabledRemoteIds = if (touchpadChanged) mergedTouchpad else emptySet()
    )
    val appliedPatch = PortablePreferencePatch(
        dynamicColors = if (dynamicChanged) selected.dynamicColors else null,
        pureBlack = if (pureBlackChanged) selected.pureBlack else null,
        volumeKeyMapping = if (volumeChanged) selected.volumeKeyMapping else null,
        homeCardSubtitleMode = if (subtitleChanged) selected.homeCardSubtitleMode else null,
        touchpadEnabledRemoteIds = if (touchpadChanged) mergedTouchpad else null
    )
    return PortablePreferenceDiff(
        previous = previous,
        applied = applied,
        appliedPatch = appliedPatch,
        touchpadChanged = touchpadChanged
    )
}

@Serializable
data class OverwrittenRemoteUndoEntry(
    val id: String,
    val beforeName: String,
    val beforeFingerprint: String,
    val afterName: String,
    val afterFingerprint: String,
    val beforeAvailable: Boolean = true,
    val afterCategory: DeviceCategory? = null
)

@Serializable
data class AddedRemoteUndoEntry(
    val id: String,
    val name: String,
    val room: String = "",
    val wasCopy: Boolean = false,
    val committedFingerprint: String,
    val category: DeviceCategory? = null
)

@Serializable
data class BackupImportUndoRecord(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val transactionId: String,
    val committedAt: Long,
    val overwrittenRemotes: List<OverwrittenRemoteUndoEntry> = emptyList(),
    val addedRemotes: List<AddedRemoteUndoEntry> = emptyList(),
    val addedRooms: List<String> = emptyList(),
    val previousPreferences: PortablePreferences? = null,
    val appliedPreferences: PortablePreferences? = null,
    val keptCount: Int = 0,
    val touchpadPreferencesChanged: Boolean = false
) {
    fun includesTouchpadPreferences(): Boolean =
        touchpadPreferencesChanged || appliedPreferences?.touchpadEnabledRemoteIds?.isNotEmpty() == true

    fun hasPreferenceChanges(): Boolean =
        touchpadPreferencesChanged || appliedPreferences?.hasAny() == true

    fun hasRecordedChanges(): Boolean =
        overwrittenRemotes.isNotEmpty() ||
            addedRemotes.isNotEmpty() ||
            addedRooms.isNotEmpty() ||
            hasPreferenceChanges()

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
internal data class RecoverySnapshotDocument(
    val format: String = "rimoat.backup",
    val version: Int = 2,
    val exportedAt: Long = System.currentTimeMillis(),
    val remotes: List<RemoteProfile>,
    val rooms: List<String> = emptyList(),
    val preferences: PortablePreferences? = null,
    val widgetBindings: List<WidgetBindingSnapshot> = emptyList(),
    val undoRecord: BackupImportUndoRecord? = null
) {
    fun toRemoteBackup(): RemoteBackup = RemoteBackup(
        format = format,
        version = version,
        exportedAt = exportedAt,
        remotes = remotes,
        rooms = rooms,
        preferences = preferences,
        widgetBindings = widgetBindings
    )
}

enum class UndoPreferenceField {
    DYNAMIC_COLORS,
    PURE_BLACK,
    VOLUME_KEY_MAPPING,
    HOME_CARD_SUBTITLE_MODE,
    TOUCHPAD_ENABLED_REMOTE_IDS
}

enum class BackupImportUndoConflictKind {
    OVERWRITTEN_REMOTE_EDITED,
    OVERWRITTEN_REMOTE_DELETED,
    OVERWRITTEN_BEFORE_UNAVAILABLE,
    ADDED_REMOTE_EDITED,
    ADDED_REMOTE_DELETED,
    ID_COLLISION,
    UNREADABLE_CURRENT_RECORD,
    ROOM_IN_USE,
    ROOM_ALREADY_REMOVED,
    PREFERENCE_CHANGED
}

data class BackupImportUndoConflict(
    val kind: BackupImportUndoConflictKind,
    val remoteId: String? = null,
    val displayName: String? = null,
    val roomName: String? = null,
    val preferenceField: UndoPreferenceField? = null
)

sealed interface BackupImportUndoStatus {
    data object None : BackupImportUndoStatus

    data class Available(
        val transactionId: String,
        val committedAt: Long,
        val overwrittenCount: Int,
        val addedCount: Int,
        val copiedCount: Int,
        val addedRoomCount: Int,
        val preferencesChanged: Boolean
    ) : BackupImportUndoStatus

    data class LegacyUnscoped(val snapshotAt: Long) : BackupImportUndoStatus

    data object Corrupted : BackupImportUndoStatus

    data object UncommittedOrMismatched : BackupImportUndoStatus
}

sealed interface BackupImportUndoPreview {
    data object None : BackupImportUndoPreview

    data class LegacyUnscoped(
        val snapshotAt: Long,
        val snapshotRemoteCount: Int,
        val snapshotRoomCount: Int
    ) : BackupImportUndoPreview

    data class Corrupted(val detail: UiText) : BackupImportUndoPreview

    data object UncommittedOrMismatched : BackupImportUndoPreview

    data class Ready(
        val transactionId: String,
        val committedAt: Long,
        val remotesToRestore: List<RemoteProfile>,
        val remotesToRemove: List<AddedRemoteUndoEntry>,
        val roomsToRemove: List<String>,
        val preferencesToRestore: PortablePreferences?,
        val restoredPreferenceFields: List<UndoPreferenceField>,
        val conflicts: List<BackupImportUndoConflict>,
        val expectedCommittedFingerprints: Map<String, String>
    ) : BackupImportUndoPreview {
        val addedToRemoveCount: Int get() = remotesToRemove.count { !it.wasCopy }
        val copiedToRemoveCount: Int get() = remotesToRemove.count { it.wasCopy }
        val canCommit: Boolean
            get() = remotesToRestore.isNotEmpty() ||
                remotesToRemove.isNotEmpty() ||
                roomsToRemove.isNotEmpty() ||
                restoredPreferenceFields.isNotEmpty() ||
                preferencesToRestore?.hasAny() == true

        fun matchesActionScope(other: Ready): Boolean =
            transactionId == other.transactionId &&
                remotesToRestore.map { it.id }.toSet() == other.remotesToRestore.map { it.id }.toSet() &&
                remotesToRemove.map { it.id }.toSet() == other.remotesToRemove.map { it.id }.toSet() &&
                roomsToRemove.toSet() == other.roomsToRemove.toSet() &&
                preferencesToRestore == other.preferencesToRestore &&
                restoredPreferenceFields.toSet() == other.restoredPreferenceFields.toSet() &&
                expectedCommittedFingerprints == other.expectedCommittedFingerprints

        internal fun toRestorePreferencePatch(): PortablePreferencePatch? {
            val prefs = preferencesToRestore ?: return null
            val includeTouchpad = UndoPreferenceField.TOUCHPAD_ENABLED_REMOTE_IDS in restoredPreferenceFields
            return PortablePreferencePatch(
                dynamicColors = prefs.dynamicColors,
                pureBlack = prefs.pureBlack,
                volumeKeyMapping = prefs.volumeKeyMapping,
                homeCardSubtitleMode = prefs.homeCardSubtitleMode,
                touchpadEnabledRemoteIds = if (includeTouchpad) prefs.touchpadEnabledRemoteIds else null
            ).takeIf { it.hasAny() }
        }
    }
}

data class BackupImportUndoResult(
    val transactionId: String,
    val remotesRestored: Int,
    val addedRemotesRemoved: Int,
    val copiedRemotesRemoved: Int,
    val roomsRemoved: Int,
    val preferencesRestored: Boolean,
    val restoredPreferenceFields: List<UndoPreferenceField>,
    val skippedConflicts: List<BackupImportUndoConflict>
) {
    val totalRemotesRemoved: Int get() = addedRemotesRemoved + copiedRemotesRemoved
    val totalChangesApplied: Int
        get() = remotesRestored + totalRemotesRemoved + roomsRemoved + if (preferencesRestored) 1 else 0
}

data class ValidatedBackupExport(
    val text: String,
    val utf8ByteCount: Int,
    val backup: RemoteBackup
)

enum class UnreadableRecordSource { DATABASE, LEGACY_FILE }

data class UnreadableRemoteRecord(
    val id: String,
    val displayName: String? = null,
    val source: UnreadableRecordSource = UnreadableRecordSource.DATABASE
)

/** Explicit scope for external backup export and narrowed recovery/batch exports. */
sealed interface BackupExportScope {
    val includePreferences: Boolean

    data class Full(override val includePreferences: Boolean = true) : BackupExportScope

    data class SingleRemote(
        val remoteId: String,
        override val includePreferences: Boolean = false
    ) : BackupExportScope

    data class Room(
        val room: String,
        override val includePreferences: Boolean = false,
        val allowIncompleteStorage: Boolean = false
    ) : BackupExportScope

    data class Subset(
        val remoteIds: List<String>,
        val rooms: List<String>,
        override val includePreferences: Boolean = false,
        val allowIncompleteStorage: Boolean = false
    ) : BackupExportScope
}

sealed interface BackupExportIssue {
    data class UnreadableRecords(
        val records: List<UnreadableRemoteRecord>,
        val readableCount: Int
    ) : BackupExportIssue {
        val unreadableCount: Int get() = records.size
    }

    data class TooManyRemotes(
        val actualCount: Int,
        val maxCount: Int = RemoteBackupCodec.MAX_PROFILES
    ) : BackupExportIssue

    data class TooManyRooms(
        val actualCount: Int,
        val maxCount: Int = RemoteBackupCodec.MAX_ROOMS,
        val usedRoomCount: Int
    ) : BackupExportIssue

    data class PayloadTooLarge(
        val actualBytes: Int,
        val maxBytes: Int = RemoteBackupCodec.MAX_BYTES,
        val oversizedRemoteIds: List<String> = emptyList()
    ) : BackupExportIssue

    data class InvalidContent(
        val detail: UiText
    ) : BackupExportIssue
}

enum class BackupExportOptionKind {
    BATCH_PART,
    OMIT_UNUSED_ROOMS,
    BY_ROOM,
    READABLE_SUBSET
}

data class BackupExportOption(
    val id: String,
    val kind: BackupExportOptionKind,
    val scope: BackupExportScope,
    val suggestedFileName: String,
    val remoteCount: Int,
    val roomCount: Int,
    val estimatedBytes: Int,
    val partIndex: Int? = null,
    val partTotal: Int? = null,
    val roomName: String? = null,
    val includesPreferences: Boolean = false,
    val unreadableExcludedCount: Int = 0
)

sealed interface BackupExportPreflight {
    data class Ready(val export: ValidatedBackupExport) : BackupExportPreflight

    data class Blocked(
        val requestedScope: BackupExportScope,
        val summary: UiText,
        val issues: List<BackupExportIssue>,
        val options: List<BackupExportOption>,
        val unreadableRecords: List<UnreadableRemoteRecord> = emptyList(),
        val oversizedRemoteNames: List<String> = emptyList(),
        val readableRemoteCount: Int = 0
    ) : BackupExportPreflight
}

class BackupExportBlockedException(
    val blocked: BackupExportPreflight.Blocked,
    cause: Throwable? = null
) : IllegalStateException(cause), UiTextCarryable {
    override val uiText: UiText get() = blocked.summary
    override val action: ErrorAction? = null
}

/** Validate the whole document before the repository writes any files. */
object RemoteBackupCodec {
    const val MAX_BYTES = 8 * 1024 * 1024
    const val MAX_PROFILES = 500
    const val MAX_ROOMS = 500
    const val MAX_WIDGET_BINDINGS = 200
    private const val MAX_WIDGET_SHORTCUTS = 12
    private const val MAX_PANEL_LAYOUT_KEYS = 512
    private const val MAX_PANEL_LAYOUT_JSON_BYTES = 1024 * 1024
    private const val MAX_VERIFIED_FUNCTIONS = 512
    private const val MAX_VERIFIED_FUNCTIONS_JSON_BYTES = 512 * 1024
    private const val MAX_SOURCE_REMOTE_ID_LENGTH = 128
    private const val MAX_BRAND_LENGTH = 100
    private const val MAX_BUTTON_LABEL_LENGTH = 100
    private const val MAX_BUTTON_METADATA_LENGTH = 128
    private const val MAX_CATALOG_TEMPERATURE_LENGTH = 32
    private const val MAX_RAW_PULSES = 20_000
    private const val MAX_RAW_TOTAL_DURATION_US = 2_000_000L
    private const val MAX_JSON_NESTING_DEPTH = 64
    private val REMOTE_ID_PATTERN = Regex("[A-Za-z0-9_-]{1,128}")
    internal fun isValidRemoteId(id: String): Boolean = id.matches(REMOTE_ID_PATTERN)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val snapshotJson = Json(json) { prettyPrint = false }
    fun encode(profiles: List<RemoteProfile>): String = encode(RemoteBackup(remotes = profiles))
    fun encode(backup: RemoteBackup): String = json.encodeToString(RemoteBackup.serializer(), backup)

    /**
     * Encode an external backup and validate it against the same rules used by [decodeBackup],
     * including profile count, room count, per-profile constraints, UTF-8 byte count, and round-trip decode.
     */
    fun encodeValidatedExport(backup: RemoteBackup): ValidatedBackupExport {
        validateBackup(backup)
        val encoded = encode(backup)
        val bytes = encoded.toByteArray(Charsets.UTF_8)
        requireUiText(bytes.size <= MAX_BYTES, R.string.msg_backup_split_needed)
        val decoded = verifyExternalBackupPayload(encoded)
        return ValidatedBackupExport(
            text = encoded,
            utf8ByteCount = bytes.size,
            backup = decoded
        )
    }

    /** Verify serialized external backup text through the official import decoder before writing. */
    fun verifyExternalBackupPayload(text: String): RemoteBackup {
        val bytes = text.toByteArray(Charsets.UTF_8)
        requireUiText(bytes.size <= MAX_BYTES, R.string.msg_backup_too_large)
        val decoded = decodeBackup(text)
        validateBackup(decoded)
        return decoded
    }

    internal fun encodedSingleProfileBackupUtf8Size(profile: RemoteProfile): Int =
        encode(
            RemoteBackup(
                remotes = listOf(profile),
                rooms = listOf(profile.room).filter { it.isNotBlank() }
            )
        ).toByteArray(Charsets.UTF_8).size

    // Internal snapshots cover the entire local library, not a single external import.
    @androidx.annotation.VisibleForTesting
    fun encodeRecoverySnapshot(backup: RemoteBackup): String =
        snapshotJson.encodeToString(RemoteBackup.serializer(), backup)

    internal fun decodeRecoverySnapshot(text: String): RemoteBackup =
        decodeRecoverySnapshotDocument(text).toRemoteBackup()

    internal fun encodeRecoverySnapshotDocument(document: RecoverySnapshotDocument): String =
        snapshotJson.encodeToString(RecoverySnapshotDocument.serializer(), document)

    internal fun validateRecoverySnapshotDocument(document: RecoverySnapshotDocument) {
        validateContents(document.toRemoteBackup())
        document.undoRecord?.let { validateUndoRecord(document, it) }
    }

    private fun ensureJsonNestingWithinLimit(
        text: String,
        failureRes: Int = R.string.msg_backup_format_unsupported,
        maxDepth: Int = MAX_JSON_NESTING_DEPTH
    ) {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in 0 until text.length) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    requireUiText(depth <= maxDepth, failureRes)
                }
                '}', ']' -> if (depth > 0) depth--
            }
        }
    }

    internal fun decodeRecoverySnapshotDocument(text: String): RecoverySnapshotDocument {
        val document = try {
            ensureJsonNestingWithinLimit(text, failureRes = R.string.backup_undo_snapshot_corrupted)
            snapshotJson.decodeFromString(RecoverySnapshotDocument.serializer(), text)
        } catch (e: UiTextArgumentException) {
            throw e
        } catch (e: SerializationException) {
            throw UiTextArgumentException(UiText.Resource(R.string.backup_undo_snapshot_corrupted), e)
        } catch (e: IllegalArgumentException) {
            throw UiTextArgumentException(UiText.Resource(R.string.backup_undo_snapshot_corrupted), e)
        }
        validateRecoverySnapshotDocument(document)
        return document
    }

    internal fun profileUndoFingerprint(profile: RemoteProfile): String {
        val canonical = profile.copy(lastUsedAt = 0L)
        val encoded = snapshotJson.encodeToString(RemoteProfile.serializer(), canonical)
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun validateUndoRecord(document: RecoverySnapshotDocument, record: BackupImportUndoRecord) {
        val idPattern = Regex("[A-Za-z0-9_-]{1,128}")
        requireUiText(
            record.schemaVersion == BackupImportUndoRecord.CURRENT_SCHEMA_VERSION,
            R.string.backup_undo_snapshot_corrupted
        )
        requireUiText(
            record.transactionId.isNotBlank() && record.transactionId.length <= 128 && record.committedAt > 0L,
            R.string.backup_undo_snapshot_corrupted
        )
        requireUiText(record.hasRecordedChanges(), R.string.backup_undo_snapshot_corrupted)

        val overwrittenIds = record.overwrittenRemotes.map { it.id }
        val addedIds = record.addedRemotes.map { it.id }
        requireUiText(
            overwrittenIds.distinct().size == overwrittenIds.size &&
                addedIds.distinct().size == addedIds.size &&
                overwrittenIds.none { it in addedIds.toSet() },
            R.string.backup_undo_snapshot_corrupted
        )

        val snapshotRemotesById = document.remotes.associateBy { it.id }
        for (entry in record.overwrittenRemotes) {
            requireUiText(
                entry.id.matches(idPattern) &&
                    entry.beforeName.isNotBlank() &&
                    entry.afterName.isNotBlank() &&
                    entry.afterFingerprint.isNotBlank(),
                R.string.backup_undo_snapshot_corrupted
            )
            if (entry.beforeAvailable) {
                val beforeProfile = snapshotRemotesById[entry.id]
                requireUiText(
                    beforeProfile != null &&
                        entry.beforeFingerprint.isNotBlank() &&
                        profileUndoFingerprint(beforeProfile) == entry.beforeFingerprint,
                    R.string.backup_undo_snapshot_corrupted
                )
            }
        }
        for (entry in record.addedRemotes) {
            requireUiText(
                entry.id.matches(idPattern) &&
                    entry.name.isNotBlank() &&
                    entry.name.length <= 100 &&
                    entry.room.length <= 60 &&
                    entry.committedFingerprint.isNotBlank(),
                R.string.backup_undo_snapshot_corrupted
            )
        }
        requireUiText(
            record.addedRooms.all { it.isNotBlank() && it.length <= 60 } &&
                record.addedRooms.distinct().size == record.addedRooms.size,
            R.string.backup_undo_snapshot_corrupted
        )

        val prevPrefs = record.previousPreferences
        val appliedPrefs = record.appliedPreferences
        val includesTouchpad = record.includesTouchpadPreferences()
        if (prevPrefs != null || appliedPrefs != null || record.touchpadPreferencesChanged) {
            requireUiText(
                prevPrefs != null && appliedPrefs != null && record.hasPreferenceChanges(),
                R.string.backup_undo_snapshot_corrupted
            )
            val prev = checkNotNull(prevPrefs)
            val applied = checkNotNull(appliedPrefs)
            requireUiText(
                (prev.dynamicColors != null) == (applied.dynamicColors != null) &&
                    (prev.dynamicColors == null || prev.dynamicColors != applied.dynamicColors) &&
                    (prev.pureBlack != null) == (applied.pureBlack != null) &&
                    (prev.pureBlack == null || prev.pureBlack != applied.pureBlack) &&
                    (prev.volumeKeyMapping != null) == (applied.volumeKeyMapping != null) &&
                    (prev.volumeKeyMapping == null || prev.volumeKeyMapping != applied.volumeKeyMapping) &&
                    (prev.homeCardSubtitleMode != null) == (applied.homeCardSubtitleMode != null) &&
                    (prev.homeCardSubtitleMode == null || prev.homeCardSubtitleMode != applied.homeCardSubtitleMode) &&
                    if (includesTouchpad) {
                        prev.touchpadEnabledRemoteIds != applied.touchpadEnabledRemoteIds &&
                            prev.touchpadEnabledRemoteIds.all(::isValidRemoteId) &&
                            applied.touchpadEnabledRemoteIds.all(::isValidRemoteId)
                    } else {
                        prev.touchpadEnabledRemoteIds.isEmpty() && applied.touchpadEnabledRemoteIds.isEmpty()
                    },
                R.string.backup_undo_snapshot_corrupted
            )
        }
    }

    fun decode(text: String): List<RemoteProfile> = decodeBackup(text).remotes
    fun decodeBackup(text: String): RemoteBackup {
        requireUiText(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES, R.string.msg_backup_too_large)
        val payload = text.removePrefix("\uFEFF")
        ensureJsonNestingWithinLimit(payload)
        val root = try {
            val parsed = json.parseToJsonElement(payload)
            requireUiText(parsed is JsonObject, R.string.msg_backup_format_unsupported)
            parsed as JsonObject
        } catch (e: UiTextArgumentException) {
            throw e
        } catch (e: SerializationException) {
            throw UiTextArgumentException(UiText.Resource(R.string.msg_backup_format_unsupported), e)
        } catch (e: IllegalArgumentException) {
            throw UiTextArgumentException(UiText.Resource(R.string.msg_backup_format_unsupported), e)
        }
        val backup = try {
            if ("remotes" in root) {
                json.decodeFromJsonElement(RemoteBackup.serializer(), root).also {
                    requireUiText(it.format == "rimoat.backup" && it.version in 1..2, R.string.msg_backup_format_unsupported)
                }
            } else {
                RemoteBackup(version = 1, remotes = listOf(json.decodeFromJsonElement(RemoteProfile.serializer(), root)))
            }
        } catch (e: UiTextArgumentException) {
            throw e
        } catch (e: SerializationException) {
            throw UiTextArgumentException(UiText.Resource(R.string.msg_backup_format_unsupported), e)
        }
        validateBackup(backup)
        val normalized = backup.copy(
            remotes = backup.remotes.map { LegacyRemoteMigration.normalizeKeys(LegacyRemoteMigration.upgradeLegacyAc(it)) },
            rooms = (backup.rooms + backup.remotes.map { it.room }).filter { it.isNotBlank() }.distinct()
        )
        validateBackup(normalized)
        return normalized
    }
    fun validateBackup(backup: RemoteBackup) {
        requireUiText(backup.remotes.size <= MAX_PROFILES, R.string.msg_backup_profile_count, MAX_PROFILES.toString())
        requireUiText(backup.rooms.size <= MAX_ROOMS, R.string.backup_export_room_limit, MAX_ROOMS)
        validateContents(backup)
    }

    private fun validateContents(backup: RemoteBackup) {
        requireUiText(backup.format == "rimoat.backup" && backup.version in 1..2, R.string.msg_backup_format_unsupported)
        requireUiText(backup.remotes.map { it.id }.distinct().size == backup.remotes.size, R.string.msg_backup_duplicate_ids)
        requireUiText(backup.rooms.all { it.isNotBlank() && it.length <= 60 } && backup.rooms.distinct().size == backup.rooms.size, R.string.msg_name_room_invalid)
        backup.preferences?.touchpadEnabledRemoteIds?.let { touchpadIds ->
            requireUiText(
                touchpadIds.size <= MAX_PROFILES && touchpadIds.all { it.matches(REMOTE_ID_PATTERN) },
                R.string.msg_remote_id_invalid
            )
        }
        requireUiText(backup.widgetBindings.size <= MAX_WIDGET_BINDINGS, R.string.msg_backup_format_unsupported)
        backup.widgetBindings.forEach { binding ->
            requireUiText(
                binding.kind.isNotBlank() && binding.kind.length <= 32 &&
                    binding.arrangement.isNotBlank() && binding.arrangement.length <= 32 &&
                    (binding.remoteId.isEmpty() || binding.remoteId.matches(REMOTE_ID_PATTERN)) &&
                    binding.shortcuts.size <= MAX_WIDGET_SHORTCUTS,
                R.string.msg_backup_format_unsupported
            )
            binding.shortcuts.forEach { shortcut ->
                requireUiText(
                    shortcut.remoteId.matches(REMOTE_ID_PATTERN) &&
                        shortcut.buttonId.isNotBlank() && shortcut.buttonId.length <= 200 &&
                        (shortcut.timerMinutes == null || shortcut.timerMinutes in 1..1440),
                    R.string.msg_backup_format_unsupported
                )
            }
        }
        backup.remotes.forEach(::validate)
    }
    fun plan(backup: RemoteBackup, existingIds: Set<String>, choices: Map<String, ConflictChoice>): List<RemoteProfile> =
        BackupImportPlan(backup.remotes, existingIds, choices).materialize()

    internal fun validateAcSettings(settings: AcSettings) {
        requireUiText(settings.temperature in AC_TEMP_RANGE, R.string.msg_ac_temperature_invalid)
        requireUiText(settings.timerMinutes in 0..1440, R.string.msg_ac_timer_invalid)
    }

    private fun validateRawPattern(pattern: List<Int>) {
        requireUiText(pattern.size <= MAX_RAW_PULSES, R.string.msg_frequency_pulses_invalid)
        requireUiText(
            pattern.all { it != 0 && it != Int.MIN_VALUE } &&
                pattern.sumOf { kotlin.math.abs(it.toLong()) } <= MAX_RAW_TOTAL_DURATION_US,
            R.string.msg_pulses_invalid
        )
    }

    internal fun validatePanelLayout(layout: RemotePanelLayout) {
        requireUiText(
            layout.order.size <= MAX_PANEL_LAYOUT_KEYS &&
                layout.order.all { it.isNotBlank() && it.length <= 256 } &&
                layout.hidden.size <= MAX_PANEL_LAYOUT_KEYS &&
                layout.hidden.all { it.isNotBlank() && it.length <= 256 },
            R.string.msg_backup_format_unsupported
        )
        val channels = layout.favoriteChannels
        requireUiText(
            channels.size <= FavoriteChannelMacro.MAX_MACROS_PER_REMOTE &&
                channels.map { it.id }.distinct().size == channels.size,
            R.string.msg_backup_format_unsupported
        )
        channels.forEach { macro ->
            requireUiText(
                macro.id.isNotBlank() && macro.id.length <= FavoriteChannelMacro.MAX_ID_LENGTH &&
                    macro.name.isNotBlank() && macro.name.length <= FavoriteChannelMacro.MAX_NAME_LENGTH &&
                    FavoriteChannelMacro.isValidDigits(macro.digits) &&
                    macro.stepDelayMs in FavoriteChannelMacro.MIN_STEP_DELAY_MS..FavoriteChannelMacro.MAX_STEP_DELAY_MS,
                R.string.msg_backup_format_unsupported
            )
        }
        val approxLayoutChars = layout.order.sumOf { it.length.toLong() } +
            layout.hidden.sumOf { it.length.toLong() } +
            channels.sumOf { it.id.length.toLong() + it.name.length.toLong() + it.digits.length.toLong() }
        // Fast-path avoids serialization when even worst-case \uXXXX escaping stays below the row budget.
        if (approxLayoutChars > 160_000L) {
            val encodedBytes = snapshotJson.encodeToString(RemotePanelLayout.serializer(), layout)
                .toByteArray(Charsets.UTF_8)
                .size
            requireUiText(encodedBytes <= MAX_PANEL_LAYOUT_JSON_BYTES, R.string.msg_backup_format_unsupported)
        }
    }

    fun validate(profile: RemoteProfile) {
        requireUiText(profile.id.matches(Regex("[A-Za-z0-9_-]{1,128}")), R.string.msg_remote_id_invalid)
        requireUiText(profile.name.isNotBlank() && profile.name.length <= 100 && profile.room.length <= 60, R.string.msg_name_room_invalid)
        requireUiText(profile.brand.length <= MAX_BRAND_LENGTH, R.string.msg_enter_valid_brand)
        profile.sourceRemoteId?.let { sourceId ->
            requireUiText(sourceId.length <= MAX_SOURCE_REMOTE_ID_LENGTH, R.string.msg_remote_id_invalid)
        }
        requireUiText(
            profile.verifiedFunctions.size <= MAX_VERIFIED_FUNCTIONS &&
                profile.verifiedFunctions.all { it.length <= 200 },
            R.string.msg_buttons_invalid
        )
        val approxVerifiedChars = profile.verifiedFunctions.sumOf { it.length.toLong() }
        if (approxVerifiedChars > 80_000L) {
            val encodedBytes = snapshotJson.encodeToString(
                JsonArray.serializer(),
                JsonArray(profile.verifiedFunctions.map { JsonPrimitive(it) })
            ).toByteArray(Charsets.UTF_8).size
            requireUiText(encodedBytes <= MAX_VERIFIED_FUNCTIONS_JSON_BYTES, R.string.msg_buttons_invalid)
        }
        requireUiText(profile.buttons.size <= 256 && profile.buttons.map { it.id }.distinct().size == profile.buttons.size, R.string.msg_buttons_invalid)
        validateAcSettings(profile.acSettings)
        validatePanelLayout(profile.panelLayout)
        profile.buttons.forEach { button ->
            requireUiText(button.captureSource != CaptureSource.DEMO, R.string.learning_demo_preview)
            requireUiText(
                button.label.isNotBlank() &&
                    button.label.length <= MAX_BUTTON_LABEL_LENGTH &&
                    button.id.length in 1..200,
                R.string.msg_button_id_invalid
            )
            requireUiText(
                (button.iconName?.length ?: 0) <= MAX_BUTTON_METADATA_LENGTH &&
                    (button.sourceSlot?.length ?: 0) <= MAX_BUTTON_METADATA_LENGTH &&
                    (button.builtinLabel?.length ?: 0) <= MAX_BUTTON_LABEL_LENGTH,
                R.string.msg_button_id_invalid
            )
            button.catalogLabel?.let { catalogLabel ->
                requireUiText(
                    (catalogLabel.temperature?.length ?: 0) <= MAX_CATALOG_TEMPERATURE_LENGTH,
                    R.string.msg_button_id_invalid
                )
            }
            button.matchConclusion?.let { conclusion ->
                requireUiText(
                    conclusion.functionId.length <= 200 && conclusion.signalVersion.length <= 128,
                    R.string.msg_button_id_invalid
                )
            }
            requireUiText(button.row in 0..256 && button.col in 0..32 && button.spanCol in 1..32, R.string.msg_button_layout_invalid)
            requireUiText(
                button.alternateFrequencyHz in 1000..1_000_000 && button.alternateRawPattern.size <= MAX_RAW_PULSES &&
                    button.alternateRawPattern.all { it > 0 } &&
                    button.alternateRawPattern.sumOf { it.toLong() } <= MAX_RAW_TOTAL_DURATION_US,
                R.string.msg_alternate_signal_invalid
            )
            when (button.signalType) {
                SignalType.NEC -> {
                    requireUiText(button.necAddress in 0..65535 && button.necCommand in 0..255, R.string.msg_nec_button_invalid)
                    validateRawPattern(button.rawPattern)
                }
                SignalType.RAW -> {
                    requireUiText(button.frequencyHz in 1000..1_000_000, R.string.msg_frequency_pulses_invalid)
                    validateRawPattern(button.rawPattern)
                }
            }
        }
    }

    fun plan(profiles: List<RemoteProfile>, existingIds: Set<String>, mode: ImportMode): List<RemoteProfile> =
        BackupImportPlan(profiles, existingIds, emptyMap(), copyAll = mode == ImportMode.COPIES).materialize()
}
