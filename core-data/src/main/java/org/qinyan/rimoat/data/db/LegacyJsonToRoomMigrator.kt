package org.qinyan.rimoat.data.db

import org.qinyan.rimoat.i18n.R
import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.qinyan.rimoat.data.AcSignalEncoder
import org.qinyan.rimoat.data.AtomicLocalFile
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.LegacyRemoteMigration
import org.qinyan.rimoat.data.PortablePreferenceStore
import org.qinyan.rimoat.data.PortablePreferences
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.i18n.AppError
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.checkUiText
import org.qinyan.rimoat.i18n.requireUiText
import java.io.File
import java.util.UUID

internal val REMOTE_ID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")
private val REMOTE_FILE_NAME_REGEX = Regex("[A-Za-z0-9_-]{1,128}\\.json")
private val MIGRATION_REMOTE_RELATIVE_REGEX = Regex("remotes/[A-Za-z0-9_-]{1,128}\\.json")
private val AC_SOURCE_ID_REGEX = Regex("^(R_air_\\d+_\\d+)_")
private val stringListSerializer = ListSerializer(String.serializer())

internal data class LegacyMigrationResult(
    val migratedRemoteIds: Set<String> = emptySet(),
    val unreadableRemoteError: AppError? = null
)

internal suspend fun inferAcProtocol(
    profile: RemoteProfile,
    acSignals: AcSignalEncoder?
): RemoteProfile {
    if (profile.category != DeviceCategory.AC || profile.useStaticAcButtons || profile.acProtocolId != null) {
        return profile
    }
    val source = profile.sourceRemoteId ?: profile.buttons.firstNotNullOfOrNull {
        AC_SOURCE_ID_REGEX.find(it.id)?.groupValues?.get(1)
    }
    return if (source != null && acSignals != null) {
        profile.copy(sourceRemoteId = source, acProtocolId = acSignals.protocolFor(source))
    } else {
        profile
    }
}

/** One-time crash-safe import of file-based remotes, trash, rooms, and pending journals into Room. */
internal object LegacyJsonToRoomMigrator {
    @Serializable
    private data class MigrationJournal(
        val originals: Map<String, String?>,
        val preferences: PortablePreferences? = null
    )

    @Serializable
    private data class RoomMutation(
        val rooms: List<String>,
        val profiles: List<RemoteProfile>
    )

