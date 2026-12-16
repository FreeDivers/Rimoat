package org.qinyan.rimoat

import android.app.Application
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MigrationRegressionTest {
    @get:Rule val strings = AppStringsResourceRule()

    private val remote = LegacyRemoteMigration.normalizeKeys(
        RemoteProfile(
            "migration_original", "Migration original", room = "Occupied", updatedAt = 1L,
            buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
        )
    )

    private data class RemoteRowSnapshot(
        val id: String,
        val name: String,
        val brand: String,
        val category: String,
        val room: String,
        val isFavorite: Int,
        val updatedAt: Long,
        val lastUsedAt: Long,
        val lastSentAt: Long,
        val sourceRemoteId: String?,
        val acProtocolId: Int?,
        val acSettingsJson: String,
        val useStaticAcButtons: Int,
        val verifiedFunctionsJson: String,
        val catalogVersion: Int,
        val panelLayoutJson: String,
        val applianceType: String?,
        val keySchemaVersion: Int,
        val brandIdx: Int?,
        val buttonsByteLength: Int,
        val buttonsSha256: String
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hashRemoteButtons(
        db: SupportSQLiteDatabase,
        id: String
    ): Pair<Int, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0
        db.query(
            """
            SELECT buttonId, sortOrder, label, iconName, row, col, spanCol, signalType, frequencyHz,
                   rawPatternJson, necAddress, necCommand, necExtended, sourceKeyType, sourceSlot,
                   alternateRawPatternJson, alternateFrequencyHz, isLearned, acAction, builtinLabel,
                   buttonKey, catalogLabelJson, captureSource, matchConclusionJson
            FROM remote_buttons
            WHERE remoteId = ?
            ORDER BY sortOrder ASC
            """.trimIndent(),
            arrayOf(id)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                for (col in 0 until cursor.columnCount) {
                    val token = if (cursor.isNull(col)) "<null>" else cursor.getString(col)
                    val bytes = "$token|".toByteArray(Charsets.UTF_8)
                    totalBytes += bytes.size
                    digest.update(bytes)
                }
            }
        }
        return totalBytes to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun snapshotRemoteRows(repo: RemoteRepository): Map<String, RemoteRowSnapshot> {
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        val rows = linkedMapOf<String, RemoteRowSnapshot>()
        db.query(
            """
            SELECT id, name, brand, category, room, isFavorite, updatedAt, lastUsedAt, lastSentAt,
                   sourceRemoteId, acProtocolId, acSettingsJson, useStaticAcButtons,
                   verifiedFunctionsJson, catalogVersion, panelLayoutJson, applianceType,
                   keySchemaVersion, brandIdx
            FROM remotes
            ORDER BY id
            """.trimIndent()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                rows[id] = RemoteRowSnapshot(
                    id = id,
                    name = cursor.getString(1),
                    brand = cursor.getString(2),
                    category = cursor.getString(3),
                    room = cursor.getString(4),
                    isFavorite = cursor.getInt(5),
                    updatedAt = cursor.getLong(6),
                    lastUsedAt = cursor.getLong(7),
                    lastSentAt = cursor.getLong(8),
                    sourceRemoteId = if (cursor.isNull(9)) null else cursor.getString(9),
                    acProtocolId = if (cursor.isNull(10)) null else cursor.getInt(10),
                    acSettingsJson = cursor.getString(11),
                    useStaticAcButtons = cursor.getInt(12),
                    verifiedFunctionsJson = cursor.getString(13),
                    catalogVersion = cursor.getInt(14),
                    panelLayoutJson = cursor.getString(15),
                    applianceType = if (cursor.isNull(16)) null else cursor.getString(16),
                    keySchemaVersion = cursor.getInt(17),
                    brandIdx = if (cursor.isNull(18)) null else cursor.getInt(18),
                    buttonsByteLength = 0,
                    buttonsSha256 = ""
                )
            }
        }
        rows.keys.toList().forEach { id ->
            val (byteLen, sha) = hashRemoteButtons(db, id)
            rows[id] = rows.getValue(id).copy(buttonsByteLength = byteLen, buttonsSha256 = sha)
        }
        return rows
    }

    private fun snapshotRoomRows(repo: RemoteRepository): List<Pair<String, Int>> {
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        return buildList {
            db.query("SELECT name, sortOrder FROM rooms ORDER BY sortOrder, name").use { cursor ->
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1))
            }
        }
    }

    private fun snapshotTrashCount(repo: RemoteRepository): Int {
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        return db.query("SELECT COUNT(*) FROM trash_remotes").use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }
    }

    private fun snapshotMetaRows(repo: RemoteRepository): Map<String, String> {
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        return buildMap {
            db.query("SELECT key, value FROM storage_meta ORDER BY key").use { cursor ->
                while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1))
            }
        }
    }

    private fun nonDbFileBytes(dir: File): Map<String, ByteArray> = dir.walkTopDown()
        .filter { it.isFile }
        .map { it.relativeTo(dir).invariantSeparatorsPath to it }
        .filterNot { (path, _) -> path.startsWith("db/") }
        .associate { (path, file) -> path to file.readBytes() }

    @Test fun versionOneAndSingleProfileRemainCompatibleAndVersionTwoKeepsEmptyRooms() {
        val legacy = RemoteBackupCodec.decodeBackup("""{"format":"rimoat.backup","version":1,"remotes":[{"id":"old","name":"Old"}]}""")
        assertEquals("old", legacy.remotes.single().id)
        assertEquals(RemotePanelLayout(), legacy.remotes.single().panelLayout)
        assertEquals(remote, RemoteBackupCodec.decodeBackup(Json.encodeToString(remote)).remotes.single())
        val empty = RemoteBackup(remotes = emptyList(), rooms = listOf("Empty room"), preferences = PortablePreferences(true, false))
        assertEquals(empty, RemoteBackupCodec.decodeBackup(RemoteBackupCodec.encode(empty)))
        assertTrue(runCatching { RemoteBackupCodec.decodeBackup(RemoteBackupCodec.encode(empty.copy(version = 3))) }.isFailure)
    }

    @Test fun conflictChoicesPreserveSignalsAndProduceExactSummary() {
        val incoming = remote.copy(name = "Incoming")
        val added = remote.copy(id = "migration_new", name = "New")
        val backup = RemoteBackup(remotes = listOf(incoming, added))
        val existing = setOf(remote.id)
        assertEquals(ImportSummary(1, 1, 1, 0), importSummary(backup, existing, emptyMap()))
        assertEquals(listOf(added), RemoteBackupCodec.plan(backup, existing, emptyMap()))
        assertEquals(incoming, RemoteBackupCodec.plan(backup, existing, mapOf(remote.id to ConflictChoice.OVERWRITE)).first())
        val copy = RemoteBackupCodec.plan(backup, existing, mapOf(remote.id to ConflictChoice.COPY)).first()
        assertNotEquals(remote.id, copy.id)
        assertEquals(remote.buttons, copy.buttons)
        assertEquals(ImportSummary(2, 1, 0, 0), importSummary(backup, existing, mapOf(remote.id to ConflictChoice.COPY)))
    }

    private class MemoryPreferences {
        val values = mutableMapOf<String, Any?>()
        var failNextCommit = false
        val preferences: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getBoolean" -> values[args!![0] as String] as? Boolean ?: args[1]
                "getString" -> values[args!![0] as String] as? String ?: args[1]
                "edit" -> {
                    val writes = mutableMapOf<String, Any?>()
                    lateinit var editor: SharedPreferences.Editor
                    editor = Proxy.newProxyInstance(
                        SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(SharedPreferences.Editor::class.java)
                    ) { _, editMethod, editArgs ->
                        when (editMethod.name) {
                            "putBoolean" -> { writes[editArgs!![0] as String] = editArgs[1] as Boolean; editor }
                            "putString" -> { writes[editArgs!![0] as String] = editArgs[1] as String?; editor }
                            "commit" -> if (failNextCommit) { failNextCommit = false; false } else { values.putAll(writes); true }
                            else -> error(editMethod.name)
                        }
                    } as SharedPreferences.Editor
                    editor
                }
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    private fun testContext(dir: File, prefs: MemoryPreferences) =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir() = dir
            override fun getSharedPreferences(name: String, mode: Int) = prefs.preferences
        }

    private fun storage(block: suspend (RemoteRepository, File, MemoryPreferences) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("rimoat-migration-test-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefs = MemoryPreferences()
        val context = testContext(dir, prefs)
        var repository: RemoteRepository? = null
        try {
            repository = RemoteRepository(context, scope)
            repository.awaitLoaded()
            block(repository, dir, prefs)
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            repository?.close()
            dir.deleteRecursively()
        }
    }

    private suspend fun assertImportWithRecoverySnapshot(repo: RemoteRepository, dir: File, prefs: MemoryPreferences) {
        prefs.values["use_dynamic_color"] = false
        prefs.values["pure_black_background"] = true
        val beforeRemotes = repo.remotes.value
        val beforeRooms = repo.rooms.value
        val beforeRows = snapshotRemoteRows(repo)
        val incoming = remote.copy(id = "migration_incoming", room = "Imported room")

        assertEquals(
            1,
            repo.importBackup(
                RemoteBackup(remotes = listOf(incoming)),
                emptyMap(),
                PortablePreferences(true, false)
            )
        )

        val afterRows = snapshotRemoteRows(repo)
        beforeRows.forEach { (id, row) -> assertEquals(id, row, afterRows[id]) }
        assertEquals(beforeRemotes.size + 1, afterRows.size)
        assertEquals(beforeRemotes.size + 1, repo.remotes.value.size)
        assertEquals(incoming, repo.getRemote(incoming.id))
        assertTrue("Imported room" in repo.rooms.value)
        assertEquals(PortablePreferences(true, false, false, HomeCardSubtitleMode.ROOM_AND_BRAND), repo.portablePreferences())
        val snapshot = repo.readRecoverySnapshot()
        assertEquals(beforeRemotes, snapshot.remotes)
        assertEquals(beforeRooms, snapshot.rooms)
        assertEquals(PortablePreferences(false, true, false, HomeCardSubtitleMode.ROOM_AND_BRAND), snapshot.preferences)
        assertFalse(File(dir, "migration/before-import.json").readText().contains('\n'))
        assertFalse(File(dir, "migration/pending.json").exists())
        repo.loadAllRemotes()
        assertEquals(beforeRemotes.size + 1, repo.remotes.value.size)
        assertEquals(incoming, repo.getRemote(incoming.id))
        assertEquals(snapshot, repo.readRecoverySnapshot())
    }

    @Test fun migrationIncludesEmptyRoomsAndPreservesSnapshotBeforeOverwrite() = storage { repo, _, prefs ->
        repo.saveRemote(remote)
        val saved = checkNotNull(repo.getRemote(remote.id))
        repo.editRoom(null, "Empty original")
        prefs.values["use_dynamic_color"] = true
        prefs.values["pure_black_background"] = false
        repo.importBackup(
            RemoteBackup(remotes = listOf(remote.copy(name = "Replaced")), rooms = listOf("Empty imported")),
            mapOf(remote.id to ConflictChoice.OVERWRITE)
        )
        assertEquals("Replaced", repo.getRemote(remote.id)?.name)
        assertTrue(repo.rooms.value.containsAll(listOf("Empty original", "Empty imported", "Occupied")))
        val snapshot = repo.readRecoverySnapshot()
        assertEquals(saved, snapshot.remotes.single())
        assertTrue(snapshot.rooms.contains("Empty original"))
        assertFalse(snapshot.rooms.contains("Empty imported"))
        assertEquals(PortablePreferences(true, false, false, HomeCardSubtitleMode.ROOM_AND_BRAND), snapshot.preferences)
    }

    @Test fun preferenceFailureRollsBackProfilesRoomsAndSelectedPreferences() = storage { repo, dir, prefs ->
        repo.saveRemote(remote)
        val saved = checkNotNull(repo.getRemote(remote.id))
        repo.editRoom(null, "Empty original")
        val originalRows = snapshotRemoteRows(repo)
        val originalRooms = snapshotRoomRows(repo)
        prefs.values["use_dynamic_color"] = false
        prefs.failNextCommit = true
        val incoming = RemoteBackup(
            remotes = listOf(remote.copy(name = "Changed"), remote.copy(id = "migration_new")),
            rooms = listOf("New room")
        )
        assertTrue(
            runCatching {
                repo.importBackup(incoming, mapOf(remote.id to ConflictChoice.OVERWRITE), PortablePreferences(true, true))
            }.isFailure
        )
        assertEquals(originalRows, snapshotRemoteRows(repo))
        assertEquals(originalRooms, snapshotRoomRows(repo))
        assertNull(repo.getRemote("migration_new"))
        assertEquals(false, prefs.values["use_dynamic_color"])
        assertEquals(saved, repo.getRemote(remote.id))
        assertFalse(File(dir, "migration/pending.json").exists())

        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cold = RemoteRepository(testContext(dir, prefs), coldScope)
        try {
            cold.awaitLoaded()
            assertEquals(listOf(saved), cold.remotes.value)
            assertEquals(listOf("Empty original", "Occupied"), cold.rooms.value)
        } finally {
            coldScope.coroutineContext[Job]!!.cancelAndJoin()
            cold.close()
        }
    }

    @Test fun interruptedMigrationRestoresReplacementsAndDeletesOnlyNewFiles() = runBlocking {
        val dir = Files.createTempDirectory("rimoat-migration-recovery-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefs = MemoryPreferences()
        val context = testContext(dir, prefs)
        val repos = mutableListOf<RemoteRepository>()
        try {
            val codec = Json { encodeDefaults = true }
            val remotesDir = File(dir, "remotes").apply { mkdirs() }
            val original = codec.encodeToString(remote)
            val untouched = File(dir, "unrelated-user-data.txt").apply { writeText("Preserve") }
            File(remotesDir, "${remote.id}.json").writeText(codec.encodeToString(remote.copy(name = "Partial")))
            File(remotesDir, "migration_new.json").writeText(codec.encodeToString(remote.copy(id = "migration_new")))
            val journal = File(dir, "migration/pending.json").apply { parentFile!!.mkdirs() }
            journal.writeText(
                """{"originals":{"remotes/${remote.id}.json":${Json.encodeToString(original)},"remotes/migration_new.json":null},"preferences":null}"""
            )

            val repo = RemoteRepository(context, scope).also { repos += it }
            repo.awaitLoaded()
            assertEquals(remote, repo.getRemote(remote.id))
            assertNull(repo.getRemote("migration_new"))
            assertEquals(listOf(remote.id), repo.remotes.value.map { it.id })
            assertFalse(File(remotesDir, "migration_new.json").exists())
            assertFalse(File(remotesDir, "${remote.id}.json").exists())
            assertEquals("Preserve", untouched.readText())
            assertFalse(journal.exists())

            val cold = RemoteRepository(context, scope).also { repos += it }
            cold.awaitLoaded()
            assertEquals(listOf(remote), cold.remotes.value)
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            repos.asReversed().forEach { it.close() }
            dir.deleteRecursively()
        }
    }

    @Test fun importAndRecoveryAllowMoreThanFiveHundredExistingProfiles() = storage { repo, dir, prefs ->
        repo.importRemotes(List(500) { index -> remote.copy(id = "migration_profile_$index") }, ImportMode.MERGE)
        repo.saveRemote(remote.copy(id = "migration_profile_500"))

        assertImportWithRecoverySnapshot(repo, dir, prefs)
        assertEquals(501, repo.readRecoverySnapshot().remotes.size)
    }

    @Test fun importAndRecoveryAllowMoreThanFiveHundredIndependentRooms() = storage { repo, dir, prefs ->
        repo.importBackup(RemoteBackup(remotes = emptyList(), rooms = List(500) { "Room $it" }), emptyMap())
        repo.editRoom(null, "Room 500")

        assertImportWithRecoverySnapshot(repo, dir, prefs)
        assertEquals(501, repo.readRecoverySnapshot().rooms.size)
    }

    @Test fun importAndRecoveryAllowCompactSnapshotsOverEightMiB() = storage { repo, dir, prefs ->
        val longPattern = List(20_000) { 99 }
        val oversized = remote.copy(
            id = "migration_large", name = "Large profile",
            buttons = List(145) { index -> RemoteButton("raw_$index", "Key $index", rawPattern = longPattern) }
        )
        RemoteBackupCodec.validate(oversized)
        assertTrue(
            RemoteBackupCodec.encodeRecoverySnapshot(RemoteBackup(remotes = listOf(oversized)))
                .toByteArray(Charsets.UTF_8).size > RemoteBackupCodec.MAX_BYTES
        )
        repo.saveRemote(oversized)
        val savedOversized = checkNotNull(repo.getRemote(oversized.id))

        assertImportWithRecoverySnapshot(repo, dir, prefs)
        val snapshotFile = File(dir, "migration/before-import.json")
        assertTrue(snapshotFile.length() > RemoteBackupCodec.MAX_BYTES)
        assertTrue(runCatching { RemoteBackupCodec.decodeBackup(snapshotFile.readText()) }.isFailure)
        assertEquals(savedOversized, repo.getRemote(oversized.id))
    }

    @Test fun recoveryReadsPrettyPrintedSnapshotsAndStillRejectsInvalidContents() {
        val backup = RemoteBackup(
            remotes = listOf(remote), rooms = listOf(remote.room),
            preferences = PortablePreferences(false, true)
        )
        assertEquals(backup, RemoteBackupCodec.decodeRecoverySnapshot(RemoteBackupCodec.encode(backup)))
        val invalid = listOf(
            backup.copy(format = "unknown"), backup.copy(version = 3),
            backup.copy(remotes = listOf(remote, remote)),
            backup.copy(remotes = listOf(remote.copy(id = "../outside"))),
            backup.copy(remotes = listOf(remote.copy(buttons = listOf(RemoteButton("bad", "Bad", rawPattern = listOf(0)))))),
            backup.copy(rooms = listOf(" ")), backup.copy(rooms = listOf("Room", "Room")),
            backup.copy(rooms = listOf("x".repeat(61)))
        )
        invalid.forEach {
            assertTrue(runCatching { RemoteBackupCodec.decodeRecoverySnapshot(RemoteBackupCodec.encode(it)) }.isFailure)
        }
        assertTrue(runCatching { RemoteBackupCodec.decodeRecoverySnapshot("{") }.isFailure)
    }

    @Test fun externalImportsStillRejectProfileAndRoomCountsBeforeAnyWrites() = storage { repo, dir, _ ->
        repo.saveRemote(remote)
        repo.importBackup(RemoteBackup(remotes = emptyList(), rooms = listOf("Baseline room")), emptyMap())
        val beforeRemotes = snapshotRemoteRows(repo)
        val beforeRooms = snapshotRoomRows(repo)
        val beforeTrash = snapshotTrashCount(repo)
        val beforeMeta = snapshotMetaRows(repo)
        val snapshotFile = File(dir, "migration/before-import.json")
        val beforeSnapshotBytes = snapshotFile.readBytes()
        val beforeNonDbFiles = nonDbFileBytes(dir)
        val invalid = listOf(
            RemoteBackup(remotes = List(501) { remote.copy(id = "external_$it") }),
            RemoteBackup(remotes = emptyList(), rooms = List(501) { "Room $it" })
        )
        invalid.forEach { backup ->
            assertTrue(runCatching { RemoteBackupCodec.decodeBackup(RemoteBackupCodec.encode(backup)) }.isFailure)
            assertTrue(runCatching { repo.importBackup(backup, emptyMap()) }.isFailure)
            assertEquals(beforeRemotes, snapshotRemoteRows(repo))
            assertEquals(beforeRooms, snapshotRoomRows(repo))
            assertEquals(beforeTrash, snapshotTrashCount(repo))
            assertEquals(beforeMeta, snapshotMetaRows(repo))
            assertArrayEquals(beforeSnapshotBytes, snapshotFile.readBytes())
            val actualNonDbFiles = nonDbFileBytes(dir)
            assertEquals(beforeNonDbFiles.keys, actualNonDbFiles.keys)
            beforeNonDbFiles.forEach { (path, bytes) -> assertArrayEquals(path, bytes, actualNonDbFiles.getValue(path)) }
        }
    }

    @Test fun portablePreferencesNeverExportSystemOrHardwareIdentities() = storage { repo, _, prefs ->
        prefs.values["usb_permission"] = true
        repo.importBackup(RemoteBackup(remotes = emptyList(), rooms = listOf("Empty")), emptyMap(), PortablePreferences(true, null))
        assertEquals(setOf("usb_permission", "use_dynamic_color"), prefs.values.keys)
        val exported = repo.exportRemotes(preferences = repo.portablePreferences())
        assertFalse(exported.contains("usb_permission"))
        assertFalse(exported.contains("widgetId"))
        assertEquals(PortablePreferences(true, false, false, HomeCardSubtitleMode.ROOM_AND_BRAND), RemoteBackupCodec.decodeBackup(exported).preferences)
    }

    @Test fun recoverySnapshotKeepsCurrentPortablePreferencesWhenImportDoesNotChangeThem() = storage { repo, _, prefs ->
        prefs.values["use_dynamic_color"] = true
        prefs.values["pure_black_background"] = false
        repo.importBackup(
            RemoteBackup(
                remotes = emptyList(),
                rooms = listOf("Imported room"),
                preferences = PortablePreferences(false, true)
            ),
            emptyMap()
        )

        assertEquals(PortablePreferences(true, false, false, HomeCardSubtitleMode.ROOM_AND_BRAND), repo.readRecoverySnapshot().preferences)
        assertEquals(PortablePreferences(true, false, false, HomeCardSubtitleMode.ROOM_AND_BRAND), repo.portablePreferences())
    }

    @Test fun directBackupImportNormalizesBeforeWritingAndKeepsVersionTwo() = storage { repo, dir, prefs ->
        val button = RemoteButton("direction_上", "上", builtinLabel = "上", rawPattern = listOf(9000, 4500, 560))
        val incoming = RemoteProfile(
            "legacy_keys", "Legacy TV", category = DeviceCategory.TV,
            buttons = listOf(button), verifiedFunctions = listOf("上"),
            panelLayout = RemotePanelLayout(hidden = setOf("key:direction_上"))
        )
        repo.importBackup(RemoteBackup(remotes = listOf(incoming)), emptyMap())
        val saved = checkNotNull(repo.getRemote(incoming.id))
        assertEquals(LegacyRemoteMigration.normalizeKeys(incoming), saved)
        assertFalse(File(dir, "remotes/legacy_keys.json").exists())

        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        db.query("SELECT keySchemaVersion, panelLayoutJson FROM remotes WHERE id = 'legacy_keys'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(LegacyRemoteMigration.KEY_SCHEMA_VERSION, cursor.getInt(0))
            assertEquals(saved.panelLayout, Json.decodeFromString<RemotePanelLayout>(cursor.getString(1)))
        }
        db.query("SELECT buttonId, buttonKey, rawPatternJson FROM remote_buttons WHERE remoteId = 'legacy_keys'").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(saved.buttons.single().id, cursor.getString(0))
            assertEquals(saved.buttons.single().key?.name, cursor.getString(1))
            assertFalse(cursor.getString(2).contains('\n'))
        }

        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cold = RemoteRepository(testContext(dir, prefs), coldScope)
        try {
            cold.awaitLoaded()
            assertEquals(saved, cold.getRemote(incoming.id))
        } finally {
            coldScope.coroutineContext[Job]!!.cancelAndJoin()
            cold.close()
        }

        val exported = RemoteBackupCodec.decodeBackup(repo.exportRemotes())
        assertEquals(2, exported.version)
        assertEquals(saved, exported.remotes.single())
    }

    @Test fun volumeKeyMappingRoundTripsThroughPortablePreferencesAndBackup() = storage { repo, _, prefs ->
        assertEquals(PortablePreferences(false, false, false, HomeCardSubtitleMode.ROOM_AND_BRAND), repo.portablePreferences())

        repo.importBackup(
            RemoteBackup(remotes = emptyList()),
            emptyMap(),
            PortablePreferences(dynamicColors = true, pureBlack = false, volumeKeyMapping = true)
        )
        assertEquals(true, prefs.values["volume_key_mapping"])
        assertEquals(PortablePreferences(true, false, true, HomeCardSubtitleMode.ROOM_AND_BRAND), repo.portablePreferences())

        val exported = repo.exportRemotes(preferences = repo.portablePreferences())
        val decoded = RemoteBackupCodec.decodeBackup(exported)
        assertEquals(PortablePreferences(true, false, true, HomeCardSubtitleMode.ROOM_AND_BRAND), decoded.preferences)

        // Partial update with volumeKeyMapping == null preserves the stored value.
        repo.importBackup(
            RemoteBackup(remotes = emptyList()),
            emptyMap(),
            PortablePreferences(dynamicColors = false, pureBlack = null, volumeKeyMapping = null)
        )
        assertEquals(PortablePreferences(false, false, true, HomeCardSubtitleMode.ROOM_AND_BRAND), repo.portablePreferences())

        // Failed preference commit rolls back volume_key_mapping cleanly.
        prefs.failNextCommit = true
        assertTrue(
            runCatching {
                repo.importBackup(
                    RemoteBackup(remotes = emptyList()),
                    emptyMap(),
                    PortablePreferences(volumeKeyMapping = false)
                )
            }.isFailure
        )
        assertEquals(true, prefs.values["volume_key_mapping"])
    }

    @Test fun legacyBackupOmittingVolumeKeyMappingDecodesAndPreservesExistingPreference() = storage { repo, _, prefs ->
        val legacyJson = """
            {
              "format": "rimoat.backup",
              "version": 2,
              "remotes": [],
              "rooms": [],
              "preferences": {
                "dynamicColors": true,
                "pureBlack": false
              }
            }
        """.trimIndent()
        val decoded = RemoteBackupCodec.decodeBackup(legacyJson)
        assertEquals(
            PortablePreferences(dynamicColors = true, pureBlack = false, volumeKeyMapping = null, homeCardSubtitleMode = null),
            decoded.preferences
        )

        prefs.values["volume_key_mapping"] = true
        prefs.values["home_card_subtitle_mode"] = HomeCardSubtitleMode.ROOM_ONLY.name
        repo.importBackup(decoded, emptyMap(), decoded.preferences)
        assertEquals(true, prefs.values["use_dynamic_color"])
        assertEquals(false, prefs.values["pure_black_background"])
        assertEquals(true, prefs.values["volume_key_mapping"])
        assertEquals(HomeCardSubtitleMode.ROOM_ONLY.name, prefs.values["home_card_subtitle_mode"])
        assertEquals(PortablePreferences(true, false, true, HomeCardSubtitleMode.ROOM_ONLY), repo.portablePreferences())
    }

    @Test fun homeCardSubtitleModeRoundTripsAndRollsBackOnPreferenceFailure() = storage { repo, _, prefs ->
        repo.importBackup(
            RemoteBackup(remotes = emptyList()),
            emptyMap(),
            PortablePreferences(homeCardSubtitleMode = HomeCardSubtitleMode.BRAND_ONLY)
        )
        assertEquals(HomeCardSubtitleMode.BRAND_ONLY.name, prefs.values["home_card_subtitle_mode"])
        assertEquals(PortablePreferences(false, false, false, HomeCardSubtitleMode.BRAND_ONLY), repo.portablePreferences())

        val exported = repo.exportRemotes(preferences = repo.portablePreferences())
        val decoded = RemoteBackupCodec.decodeBackup(exported)
        assertEquals(HomeCardSubtitleMode.BRAND_ONLY, decoded.preferences?.homeCardSubtitleMode)

        prefs.failNextCommit = true
        assertTrue(
            runCatching {
                repo.importBackup(
                    RemoteBackup(remotes = emptyList()),
                    emptyMap(),
                    PortablePreferences(homeCardSubtitleMode = HomeCardSubtitleMode.NONE)
                )
            }.isFailure
        )
        assertEquals(HomeCardSubtitleMode.BRAND_ONLY.name, prefs.values["home_card_subtitle_mode"])
    }

    @Test fun consecutiveImportsUndoOnlyLatestAndFailedOrNoOpSecondPreservesFirst() = storage { repo, dir, prefs ->
        repo.saveRemote(remote)
        val originalBase = checkNotNull(repo.getRemote(remote.id))
        prefs.values["use_dynamic_color"] = false
        prefs.values["pure_black_background"] = false
        prefs.values["volume_key_mapping"] = false

        val firstIncoming = remote.copy(id = "first_import_remote", name = "First Imported", room = "RoomOne")
        val firstResult = repo.importBackupWithResult(
            RemoteBackup(remotes = listOf(firstIncoming), rooms = listOf("RoomOne")),
            emptyMap(),
            PortablePreferences(pureBlack = true)
        )
        assertEquals(1, firstResult.summary.newRemotes)
        assertTrue(firstResult.preferencesApplied)
        val firstStatus = repo.undoImportStatus.value as BackupImportUndoStatus.Available
        val snapshotAfterFirst = File(dir, "migration/before-import.json").readBytes()

        // Zero-change import (all conflicts kept, existing room, unchanged preference) must not clobber first undo.
        val noOpResult = repo.importBackupWithResult(
            RemoteBackup(remotes = listOf(firstIncoming.copy(name = "Ignored")), rooms = listOf("RoomOne")),
            mapOf(firstIncoming.id to ConflictChoice.KEEP),
            PortablePreferences(pureBlack = true)
        )
        assertEquals(0, noOpResult.summary.written)
        assertEquals(0, noOpResult.roomsAdded)
        assertFalse(noOpResult.preferencesApplied)
        assertEquals(firstStatus, repo.undoImportStatus.value)
        assertArrayEquals(snapshotAfterFirst, File(dir, "migration/before-import.json").readBytes())

        // Failed second import (preference commit fails) must roll back and keep first undo intact.
        prefs.failNextCommit = true
        val failingSecond = RemoteBackup(
            remotes = listOf(remote.copy(name = "Failed Overwrite"), remote.copy(id = "failed_add", room = "FailedRoom")),
            rooms = listOf("FailedRoom")
        )
        assertTrue(
            runCatching {
                repo.importBackupWithResult(
                    failingSecond,
                    mapOf(remote.id to ConflictChoice.OVERWRITE),
                    PortablePreferences(dynamicColors = true)
                )
            }.isFailure
        )
        assertFalse(File(dir, "migration/before-import.staged.json").exists())
        assertEquals(firstStatus, repo.undoImportStatus.value)
        assertArrayEquals(snapshotAfterFirst, File(dir, "migration/before-import.json").readBytes())
        assertEquals(originalBase, repo.getRemote(remote.id))
        assertNull(repo.getRemote("failed_add"))
        assertFalse("FailedRoom" in repo.rooms.value)

        // Failed second import (SQLite trigger abort) also preserves first undo.
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        db.execSQL(
            """CREATE TRIGGER reject_second_import BEFORE INSERT ON remotes WHEN NEW.id = 'failed_add'
               BEGIN SELECT RAISE(ABORT, 'Simulated DB failure'); END"""
        )
        assertTrue(
            runCatching {
                repo.importBackupWithResult(failingSecond, mapOf(remote.id to ConflictChoice.OVERWRITE))
            }.isFailure
        )
        db.execSQL("DROP TRIGGER reject_second_import")
        assertFalse(File(dir, "migration/before-import.staged.json").exists())
        assertEquals(firstStatus, repo.undoImportStatus.value)
        assertArrayEquals(snapshotAfterFirst, File(dir, "migration/before-import.json").readBytes())

        // Committed second import supersedes first undo scope: overwrites base, copies firstIncoming, adds second_new.
        val secondIncoming = RemoteBackup(
            remotes = listOf(
                remote.copy(name = "Overwritten By Second", room = "RoomTwo"),
                firstIncoming.copy(name = "Copied Source"),
                remote.copy(id = "second_import_remote", name = "Second Imported", room = "RoomTwo")
            ),
            rooms = listOf("RoomTwo")
        )
        val secondResult = repo.importBackupWithResult(
            secondIncoming,
            mapOf(
                remote.id to ConflictChoice.OVERWRITE,
                firstIncoming.id to ConflictChoice.COPY
            ),
            PortablePreferences(dynamicColors = true)
        )
        assertEquals(1, secondResult.summary.overwritten)
        assertEquals(1, secondResult.summary.copied)
        assertEquals(1, secondResult.summary.newRemotes)
        val secondStatus = repo.undoImportStatus.value as BackupImportUndoStatus.Available
        assertNotEquals(firstStatus.transactionId, secondStatus.transactionId)

        // Undo reverts ONLY the second import while preserving the first import's remote, room, and preference.
        val undoResult = repo.undoLastImport()
        assertEquals(secondStatus.transactionId, undoResult.transactionId)
        assertEquals(1, undoResult.remotesRestored)
        assertEquals(1, undoResult.addedRemotesRemoved)
        assertEquals(1, undoResult.copiedRemotesRemoved)
        assertEquals(1, undoResult.roomsRemoved)
        assertTrue(undoResult.preferencesRestored)
        assertEquals(listOf(UndoPreferenceField.DYNAMIC_COLORS), undoResult.restoredPreferenceFields)
        assertTrue(undoResult.skippedConflicts.isEmpty())

        assertEquals(originalBase, repo.getRemote(remote.id))
        assertEquals(firstIncoming, repo.getRemote(firstIncoming.id))
        assertNull(repo.getRemote("second_import_remote"))
        assertEquals(2, repo.remotes.value.size)
        assertTrue("RoomOne" in repo.rooms.value)
        assertFalse("RoomTwo" in repo.rooms.value)
        assertEquals(
            PortablePreferences(false, true, false, HomeCardSubtitleMode.ROOM_AND_BRAND),
            repo.portablePreferences()
        )
        assertEquals(BackupImportUndoStatus.None, repo.undoImportStatus.value)

        // Duplicate undo is rejected cleanly without touching stored data.
        val duplicateError = runCatching { repo.undoLastImport() }.exceptionOrNull()
        assertTrue(duplicateError is UiTextException)
        assertEquals(UiText.Resource(R.string.backup_undo_unavailable), (duplicateError as UiTextException).uiText)
        assertEquals(2, repo.loadAllRemotes().size)
    }

    @Test fun processRestartReconcilesInterruptedImportAndUndoWritesAndPreventsDuplicateUndo() = storage { repo, dir, prefs ->
        repo.saveRemote(remote)
        val originalBase = checkNotNull(repo.getRemote(remote.id))
        val incoming = remote.copy(id = "restart_added", name = "Restart Added", room = "RestartRoom")

        // Simulate crash immediately after DB commit and before staged snapshot is promoted.
        repo.afterImportDbCommitForTest = { throw IllegalStateException("Simulated crash after import DB commit") }
        assertTrue(
            runCatching {
                repo.importBackupWithResult(
                    RemoteBackup(remotes = listOf(incoming), rooms = listOf("RestartRoom")),
                    emptyMap(),
                    PortablePreferences(volumeKeyMapping = true)
                )
            }.isFailure
        )
        repo.afterImportDbCommitForTest = null
        assertTrue(File(dir, "migration/before-import.staged.json").exists())
        assertFalse(File(dir, "migration/before-import.json").exists())

        // Cold restart reconciles staged snapshot into before-import.json and restores full undo capability.
        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restarted1 = RemoteRepository(testContext(dir, prefs), scope1)
        try {
            restarted1.awaitLoaded()
            assertFalse(File(dir, "migration/before-import.staged.json").exists())
            assertTrue(File(dir, "migration/before-import.json").exists())
            assertTrue(restarted1.undoImportStatus.value is BackupImportUndoStatus.Available)
            assertEquals(listOf(originalBase), restarted1.readRecoverySnapshot().remotes)

            // Leave a truncated pre-commit staged file from a hypothetical later crash; restart must discard it.
            File(dir, "migration/before-import.staged.json").writeText("{truncated-staged")
        } finally {
            scope1.coroutineContext[Job]!!.cancelAndJoin()
            restarted1.close()
        }

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restarted2 = RemoteRepository(testContext(dir, prefs), scope2)
        try {
            restarted2.awaitLoaded()
            assertFalse(File(dir, "migration/before-import.staged.json").exists())
            assertTrue(restarted2.undoImportStatus.value is BackupImportUndoStatus.Available)

            // Simulate crash immediately after undo DB commit and before deleting before-import.json.
            restarted2.afterUndoDbCommitForTest = { throw IllegalStateException("Simulated crash after undo DB commit") }
            assertTrue(runCatching { restarted2.undoLastImport() }.isFailure)
            restarted2.afterUndoDbCommitForTest = null
            assertTrue(File(dir, "migration/before-import.json").exists())
        } finally {
            scope2.coroutineContext[Job]!!.cancelAndJoin()
            restarted2.close()
        }

        // Next process restart sees the undone marker, cleans up stale snapshot, and prevents duplicate undo.
        val scope3 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restarted3 = RemoteRepository(testContext(dir, prefs), scope3)
        try {
            restarted3.awaitLoaded()
            assertFalse(File(dir, "migration/before-import.json").exists())
            assertEquals(BackupImportUndoStatus.None, restarted3.undoImportStatus.value)
            assertEquals(listOf(originalBase), restarted3.remotes.value)
            assertFalse("RestartRoom" in restarted3.rooms.value)
            assertEquals(false, restarted3.portablePreferences().volumeKeyMapping)
            assertTrue(runCatching { restarted3.undoLastImport() }.isFailure)
        } finally {
            scope3.coroutineContext[Job]!!.cancelAndJoin()
            restarted3.close()
        }
    }

    @Test fun undoPreferenceOrDbFailureRollsBackAtomicallyAndRecoversOnRetry() = storage { repo, dir, prefs ->
        repo.saveRemote(remote)
        val originalBase = checkNotNull(repo.getRemote(remote.id))
        prefs.values["use_dynamic_color"] = false
        prefs.values["pure_black_background"] = false

        repo.importBackupWithResult(
            RemoteBackup(
                remotes = listOf(
                    remote.copy(name = "Replaced Name"),
                    remote.copy(id = "undo_retry_added", name = "Added Remote", room = "AddedRoom")
                ),
                rooms = listOf("AddedRoom")
            ),
            mapOf(remote.id to ConflictChoice.OVERWRITE),
            PortablePreferences(dynamicColors = true, pureBlack = true)
        )

        val rowsBeforeFailedUndo = snapshotRemoteRows(repo)
        val roomsBeforeFailedUndo = snapshotRoomRows(repo)
        val metaBeforeFailedUndo = snapshotMetaRows(repo)
        val snapshotBytesBeforeFailedUndo = File(dir, "migration/before-import.json").readBytes()

        // Preference commit failure during undo must roll back Room rows, rooms, meta marker, and snapshot.
        prefs.failNextCommit = true
        assertTrue(runCatching { repo.undoLastImport() }.isFailure)

        assertEquals(rowsBeforeFailedUndo, snapshotRemoteRows(repo))
        assertEquals(roomsBeforeFailedUndo, snapshotRoomRows(repo))
        assertEquals(metaBeforeFailedUndo, snapshotMetaRows(repo))
        assertArrayEquals(snapshotBytesBeforeFailedUndo, File(dir, "migration/before-import.json").readBytes())
        assertEquals(true, prefs.values["use_dynamic_color"])
        assertEquals(true, prefs.values["pure_black_background"])
        assertTrue(repo.undoImportStatus.value is BackupImportUndoStatus.Available)

        // Retry after transient failure resolves must succeed cleanly and persist across cold restart.
        val result = repo.undoLastImport()
        assertEquals(1, result.remotesRestored)
        assertEquals(1, result.addedRemotesRemoved)
        assertEquals(1, result.roomsRemoved)
        assertTrue(result.preferencesRestored)
        assertEquals(listOf(originalBase), repo.remotes.value)
        assertFalse("AddedRoom" in repo.rooms.value)
        assertEquals(false, prefs.values["use_dynamic_color"])
        assertEquals(false, prefs.values["pure_black_background"])
        assertFalse(File(dir, "migration/before-import.json").exists())

        val coldScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cold = RemoteRepository(testContext(dir, prefs), coldScope)
        try {
            cold.awaitLoaded()
            assertEquals(listOf(originalBase), cold.remotes.value)
            assertEquals(listOf("Occupied"), cold.rooms.value)
            assertEquals(BackupImportUndoStatus.None, cold.undoImportStatus.value)
        } finally {
            coldScope.coroutineContext[Job]!!.cancelAndJoin()
            cold.close()
        }
    }

    @Test fun legacyUnscopedCorruptedAndUncommittedSnapshotsAreBlockedWithoutModifyingData() = storage { repo, dir, prefs ->
        repo.saveRemote(remote)
        val saved = checkNotNull(repo.getRemote(remote.id))
        val baselineRows = snapshotRemoteRows(repo)
        val baselineRooms = snapshotRoomRows(repo)
        val snapshotFile = File(dir, "migration/before-import.json").apply { parentFile!!.mkdirs() }

        // 1. Legacy unscoped before-import.json (no undoRecord): readRecoverySnapshot works, undo refuses blind wipe.
        val legacyBackup = RemoteBackup(
            remotes = listOf(remote.copy(id = "older_only", name = "Older Remote")),
            rooms = listOf("OlderRoom")
        )
        snapshotFile.writeText(RemoteBackupCodec.encodeRecoverySnapshot(legacyBackup))
        assertEquals(legacyBackup, repo.readRecoverySnapshot())
        val legacyPreview = repo.prepareUndoLastImport()
        assertTrue(legacyPreview is BackupImportUndoPreview.LegacyUnscoped)
        assertTrue(repo.undoImportStatus.value is BackupImportUndoStatus.LegacyUnscoped)
        val legacyError = runCatching { repo.undoLastImport() }.exceptionOrNull()
        assertTrue(legacyError is UiTextException)
        assertEquals(UiText.Resource(R.string.backup_undo_legacy_unscoped_error), (legacyError as UiTextException).uiText)
        assertEquals(baselineRows, snapshotRemoteRows(repo))
        assertEquals(baselineRooms, snapshotRoomRows(repo))

        // 2. Corrupted snapshot JSON is blocked without touching data.
        snapshotFile.writeText("{corrupted-json")
        val corruptPreview = repo.prepareUndoLastImport()
        assertTrue(corruptPreview is BackupImportUndoPreview.Corrupted)
        assertEquals(BackupImportUndoStatus.Corrupted, repo.undoImportStatus.value)
        assertTrue(runCatching { repo.undoLastImport() }.isFailure)
        assertEquals(baselineRows, snapshotRemoteRows(repo))
        assertEquals(baselineRooms, snapshotRoomRows(repo))

        // 3. Valid structured snapshot whose transactionId is not committed in storage_meta is blocked.
        val fakeAdded = remote.copy(id = "ghost_remote", name = "Ghost")
        val uncommittedText = RemoteBackupCodec.encodeRecoverySnapshotDocument(
            RecoverySnapshotDocument(
                exportedAt = 1_700_000_000_000L,
                remotes = listOf(saved),
                rooms = listOf(saved.room),
                preferences = repo.portablePreferences(),
                undoRecord = BackupImportUndoRecord(
                    transactionId = "uncommitted-tx-id",
                    committedAt = 1_700_000_000_000L,
                    addedRemotes = listOf(
                        AddedRemoteUndoEntry(
                            id = fakeAdded.id,
                            name = fakeAdded.name,
                            room = fakeAdded.room,
                            committedFingerprint = RemoteBackupCodec.profileUndoFingerprint(fakeAdded)
                        )
                    )
                )
            )
        )
        snapshotFile.writeText(uncommittedText)
        val uncommittedPreview = repo.prepareUndoLastImport()
        assertEquals(BackupImportUndoPreview.UncommittedOrMismatched, uncommittedPreview)
        assertEquals(BackupImportUndoStatus.UncommittedOrMismatched, repo.undoImportStatus.value)
        val uncommittedError = runCatching { repo.undoLastImport() }.exceptionOrNull()
        assertTrue(uncommittedError is UiTextException)
        assertEquals(
            UiText.Resource(R.string.backup_undo_snapshot_uncommitted),
            (uncommittedError as UiTextException).uiText
        )
        assertEquals(baselineRows, snapshotRemoteRows(repo))
        assertEquals(baselineRooms, snapshotRoomRows(repo))
    }
}
