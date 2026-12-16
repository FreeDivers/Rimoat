package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ContextWrapper
import kotlinx.coroutines.*
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteStorageRegressionTest {
    @get:Rule val strings = AppStringsResourceRule()

    private fun context(dir: File) = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getFilesDir(): File = dir
    }

    private fun withTempStorage(
        prefix: String,
        block: suspend (dir: File, scope: CoroutineScope, track: (RemoteRepository) -> RemoteRepository) -> Unit
    ) = runBlocking {
        val dir = Files.createTempDirectory(prefix).toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repos = mutableListOf<RemoteRepository>()
        try {
            block(dir, scope) { repo -> repo.also { repos += it } }
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            repos.asReversed().forEach { it.close() }
            dir.deleteRecursively()
        }
    }

    @Test fun roomNamesReuseExistingSpellingAndTrashClearsOnlyDeletedVersions() = withTempStorage("rooms-trash-") { dir, scope, track ->
        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        assertEquals(File(dir, "db/rimoat.db").canonicalFile, repo.databaseFile.canonicalFile)
        repo.editRoom(null, "  Study  ")
        assertEquals(listOf("Study"), repo.rooms.value)
        assertTrue(runCatching { repo.editRoom(null, "study") }.isFailure)
        assertEquals("Study", resolveRoomName("  STUDY  ", repo.rooms.value))
        repo.saveRemote(RemoteProfile("kept", "Active remote"))
        repo.updateDetails("kept", "Active remote", " study ")
        assertEquals("Study", repo.remotes.value.single().room)
        repeat(2) {
            repo.saveRemote(RemoteProfile("deleted", "Deleted version $it"))
            repo.deleteRemote("deleted")
        }
        assertEquals(2, repo.deletedEntries().size)
        repo.emptyTrash()
        assertTrue(repo.deletedEntries().isEmpty())
        assertEquals("kept", repo.remotes.value.single().id)
        assertEquals(listOf("Study"), repo.rooms.value)
        val cold = track(RemoteRepository(context(dir), scope))
        cold.awaitLoaded()
        assertTrue(cold.deletedEntries().isEmpty())
        assertEquals("kept", cold.remotes.value.single().id)
        repo.emptyTrash()
    }

    @Test fun reloadClearsOldErrorsAndRetainsCurrentPartialFailures() = withTempStorage("reload-remotes-") { dir, scope, track ->
        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        repo.saveRemote(RemoteProfile("broken", "损坏遥控器"))
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        db.execSQL("UPDATE remotes SET panelLayoutJson = '{' WHERE id = 'broken'")
        assertTrue(repo.loadAllRemotes().isEmpty())
        assertEquals(UiText.resource(R.string.msg_remote_file_unreadable, "broken"), repo.errorMessage.value)

        repo.saveRemote(RemoteProfile("valid", "电视"))
        assertEquals(listOf("valid"), repo.loadAllRemotes().map { it.id })
        assertEquals(UiText.resource(R.string.msg_remote_file_unreadable, "broken"), repo.errorMessage.value)

        db.execSQL("UPDATE remotes SET panelLayoutJson = '{}' WHERE id = 'broken'")
        assertEquals(setOf("broken", "valid"), repo.loadAllRemotes().map { it.id }.toSet())
        assertNull(repo.errorMessage.value)

        db.execSQL("UPDATE remotes SET panelLayoutJson = '{' WHERE id = 'broken'")
        assertEquals(listOf("valid"), repo.loadAllRemotes().map { it.id })
        assertNotNull(repo.errorMessage.value)

        db.execSQL("DELETE FROM remotes WHERE id = 'broken'")
        assertEquals(listOf("valid"), repo.loadAllRemotes().map { it.id })
        assertNull(repo.errorMessage.value)
    }

    @Test fun corruptRoomMetadataDoesNotBlockProfilesAndIsPreservedForRecovery() = withTempStorage("corrupt-rooms-test") { dir, scope, track ->
        val codec = Json { encodeDefaults = true }
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val living = RemoteProfile("living", "电视", room = "客厅")
        File(remotesDir, "living.json").writeText(codec.encodeToString(RemoteProfile.serializer(), living))
        val broken = "[\"空房间\","
        File(dir, "rooms.json").writeText(broken)

        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        assertEquals(1, repo.remotes.value.size)
        assertEquals(listOf("客厅"), repo.rooms.value)
        assertEquals(UiText.Resource(R.string.msg_rooms_recovered), repo.errorMessage.value)
        assertFalse(File(remotesDir, "living.json").exists())

        repo.toggleFavorite("living")
        assertTrue(repo.getRemote("living")!!.isFavorite)
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("rooms-corrupt-") && it.readText() == broken })

        val cold = track(RemoteRepository(context(dir), scope))
        cold.awaitLoaded()
        assertEquals(listOf("客厅"), cold.rooms.value)
        assertTrue(cold.getRemote("living")!!.isFavorite)
        assertNull(cold.errorMessage.value)
    }

    @Test fun unreadableRoomPathDoesNotGetReplacedWithEmptyMetadata() = withTempStorage("unreadable-rooms-test") { dir, scope, track ->
        val roomsDir = File(dir, "rooms.json").apply { mkdir() }
        val preserved = File(roomsDir, "original").apply { writeText("preserve") }

        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        assertNotNull(repo.errorMessage.value)
        assertTrue(runCatching { repo.saveRemote(RemoteProfile("new", "电视")) }.isFailure)
        assertTrue(roomsDir.isDirectory)
        assertEquals("preserve", preserved.readText())
    }

    @Test fun invalidOrMismatchedLocalProfilesCannotProduceDuplicateListKeys() = withTempStorage("invalid-profile-test") { dir, scope, track ->
        val codec = Json { encodeDefaults = true; prettyPrint = true }
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val original = codec.encodeToString(RemoteProfile.serializer(), RemoteProfile("valid", "电视"))
        val invalidJson = codec.encodeToString(RemoteProfile.serializer(), RemoteProfile("../invalid", "电视"))
        File(remotesDir, "valid.json").writeText(original)
        File(remotesDir, "duplicate.json").writeText(original)
        File(remotesDir, "invalid.json").writeText(invalidJson)

        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        assertEquals(listOf("valid"), repo.remotes.value.map { it.id })
        assertFalse(File(remotesDir, "valid.json").exists())
        assertEquals(original, File(remotesDir, "duplicate.json").readText())
        assertEquals(invalidJson, File(remotesDir, "invalid.json").readText())

        val warning = repo.errorMessage.value as UiText.Resource
        assertEquals(R.string.msg_remote_file_unreadable, warning.id)
        assertEquals(1, warning.arguments.size)
        assertTrue(warning.arguments.single() in listOf("duplicate.json", "invalid.json"))

        assertEquals(listOf("valid"), repo.loadAllRemotes().map { it.id })
        assertNull(repo.errorMessage.value)
        assertTrue(File(remotesDir, "duplicate.json").exists())
        assertTrue(File(remotesDir, "invalid.json").exists())
    }

    @Test fun deletedRemotesStayDeletedAcrossRepositoryRecreation() = withTempStorage("remote-storage-test") { dir, scope, track ->
        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        repo.remotes.value.forEach { repo.deleteRemote(it.id) }
        assertTrue(repo.remotes.value.isEmpty())
        val cold = track(RemoteRepository(context(dir), scope))
        cold.awaitLoaded()
        assertTrue(cold.remotes.value.isEmpty())
    }

    @Test fun newInstallStartsEmptyAndExistingProfilesSurviveWithoutPresetSeeding() = withTempStorage("remote-empty-test") { dir, scope, track ->
        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        assertTrue(repo.remotes.value.isEmpty())
        val edited = RemoteProfile("preset_tv_xiaomi", "用户修改的遥控器")
        repo.saveRemote(edited)
        repo.saveRemote(RemoteProfile("custom", "学习得到的遥控器"))
        val cold = track(RemoteRepository(context(dir), scope))
        cold.awaitLoaded()
        assertEquals(2, cold.remotes.value.size)
        assertEquals(edited.name, cold.getRemote(edited.id)?.name)
        assertNotNull(cold.getRemote("custom"))
    }

    @Test fun roomRenameMoveAndRemovalPersistWithoutDeletingRemotes() = withTempStorage("room-storage-test") { dir, scope, track ->
        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        repo.editRoom(null, "客厅")
        repo.editRoom(null, "空房间")
        repo.saveRemote(RemoteProfile("learned", "学习遥控器"))
        repo.moveToRoom("learned", "客厅")
        repo.editRoom("客厅", "卧室")
        assertEquals("卧室", repo.getRemote("learned")?.room)
        assertTrue(runCatching { repo.editRoom("卧室", "空房间") }.isFailure)
        val cold = track(RemoteRepository(context(dir), scope))
        cold.awaitLoaded()
        assertEquals(setOf("卧室", "空房间"), cold.rooms.value.toSet())
        cold.editRoom("卧室", null)
        assertEquals("", cold.getRemote("learned")?.room)
        assertEquals(1, cold.remotes.value.size)
        assertEquals(listOf("空房间"), cold.rooms.value)
    }

    @Test fun failedReplacementKeepsOriginalAndRemovesTemporaryFile() {
        val dir = Files.createTempDirectory("remote-atomic-test").toFile()
        try {
            val target = File(dir, "profile.json").apply { mkdir() }
            val original = File(target, "original").apply { writeText("preserved") }
            assertTrue(runCatching { AtomicLocalFile.write(target, "new content") }.isFailure)
            assertEquals("preserved", original.readText())
            assertEquals(listOf("profile.json"), dir.listFiles()!!.map { it.name })
        } finally { dir.deleteRecursively() }
    }

    @Test fun pendingRoomRenameReplaysBeforeLoadingProfiles() = withTempStorage("room-recovery-test") { dir, scope, track ->
        val codec = Json { encodeDefaults = true }
        val first = RemoteProfile("first", "第一个", room = "旧房间")
        val second = RemoteProfile("second", "第二个", room = "旧房间")
        val planned = listOf(first, second).map { it.copy(room = "新房间") }
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        File(dir, "rooms.json").writeText("[\"旧房间\"]")
        // Simulate interruption after only one remote file was replaced.
        File(remotesDir, "first.json").writeText(codec.encodeToString(RemoteProfile.serializer(), planned[0]))
        File(remotesDir, "second.json").writeText(codec.encodeToString(RemoteProfile.serializer(), second))
        val profiles = codec.encodeToString(ListSerializer(RemoteProfile.serializer()), planned)
        File(dir, "room-mutation.json").writeText("{\"rooms\":[\"新房间\"],\"profiles\":$profiles}")

        val cold = track(RemoteRepository(context(dir), scope))
        cold.awaitLoaded()
        assertTrue(cold.remotes.value.all { it.room == "新房间" })
        assertEquals(listOf("新房间"), cold.rooms.value)
        assertFalse(File(dir, "room-mutation.json").exists())
        assertFalse(File(remotesDir, "first.json").exists())
        assertFalse(File(remotesDir, "second.json").exists())
        assertFalse(File(dir, "rooms.json").exists())
        assertEquals(2, cold.remotes.value.size)

        val reopened = track(RemoteRepository(context(dir), scope))
        reopened.awaitLoaded()
        assertTrue(reopened.remotes.value.all { it.room == "新房间" })
        assertEquals(listOf("新房间"), reopened.rooms.value)
    }

    @Test fun loadingLegacyFilesWritesMetadataOnceAndKeepsSignalAndLayoutReferences() = withTempStorage("key-migration-test") { dir, scope, track ->
        val old = RemoteProfile(
            "legacy", "TV", sourceRemoteId = "R_compat_stb_42_1", category = DeviceCategory.TV,
            updatedAt = 123L,
            buttons = listOf(
                RemoteButton(
                    "direction_上", "上", builtinLabel = "上",
                    rawPattern = listOf(9000, 4500, 560)
                )
            ),
            verifiedFunctions = listOf("上"),
            panelLayout = RemotePanelLayout(hidden = setOf("key:direction_上"))
        )
        val codec = Json { encodeDefaults = true }
        val file = File(dir, "remotes/legacy.json").apply { parentFile!!.mkdirs() }
        file.writeText(codec.encodeToString(RemoteProfile.serializer(), old))

        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        val first = repo.remotes.value.single()
        assertEquals(LegacyRemoteMigration.normalizeKeys(old), first)
        assertEquals(ApplianceType.SET_TOP_BOX, first.applianceType)
        assertEquals(42, first.brandIdx)
        assertEquals(listOf("UP"), first.verifiedFunctions)
        assertEquals(123L, first.updatedAt)
        assertFalse(file.exists())

        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        val persistedBefore = db.query(
            "SELECT updatedAt, keySchemaVersion, panelLayoutJson FROM remotes WHERE id = 'legacy'"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            listOf(cursor.getLong(0), cursor.getInt(1), cursor.getString(2))
        }
        val buttonBefore = db.query(
            "SELECT buttonId, buttonKey, rawPatternJson FROM remote_buttons WHERE remoteId = 'legacy' ORDER BY sortOrder ASC"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2))
        }
        assertEquals(123L, persistedBefore[0])
        assertEquals(LegacyRemoteMigration.KEY_SCHEMA_VERSION, persistedBefore[1])
        assertFalse((persistedBefore[2] as String).contains('\n'))
        assertFalse((buttonBefore[2] as String).contains('\n'))

        db.execSQL(
            """
            CREATE TRIGGER block_reload_rewrite
            BEFORE UPDATE ON remotes
            BEGIN
                SELECT RAISE(ABORT, 'Reload must not rewrite already-normalized row');
            END
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TRIGGER block_reload_button_rewrite
            BEFORE UPDATE ON remote_buttons
            BEGIN
                SELECT RAISE(ABORT, 'Reload must not rewrite already-normalized button row');
            END
            """.trimIndent()
        )
        try {
            assertEquals(first, repo.loadAllRemotes().single())
            assertNull(repo.errorMessage.value)
        } finally {
            db.execSQL("DROP TRIGGER IF EXISTS block_reload_rewrite")
            db.execSQL("DROP TRIGGER IF EXISTS block_reload_button_rewrite")
        }
        val persistedAfter = db.query(
            "SELECT updatedAt, keySchemaVersion, panelLayoutJson FROM remotes WHERE id = 'legacy'"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            listOf(cursor.getLong(0), cursor.getInt(1), cursor.getString(2))
        }
        val buttonAfter = db.query(
            "SELECT buttonId, buttonKey, rawPatternJson FROM remote_buttons WHERE remoteId = 'legacy' ORDER BY sortOrder ASC"
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2))
        }
        assertEquals(persistedBefore, persistedAfter)
        assertEquals(buttonBefore, buttonAfter)
    }

    @Test fun keyMigrationPreservesSavedTimestampsAndFavoriteOrderingAcrossReloads() = withTempStorage("key-order-test") { dir, scope, track ->
        val profiles = listOf(
            RemoteProfile("tv", "TV", category = DeviceCategory.TV, updatedAt = 1_000L),
            RemoteProfile("fan", "Fan", category = DeviceCategory.FAN, updatedAt = 3_000L),
            RemoteProfile("ac", "AC", category = DeviceCategory.AC, updatedAt = 2_000L),
            RemoteProfile("favorite", "Favorite", isFavorite = true, updatedAt = 500L)
        )
        val codec = Json { encodeDefaults = true }
        val directory = File(dir, "remotes").apply { mkdirs() }
        profiles.forEach { File(directory, "${it.id}.json").writeText(codec.encodeToString(RemoteProfile.serializer(), it)) }

        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        repeat(2) {
            val loaded = repo.remotes.value
            assertEquals(listOf("favorite", "fan", "ac", "tv"), loaded.map { it.id })
            assertEquals(profiles.associate { it.id to it.updatedAt }, loaded.associate { it.id to it.updatedAt })
            assertTrue(loaded.all { it.keySchemaVersion == LegacyRemoteMigration.KEY_SCHEMA_VERSION })
            val dbRows = buildMap {
                db.query("SELECT id, updatedAt, keySchemaVersion FROM remotes").use { cursor ->
                    while (cursor.moveToNext()) {
                        put(cursor.getString(0), cursor.getLong(1) to cursor.getInt(2))
                    }
                }
            }
            loaded.forEach { profile ->
                assertFalse(File(directory, "${profile.id}.json").exists())
                assertEquals(profile.updatedAt to LegacyRemoteMigration.KEY_SCHEMA_VERSION, dbRows[profile.id])
            }
            repo.loadAllRemotes()
        }
    }
}
