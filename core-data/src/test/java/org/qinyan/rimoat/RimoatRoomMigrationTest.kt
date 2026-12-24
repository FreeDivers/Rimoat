package org.qinyan.rimoat

import org.qinyan.rimoat.i18n.R
import android.app.Application
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.db.RimoatDatabase
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.Locale
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RimoatRoomMigrationTest {
    @get:Rule val strings = AppStringsResourceRule()

    private val legacyJson = Json { encodeDefaults = true; prettyPrint = true }

    private val legacyStandardNecPowerPattern = listOf(
        9000, 4500,
        560, 560, 560, 560, 560, 1690, 560, 560,
        560, 560, 560, 560, 560, 560, 560, 560,
        560, 1690, 560, 1690, 560, 560, 560, 1690,
        560, 1690, 560, 1690, 560, 1690, 560, 1690,
        560, 560, 560, 560, 560, 560, 560, 1690,
        560, 560, 560, 560, 560, 560, 560, 560,
        560, 1690, 560, 1690, 560, 1690, 560, 560,
        560, 1690, 560, 1690, 560, 1690, 560, 1690,
        560
    )

    private class MemoryPreferences {
        val values = mutableMapOf<String, Any?>()
        var failNextCommit = false
        val preferences: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "contains" -> values.containsKey(args!![0] as String)
                "getBoolean" -> values[args!![0] as String] as? Boolean ?: args[1]
                "getString" -> values[args!![0] as String] as? String ?: args[1]
                "getStringSet" -> {
                    @Suppress("UNCHECKED_CAST")
                    (values[args!![0] as String] as? Set<String>)?.let { LinkedHashSet(it) } ?: args[1]
                }
                "edit" -> {
                    val writes = mutableMapOf<String, Any?>()
                    val removals = mutableSetOf<String>()
                    lateinit var editor: SharedPreferences.Editor
                    editor = Proxy.newProxyInstance(
                        SharedPreferences.Editor::class.java.classLoader,
                        arrayOf(SharedPreferences.Editor::class.java)
                    ) { _, editMethod, editArgs ->
                        when (editMethod.name) {
                            "putBoolean" -> {
                                val key = editArgs!![0] as String
                                removals.remove(key)
                                writes[key] = editArgs[1] as Boolean
                                editor
                            }
                            "putString" -> {
                                val key = editArgs!![0] as String
                                removals.remove(key)
                                writes[key] = editArgs[1] as String?
                                editor
                            }
                            "putStringSet" -> {
                                @Suppress("UNCHECKED_CAST")
                                val key = editArgs!![0] as String
                                removals.remove(key)
                                writes[key] = (editArgs[1] as? Set<String>)?.let { LinkedHashSet(it) }
                                editor
                            }
                            "remove" -> {
                                val key = editArgs!![0] as String
                                writes.remove(key)
                                removals.add(key)
                                editor
                            }
                            "commit" -> if (failNextCommit) {
                                failNextCommit = false
                                false
                            } else {
                                removals.forEach(values::remove)
                                values.putAll(writes)
                                true
                            }
                            else -> error("Unexpected editor method: ${editMethod.name}")
                        }
                    } as SharedPreferences.Editor
                    editor
                }
                else -> error("Unexpected preferences method: ${method.name}")
            }
        } as SharedPreferences
    }

    private fun isolatedContext(dir: File, prefs: MemoryPreferences? = null) =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File = dir
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                prefs?.preferences ?: super.getSharedPreferences(name, mode)
        }

    private fun withTempDir(prefix: String, block: suspend (File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory(prefix).toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun <T> withRepo(
        dir: File,
        prefs: MemoryPreferences? = null,
        upgradeCatalog: (suspend (RemoteProfile) -> RemoteProfile)? = null,
        block: suspend (RemoteRepository) -> T
    ): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = RemoteRepository(
            context = isolatedContext(dir, prefs),
            scope = scope,
            upgradeCatalog = upgradeCatalog
        )
        return try {
            repo.awaitLoaded()
            block(repo)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            repo.close()
        }
    }

    private fun queryMeta(db: SupportSQLiteDatabase, key: String): String? =
        db.query("SELECT value FROM storage_meta WHERE key = ?", arrayOf(key)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun queryInt(db: SupportSQLiteDatabase, sql: String, args: Array<out Any> = emptyArray()): Int =
        (if (args.isEmpty()) db.query(sql) else db.query(sql, args)).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private fun queryString(db: SupportSQLiteDatabase, sql: String, args: Array<out Any> = emptyArray()): String =
        (if (args.isEmpty()) db.query(sql) else db.query(sql, args)).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getString(0)
        }

    private fun queryNames(db: SupportSQLiteDatabase, sql: String): Set<String> = buildSet {
        db.query(sql).use { cursor ->
            while (cursor.moveToNext()) add(cursor.getString(0))
        }
    }

    private fun queryColumnNames(db: SupportSQLiteDatabase, table: String): Set<String> = buildSet {
        db.query("PRAGMA table_info($table)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) add(cursor.getString(nameIdx))
        }
    }

    @Test
    fun endToEndLegacyJsonMigrationPreservesValidDataAndKeepsCorruptAndUnrelatedFiles() = withTempDir("room-e2e-") { dir ->
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val trashDir = File(remotesDir, ".trash").apply { mkdirs() }
        val migrationDir = File(dir, "migration").apply { mkdirs() }

        val legacyTv = RemoteProfile(
            id = "legacy_tv",
            name = "Legacy TV",
            brand = "BrandA",
            category = DeviceCategory.TV,
            room = "Living Room",
            sourceRemoteId = "R_compat_stb_42_1",
            updatedAt = 12_345L,
            lastUsedAt = 999L,
            verifiedFunctions = listOf("上"),
            panelLayout = RemotePanelLayout(
                order = listOf("key:direction_上", "key:power"),
                hidden = setOf("key:direction_左")
            ),
            buttons = listOf(
                RemoteButton("direction_上", "上", builtinLabel = "上", rawPattern = listOf(9000, 4500, 560)),
                RemoteButton("direction_左", "左", builtinLabel = "左", rawPattern = listOf(4500, 4500, 560)),
                RemoteButton("power", "Power", signalType = SignalType.NEC, necAddress = 0x00FF, necCommand = 0x08)
            )
        )
        val legacyGree = LegacyRemoteMigration.greeAc.copy(
            sourceRemoteId = null,
            acProtocolId = null,
            useStaticAcButtons = false,
            updatedAt = 23_456L,
            acSettings = AcSettings(
                powerOn = true,
                temperature = 23,
                mode = AcMode.HEAT,
                fanSpeed = AcFanSpeed.HIGH,
                timerMinutes = 90
            ),
            buttons = LegacyRemoteMigration.greeAc.buttons.map { button ->
                button.copy(signalType = SignalType.RAW, frequencyHz = 38000, rawPattern = legacyStandardNecPowerPattern)
            }
        )
        val catalogTv = RemoteProfile(
            id = "catalog_tv",
            name = "Catalog TV",
            category = DeviceCategory.TV,
            catalogVersion = 0,
            updatedAt = 34_567L,
            buttons = listOf(
                RemoteButton("power", "Power", signalType = SignalType.NEC, necAddress = 0x00FF, necCommand = 0x12)
            )
        )
        val trashV1Id = "trash_id-1700000001000-00000000-0000-0000-0000-000000000001.json"
        val trashV2Id = "trash_id-1700000002000-00000000-0000-0000-0000-000000000002.json"
        val trashV1 = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "trash_id",
                name = "Deleted v1",
                buttons = listOf(RemoteButton("pwr", "Power", rawPattern = listOf(1200, 600, 600)))
            )
        )
        val trashV2 = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "trash_id",
                name = "Deleted v2",
                buttons = listOf(RemoteButton("pwr", "Power", signalType = SignalType.NEC, necAddress = 0x1234, necCommand = 0x22))
            )
        )

        File(remotesDir, "legacy_tv.json").writeText(legacyJson.encodeToString(legacyTv))
        File(remotesDir, "preset_ac_gree.json").writeText(legacyJson.encodeToString(legacyGree))
        File(remotesDir, "catalog_tv.json").writeText(legacyJson.encodeToString(catalogTv))
        File(remotesDir, "corrupt_profile.json").writeText("{broken")
        File(trashDir, trashV1Id).writeText(legacyJson.encodeToString(trashV1))
        File(trashDir, trashV2Id).writeText(legacyJson.encodeToString(trashV2))
        File(trashDir, "corrupt_trash.json").writeText("{")
        File(dir, "rooms.json").writeText("""["Guest Room","Study"]""")

        val snapshotBackup = RemoteBackup(
            remotes = listOf(LegacyRemoteMigration.normalizeKeys(catalogTv)),
            rooms = listOf("Study"),
            preferences = PortablePreferences(dynamicColors = true, pureBlack = false)
        )
        val snapshotText = RemoteBackupCodec.encodeRecoverySnapshot(snapshotBackup)
        val snapshotFile = File(migrationDir, "before-import.json").apply { writeText(snapshotText) }
        val unrelatedFile = File(dir, "unrelated-notes.txt").apply { writeText("do not remove") }

        var catalogUpgrades = 0
        val upgrader: suspend (RemoteProfile) -> RemoteProfile = { profile ->
            if (profile.id == "catalog_tv" && profile.catalogVersion < 3) {
                catalogUpgrades++
                profile.copy(catalogVersion = 3)
            } else {
                profile
            }
        }

        withRepo(dir, upgradeCatalog = upgrader) { repo ->
            assertEquals(File(dir, "db/rimoat.db").canonicalFile, repo.databaseFile.canonicalFile)
            assertTrue(repo.databaseFile.exists())
            assertEquals(3, repo.remotes.value.size)

            val migratedTv = checkNotNull(repo.getRemote("legacy_tv"))
            assertEquals(LegacyRemoteMigration.normalizeKeys(legacyTv), migratedTv)
            assertEquals(listOf("direction_up", "direction_left", "power"), migratedTv.buttons.map { it.id })
            assertEquals(listOf("key:direction_up", "key:power"), migratedTv.panelLayout.order)
            assertEquals(setOf("key:direction_left"), migratedTv.panelLayout.hidden)
            assertEquals(ApplianceType.SET_TOP_BOX, migratedTv.applianceType)
            assertEquals(42, migratedTv.brandIdx)
            assertEquals(listOf("UP"), migratedTv.verifiedFunctions)
            assertEquals(12_345L, migratedTv.updatedAt)
            assertEquals(999L, migratedTv.lastUsedAt)

            val migratedGree = checkNotNull(repo.getRemote("preset_ac_gree"))
            assertEquals(184, migratedGree.acProtocolId)
            assertEquals("R_air_25_1", migratedGree.sourceRemoteId)
            assertFalse(migratedGree.useStaticAcButtons)
            assertEquals(legacyGree.acSettings, migratedGree.acSettings)
            assertEquals(23_456L, migratedGree.updatedAt)
            assertEquals(GreeAcSignals.power, migratedGree.buttons.first { it.id == "ac_power" }.rawPattern)

            val migratedCatalog = checkNotNull(repo.getRemote("catalog_tv"))
            assertEquals(3, migratedCatalog.catalogVersion)
            assertEquals(34_567L, migratedCatalog.updatedAt)
            assertEquals(1, catalogUpgrades)

            val trash = repo.deletedEntries()
            assertEquals(listOf(trashV2Id, trashV1Id), trash.map { it.entryId })
            assertEquals(listOf(1700000002000L, 1700000001000L), trash.map { it.deletedAt })
            assertEquals(trashV2.buttons, trash[0].profile.buttons)
            assertEquals(trashV1.buttons, trash[1].profile.buttons)

            assertEquals(listOf("Guest Room", "Living Room", "Study"), repo.rooms.value)

            val warning = repo.errorMessage.value as UiText.Resource
            assertEquals(R.string.msg_remote_file_unreadable, warning.id)
            assertTrue(warning.arguments.single() in listOf("corrupt_profile.json", "corrupt_trash.json"))

            assertFalse(File(remotesDir, "legacy_tv.json").exists())
            assertFalse(File(remotesDir, "preset_ac_gree.json").exists())
            assertFalse(File(remotesDir, "catalog_tv.json").exists())
            assertFalse(File(trashDir, trashV1Id).exists())
            assertFalse(File(trashDir, trashV2Id).exists())
            assertFalse(File(dir, "rooms.json").exists())

            assertEquals("{broken", File(remotesDir, "corrupt_profile.json").readText())
            assertEquals("{", File(trashDir, "corrupt_trash.json").readText())
            assertEquals(snapshotText, snapshotFile.readText())
            assertEquals("do not remove", unrelatedFile.readText())

            val db = repo.openDatabaseForTest().openHelper.writableDatabase
            assertEquals("done", queryMeta(db, "legacy_json_migrated_v1"))
            assertNull(queryMeta(db, "legacy_json_cleanup_paths_v1"))
        }

        withRepo(dir, upgradeCatalog = upgrader) { cold ->
            assertEquals(3, cold.remotes.value.size)
            assertEquals(2, cold.deletedEntries().size)
            assertEquals(listOf("Guest Room", "Living Room", "Study"), cold.rooms.value)
            assertEquals(snapshotBackup, cold.readRecoverySnapshot())
            assertNull(cold.errorMessage.value)
            assertEquals(1, catalogUpgrades)
        }
    }

    @Test
    fun cleanLegacyMigrationRemovesEmptyLegacyDirectories() = withTempDir("room-clean-dirs-") { dir ->
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val trashDir = File(remotesDir, ".trash").apply { mkdirs() }
        File(remotesDir, "only.json").writeText(legacyJson.encodeToString(RemoteProfile("only", "Only TV", room = "Studio")))
        File(trashDir, "old-1700000000000-00000000-0000-0000-0000-000000000001.json").writeText(
            legacyJson.encodeToString(RemoteProfile("old", "Old TV"))
        )
        File(dir, "rooms.json").writeText("""["Studio","Hallway"]""")

        withRepo(dir) { repo ->
            assertNull(repo.errorMessage.value)
            assertEquals(listOf("only"), repo.remotes.value.map { it.id })
            assertEquals(1, repo.deletedEntries().size)
            assertEquals(listOf("Hallway", "Studio"), repo.rooms.value)
            assertFalse(trashDir.exists())
            assertFalse(remotesDir.exists())
            assertFalse(File(dir, "rooms.json").exists())
        }
    }

    @Test
    fun legacyMigrationReplaysPendingMigrationRoomAndImportJournalsInOrder() = withTempDir("room-journals-") { dir ->
        val prefs = MemoryPreferences().apply {
            values["use_dynamic_color"] = false
            values["pure_black_background"] = true
        }
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val migrationDir = File(dir, "migration").apply { mkdirs() }

        val existingOriginal = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile("r_existing", "Restored Original", room = "Old Room", updatedAt = 100L)
        )
        val existingOriginalJson = legacyJson.encodeToString(existingOriginal)
        File(remotesDir, "r_existing.json").writeText(
            legacyJson.encodeToString(existingOriginal.copy(name = "Partial Overwrite"))
        )
        File(remotesDir, "r_aborted_migration.json").writeText(
            legacyJson.encodeToString(RemoteProfile("r_aborted_migration", "Aborted"))
        )
        val pendingMigration = File(migrationDir, "pending.json").apply {
            writeText(
                """{"originals":{"remotes/r_existing.json":${Json.encodeToString(existingOriginalJson)},"remotes/r_aborted_migration.json":null},"preferences":{"dynamicColors":true,"pureBlack":false}}"""
            )
        }

        val roomRemote = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile("r_room", "Room Remote", room = "Old Room", updatedAt = 200L)
        )
        val roomRemoteUpdated = roomRemote.copy(room = "Renamed Room")
        File(remotesDir, "r_room.json").writeText(legacyJson.encodeToString(roomRemote))
        val plannedProfiles = legacyJson.encodeToString(ListSerializer(RemoteProfile.serializer()), listOf(roomRemoteUpdated))
        val roomJournal = File(dir, "room-mutation.json").apply {
            writeText("""{"rooms":["Empty Room","Old Room","Renamed Room"],"profiles":$plannedProfiles}""")
        }

        File(remotesDir, "r_partial_import.json").writeText(
            legacyJson.encodeToString(RemoteProfile("r_partial_import", "Partial Import"))
        )
        val importJournal = File(remotesDir, ".import-pending.json").apply {
            writeText("""["r_partial_import"]""")
        }
        val unrelated = File(dir, "unrelated.txt").apply { writeText("keep me") }

        withRepo(dir, prefs) { repo ->
            assertEquals(setOf("r_existing", "r_room"), repo.remotes.value.map { it.id }.toSet())
            assertEquals("Restored Original", repo.getRemote("r_existing")?.name)
            assertEquals("Old Room", repo.getRemote("r_existing")?.room)
            assertEquals("Renamed Room", repo.getRemote("r_room")?.room)
            assertNull(repo.getRemote("r_aborted_migration"))
            assertNull(repo.getRemote("r_partial_import"))
            assertEquals(listOf("Empty Room", "Old Room", "Renamed Room"), repo.rooms.value)
            assertEquals(true, prefs.values["use_dynamic_color"])
            assertEquals(false, prefs.values["pure_black_background"])
            assertFalse(pendingMigration.exists())
            assertFalse(roomJournal.exists())
            assertFalse(importJournal.exists())
            assertFalse(File(remotesDir, "r_aborted_migration.json").exists())
            assertFalse(File(remotesDir, "r_partial_import.json").exists())
            assertEquals("keep me", unrelated.readText())
        }
    }

    @Test
    fun legacyMigrationHandlesCorruptRoomsJsonAndPreservesBackup() = withTempDir("room-corrupt-rooms-") { dir ->
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        File(remotesDir, "tv.json").writeText(legacyJson.encodeToString(RemoteProfile("tv", "Den TV", room = "Den")))
        val broken = "[\"Broken\","
        File(dir, "rooms.json").writeText(broken)

        withRepo(dir) { repo ->
            assertEquals(listOf("tv"), repo.remotes.value.map { it.id })
            assertEquals(listOf("Den"), repo.rooms.value)
            assertEquals(UiText.Resource(R.string.msg_rooms_recovered), repo.errorMessage.value)
            assertFalse(File(remotesDir, "tv.json").exists())
            assertTrue(dir.listFiles().orEmpty().any { it.name.startsWith("rooms-corrupt-") && it.readText() == broken })
        }
    }

    @Test
    fun legacyMigrationCatalogUpgradeFailureKeepsPreCatalogProfileAndRecordsError() = withTempDir("room-catalog-fail-") { dir ->
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val profile = RemoteProfile(
            id = "failing_catalog",
            name = "Catalog TV",
            category = DeviceCategory.TV,
            updatedAt = 500L,
            buttons = listOf(RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560)))
        )
        File(remotesDir, "failing_catalog.json").writeText(legacyJson.encodeToString(profile))

        withRepo(dir, upgradeCatalog = { throw IllegalStateException("Catalog read failure") }) { repo ->
            assertEquals(LegacyRemoteMigration.normalizeKeys(profile), repo.getRemote("failing_catalog"))
            assertFalse(File(remotesDir, "failing_catalog.json").exists())
            assertEquals(
                UiText.resource(R.string.msg_button_upgrade_failed, "Catalog TV"),
                repo.errorMessage.value
            )
        }
    }

    @Test
    fun migrationIsIdempotentAcrossRestartsAndResumesPendingCleanupWithoutRevertingRoomEdits() = withTempDir("room-idempotent-") { dir ->
        val remotesDir = File(dir, "remotes").apply { mkdirs() }
        val trashDir = File(remotesDir, ".trash").apply { mkdirs() }
        val trashFileName = "deleted-1700000000000-00000000-0000-0000-0000-000000000001.json"

        val legacyAlpha = RemoteProfile("alpha", "Legacy Alpha", room = "Legacy Room", updatedAt = 100L)
        val legacyBeta = RemoteProfile("beta", "Legacy Beta", updatedAt = 200L)
        val legacyDeleted = RemoteProfile("deleted", "Deleted Remote")

        File(remotesDir, "alpha.json").writeText(legacyJson.encodeToString(legacyAlpha))
        File(remotesDir, "beta.json").writeText(legacyJson.encodeToString(legacyBeta))
        File(trashDir, trashFileName).writeText(legacyJson.encodeToString(legacyDeleted))
        File(dir, "rooms.json").writeText("""["Legacy Room"]""")

        withRepo(dir) { repo ->
            assertEquals("done", queryMeta(repo.openDatabaseForTest().openHelper.writableDatabase, "legacy_json_migrated_v1"))
            repo.updateDetails("alpha", "Edited Alpha", "New Room")
            repo.saveRemote(RemoteProfile("gamma", "Gamma TV"))
        }

        // Phase A: Once marked done, restarting must ignore stray legacy files and preserve Room edits.
        remotesDir.mkdirs()
        val strayAlpha = File(remotesDir, "alpha.json").apply {
            writeText(legacyJson.encodeToString(legacyAlpha))
        }
        withRepo(dir) { repo ->
            assertEquals(3, repo.remotes.value.size)
            assertEquals("Edited Alpha", repo.getRemote("alpha")?.name)
            assertEquals("New Room", repo.getRemote("alpha")?.room)
            assertEquals("Gamma TV", repo.getRemote("gamma")?.name)
            assertEquals(1, repo.deletedEntries().size)
            assertTrue(strayAlpha.exists())

            // Phase B: Simulate crash after DB commit and before legacy cleanup finished.
            trashDir.mkdirs()
            File(remotesDir, "beta.json").writeText(legacyJson.encodeToString(legacyBeta))
            File(trashDir, trashFileName).writeText(legacyJson.encodeToString(legacyDeleted))
            File(dir, "rooms.json").writeText("""["Legacy Room"]""")
            File(remotesDir, "corrupt.json").writeText("{")
            val snapshotFile = File(dir, "migration/before-import.json").apply {
                parentFile!!.mkdirs()
                writeText(RemoteBackupCodec.encodeRecoverySnapshot(RemoteBackup(remotes = emptyList())))
            }
            assertTrue(snapshotFile.exists())
            File(dir, "unrelated.txt").writeText("preserve")

            val db = repo.openDatabaseForTest().openHelper.writableDatabase
            val cleanupPaths = Json.encodeToString(
                listOf(
                    "remotes/alpha.json",
                    "remotes/beta.json",
                    "remotes/.trash/$trashFileName",
                    "rooms.json"
                )
            )
            db.execSQL(
                "INSERT OR REPLACE INTO storage_meta (key, value) VALUES (?, ?)",
                arrayOf("legacy_json_migrated_v1", "migrated")
            )
            db.execSQL(
                "INSERT OR REPLACE INTO storage_meta (key, value) VALUES (?, ?)",
                arrayOf("legacy_json_cleanup_paths_v1", cleanupPaths)
            )
        }

        withRepo(dir) { resumed ->
            assertFalse(File(remotesDir, "alpha.json").exists())
            assertFalse(File(remotesDir, "beta.json").exists())
            assertFalse(File(trashDir, trashFileName).exists())
            assertFalse(File(dir, "rooms.json").exists())
            assertFalse(trashDir.exists())

            assertEquals("{", File(remotesDir, "corrupt.json").readText())
            assertTrue(File(dir, "migration/before-import.json").exists())
            assertEquals("preserve", File(dir, "unrelated.txt").readText())

            assertEquals(3, resumed.remotes.value.size)
            assertEquals("Edited Alpha", resumed.getRemote("alpha")?.name)
            assertEquals("New Room", resumed.getRemote("alpha")?.room)
            assertEquals("Legacy Beta", resumed.getRemote("beta")?.name)
            assertEquals("Gamma TV", resumed.getRemote("gamma")?.name)
            assertEquals(1, resumed.deletedEntries().size)

            val db = resumed.openDatabaseForTest().openHelper.writableDatabase
            assertEquals("done", queryMeta(db, "legacy_json_migrated_v1"))
            assertNull(queryMeta(db, "legacy_json_cleanup_paths_v1"))
        }
    }

    @Test
    fun partialUpdatesNeverTouchButtonsJsonAndStoreCompactJson() = withTempDir("room-partial-update-") { dir ->
        val buttons = listOf(
            RemoteButton("power", "Power", rawPattern = listOf(9000, 4500, 560, 1690)),
            RemoteButton("mute", "Mute", signalType = SignalType.NEC, necAddress = 0x00FF, necCommand = 0x09)
        )
        val initial = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "ac_main",
                name = "Main AC",
                category = DeviceCategory.AC,
                room = "Living",
                acProtocolId = 27,
                buttons = buttons
            )
        )
        val expectedAcSettings = AcSettings(temperature = 22, mode = AcMode.HEAT, fanSpeed = AcFanSpeed.LOW)
        val expectedLayout = RemotePanelLayout(order = listOf("key:power", "key:mute"), hidden = setOf("key:mute"))
        val updatedPowerButton = initial.buttons.first { it.id == "power" }.copy(rawPattern = listOf(4500, 4500, 560))

        withRepo(dir) { repo ->
            repo.saveRemote(initial)
            repo.setUpdatedAtForTest(initial.id, 1_000L)

            val db = repo.openDatabaseForTest().openHelper.writableDatabase
            val storedButtonsCount = queryInt(
                db,
                "SELECT COUNT(*) FROM remote_buttons WHERE remoteId = ?",
                arrayOf(initial.id)
            )
            assertEquals(initial.buttons.size, storedButtonsCount)
            val storedPowerRaw = queryString(
                db,
                "SELECT rawPatternJson FROM remote_buttons WHERE remoteId = ? AND buttonId = 'power'",
                arrayOf(initial.id)
            )
            assertFalse(storedPowerRaw.contains('\n'))

            db.execSQL(
                """
                CREATE TRIGGER block_buttons_rewrite
                BEFORE UPDATE ON remote_buttons
                BEGIN
                    SELECT RAISE(ABORT, 'remote_buttons must not be rewritten during metadata update');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER block_buttons_delete
                BEFORE DELETE ON remote_buttons
                BEGIN
                    SELECT RAISE(ABORT, 'remote_buttons must not be deleted during metadata update');
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER block_row_replace
                BEFORE DELETE ON remotes
                BEGIN
                    SELECT RAISE(ABORT, 'partial update must not replace row');
                END
                """.trimIndent()
            )

            repo.markUsed(initial.id)
            assertEquals(1_000L, repo.getRemote(initial.id)!!.updatedAt)
            assertTrue(repo.getRemote(initial.id)!!.lastUsedAt > 0L)

            repo.updateAcSettings(initial.id, expectedAcSettings)
            assertEquals(1_000L, repo.getRemote(initial.id)!!.updatedAt)
            assertEquals(expectedAcSettings, repo.getRemote(initial.id)!!.acSettings)
            assertTrue(repo.getRemote(initial.id)!!.lastSentAt > 0L)

            repo.toggleFavorite(initial.id)
            assertTrue(repo.getRemote(initial.id)!!.isFavorite)

            repo.updateDetails(initial.id, "Updated AC", "Bedroom")
            assertEquals("Updated AC", repo.getRemote(initial.id)!!.name)
            assertEquals("Bedroom", repo.getRemote(initial.id)!!.room)

            repo.editRoom(null, "Office")
            repo.moveToRoom(initial.id, "Office")
            assertEquals("Office", repo.getRemote(initial.id)!!.room)

            repo.updatePanelLayout(initial.id, expectedLayout)
            assertEquals(expectedLayout, repo.getRemote(initial.id)!!.panelLayout)

            val beforeRoomEditsUpdatedAt = repo.getRemote(initial.id)!!.updatedAt
            repo.editRoom("Office", "Study")
            assertEquals("Study", repo.getRemote(initial.id)!!.room)
            assertEquals(beforeRoomEditsUpdatedAt, repo.getRemote(initial.id)!!.updatedAt)

            repo.editRoom("Study", null)
            assertEquals("", repo.getRemote(initial.id)!!.room)
            assertEquals(beforeRoomEditsUpdatedAt, repo.getRemote(initial.id)!!.updatedAt)

            // Confirm the UPDATE ON remote_buttons trigger actively aborts button writes.
            db.execSQL("DROP TRIGGER block_row_replace")
            db.execSQL("DROP TRIGGER block_buttons_delete")
            assertTrue(runCatching { repo.updateButton(initial.id, updatedPowerButton) }.isFailure)
            assertEquals(
                storedPowerRaw,
                queryString(
                    db,
                    "SELECT rawPatternJson FROM remote_buttons WHERE remoteId = ? AND buttonId = 'power'",
                    arrayOf(initial.id)
                )
            )
        }

        withRepo(dir) { cold ->
            val persisted = checkNotNull(cold.getRemote(initial.id))
            assertEquals("Updated AC", persisted.name)
            assertEquals("", persisted.room)
            assertTrue(persisted.isFavorite)
            assertEquals(expectedAcSettings, persisted.acSettings)
            assertEquals(expectedLayout, persisted.panelLayout)
            assertEquals(initial.buttons, persisted.buttons)

            val db = cold.openDatabaseForTest().openHelper.writableDatabase
            db.execSQL("DROP TRIGGER IF EXISTS block_buttons_rewrite")
            cold.updateButton(initial.id, updatedPowerButton)
            assertEquals(
                updatedPowerButton.rawPattern,
                cold.getRemote(initial.id)!!.buttons.first { it.id == "power" }.rawPattern
            )
        }

        withRepo(dir) { afterButtonUpdate ->
            assertEquals(
                updatedPowerButton.rawPattern,
                afterButtonUpdate.getRemote(initial.id)!!.buttons.first { it.id == "power" }.rawPattern
            )
        }
    }

    @Test
    fun oversizedProfileOverEightMiBRoundTripsThroughActiveAndTrashStorage() = withTempDir("room-oversized-") { dir ->
        val longPattern = List(20_000) { 99 }
        val oversized = RemoteProfile(
            id = "oversized_remote",
            name = "Large Remote",
            category = DeviceCategory.CUSTOM,
            room = "Lab",
            buttons = List(145) { index ->
                RemoteButton("raw_$index", "Key $index", rawPattern = longPattern)
            }
        )
        RemoteBackupCodec.validate(oversized)

        val saved = withRepo(dir) { repo ->
            repo.saveRemote(oversized)
            val db = repo.openDatabaseForTest().openHelper.writableDatabase
            val buttonsBytes = queryInt(
                db,
                "SELECT SUM(length(CAST(rawPatternJson AS BLOB))) FROM remote_buttons WHERE remoteId = ?",
                arrayOf(oversized.id)
            )
            assertTrue("Expected > 8 MiB rawPatternJson total, got $buttonsBytes", buttonsBytes > RemoteBackupCodec.MAX_BYTES)
            checkNotNull(repo.getRemote(oversized.id))
        }

        withRepo(dir) { cold1 ->
            assertEquals(saved, cold1.getRemote(oversized.id))
            assertTrue(cold1.deleteRemote(oversized.id))
            assertNull(cold1.getRemote(oversized.id))
            val db = cold1.openDatabaseForTest().openHelper.writableDatabase
            val profileBytes = queryInt(
                db,
                "SELECT length(CAST(profileJson AS BLOB)) FROM trash_remotes WHERE remoteId = ?",
                arrayOf(oversized.id)
            )
            assertTrue("Expected > 8 MiB profileJson, got $profileBytes", profileBytes > RemoteBackupCodec.MAX_BYTES)
        }

        withRepo(dir) { cold2 ->
            val entry = cold2.deletedEntries().single()
            assertEquals(saved, entry.profile)
            cold2.restoreDeleted(oversized.id, entry.entryId)
            assertTrue(cold2.deletedEntries().isEmpty())
        }

        withRepo(dir) { cold3 ->
            val restored = checkNotNull(cold3.getRemote(oversized.id))
            assertEquals(saved, restored.copy(updatedAt = saved.updatedAt))
            assertTrue(cold3.deletedEntries().isEmpty())
        }
    }

    @Test
    fun transactionConsistencyAcrossRoomEditsBackupConflictsTrashAndPreferenceRollback() = withTempDir("room-tx-") { dir ->
        val prefs = MemoryPreferences().apply {
            values["use_dynamic_color"] = false
        }
        val r1 = RemoteProfile("r1", "Remote 1", room = "Living", buttons = listOf(RemoteButton("k1", "K1", rawPattern = listOf(1000, 500))))
        val r2 = RemoteProfile("r2", "Remote 2", room = "Living", buttons = listOf(RemoteButton("k2", "K2", rawPattern = listOf(2000, 500))))
        val r3 = RemoteProfile("r3", "Remote 3", room = "Kitchen", buttons = listOf(RemoteButton("k3", "K3", rawPattern = listOf(3000, 500))))

        withRepo(dir, prefs) { repo ->
            repo.saveRemote(r1)
            repo.saveRemote(r2)
            repo.saveRemote(r3)
            repo.setUpdatedAtForTest("r1", 10L)
            repo.setUpdatedAtForTest("r2", 20L)
            repo.setUpdatedAtForTest("r3", 30L)

            // Room rename and delete apply across all affected remotes without altering updatedAt.
            repo.editRoom("Living", "Lounge")
            assertEquals("Lounge", repo.getRemote("r1")?.room)
            assertEquals("Lounge", repo.getRemote("r2")?.room)
            assertEquals("Kitchen", repo.getRemote("r3")?.room)
            assertEquals(10L, repo.getRemote("r1")?.updatedAt)
            assertEquals(20L, repo.getRemote("r2")?.updatedAt)
            assertEquals(listOf("Kitchen", "Lounge"), repo.rooms.value)

            repo.editRoom("Lounge", null)
            assertEquals("", repo.getRemote("r1")?.room)
            assertEquals("", repo.getRemote("r2")?.room)
            assertEquals("Kitchen", repo.getRemote("r3")?.room)
            assertEquals(listOf("Kitchen"), repo.rooms.value)

            // Batch import applies KEEP, OVERWRITE, COPY, and new additions together.
            val batch = RemoteBackup(
                remotes = listOf(
                    r1.copy(name = "Should Not Overwrite"),
                    r2.copy(name = "Overwritten 2", buttons = listOf(RemoteButton("k2", "K2", rawPattern = listOf(2222, 555)))),
                    r3.copy(name = "Copied 3"),
                    RemoteProfile("r4", "Added 4", room = "Hall")
                ),
                rooms = listOf("Balcony")
            )
            val written = repo.importBackup(
                backup = batch,
                choices = mapOf(
                    "r1" to ConflictChoice.KEEP,
                    "r2" to ConflictChoice.OVERWRITE,
                    "r3" to ConflictChoice.COPY
                )
            )
            assertEquals(3, written)
            assertEquals("Remote 1", repo.getRemote("r1")?.name)
            assertEquals("Overwritten 2", repo.getRemote("r2")?.name)
            assertEquals(listOf(2222, 555), repo.getRemote("r2")?.buttons?.single()?.rawPattern)
            assertEquals("Remote 3", repo.getRemote("r3")?.name)
            assertEquals("Added 4", repo.getRemote("r4")?.name)
            assertEquals(5, repo.remotes.value.size)
            val copied = repo.remotes.value.single { it.id !in setOf("r1", "r2", "r3", "r4") }
            assertEquals(r3.buttons.map { it.rawPattern }, copied.buttons.map { it.rawPattern })
            assertEquals(listOf("Balcony", "Hall", "Kitchen", "Living"), repo.rooms.value)

            // Injected write failure aborts before mutating storage.
            repo.beforeWriteForTest = { throw IOException("Simulated write failure") }
            try {
                assertTrue(runCatching { repo.saveRemote(RemoteProfile("blocked", "Blocked")) }.isFailure)
            } finally {
                repo.beforeWriteForTest = null
            }
            assertNull(repo.getRemote("blocked"))

            // Preference commit failure rolls back Room writes atomically.
            prefs.failNextCommit = true
            val rollbackBackup = RemoteBackup(
                remotes = listOf(r1.copy(name = "Rolled Back"), RemoteProfile("r5", "Should Roll Back")),
                rooms = listOf("Rollback Room")
            )
            assertTrue(
                runCatching {
                    repo.importBackup(
                        backup = rollbackBackup,
                        choices = mapOf("r1" to ConflictChoice.OVERWRITE),
                        preferences = PortablePreferences(dynamicColors = true)
                    )
                }.isFailure
            )
            assertEquals(false, prefs.values["use_dynamic_color"])
        }

        withRepo(dir, prefs) { cold ->
            assertEquals("Remote 1", cold.getRemote("r1")?.name)
            assertNull(cold.getRemote("r5"))
            assertFalse("Rollback Room" in cold.rooms.value)
            assertEquals(5, cold.remotes.value.size)

            // Multi-version trash restore, active ID conflict rejection, and emptyTrash.
            cold.deleteRemote("r1")
            cold.saveRemote(r1.copy(name = "Remote 1 v2"))
            cold.deleteRemote("r1")
            val entries = cold.deletedEntries()
            assertEquals(2, entries.size)
            assertEquals(2, entries.map { it.entryId }.distinct().size)

            val v1 = entries.first { it.profile.name == "Remote 1" }
            val v2 = entries.first { it.profile.name == "Remote 1 v2" }
            cold.restoreDeleted("r1", v1.entryId)
            assertEquals("Remote 1", cold.getRemote("r1")?.name)
            assertEquals(listOf(v2.entryId), cold.deletedEntries().map { it.entryId })

            val conflictFailure = runCatching { cold.restoreDeleted("r1", v2.entryId) }.exceptionOrNull()
            assertTrue(conflictFailure is UiTextException)
            assertEquals(UiText.Resource(R.string.msg_trash_existing_id), (conflictFailure as UiTextException).uiText)
            assertEquals("Remote 1", cold.getRemote("r1")?.name)
            assertEquals(listOf(v2.entryId), cold.deletedEntries().map { it.entryId })

            cold.emptyTrash()
            assertTrue(cold.deletedEntries().isEmpty())
            assertEquals(5, cold.remotes.value.size)
        }

        withRepo(dir, prefs) { reopened ->
            assertTrue(reopened.deletedEntries().isEmpty())
            assertEquals(5, reopened.remotes.value.size)
        }
    }

    @Test
    fun exportedV1SchemaCreatesValidDatabaseAndRepositoryUsesWalMode() = withTempDir("room-schema-") { dir ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val schemaAssetPath = "${RimoatDatabase::class.java.name}/1.json"
        val schemaText = instrumentation.context.assets.open(schemaAssetPath).bufferedReader().use { it.readText() }
        assertTrue(schemaText.contains("remotes"))
        assertTrue(schemaText.contains("trash_remotes"))
        assertTrue(schemaText.contains("rooms"))
        assertTrue(schemaText.contains("storage_meta"))

        val dbName = "schema-validation-${UUID.randomUUID()}.db"
        val app = RuntimeEnvironment.getApplication()
        val dbFile = app.getDatabasePath(dbName).apply { parentFile?.mkdirs() }
        // Use the File + AndroidSQLiteDriver overload so Robolectric's absolute Windows path matches the driver.
        val helper = MigrationTestHelper(
            instrumentation = instrumentation,
            file = dbFile,
            driver = AndroidSQLiteDriver(),
            databaseClass = RimoatDatabase::class
        )
        var openedByRoom: RimoatDatabase? = null
        try {
            val connection = helper.createDatabase(1)
            try {
                assertTrue(dbFile.exists())
            } finally {
                connection.close()
            }

            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { rawDb ->
                assertEquals(1, rawDb.version)
                val rawTables = buildSet {
                    rawDb.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
                assertTrue(rawTables.containsAll(listOf("remotes", "trash_remotes", "rooms", "storage_meta", "room_master_table")))
                val identityHash = rawDb.rawQuery(
                    "SELECT identity_hash FROM room_master_table WHERE id = 42",
                    null
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getString(0)
                }
                assertTrue(identityHash.isNotBlank())
                assertTrue(schemaText.contains(identityHash))
            }

            openedByRoom = Room.databaseBuilder(app, RimoatDatabase::class.java, dbName)
                .addMigrations(RimoatDatabase.MIGRATION_1_TO_2)
                .allowMainThreadQueries()
                .build()
            val db = openedByRoom.openHelper.writableDatabase
            val tables = queryNames(db, "SELECT name FROM sqlite_master WHERE type = 'table'")
            assertTrue(tables.containsAll(listOf("remotes", "remote_buttons", "trash_remotes", "rooms", "storage_meta")))
            assertEquals(
                setOf(
                    "id", "name", "brand", "category", "room", "isFavorite",
                    "updatedAt", "lastUsedAt", "lastSentAt", "sourceRemoteId",
                    "acProtocolId", "acSettingsJson", "useStaticAcButtons",
                    "verifiedFunctionsJson", "catalogVersion", "panelLayoutJson",
                    "applianceType", "keySchemaVersion", "brandIdx"
                ),
                queryColumnNames(db, "remotes")
            )
            assertEquals(
                setOf(
                    "remoteId", "buttonId", "sortOrder", "label", "iconName",
                    "row", "col", "spanCol", "signalType", "frequencyHz",
                    "rawPatternJson", "necAddress", "necCommand", "necExtended",
                    "sourceKeyType", "sourceSlot", "alternateRawPatternJson",
                    "alternateFrequencyHz", "isLearned", "acAction", "builtinLabel",
                    "buttonKey", "catalogLabelJson", "captureSource", "matchConclusionJson"
                ),
                queryColumnNames(db, "remote_buttons")
            )
            assertEquals(
                setOf("entryId", "remoteId", "profileJson", "deletedAt"),
                queryColumnNames(db, "trash_remotes")
            )
            assertEquals(setOf("name", "sortOrder"), queryColumnNames(db, "rooms"))
            assertEquals(setOf("key", "value"), queryColumnNames(db, "storage_meta"))

            val remoteIndices = queryNames(
                db,
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'remotes' AND name NOT LIKE 'sqlite_autoindex_%'"
            )
            val buttonIndices = queryNames(
                db,
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'remote_buttons' AND name NOT LIKE 'sqlite_autoindex_%'"
            )
            val trashIndices = queryNames(
                db,
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'trash_remotes' AND name NOT LIKE 'sqlite_autoindex_%'"
            )
            assertTrue("Expected indices on remotes, found $remoteIndices", remoteIndices.size >= 2)
            assertTrue("Expected indices on remote_buttons, found $buttonIndices", buttonIndices.size >= 2)
            assertTrue("Expected indices on trash_remotes, found $trashIndices", trashIndices.size >= 2)
            assertEquals(0, queryInt(db, "SELECT COUNT(*) FROM remotes"))
            assertEquals(0, queryInt(db, "SELECT COUNT(*) FROM remote_buttons"))
        } finally {
            openedByRoom?.close()
            app.deleteDatabase(dbName)
            File("${dbFile.path}-wal").delete()
            File("${dbFile.path}-shm").delete()
            File("${dbFile.path}.lck").delete()
        }

        withRepo(dir) { repo ->
            val journalMode = queryString(
                repo.openDatabaseForTest().openHelper.writableDatabase,
                "PRAGMA journal_mode"
            ).lowercase(Locale.ROOT)
            assertEquals("wal", journalMode)
        }
    }

    @Test
    fun migration1To2PreservesOversizedRemoteDualStateSignalsAcSettingsTrashAndUndoSnapshot() = withTempDir("room-v1-v2-") { dir ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val v2SchemaText = instrumentation.context.assets
            .open("${RimoatDatabase::class.java.name}/2.json")
            .bufferedReader()
            .use { it.readText() }
        assertTrue(v2SchemaText.contains("remote_buttons"))
        assertTrue(v2SchemaText.contains("\"onDelete\": \"CASCADE\""))

        val dbFile = File(dir, "db/${RimoatDatabase.DB_NAME}").apply { parentFile?.mkdirs() }
        val helper = MigrationTestHelper(
            instrumentation = instrumentation,
            file = dbFile,
            driver = AndroidSQLiteDriver(),
            databaseClass = RimoatDatabase::class
        )

        val giantButtons = List(160) { index ->
            RemoteButton(
                id = "giant_btn_$index",
                label = "Giant $index",
                row = index / 4,
                col = index % 4,
                spanCol = 1,
                signalType = SignalType.RAW,
                frequencyHz = 38000,
                rawPattern = List(2600) { pulseIdx -> 500 + ((index + pulseIdx) % 400) },
                isLearned = index % 2 == 0,
                captureSource = if (index % 2 == 0) org.qinyan.rimoat.hardware.CaptureSource.HARDWARE else null
            )
        }
        val giantRemote = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "giant_v1",
                name = "Oversized Lab Remote",
                brand = "LabBrand",
                category = DeviceCategory.CUSTOM,
                room = "Lab",
                buttons = giantButtons,
                updatedAt = 10_000L,
                isFavorite = true,
                applianceType = ApplianceType.CUSTOM
            )
        )

        val rc6Remote = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "dual_rc6_v1",
                name = "Philips RC6 TV",
                brand = "Philips",
                category = DeviceCategory.TV,
                room = "Living",
                updatedAt = 20_000L,
                lastUsedAt = 21_000L,
                lastSentAt = 22_000L,
                sourceRemoteId = "R_tv_12_3",
                verifiedFunctions = listOf("POWER", "MUTE"),
                catalogVersion = 3,
                panelLayout = RemotePanelLayout(
                    order = listOf("key:POWER", "key:MUTE", "id:ext_hdmi"),
                    hidden = setOf("id:ext_hdmi")
                ),
                applianceType = ApplianceType.TV,
                brandIdx = 77,
                buttons = listOf(
                    RemoteButton(
                        id = "rc6_power",
                        label = "Power",
                        iconName = "power_settings_new",
                        row = 0,
                        col = 0,
                        spanCol = 2,
                        signalType = SignalType.RAW,
                        frequencyHz = 36000,
                        rawPattern = listOf(2666, 889, 444, 889, 444, 444),
                        alternateRawPattern = listOf(2666, 889, 444, 444, 889, 889),
                        alternateFrequencyHz = 36000,
                        sourceKeyType = 800,
                        sourceSlot = "power_slot",
                        isLearned = true,
                        builtinLabel = "电源",
                        key = ButtonKey.POWER,
                        catalogLabel = CatalogLabelMetadata(
                            key = ButtonKey.POWER,
                            customType = 800
                        ),
                        captureSource = org.qinyan.rimoat.hardware.CaptureSource.HARDWARE,
                        matchConclusion = ButtonMatchConclusion(
                            functionId = "POWER",
                            signalVersion = "v1-sig-hash",
                            outcome = MatchConclusionOutcome.VALID,
                            provenance = MatchConclusionProvenance.USER_CONFIRMED
                        )
                    ),
                    RemoteButton(
                        id = "nec_mute",
                        label = "Mute",
                        iconName = "volume_off",
                        row = 0,
                        col = 2,
                        spanCol = 1,
                        signalType = SignalType.NEC,
                        frequencyHz = 38000,
                        necAddress = 0x1234,
                        necCommand = 0x56,
                        necExtended = true,
                        key = ButtonKey.MUTE
                    ),
                    RemoteButton(
                        id = "ext_hdmi",
                        label = "HDMI 2",
                        row = 1,
                        col = 0,
                        spanCol = 1,
                        signalType = SignalType.RAW,
                        frequencyHz = 40000,
                        rawPattern = listOf(2400, 600, 1200, 600, 600, 600),
                        sourceSlot = "hdmi_2"
                    )
                )
            )
        )

        val acRemote = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "ac_v1",
                name = "Bedroom AC",
                brand = "Gree",
                category = DeviceCategory.AC,
                room = "Bedroom",
                updatedAt = 30_000L,
                lastSentAt = 31_000L,
                sourceRemoteId = "R_air_25_1",
                acProtocolId = 184,
                acSettings = AcSettings(
                    powerOn = true,
                    temperature = 24,
                    mode = AcMode.COOL,
                    fanSpeed = AcFanSpeed.MEDIUM,
                    isSwingOn = true
                ),
                useStaticAcButtons = false,
                verifiedFunctions = listOf("POWER"),
                applianceType = ApplianceType.AC,
                brandIdx = 25,
                buttons = listOf(
                    RemoteButton(
                        id = "ac_pwr",
                        label = "Power",
                        signalType = SignalType.RAW,
                        frequencyHz = 38000,
                        rawPattern = listOf(9000, 4500, 560),
                        acAction = AcAction.POWER_ON,
                        key = ButtonKey.POWER
                    )
                )
            )
        )

        val trashedRemote = LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = "trashed_v1",
                name = "Trashed Fan",
                brand = "Midea",
                category = DeviceCategory.FAN,
                room = "Study",
                buttons = listOf(
                    RemoteButton(
                        id = "fan_pwr",
                        label = "Power",
                        signalType = SignalType.NEC,
                        necAddress = 0x02FD,
                        necCommand = 0x01,
                        key = ButtonKey.POWER
                    )
                )
            )
        )

        val compactJson = Json { encodeDefaults = true; prettyPrint = false }
        val buttonsSerializer = ListSerializer(RemoteButton.serializer())
        val giantButtonsJson = compactJson.encodeToString(buttonsSerializer, giantRemote.buttons)
        assertTrue(
            "Expected > 1.5 MiB v1 buttonsJson, got ${giantButtonsJson.toByteArray(Charsets.UTF_8).size}",
            giantButtonsJson.toByteArray(Charsets.UTF_8).size > 1_572_864
        )

        val v1Connection = helper.createDatabase(1)
        v1Connection.close()

        SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { rawV1 ->
            fun insertV1Remote(profile: RemoteProfile) {
                val buttonsJson = compactJson.encodeToString(buttonsSerializer, profile.buttons)
                rawV1.execSQL(
                    """
                    INSERT INTO remotes (
                        id, name, brand, category, room, isFavorite, updatedAt, lastUsedAt, lastSentAt,
                        sourceRemoteId, acProtocolId, acSettingsJson, useStaticAcButtons,
                        verifiedFunctionsJson, catalogVersion, panelLayoutJson, applianceType,
                        keySchemaVersion, brandIdx, buttonsJson
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any?>(
                        profile.id,
                        profile.name,
                        profile.brand,
                        profile.category.name,
                        profile.room,
                        if (profile.isFavorite) 1 else 0,
                        profile.updatedAt,
                        profile.lastUsedAt,
                        profile.lastSentAt,
                        profile.sourceRemoteId,
                        profile.acProtocolId,
                        compactJson.encodeToString(AcSettings.serializer(), profile.acSettings),
                        if (profile.useStaticAcButtons) 1 else 0,
                        compactJson.encodeToString(ListSerializer(String.serializer()), profile.verifiedFunctions),
                        profile.catalogVersion,
                        compactJson.encodeToString(RemotePanelLayout.serializer(), profile.panelLayout),
                        profile.applianceType?.name,
                        profile.keySchemaVersion,
                        profile.brandIdx,
                        buttonsJson
                    )
                )
            }
            insertV1Remote(giantRemote)
            insertV1Remote(rc6Remote)
            insertV1Remote(acRemote)

            rawV1.execSQL(
                "INSERT INTO trash_remotes (entryId, remoteId, profileJson, deletedAt) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(
                    "trash_entry_1",
                    trashedRemote.id,
                    compactJson.encodeToString(RemoteProfile.serializer(), trashedRemote),
                    55_000L
                )
            )
            rawV1.execSQL("INSERT INTO rooms (name, sortOrder) VALUES ('Lab', 0), ('Living', 0), ('Bedroom', 0), ('Study', 0)")
            rawV1.execSQL(
                "INSERT INTO storage_meta (key, value) VALUES (?, ?)",
                arrayOf<Any>(RimoatDatabase.LEGACY_MIGRATION_META_KEY, RimoatDatabase.MIGRATION_STATE_DONE)
            )
        }

        // Validate schema migration 1 -> 2 directly against exported 2.json.
        helper.runMigrationsAndValidate(2, listOf(RimoatDatabase.MIGRATION_1_TO_2)).close()

        // Open migrated database through RemoteRepository and verify 100% lossless round-trip + trash + import undo.
        withRepo(dir) { repo ->
            assertEquals(giantRemote, repo.getRemote("giant_v1"))
            assertEquals(rc6Remote, repo.getRemote("dual_rc6_v1"))
            assertEquals(acRemote, repo.getRemote("ac_v1"))
            assertEquals(listOf("Bedroom", "Lab", "Living", "Study"), repo.rooms.value)

            val trashedEntry = repo.deletedEntries().single()
            assertEquals(trashedRemote, trashedEntry.profile)
            repo.restoreDeleted(trashedRemote.id, trashedEntry.entryId)
            assertEquals(trashedRemote, repo.getRemote(trashedRemote.id)?.copy(updatedAt = trashedRemote.updatedAt))

            // Verify before-import.json undo snapshot works cleanly on migrated v2 storage.
            val imported = RemoteProfile(
                id = "imported_after_v2",
                name = "Imported Projector",
                category = DeviceCategory.PROJECTOR,
                room = "Living",
                buttons = listOf(RemoteButton("pjt_pwr", "Power", rawPattern = listOf(9000, 4500, 560)))
            )
            repo.importBackup(
                backup = RemoteBackup(
                    remotes = listOf(
                        rc6Remote.copy(name = "Overwritten RC6 TV"),
                        imported
                    )
                ),
                choices = mapOf(rc6Remote.id to ConflictChoice.OVERWRITE)
            )
            assertTrue(File(dir, "migration/before-import.json").exists())
            assertEquals("Overwritten RC6 TV", repo.getRemote(rc6Remote.id)?.name)
            assertNotNull(repo.getRemote(imported.id))

            val undoResult = repo.undoLastImport()
            assertEquals(1, undoResult.remotesRestored)
            assertEquals(1, undoResult.addedRemotesRemoved)
            assertNull(repo.getRemote(imported.id))
            assertEquals(rc6Remote, repo.getRemote(rc6Remote.id)?.copy(updatedAt = rc6Remote.updatedAt))
        }
    }

    @Test
    fun localizedButtonMutationsCascadeDeleteAndRoomSortOrderWorkWithoutRewritingSiblings() = withTempDir("room-v2-ops-") { dir ->
        val initial = RemoteProfile(
            id = "tv_localized",
            name = "Living TV",
            brand = "Sony",
            category = DeviceCategory.TV,
            room = "Living",
            applianceType = ApplianceType.TV,
            brandIdx = 12,
            buttons = listOf(
                RemoteButton(
                    id = "power",
                    label = "Power",
                    signalType = SignalType.RAW,
                    frequencyHz = 40000,
                    rawPattern = listOf(2400, 600, 1200, 600),
                    key = ButtonKey.POWER
                ),
                RemoteButton(
                    id = "vol_up",
                    label = "Vol+",
                    signalType = SignalType.RAW,
                    frequencyHz = 40000,
                    rawPattern = listOf(2400, 600, 600, 600),
                    key = ButtonKey.VOLUME_UP
                ),
                RemoteButton(
                    id = "mute",
                    label = "Mute",
                    signalType = SignalType.RAW,
                    frequencyHz = 40000,
                    rawPattern = listOf(2400, 600, 1200, 1200),
                    key = ButtonKey.MUTE
                )
            )
        )

        withRepo(dir) { repo ->
            repo.saveRemote(initial)
            val db = repo.openDatabaseForTest().openHelper.writableDatabase

            fun guardSiblingsExcept(allowedButtonId: String, block: suspend () -> Unit) {
                db.execSQL(
                    """
                    CREATE TRIGGER guard_sibling_update
                    BEFORE UPDATE ON remote_buttons
                    WHEN OLD.buttonId != '$allowedButtonId'
                    BEGIN
                        SELECT RAISE(ABORT, 'Sibling button row must not be updated');
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER guard_sibling_delete
                    BEFORE DELETE ON remote_buttons
                    WHEN OLD.buttonId != '$allowedButtonId'
                    BEGIN
                        SELECT RAISE(ABORT, 'Sibling button row must not be deleted');
                    END
                    """.trimIndent()
                )
                try {
                    runBlocking { block() }
                } finally {
                    db.execSQL("DROP TRIGGER IF EXISTS guard_sibling_update")
                    db.execSQL("DROP TRIGGER IF EXISTS guard_sibling_delete")
                }
            }

            // 1. Single-button add touches zero existing rows.
            val addedButton = RemoteButton(
                id = "custom_hdmi",
                label = "HDMI 1",
                signalType = SignalType.RAW,
                frequencyHz = 40000,
                rawPattern = listOf(2400, 600, 600, 1200)
            )
            guardSiblingsExcept("custom_hdmi") {
                repo.updateButton(initial.id, addedButton, invalidateConclusion = false)
            }
            assertEquals(listOf("power", "vol_up", "mute", "custom_hdmi"), repo.getRemote(initial.id)?.buttons?.map { it.id })

            // 2. Single-button rename updates only vol_up.
            val volUpBefore = repo.getRemote(initial.id)!!.buttons.first { it.id == "vol_up" }
            guardSiblingsExcept("vol_up") {
                repo.updateButton(
                    initial.id,
                    volUpBefore.copy(label = "Volume Up", builtinLabel = null, catalogLabel = null, sourceKeyType = null),
                    invalidateConclusion = false
                )
            }
            assertEquals("Volume Up", repo.getRemote(initial.id)!!.buttons.first { it.id == "vol_up" }.label)

            // 3. Single-button learn updates only mute.
            val muteBefore = repo.getRemote(initial.id)!!.buttons.first { it.id == "mute" }
            val learnedMute = muteBefore.copy(
                rawPattern = listOf(9000, 4500, 560, 1690, 560),
                frequencyHz = 38000,
                isLearned = true,
                captureSource = org.qinyan.rimoat.hardware.CaptureSource.HARDWARE
            )
            guardSiblingsExcept("mute") {
                repo.updateButton(initial.id, learnedMute, invalidateConclusion = true)
            }
            assertTrue(repo.getRemote(initial.id)!!.buttons.first { it.id == "mute" }.isLearned)

            // 4. Single-button matchConclusion updates only vol_up.
            guardSiblingsExcept("vol_up") {
                repo.updateButtonMatchConclusion(
                    remoteId = initial.id,
                    buttonId = "vol_up",
                    outcome = MatchConclusionOutcome.VALID,
                    provenance = MatchConclusionProvenance.USER_CONFIRMED
                )
            }
            assertEquals(
                MatchConclusionOutcome.VALID,
                repo.getRemote(initial.id)!!.buttons.first { it.id == "vol_up" }.matchConclusion?.outcome
            )

            // 6. Single-button delete removes only custom_hdmi.
            guardSiblingsExcept("custom_hdmi") {
                repo.deleteButton(initial.id, "custom_hdmi")
            }
            assertEquals(listOf("power", "vol_up", "mute"), repo.getRemote(initial.id)?.buttons?.map { it.id })
            assertEquals(
                3,
                queryInt(db, "SELECT COUNT(*) FROM remote_buttons WHERE remoteId = ?", arrayOf(initial.id))
            )

            // 7. Foreign-key ON DELETE CASCADE removes all child remote_buttons rows when parent remote is deleted.
            assertTrue(repo.deleteRemote(initial.id))
            assertEquals(
                0,
                queryInt(db, "SELECT COUNT(*) FROM remote_buttons WHERE remoteId = ?", arrayOf(initial.id))
            )

            // 8. RoomEntity.sortOrder persists custom ordering and preserves slot across room rename.
            repo.editRoom(null, "Study")
            repo.editRoom(null, "Kitchen")
            repo.reorderRooms(listOf("Study", "Kitchen", "Living"))
            assertEquals(listOf("Study", "Kitchen", "Living"), repo.rooms.value)

            repo.editRoom("Kitchen", "Dining")
            assertEquals(listOf("Study", "Dining", "Living"), repo.rooms.value)
        }

        withRepo(dir) { cold ->
            assertEquals(listOf("Study", "Dining", "Living"), cold.rooms.value)
        }
    }
}
