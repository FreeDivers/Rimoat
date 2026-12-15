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
import java.util.UUID

@Serializable
data class RemoteBackup(
    val format: String = "rimoat.backup",
    // Version 2 remains readable by older releases; key metadata is additive and optional.
    val version: Int = 2,
    val exportedAt: Long = System.currentTimeMillis(),
    val remotes: List<RemoteProfile>,
    val rooms: List<String> = emptyList(),
    val preferences: PortablePreferences? = null
)

/** Only portable appearance and control choices; never device bindings, authorizations or Widget IDs. */
@Serializable
data class PortablePreferences(
    val dynamicColors: Boolean? = null,
    val pureBlack: Boolean? = null,
    val volumeKeyMapping: Boolean? = null,
    val homeCardSubtitleMode: HomeCardSubtitleMode? = null
) {
    fun hasAny(): Boolean =
        dynamicColors != null || pureBlack != null || volumeKeyMapping != null || homeCardSubtitleMode != null
}

enum class ImportMode { MERGE, COPIES }
enum class ConflictChoice { KEEP, OVERWRITE, COPY }
data class ImportDocument(val backup: RemoteBackup, val skippedSignals: List<SkippedIrSignal> = emptyList())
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

data class BackupImportResult(val summary: ImportSummary, val roomsAdded: Int, val preferencesApplied: Boolean)

fun importSummary(backup: RemoteBackup, existing: Set<String>, choices: Map<String, ConflictChoice>): ImportSummary =
    BackupImportPlan(backup.remotes, existing, choices).summary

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

    fun materialize(): List<RemoteProfile> = steps.mapNotNull { (profile, action) ->
        when (action) {
            Action.KEEP -> null
            Action.ADD, Action.OVERWRITE -> profile
            Action.COPY -> {
                val suffix = AppStrings.get(R.string.msg_copy_suffix)
                val limit = if (copyAll) minOf(95, 100 - suffix.length) else 100 - suffix.length
                profile.copy(id = UUID.randomUUID().toString(), name = profile.name.take(limit) + suffix, lastUsedAt = 0)
            }
        }
    }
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
    internal fun encodeRecoverySnapshot(backup: RemoteBackup): String =
        snapshotJson.encodeToString(RemoteBackup.serializer(), backup)

    internal fun decodeRecoverySnapshot(text: String): RemoteBackup =
        snapshotJson.decodeFromString(RemoteBackup.serializer(), text).also(::validateContents)

    fun decode(text: String): List<RemoteProfile> = decodeBackup(text).remotes
    fun decodeBackup(text: String): RemoteBackup {
        requireUiText(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES, R.string.msg_backup_too_large)
        val root = try {
            val parsed = json.parseToJsonElement(text.removePrefix("\uFEFF"))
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
        backup.remotes.forEach(::validate)
    }
    fun plan(backup: RemoteBackup, existingIds: Set<String>, choices: Map<String, ConflictChoice>): List<RemoteProfile> =
        BackupImportPlan(backup.remotes, existingIds, choices).materialize()

    internal fun validateAcSettings(settings: AcSettings) {
        requireUiText(settings.temperature in 16..30, R.string.msg_ac_temperature_invalid)
        requireUiText(settings.timerMinutes in 0..1440, R.string.msg_ac_timer_invalid)
    }

    fun validate(profile: RemoteProfile) {
        requireUiText(profile.id.matches(Regex("[A-Za-z0-9_-]{1,128}")), R.string.msg_remote_id_invalid)
        requireUiText(profile.name.isNotBlank() && profile.name.length <= 100 && profile.room.length <= 60, R.string.msg_name_room_invalid)
        requireUiText(profile.buttons.size <= 256 && profile.buttons.map { it.id }.distinct().size == profile.buttons.size, R.string.msg_buttons_invalid)
        validateAcSettings(profile.acSettings)
        profile.buttons.forEach { button ->
            requireUiText(button.captureSource != CaptureSource.DEMO, R.string.learning_demo_preview)
            requireUiText(button.label.isNotBlank() && button.label.length <= 100 && button.id.length in 1..200, R.string.msg_button_id_invalid)
            requireUiText(button.row in 0..256 && button.col in 0..32 && button.spanCol in 1..32, R.string.msg_button_layout_invalid)
            requireUiText(
                button.alternateFrequencyHz in 1000..1_000_000 && button.alternateRawPattern.size <= 20000 &&
                    button.alternateRawPattern.all { it > 0 } && button.alternateRawPattern.sumOf { it.toLong() } <= 2_000_000,
                R.string.msg_alternate_signal_invalid
            )
            when (button.signalType) {
                SignalType.NEC -> requireUiText(button.necAddress in 0..65535 && button.necCommand in 0..255, R.string.msg_nec_button_invalid)
                SignalType.RAW -> {
                    requireUiText(button.frequencyHz in 1000..1_000_000 && button.rawPattern.size <= 20000, R.string.msg_frequency_pulses_invalid)
                    requireUiText(
                        button.rawPattern.all { it != 0 && it != Int.MIN_VALUE } &&
                            button.rawPattern.sumOf { kotlin.math.abs(it.toLong()) } <= 2_000_000,
                        R.string.msg_pulses_invalid
                    )
                }
            }
        }
    }

    fun plan(profiles: List<RemoteProfile>, existingIds: Set<String>, mode: ImportMode): List<RemoteProfile> =
        BackupImportPlan(profiles, existingIds, emptyMap(), copyAll = mode == ImportMode.COPIES).materialize()
}