    suspend fun ensureMigrated(
        context: Context,
        database: RimoatDatabase,
        acSignals: AcSignalEncoder?,
        upgradeCatalog: (suspend (RemoteProfile) -> RemoteProfile)?,
        onWarning: (AppError) -> Unit
    ): LegacyMigrationResult {
        val state = database.storageMetaDao().getValue(RimoatDatabase.LEGACY_MIGRATION_META_KEY)
        if (state == RimoatDatabase.MIGRATION_STATE_DONE) {
            return LegacyMigrationResult()
        }
        val filesDir = context.filesDir
        if (state == RimoatDatabase.MIGRATION_STATE_MIGRATED) {
            resumeCleanup(filesDir, database)
            return LegacyMigrationResult()
        }
        if (!hasLegacyArtifacts(filesDir)) {
            database.storageMetaDao().put(
                StorageMetaEntity(
                    key = RimoatDatabase.LEGACY_MIGRATION_META_KEY,
                    value = RimoatDatabase.MIGRATION_STATE_DONE
                )
            )
            return LegacyMigrationResult()
        }

        // Replay pending rollback/commit journals before reading final legacy files.
        replayMigrationJournal(context, filesDir)
        replayRoomMutationJournal(filesDir)
        replayPendingImportJournal(filesDir)

        val remotesDir = File(filesDir, "remotes")
        val trashDir = File(remotesDir, ".trash")
        val roomsFile = File(filesDir, "rooms.json")
        val cleanupPaths = mutableListOf<String>()

        val migratedRemotes = mutableListOf<RemoteProfile>()
        var firstUnreadableRemoteError: AppError? = null
        val remoteFiles = remotesDir.listFiles { _, name ->
            name.endsWith(".json") && name != ".import-pending.json"
        }.orEmpty().sortedBy { it.name }

        for (file in remoteFiles) {
            try {
                val content = file.readText()
                val profile = compactStorageJson.decodeFromString(RemoteProfile.serializer(), content)
                requireUiText(profile.id == file.nameWithoutExtension, R.string.msg_remote_file_id_mismatch)
                var upgraded = LegacyRemoteMigration.normalizeKeys(LegacyRemoteMigration.upgradeLegacyAc(profile))
                RemoteBackupCodec.validate(upgraded)
                try {
                    val candidate = upgradeCatalog?.invoke(upgraded) ?: upgraded
                    if (candidate != upgraded) RemoteBackupCodec.validate(candidate)
                    upgraded = candidate
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    onWarning(AppError.Resource(UiText.resource(R.string.msg_button_upgrade_failed, profile.name)))
                }
                upgraded = inferAcProtocol(upgraded, acSignals)
                migratedRemotes.add(upgraded)
                cleanupPaths.add("remotes/${file.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                val err = AppError.Resource(UiText.resource(R.string.msg_remote_file_unreadable, file.name))
                if (firstUnreadableRemoteError == null) firstUnreadableRemoteError = err
                onWarning(err)
            }
        }

        val migratedTrash = mutableListOf<TrashRemoteEntity>()
        val trashFiles = trashDir.listFiles { _, name -> name.endsWith(".json") }
            .orEmpty()
            .sortedBy { it.name }

        for (file in trashFiles) {
            try {
                val content = file.readText()
                val profile = compactStorageJson.decodeFromString(RemoteProfile.serializer(), content)
                val deletedAt = file.name.removePrefix("${profile.id}-").substringBefore('-').toLongOrNull()
                    ?: file.lastModified()
                migratedTrash.add(
                    TrashRemoteEntity(
                        entryId = file.name,
                        remoteId = profile.id,
                        profileJson = RemoteEntityMapper.encodeProfile(profile),
                        deletedAt = deletedAt
                    )
                )
                cleanupPaths.add("remotes/.trash/${file.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Corrupt trash entries are skipped and preserved on disk.
            }
        }

        val savedRooms = if (roomsFile.exists()) {
            // Propagate IOException directly so unreadable or non-file paths abort migration safely.
            val content = roomsFile.readText()
            try {
                compactStorageJson.decodeFromString(stringListSerializer, content).also {
                    cleanupPaths.add("rooms.json")
                }
            } catch (_: SerializationException) {
                val backup = File(
                    filesDir,
                    "rooms-corrupt-${System.currentTimeMillis()}-${UUID.randomUUID()}.json"
                )
                AtomicLocalFile.write(backup, content)
                cleanupPaths.add("rooms.json")
                onWarning(AppError.Resource(UiText.Resource(R.string.msg_rooms_recovered)))
                emptyList()
            }
        } else {
            emptyList()
        }

        val mergedRooms = (savedRooms + migratedRemotes.map { it.room })
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()

        val remoteEntities = migratedRemotes.map(RemoteEntityMapper::toEntity)
        val roomEntities = mergedRooms.map { RoomEntity(name = it) }
        val uniqueCleanupPaths = cleanupPaths.distinct()

        database.withTransaction {
            if (remoteEntities.isNotEmpty()) {
                database.remoteDao().upsertAll(remoteEntities)
            }
            if (migratedTrash.isNotEmpty()) {
                database.trashRemoteDao().insertIgnoreAll(migratedTrash)
            }
            if (roomEntities.isNotEmpty()) {
                database.roomDao().insertIgnoreAll(roomEntities)
            }

            val committedRemotes = database.remoteDao().countByIds(remoteEntities.map { it.id })
            check(committedRemotes == remoteEntities.size) {
                "Migrated remote count mismatch: expected ${remoteEntities.size}, found $committedRemotes"
            }
            val committedTrash = database.trashRemoteDao().countByEntryIds(migratedTrash.map { it.entryId })
            check(committedTrash == migratedTrash.size) {
                "Migrated trash count mismatch: expected ${migratedTrash.size}, found $committedTrash"
            }
            val committedRooms = database.roomDao().countByNames(roomEntities.map { it.name })
            check(committedRooms == roomEntities.size) {
                "Migrated room count mismatch: expected ${roomEntities.size}, found $committedRooms"
            }

            database.storageMetaDao().put(
                StorageMetaEntity(
                    key = RimoatDatabase.LEGACY_CLEANUP_PATHS_META_KEY,
                    value = compactStorageJson.encodeToString(stringListSerializer, uniqueCleanupPaths)
                )
            )
            database.storageMetaDao().put(
                StorageMetaEntity(
                    key = RimoatDatabase.LEGACY_MIGRATION_META_KEY,
                    value = RimoatDatabase.MIGRATION_STATE_MIGRATED
                )
            )
        }

        cleanupCommittedLegacyFiles(filesDir, database, uniqueCleanupPaths)
        return LegacyMigrationResult(
            migratedRemoteIds = migratedRemotes.mapTo(HashSet()) { it.id },
            unreadableRemoteError = firstUnreadableRemoteError
        )
    }

    private fun hasLegacyArtifacts(filesDir: File): Boolean {
        val remotesDir = File(filesDir, "remotes")
        val trashDir = File(remotesDir, ".trash")
        val hasRemoteJson = remotesDir.isDirectory &&
            remotesDir.listFiles { _, name -> name.endsWith(".json") }?.isNotEmpty() == true
        val hasTrashJson = trashDir.isDirectory &&
            trashDir.listFiles { _, name -> name.endsWith(".json") }?.isNotEmpty() == true
        return hasRemoteJson ||
            hasTrashJson ||
            File(remotesDir, ".import-pending.json").exists() ||
            File(filesDir, "rooms.json").exists() ||
            File(filesDir, "room-mutation.json").exists() ||
            File(File(filesDir, "migration"), "pending.json").exists()
    }

    private fun resolveWhitelistedMigrationTarget(filesDir: File, relative: String): File {
        require(relative == "rooms.json" || relative.matches(MIGRATION_REMOTE_RELATIVE_REGEX)) {
            "Disallowed migration target: $relative"
        }
        val base = filesDir.canonicalFile
        val target = File(base, relative).canonicalFile
        val prefix = if (base.path.endsWith(File.separator)) base.path else base.path + File.separator
        require(target.path.startsWith(prefix)) {
            "Migration target escapes files directory: $relative"
        }
        return target
    }

    private fun replayMigrationJournal(context: Context, filesDir: File) {
        val journal = File(File(filesDir, "migration"), "pending.json")
        if (!journal.exists()) return
        val transaction = compactStorageJson.decodeFromString(MigrationJournal.serializer(), journal.readText())
        transaction.originals.forEach { (relative, previous) ->
            val target = resolveWhitelistedMigrationTarget(filesDir, relative)
            if (previous == null) {
                check(!target.exists() || target.delete())
            } else {
                AtomicLocalFile.write(target, previous)
            }
        }
        transaction.preferences?.let { PortablePreferenceStore.write(context, it) }
        checkUiText(journal.delete(), R.string.msg_import_recovery_failed)
    }

    private fun replayRoomMutationJournal(filesDir: File) {
        val journal = File(filesDir, "room-mutation.json")
        if (!journal.exists()) return
        val change = compactStorageJson.decodeFromString(RoomMutation.serializer(), journal.readText())
        change.profiles.forEach(RemoteBackupCodec::validate)
        change.profiles.forEach { profile ->
            val target = resolveWhitelistedMigrationTarget(filesDir, "remotes/${profile.id}.json")
            AtomicLocalFile.write(target, RemoteEntityMapper.encodeProfile(profile))
        }
        val roomsTarget = resolveWhitelistedMigrationTarget(filesDir, "rooms.json")
        AtomicLocalFile.write(roomsTarget, compactStorageJson.encodeToString(stringListSerializer, change.rooms))
        checkUiText(journal.delete(), R.string.msg_room_update_incomplete)
    }

    private fun replayPendingImportJournal(filesDir: File) {
        val journal = File(File(filesDir, "remotes"), ".import-pending.json")
        if (!journal.exists()) return
        val ids = compactStorageJson.decodeFromString(stringListSerializer, journal.readText())
        ids.forEach { id -> require(id.matches(REMOTE_ID_REGEX)) }
        ids.forEach { id ->
            val target = resolveWhitelistedMigrationTarget(filesDir, "remotes/$id.json")
            checkUiText(!target.exists() || target.delete(), R.string.msg_import_rollback_failed)
        }
        checkUiText(journal.delete(), R.string.msg_import_recovery_failed)
    }

    private suspend fun resumeCleanup(filesDir: File, database: RimoatDatabase) {
        val recordedRaw = database.storageMetaDao().getValue(RimoatDatabase.LEGACY_CLEANUP_PATHS_META_KEY)
        val recordedPaths = recordedRaw?.let { raw ->
            runCatching { compactStorageJson.decodeFromString(stringListSerializer, raw) }.getOrNull()
        }
        val paths = recordedPaths ?: collectVerifiedLegacyFiles(filesDir, database)
        cleanupCommittedLegacyFiles(filesDir, database, paths)
    }

    private suspend fun collectVerifiedLegacyFiles(
        filesDir: File,
        database: RimoatDatabase
    ): List<String> {
        val verified = mutableListOf<String>()
        val remotesDir = File(filesDir, "remotes")
        val trashDir = File(remotesDir, ".trash")
        val roomsFile = File(filesDir, "rooms.json")

        remotesDir.listFiles { _, name ->
            name.endsWith(".json") && name != ".import-pending.json"
        }.orEmpty().forEach { file ->
            if (file.isFile &&
                file.name.matches(REMOTE_FILE_NAME_REGEX) &&
                database.remoteDao().existsById(file.nameWithoutExtension)
            ) {
                verified.add("remotes/${file.name}")
            }
        }

        trashDir.listFiles { _, name -> name.endsWith(".json") }.orEmpty().forEach { file ->
            if (file.isFile && database.trashRemoteDao().existsByEntryId(file.name)) {
                verified.add("remotes/.trash/${file.name}")
            }
        }

        if (roomsFile.isFile) {
            val content = roomsFile.readText()
            val names = try {
                compactStorageJson.decodeFromString(stringListSerializer, content)
                    .filter { it.isNotBlank() }
                    .distinct()
            } catch (_: SerializationException) {
                null
            }
            if (names != null && database.roomDao().countByNames(names) == names.size) {
                verified.add("rooms.json")
            }
        }
        return verified
    }

    private suspend fun cleanupCommittedLegacyFiles(
        filesDir: File,
        database: RimoatDatabase,
        relativePaths: List<String>
    ) {
        val remaining = mutableListOf<String>()
        for (relative in relativePaths.distinct()) {
            val target = resolveCleanupTarget(filesDir, relative) ?: continue
            if (target.exists() && !target.delete()) {
                remaining.add(relative)
            }
        }

        val remotesDir = File(filesDir, "remotes")
        val trashDir = File(remotesDir, ".trash")
        deleteDirectoryIfEmpty(trashDir)
        deleteDirectoryIfEmpty(remotesDir)

        if (remaining.isEmpty()) {
            database.withTransaction {
                database.storageMetaDao().delete(RimoatDatabase.LEGACY_CLEANUP_PATHS_META_KEY)
                database.storageMetaDao().put(
                    StorageMetaEntity(
                        key = RimoatDatabase.LEGACY_MIGRATION_META_KEY,
                        value = RimoatDatabase.MIGRATION_STATE_DONE
                    )
                )
            }
        } else {
            database.storageMetaDao().put(
                StorageMetaEntity(
                    key = RimoatDatabase.LEGACY_CLEANUP_PATHS_META_KEY,
                    value = compactStorageJson.encodeToString(stringListSerializer, remaining)
                )
            )
        }
    }

    private fun resolveCleanupTarget(filesDir: File, relative: String): File? {
        val base = filesDir.canonicalFile
        return when {
            relative == "rooms.json" -> {
                val target = File(base, "rooms.json").canonicalFile
                target.takeIf { it.parentFile == base }
            }
            relative.startsWith("remotes/.trash/") -> {
                val name = relative.removePrefix("remotes/.trash/")
                if (!name.endsWith(".json") || name.contains('/') || name.contains('\\') || File(name).name != name) {
                    null
                } else {
                    val trashDir = File(File(base, "remotes"), ".trash").canonicalFile
                    val target = File(trashDir, name).canonicalFile
                    target.takeIf { it.parentFile == trashDir }
                }
            }
            relative.startsWith("remotes/") -> {
                val name = relative.removePrefix("remotes/")
                if (!name.matches(REMOTE_FILE_NAME_REGEX)) {
                    null
                } else {
                    val remotesDir = File(base, "remotes").canonicalFile
                    val target = File(remotesDir, name).canonicalFile
                    target.takeIf { it.parentFile == remotesDir }
                }
            }
            else -> null
        }
    }

    private fun deleteDirectoryIfEmpty(dir: File) {
        if (!dir.isDirectory) return
        val entries = dir.list()
        if (entries != null && entries.isEmpty()) {
            dir.delete()
        }
    }
}
