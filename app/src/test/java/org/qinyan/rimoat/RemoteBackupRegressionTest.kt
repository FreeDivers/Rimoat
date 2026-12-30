package org.qinyan.rimoat

import android.app.Application
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.Looper
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.hardware.learning.MockIrLearner
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextArgumentException
import org.qinyan.rimoat.i18n.UiTextException
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.qinyan.rimoat.widget.WidgetRuntime
import kotlinx.coroutines.flow.first
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteBackupRegressionTest {
    @get:Rule val strings = AppStringsResourceRule()

    private val profile = LegacyRemoteMigration.normalizeKeys(
        RemoteProfile(
            "personal", "卧室美的空调", brand = "美的", category = DeviceCategory.AC,
            room = "卧室", sourceRemoteId = "R_air_40_1", acProtocolId = 27,
            verifiedFunctions = listOf("开机", "升温"), lastUsedAt = 123, updatedAt = 1L,
            buttons = listOf(RemoteButton("learned", "自学按键", frequencyHz = 39500, rawPattern = listOf(9000, -4500, 560)))
        )
    )

    private fun strictReadOnlyPreferences(): SharedPreferences = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java)
    ) { _, method, args ->
        when (method.name) {
            "getBoolean", "getString" -> args!![1]
            else -> error("Unexpected preference mutation or access: ${method.name}")
        }
    } as SharedPreferences

    private fun isolatedContext(dir: File, preferences: SharedPreferences? = null) =
        object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir() = dir
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                preferences ?: super.getSharedPreferences(name, mode)
        }

    private fun readRemoteRow(repo: RemoteRepository, id: String): List<Any?> {
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        val remoteColumns = db.query(
            """
            SELECT id, name, brand, category, room, isFavorite, updatedAt, lastUsedAt, lastSentAt,
                   sourceRemoteId, acProtocolId, acSettingsJson, useStaticAcButtons,
                   verifiedFunctionsJson, catalogVersion, panelLayoutJson, applianceType,
                   keySchemaVersion, brandIdx
            FROM remotes
            WHERE id = ?
            """.trimIndent(),
            arrayOf(id)
        ).use { cursor ->
            check(cursor.moveToFirst()) { "Missing remote row: $id" }
            List(cursor.columnCount) { index ->
                if (cursor.isNull(index)) null else cursor.getString(index)
            }
        }
        val buttonRows = db.query(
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
            val rows = mutableListOf<List<String?>>()
            while (cursor.moveToNext()) {
                rows += List(cursor.columnCount) { index ->
                    if (cursor.isNull(index)) null else cursor.getString(index)
                }
            }
            rows
        }
        return remoteColumns + listOf(buttonRows)
    }

    private fun countTrashRow(repo: RemoteRepository, entryId: String): Int {
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        return db.query("SELECT COUNT(*) FROM trash_remotes WHERE entryId = ?", arrayOf(entryId)).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }
    }

    @Test fun backupKeepsLearningMetadataAndOriginalCarrier() {
        assertEquals(profile, RemoteBackupCodec.decode(RemoteBackupCodec.encode(listOf(profile))).single())
        val copy = RemoteBackupCodec.plan(listOf(profile), setOf(profile.id), ImportMode.COPIES).single()
        assertNotEquals(profile.id, copy.id)
        assertEquals(profile.buttons, copy.buttons)
        assertEquals(profile.verifiedFunctions, copy.verifiedFunctions)
        assertEquals(profile.room, copy.room)
        assertTrue(RemoteBackupCodec.plan(listOf(profile), setOf(profile.id), ImportMode.MERGE).isEmpty())
    }

    @Test fun backupWithUtf8BomDecodesCorrectly() {
        val encoded = RemoteBackupCodec.encode(
            RemoteBackup(remotes = listOf(profile), rooms = listOf("客厅"))
        )
        val withBom = "\uFEFF$encoded"
        val decoded = RemoteBackupCodec.decodeBackup(withBom)
        assertEquals(listOf(profile), decoded.remotes)
        assertEquals(listOf("客厅", profile.room), decoded.rooms)

        val singleProfileJson = Json.encodeToString(RemoteProfile.serializer(), profile)
        assertEquals(listOf(profile), RemoteBackupCodec.decode("\uFEFF$singleProfileJson"))
    }

    @Test fun rejectsTraversalDuplicateIdsInvalidSignalsAndUnsupportedVersions() {
        val invalid = listOf(
            profile.copy(id = "../outside"), profile.copy(name = ""),
            profile.copy(buttons = listOf(RemoteButton("bad", "错误", rawPattern = listOf(Int.MIN_VALUE))))
        )
        invalid.forEach { assertTrue(runCatching { RemoteBackupCodec.decode(RemoteBackupCodec.encode(listOf(it))) }.isFailure) }
        assertTrue(runCatching { RemoteBackupCodec.decode(RemoteBackupCodec.encode(listOf(profile, profile))) }.isFailure)
        val future = RemoteBackupCodec.encode(listOf(profile)).replace("\"version\": 2", "\"version\": 999")
        assertTrue(runCatching { RemoteBackupCodec.decode(future) }.isFailure)
        assertTrue(runCatching { RemoteBackupCodec.decode("x".repeat(RemoteBackupCodec.MAX_BYTES + 1)) }.isFailure)
    }

    private fun storage(block: suspend (RemoteRepository, File, CoroutineScope) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("rimoat-backup-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val context = isolatedContext(dir, strictReadOnlyPreferences())
        var repo: RemoteRepository? = null
        try {
            repo = RemoteRepository(context, scope)
            repo.awaitLoaded()
            block(repo, dir, scope)
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test fun demoWritesAreRejectedBeforeAnyChangeToVerifiedButtonsOrExports() = storage { repo, _, _ ->
        val demo = MockIrLearner().apply { setSimulatedDelayMs(0) }.startLearning().getOrThrow()
        assertEquals(CaptureSource.DEMO, demo.captureSource)
        val legacy = RemoteBackupCodec.decode(
            """{"id":"legacy","name":"TV","buttons":[
                {"id":"power","label":"Power","key":"POWER","signalType":"NEC","necAddress":255,"necCommand":69},
                {"id":"mute","label":"Mute","key":"MUTE","isLearned":true,"rawPattern":[9000,4500,560,560]}
            ],"verifiedFunctions":["POWER","MUTE"]}"""
        ).single()
        repo.saveRemote(legacy)
        val before = repo.loadAllRemotes().single()
        assertEquals(listOf("POWER", "MUTE"), before.verifiedFunctions)
        val row = readRemoteRow(repo, before.id)
        suspend fun export() = RemoteBackupCodec.decodeBackup(repo.exportRemotes()).copy(exportedAt = 0)
        val backup = export()
        val flipper = repo.exportFlipperIr(before.id)
        val updated = before.buttons.first().withLearnedSignal(demo)
        val candidate = before.copy(buttons = listOf(updated, before.buttons.last()))
        assertEquals(demo, updated.toIrSignal())
        var writes = 0
        repo.beforeWriteForTest = { writes++ }
        suspend fun reject(write: suspend () -> Unit) {
            val error = runCatching { write() }.exceptionOrNull()
            assertTrue(error is UiTextArgumentException)
            assertEquals(UiText.Resource(R.string.learning_demo_preview), (error as UiTextArgumentException).uiText)
        }
        reject { repo.updateButton(before.id, updated) }
        reject { repo.updateButton(before.id, IrSignalSanitizer.toRemoteButton(demo, "Power", "power")) }
        reject { repo.saveRemote(candidate) }
        reject { repo.saveRemote(candidate.copy(id = "new_remote", room = "Office")) }
        reject { repo.importBackup(RemoteBackup(remotes = listOf(candidate)), mapOf(before.id to ConflictChoice.OVERWRITE)) }
        reject { RemoteBackupCodec.decode(RemoteBackupCodec.encode(listOf(candidate))) }
        assertEquals(0, writes)
        assertEquals(row, readRemoteRow(repo, before.id))
        assertEquals(listOf(before), repo.remotes.value)
        assertEquals(listOf(before), repo.loadAllRemotes())
        assertEquals(backup, export())
        assertEquals(flipper, repo.exportFlipperIr(before.id))

        val imported = RemoteBackupCodec.decode(
            """{"id":"imported","name":"Imported","buttons":[{"id":"power","label":"Power",
                "isLearned":true,"rawPattern":${demo.patternMicros.contentToString()}}]}"""
        ).single()
        assertEquals(1, repo.importRemotes(listOf(imported), ImportMode.MERGE))
        assertEquals(demo.patternMicros.toList(), repo.getRemote(imported.id)!!.buttons.single().rawPattern)
        assertNull(repo.getRemote(imported.id)!!.buttons.single().captureSource)
    }

    @Test fun mergeCannotOverwriteExistingDataAndCopiesRemainIndependent() = storage { repo, _, _ ->
        repo.saveRemote(profile)
        val original = readRemoteRow(repo, profile.id)
        assertEquals(0, repo.importRemotes(listOf(profile.copy(name = "不应覆盖")), ImportMode.MERGE))
        assertEquals(original, readRemoteRow(repo, profile.id))
        assertEquals(1, repo.importRemotes(listOf(profile), ImportMode.COPIES))
        assertEquals(2, repo.remotes.value.count { it.sourceRemoteId == profile.sourceRemoteId })
        assertEquals(original, readRemoteRow(repo, profile.id))
    }

    @Test fun mixedDecisionsMatchRowsAndColdReload() = storage { repo, dir, _ ->
        val local = listOf("keep", "copy", "replace").map { profile.copy(id = it, name = "Local $it") }
        local.forEach { repo.saveRemote(it) }
        val originalRows = local.associate { it.id to readRemoteRow(repo, it.id) }
        val backup = RemoteBackup(
            remotes = (local + profile.copy(id = "new")).map {
                it.copy(name = "Incoming ${it.id}", buttons = listOf(it.buttons.single().copy(rawPattern = listOf(700, 400, 500))))
            },
            rooms = listOf(profile.room, "Empty")
        )
        val choices = mapOf(
            "keep" to ConflictChoice.KEEP,
            "copy" to ConflictChoice.COPY,
            "replace" to ConflictChoice.OVERWRITE
        )
        val preview = importSummary(backup, local.map { it.id }.toSet(), choices)
        val result = repo.importBackupWithResult(backup, choices)
        assertEquals(preview, result.summary)
        with(result.summary) {
            assertEquals(1, newRemotes)
            assertEquals(1, copied)
            assertEquals(1, overwritten)
            assertEquals(1, kept)
            assertEquals(3, conflicts)
            assertEquals(2, added)
            assertEquals(3, written)
        }
        assertEquals(1, result.roomsAdded)
        assertFalse(result.preferencesApplied)
        val saved = repo.remotes.value.associateBy { it.id }
        assertEquals(local.size + 2, saved.size)
        for (id in listOf("keep", "copy")) assertEquals(originalRows[id], readRemoteRow(repo, id))
        for (id in listOf("replace", "new")) {
            val incoming = backup.remotes.single { it.id == id }
            assertEquals(incoming, saved[id])
            assertEquals(incoming.name, readRemoteRow(repo, id)[1])
        }
        val copy = saved.values.single { it.id !in backup.remotes.map(RemoteProfile::id) }
        assertEquals(
            mapOf("copy" to copy.id, "replace" to "replace", "new" to "new"),
            result.importedRemoteIdMap
        )
        assertFalse("keep" in result.importedRemoteIdMap)
        assertTrue(copy.name.startsWith("Incoming copy"))
        assertEquals(copy.name, readRemoteRow(repo, copy.id)[1])
        assertEquals(backup.remotes[1].buttons, copy.buttons)
        assertEquals(0L, copy.lastUsedAt)
        assertEquals(saved, repo.loadAllRemotes().associateBy { it.id })
        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restarted = RemoteRepository(isolatedContext(dir), restartScope)
        try {
            restarted.awaitLoaded()
            assertEquals(saved, restarted.remotes.value.associateBy { it.id })
            assertEquals(setOf(profile.room, "Empty"), restarted.rooms.value.toSet())
        } finally {
            restartScope.coroutineContext.job.cancelAndJoin()
            restarted.close()
        }
    }

    @Test fun missingChoiceKeepsANewConflictAndCopyAllIncludesNonconflictingItems() = storage { repo, _, _ ->
        val backup = RemoteBackup(remotes = listOf(profile, profile.copy(id = "other")))
        assertEquals(2, importSummary(backup, emptySet(), emptyMap()).newRemotes)
        repo.saveRemote(profile.copy(name = "Local"))
        val local = readRemoteRow(repo, profile.id)
        val merged = repo.importBackupWithResult(backup, emptyMap())
        assertEquals(ImportSummary(1, 1, 1, 0), merged.summary)
        assertEquals(mapOf("other" to "other"), merged.importedRemoteIdMap)
        assertEquals(local, readRemoteRow(repo, profile.id))
        val beforeKept = repo.readRecoverySnapshot()
        val allKept = repo.importBackupWithResult(backup, emptyMap())
        assertEquals(ImportSummary(0, 2, 2, 0), allKept.summary)
        assertEquals(0, allKept.roomsAdded)
        assertEquals(emptyMap<String, String>(), allKept.importedRemoteIdMap)
        assertEquals(beforeKept, repo.readRecoverySnapshot())
        val copies = repo.importBackupWithResult(
            backup.copy(remotes = listOf(profile, profile.copy(id = "unseen"))), emptyMap(), copyAll = true
        )
        assertEquals(ImportSummary(2, 1, 0, 0, copied = 2), copies.summary)
        assertEquals(0, copies.summary.newRemotes)
        assertEquals(setOf(profile.id, "unseen"), copies.importedRemoteIdMap.keys)
        val copyTargets = copies.importedRemoteIdMap.values.toSet()
        assertEquals(2, copyTargets.size)
        assertFalse(profile.id in copyTargets)
        assertFalse("unseen" in copyTargets)
        assertEquals(local, readRemoteRow(repo, profile.id))
        assertNull(repo.getRemote("unseen"))
        val loadedRemotes = repo.loadAllRemotes()
        assertEquals(4, loadedRemotes.size)
        assertTrue(loadedRemotes.map { it.id }.toSet().containsAll(copyTargets))
    }

    @Test fun conflictCreatedWhilePreparingSnapshotCannotBeOverwritten() = storage { repo, _, _ ->
        val db = repo.openDatabaseForTest().openHelper.writableDatabase
        repo.saveRemote(profile.copy(id = "source", name = "Local"))
        repo.beforeWriteForTest = {
            db.execSQL("UPDATE remotes SET id = ? WHERE id = 'source'", arrayOf(profile.id))
        }
        val error = runCatching {
            repo.importBackupWithResult(RemoteBackup(remotes = listOf(profile)), emptyMap())
        }.exceptionOrNull()
        assertTrue(error is org.qinyan.rimoat.i18n.UiTextException)
        assertEquals("Local", readRemoteRow(repo, profile.id)[1])
        assertEquals("Local", repo.loadAllRemotes().single().name)
    }

    @Test fun deletedDataCanBeRestoredAfterRestartWithoutLosingSignals() = storage { repo, dir, _ ->
        repo.saveRemote(profile); repo.deleteRemote(profile.id)
        assertNull(repo.getRemote(profile.id))
        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restarted = RemoteRepository(isolatedContext(dir), restartScope)
        try {
            restarted.awaitLoaded()
            assertEquals(profile.buttons, restarted.deletedRemotes().single().buttons)
            restarted.restoreDeleted(profile.id)
            assertEquals(profile.buttons, restarted.getRemote(profile.id)!!.buttons)
            assertTrue(restarted.deletedRemotes().isEmpty())
        } finally {
            restartScope.coroutineContext.job.cancelAndJoin()
            restarted.close()
        }
    }

    @Test fun interruptedImportRollsBackOnlyNewFilesOnRestart() = runBlocking {
        val dir = Files.createTempDirectory("rimoat-backup-recovery-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val context = isolatedContext(dir, strictReadOnlyPreferences())
        var repo: RemoteRepository? = null
        try {
            val codec = Json { encodeDefaults = true }
            val remotesDir = File(dir, "remotes").apply { mkdirs() }
            File(remotesDir, "personal.json").writeText(codec.encodeToString(RemoteProfile.serializer(), profile))
            File(remotesDir, "partial.json").writeText(
                codec.encodeToString(RemoteProfile.serializer(), profile.copy(id = "partial", name = "部分导入"))
            )
            File(remotesDir, ".import-pending.json").writeText("[\"partial\"]")

            repo = RemoteRepository(context, scope)
            repo.awaitLoaded()
            assertFalse(File(remotesDir, "partial.json").exists())
            assertFalse(File(remotesDir, "personal.json").exists())
            assertFalse(File(remotesDir, ".import-pending.json").exists())
            assertNull(repo.getRemote("partial"))
            assertEquals(profile, repo.getRemote(profile.id))
            assertEquals(listOf(profile.id), repo.remotes.value.map { it.id })
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            repo?.close()
            dir.deleteRecursively()
        }
    }

    @Test fun relearningInvalidatesOnlyTheChangedFunctionsConfirmation() = storage { repo, _, _ ->
        repo.saveRemote(profile.copy(verifiedFunctions = listOf("learned", "POWER_ON")))
        repo.updateButton(profile.id, profile.buttons.single().copy(rawPattern = listOf(1200, 600, 600)))
        val saved = repo.getRemote(profile.id)!!
        assertEquals(listOf("POWER_ON"), saved.verifiedFunctions)
        assertFalse(saved.useStaticAcButtons)
    }

    @Test fun learnedAcButtonKeepsProtocolAndControlModeAfterReloadAndBackup() = storage { repo, _, _ ->
        for (static in listOf(false, true)) {
            repo.saveRemote(profile.copy(useStaticAcButtons = static))
            val learned = profile.buttons.single().withLearnedSignal(
                org.qinyan.rimoat.hardware.IrSignal.Raw(39500, intArrayOf(1200, 600, 600))
            )
            repo.updateButton(profile.id, learned)
            repo.loadAllRemotes()
            val saved = repo.getRemote(profile.id)!!
            assertEquals(static, saved.useStaticAcButtons)
            assertEquals(profile.acProtocolId, saved.acProtocolId)
            assertEquals(listOf(learned), saved.buttons)
            assertEquals(saved, RemoteBackupCodec.decode(RemoteBackupCodec.encode(listOf(saved))).single())
        }
    }

    @Test fun acStateAndRecentUsePersistWithoutChangingDefaultOrder() = storage { repo, _, _ ->
        val older = profile.copy(updatedAt = 100L, lastSentAt = 0L)
        val newer = profile.copy(id = "newer", name = "Other AC", updatedAt = 200L)
        repo.saveRemote(older)
        repo.saveRemote(newer)
        repo.setUpdatedAtForTest(older.id, 100L)
        repo.setUpdatedAtForTest(newer.id, 200L)
        repo.loadAllRemotes()
        val order = listOf(newer.id, older.id)
        assertEquals(order, repo.remotes.value.map { it.id })
        val settings = older.acSettings.copy(temperature = 24, mode = AcMode.HEAT)
        repo.updateAcSettings(older.id, settings)
        repo.markUsed(older.id)
        assertEquals(order, repo.remotes.value.map { it.id })
        repo.loadAllRemotes()
        assertEquals(order, repo.remotes.value.map { it.id })
        val saved = repo.getRemote(older.id)!!
        assertEquals(100L, saved.updatedAt)
        assertEquals(settings, saved.acSettings)
        assertTrue(saved.lastSentAt > 0)
        assertTrue(saved.lastUsedAt > older.lastUsedAt)
        assertEquals(older.buttons, saved.buttons)
        assertEquals(older.id, repo.remotes.value.maxBy { it.lastUsedAt }.id)
        repo.updateDetails(older.id, "Renamed AC", older.room)
        assertEquals(older.id, repo.remotes.value.first().id)
        assertTrue(repo.getRemote(older.id)!!.updatedAt > 200L)
    }

    @Test fun renameAndRecentUsePersistWithoutRewritingRemoteSignals() = storage { repo, _, _ ->
        repo.saveRemote(profile)
        repo.updateDetails(profile.id, "客厅空调", "客厅")
        repo.markUsed(profile.id)
        repo.loadAllRemotes()
        val saved = repo.getRemote(profile.id)!!
        assertEquals("客厅空调", saved.name); assertEquals("客厅", saved.room)
        assertTrue(saved.lastUsedAt > 123); assertEquals(profile.buttons, saved.buttons)
        assertEquals(profile.verifiedFunctions, saved.verifiedFunctions)
    }

    @Test fun repeatedDeletionPreservesEachVersionAndRestoresTheSelectedOne() = storage { repo, _, _ ->
        repo.saveRemote(profile)
        repo.deleteRemote(profile.id)
        repo.saveRemote(profile.copy(name = "新版本"))
        repo.deleteRemote(profile.id)
        val entries = repo.deletedEntries()
        assertEquals(2, entries.size)
        assertEquals(2, entries.map { it.entryId }.distinct().size)
        val old = entries.first { it.profile.name == profile.name }
        repo.restoreDeleted(profile.id, old.entryId)
        assertEquals(profile.name, repo.getRemote(profile.id)?.name)
        assertEquals("新版本", repo.deletedEntries().single().profile.name)
        assertTrue(runCatching { repo.restoreDeleted(profile.id) }.isFailure)
    }

    @Test fun saveAndImportRejectTheSameInvalidLabels() = storage { repo, _, _ ->
        val invalid = profile.copy(buttons = listOf(profile.buttons.single().copy(label = " ")))
        assertTrue(runCatching { repo.saveRemote(invalid) }.isFailure)
        assertTrue(runCatching { RemoteBackupCodec.decode(RemoteBackupCodec.encode(listOf(invalid))) }.isFailure)
        assertNull(repo.getRemote(profile.id))
    }

    @Test fun permanentDeletionRemovesOnlySelectedVersionAndSurvivesRestart() = storage { repo, dir, _ ->
        repo.saveRemote(profile); repo.deleteRemote(profile.id)
        repo.saveRemote(profile.copy(name = "待删除版本")); repo.deleteRemote(profile.id)
        repo.saveRemote(profile.copy(name = "正在使用的版本"))
        val original = readRemoteRow(repo, profile.id)
        val selected = repo.deletedEntries().first { it.profile.name == "待删除版本" }
        repo.permanentlyDelete(selected.entryId)
        assertEquals(original, readRemoteRow(repo, profile.id))
        assertEquals(profile.name, repo.deletedEntries().single().profile.name)
        assertEquals(0, countTrashRow(repo, selected.entryId))

        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val restarted = RemoteRepository(isolatedContext(dir), restartScope)
        try {
            restarted.awaitLoaded()
            assertEquals(profile.name, restarted.deletedEntries().single().profile.name)
            assertEquals("正在使用的版本", restarted.getRemote(profile.id)?.name)
        } finally {
            restartScope.coroutineContext.job.cancelAndJoin()
            restarted.close()
        }
    }

    @Test fun permanentDeletionRejectsUnknownPathsAndLeavesTrashUnchanged() = storage { repo, dir, _ ->
        repo.saveRemote(profile); repo.deleteRemote(profile.id)
        val original = repo.deletedEntries().single()
        val outside = File(dir, "keep.json").apply { writeText("keep") }
        for (invalid in listOf("../../keep.json", outside.absolutePath, "missing.json")) {
            assertTrue(runCatching { repo.permanentlyDelete(invalid) }.isFailure)
            assertEquals(original, repo.deletedEntries().single())
            assertEquals("keep", outside.readText())
        }
        repo.permanentlyDelete(original.entryId)
        assertTrue(repo.deletedEntries().isEmpty())
        assertTrue(runCatching { repo.permanentlyDelete(original.entryId) }.isFailure)
    }

    private class MemoryPreferences {
        val values = mutableMapOf<String, Any?>()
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
                            "commit" -> {
                                removals.forEach(values::remove)
                                values.putAll(writes)
                                true
                            }
                            else -> error(editMethod.name)
                        }
                    } as SharedPreferences.Editor
                    editor
                }
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    private fun withIsolatedRepoPair(
        block: suspend (
            sourceRepo: RemoteRepository,
            sourcePrefs: MemoryPreferences,
            targetDir: File,
            targetPrefs: MemoryPreferences,
            workDir: File
        ) -> Unit
    ) = runBlocking {
        val rootDir = Files.createTempDirectory("rimoat-backup-roundtrip-").toFile()
        val sourceDir = File(rootDir, "source").apply { mkdirs() }
        val targetDir = File(rootDir, "target").apply { mkdirs() }
        val workDir = File(rootDir, "files").apply { mkdirs() }
        val sourcePrefs = MemoryPreferences()
        val targetPrefs = MemoryPreferences()
        val sourceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var sourceRepo: RemoteRepository? = null
        try {
            sourceRepo = RemoteRepository(isolatedContext(sourceDir, sourcePrefs.preferences), sourceScope)
            sourceRepo.awaitLoaded()
            block(sourceRepo, sourcePrefs, targetDir, targetPrefs, workDir)
        } finally {
            sourceScope.coroutineContext.job.cancelAndJoin()
            sourceRepo?.close()
            rootDir.deleteRecursively()
        }
    }

    private suspend fun openRepoAndRun(
        dir: File,
        prefs: MemoryPreferences,
        block: suspend (RemoteRepository) -> Unit
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = RemoteRepository(isolatedContext(dir, prefs.preferences), scope)
        try {
            repo.awaitLoaded()
            block(repo)
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            repo.close()
        }
    }

    private fun registerTrackedBackupUri(
        file: File,
        name: String
    ): Pair<Uri, AtomicInteger> {
        val app = RuntimeEnvironment.getApplication()
        val uri = Uri.Builder()
            .scheme("content")
            .authority("org.qinyan.rimoat.test.roundtrip")
            .appendPath(name)
            .build()
        val opens = AtomicInteger(0)
        val resolver = Shadows.shadowOf(app.contentResolver)
        resolver.registerInputStreamSupplier(uri) { file.inputStream() }
        resolver.registerOutputStreamSupplier(uri) {
            opens.incrementAndGet()
            file.outputStream()
        }
        return uri to opens
    }

    private fun richTvProfile(id: String = "rich_tv", room: String = "客厅"): RemoteProfile =
        LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = id,
                name = "客厅旗舰电视",
                brand = "Sony",
                category = DeviceCategory.TV,
                room = room,
                isFavorite = true,
                sourceRemoteId = "R_tv_12_1",
                applianceType = ApplianceType.TV,
                brandIdx = 12,
                verifiedFunctions = listOf("POWER", "VOLUME_UP"),
                panelLayout = RemotePanelLayout(
                    order = listOf("key:power", "key:vol_up", "key:custom_raw"),
                    hidden = setOf("key:mute")
                ),
                buttons = listOf(
                    RemoteButton(
                        id = "power",
                        label = "电源",
                        row = 0,
                        col = 0,
                        spanCol = 1,
                        signalType = SignalType.NEC,
                        necAddress = 0x10EF,
                        necCommand = 0x22,
                        necExtended = true,
                        key = ButtonKey.POWER
                    ),
                    RemoteButton(
                        id = "vol_up",
                        label = "音量+",
                        row = 1,
                        col = 0,
                        spanCol = 1,
                        signalType = SignalType.NEC,
                        necAddress = 0x0004,
                        necCommand = 0x02,
                        necExtended = true,
                        key = ButtonKey.VOLUME_UP
                    ),
                    RemoteButton(
                        id = "custom_raw",
                        label = "自定义双波形",
                        row = 2,
                        col = 1,
                        spanCol = 2,
                        signalType = SignalType.RAW,
                        frequencyHz = 38400,
                        rawPattern = listOf(9000, -4500, 560, -1690, 560),
                        alternateFrequencyHz = 38200,
                        alternateRawPattern = listOf(9000, 4500, 560, 560, 560),
                        isLearned = true
                    ),
                    RemoteButton(
                        id = "mute",
                        label = "静音",
                        row = 3,
                        col = 0,
                        spanCol = 1,
                        signalType = SignalType.NEC,
                        necAddress = 0x04,
                        necCommand = 0x09,
                        necExtended = false,
                        key = ButtonKey.MUTE
                    )
                )
            )
        )

    private fun richAcProfile(id: String = "rich_ac", room: String = "主卧"): RemoteProfile =
        LegacyRemoteMigration.normalizeKeys(
            RemoteProfile(
                id = id,
                name = "主卧变频空调",
                brand = "Gree",
                category = DeviceCategory.AC,
                room = room,
                isFavorite = false,
                sourceRemoteId = "R_air_25_1",
                acProtocolId = 184,
                useStaticAcButtons = false,
                applianceType = ApplianceType.AC,
                brandIdx = 25,
                verifiedFunctions = listOf("POWER_ON", "TEMP_UP"),
                acSettings = AcSettings(
                    powerOn = true,
                    temperature = 23,
                    mode = AcMode.HEAT,
                    fanSpeed = AcFanSpeed.HIGH,
                    isSwingOn = true,
                    counter = 1,
                    horizontalSwingOn = true,
                    windDirection = AcWindDirection.DOWN,
                    turboOn = true,
                    sleepOn = true,
                    auxiliaryHeatOn = true,
                    timerMinutes = 180,
                    temperatureDisplay = AcTemperatureDisplay.INDOOR,
                    ecoOn = false,
                    ionOn = true,
                    comfortOn = true,
                    ventilationOn = true,
                    lightOn = false,
                    dryOn = true,
                    quietOn = true
                ),
                panelLayout = RemotePanelLayout(
                    order = listOf("key:ac_learned"),
                    hidden = setOf("ac:CLEAN")
                ),
                buttons = listOf(
                    RemoteButton(
                        id = "ac_learned",
                        label = "强力除湿",
                        row = 0,
                        col = 0,
                        spanCol = 1,
                        signalType = SignalType.RAW,
                        frequencyHz = 38000,
                        rawPattern = listOf(9000, 4500, 620, 1650, 620),
                        isLearned = true
                    )
                )
            )
        )

    @Test
    fun exportAtFiveHundredRemotesRoundTripsThroughOfficialImportAndColdReload() =
        withIsolatedRepoPair { sourceRepo, sourcePrefs, targetDir, targetPrefs, workDir ->
            val tv = richTvProfile()
            val ac = richAcProfile()
            val extras = List(498) { index ->
                LegacyRemoteMigration.normalizeKeys(
                    RemoteProfile(
                        id = "remote_bulk_$index",
                        name = "设备 $index",
                        brand = "Brand",
                        category = DeviceCategory.FAN,
                        room = if (index % 2 == 0) "客厅" else "主卧",
                        buttons = listOf(
                            RemoteButton(
                                id = "power",
                                label = "电源",
                                signalType = SignalType.NEC,
                                necAddress = index % 256,
                                necCommand = (index * 3) % 256
                            )
                        )
                    )
                )
            }
            sourceRepo.importBackup(
                RemoteBackup(
                    remotes = listOf(tv, ac) + extras,
                    rooms = listOf("客厅", "主卧", "书房")
                ),
                emptyMap()
            )
            sourcePrefs.values["use_dynamic_color"] = true
            sourcePrefs.values["pure_black_background"] = true
            sourcePrefs.values["volume_key_mapping"] = true
            sourcePrefs.values["home_card_subtitle_mode"] = HomeCardSubtitleMode.BRAND_ONLY.name

            val backupFile = File(workDir, "exact-500-remotes.json")
            val (uri, opens) = registerTrackedBackupUri(backupFile, backupFile.name)
            val fileStore = BackupFileStore(RuntimeEnvironment.getApplication())

            val preflight = sourceRepo.prepareBackupExport(BackupExportScope.Full(includePreferences = true))
            assertTrue(preflight is BackupExportPreflight.Ready)
            val exportedText = sourceRepo.exportRemotes(preferences = sourceRepo.portablePreferences())
            fileStore.write(uri, exportedText)
            assertEquals(1, opens.get())

            val importedDoc = fileStore.readDocument(uri)
            assertEquals(500, importedDoc.backup.remotes.size)
            assertEquals(setOf("客厅", "主卧", "书房"), importedDoc.backup.rooms.toSet())
            assertEquals(
                PortablePreferences(true, true, true, HomeCardSubtitleMode.BRAND_ONLY),
                importedDoc.backup.preferences
            )

            // Apply only a selected subset of preferences to verify selected vs unselected handling.
            targetPrefs.values["use_dynamic_color"] = false
            targetPrefs.values["pure_black_background"] = false
            targetPrefs.values["volume_key_mapping"] = false
            targetPrefs.values["home_card_subtitle_mode"] = HomeCardSubtitleMode.ROOM_AND_BRAND.name
            val selectedPrefs = PortablePreferences(
                dynamicColors = null,
                pureBlack = true,
                volumeKeyMapping = null,
                homeCardSubtitleMode = HomeCardSubtitleMode.BRAND_ONLY
            )

            openRepoAndRun(targetDir, targetPrefs) { emptyRepo ->
                val result = emptyRepo.importBackupWithResult(importedDoc.backup, emptyMap(), selectedPrefs)
                assertEquals(500, result.summary.newRemotes)
                assertTrue(result.preferencesApplied)
            }

            // Cold reload target repository from disk and verify every exported field.
            openRepoAndRun(targetDir, targetPrefs) { reloaded ->
                assertEquals(500, reloaded.remotes.value.size)
                assertEquals(setOf("客厅", "主卧", "书房"), reloaded.rooms.value.toSet())
                val reloadedTv = checkNotNull(reloaded.getRemote(tv.id))
                assertEquals(tv.name, reloadedTv.name)
                assertEquals(tv.room, reloadedTv.room)
                assertEquals(tv.buttons, reloadedTv.buttons)
                assertEquals(tv.panelLayout, reloadedTv.panelLayout)
                assertEquals(tv.verifiedFunctions, reloadedTv.verifiedFunctions)
                assertEquals(tv.isFavorite, reloadedTv.isFavorite)
                val reloadedAc = checkNotNull(reloaded.getRemote(ac.id))
                assertEquals(ac.name, reloadedAc.name)
                assertEquals(ac.room, reloadedAc.room)
                assertEquals(ac.buttons, reloadedAc.buttons)
                assertEquals(ac.panelLayout, reloadedAc.panelLayout)
                assertEquals(ac.acSettings, reloadedAc.acSettings)
                assertEquals(ac.acProtocolId, reloadedAc.acProtocolId)
                assertEquals(
                    PortablePreferences(
                        dynamicColors = false,
                        pureBlack = true,
                        volumeKeyMapping = false,
                        homeCardSubtitleMode = HomeCardSubtitleMode.BRAND_ONLY
                    ),
                    reloaded.portablePreferences()
                )
            }
        }

    @Test
    fun exportAtFiveHundredOneRemotesBlocksWithoutTouchingTargetAndBatchSplitRestoresAll() =
        withIsolatedRepoPair { sourceRepo, sourcePrefs, targetDir, targetPrefs, workDir ->
            val first500 = List(500) { index ->
                LegacyRemoteMigration.normalizeKeys(
                    RemoteProfile(
                        id = "split_remote_$index",
                        name = "遥控器 $index",
                        category = DeviceCategory.TV,
                        room = if (index < 260) "客厅" else "卧室",
                        buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                    )
                )
            }
            sourceRepo.importRemotes(first500, ImportMode.MERGE)
            val extra501 = LegacyRemoteMigration.normalizeKeys(
                RemoteProfile(
                    id = "split_remote_500",
                    name = "遥控器 500",
                    category = DeviceCategory.AC,
                    room = "卧室",
                    acSettings = AcSettings(temperature = 21, mode = AcMode.COOL, timerMinutes = 60),
                    buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                )
            )
            sourceRepo.saveRemote(extra501)
            sourcePrefs.values["pure_black_background"] = true

            val sentinelContent = "ORIGINAL-SENTINEL-501-REMOTES"
            val sentinelFile = File(workDir, "sentinel-501-remotes.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedBackupUri(sentinelFile, sentinelFile.name)
            val fileStore = BackupFileStore(RuntimeEnvironment.getApplication())

            val preflight = sourceRepo.prepareBackupExport(BackupExportScope.Full(includePreferences = true))
            assertTrue(preflight is BackupExportPreflight.Blocked)
            val blocked = preflight as BackupExportPreflight.Blocked
            assertTrue(blocked.issues.any { it is BackupExportIssue.TooManyRemotes && it.actualCount == 501 && it.maxCount == 500 })

            assertTrue(runCatching { sourceRepo.exportRemotes(preferences = sourceRepo.portablePreferences()) }.exceptionOrNull() is BackupExportBlockedException)
            // Direct BackupFileStore.write must also reject unimportable 501-profile payloads before opening the stream.
            assertTrue(runCatching { fileStore.write(sentinelUri, RemoteBackupCodec.encode(sourceRepo.remotes.value)) }.isFailure)
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())

            // Internal recovery snapshot retains its independent capacity strategy (>500 remotes).
            sourceRepo.importBackup(RemoteBackup(remotes = emptyList(), rooms = listOf("快照测试房")), emptyMap())
            assertEquals(501, sourceRepo.readRecoverySnapshot().remotes.size)

            val batches = blocked.options.filter { it.kind == BackupExportOptionKind.BATCH_PART }
            assertEquals(2, batches.size)
            assertEquals(listOf(500, 1), batches.map { it.remoteCount })

            val partFiles = batches.mapIndexed { idx, option ->
                val partFile = File(workDir, "split-part-${idx + 1}.json")
                val (partUri, _) = registerTrackedBackupUri(partFile, partFile.name)
                val validated = sourceRepo.exportBackup(
                    option.scope,
                    if (option.includesPreferences) sourceRepo.portablePreferences() else null
                )
                fileStore.write(partUri, validated.text)
                partUri
            }

            openRepoAndRun(targetDir, targetPrefs) { emptyRepo ->
                for (partUri in partFiles) {
                    val doc = fileStore.readDocument(partUri)
                    emptyRepo.importBackupWithResult(doc.backup, emptyMap(), doc.backup.preferences)
                }
            }
            openRepoAndRun(targetDir, targetPrefs) { reloaded ->
                assertEquals(501, reloaded.remotes.value.size)
                assertEquals(extra501.acSettings, reloaded.getRemote(extra501.id)?.acSettings)
                assertEquals(true, reloaded.portablePreferences().pureBlack)
            }

            // Room-scoped option also works and stays within limits.
            val livingRoomOption = blocked.options.first { it.kind == BackupExportOptionKind.BY_ROOM && it.roomName == "客厅" }
            val roomFile = File(workDir, "living-room-only.json")
            val (roomUri, _) = registerTrackedBackupUri(roomFile, roomFile.name)
            fileStore.write(roomUri, sourceRepo.exportBackup(livingRoomOption.scope).text)
            val decodedRoom = fileStore.readDocument(roomUri).backup
            assertEquals(260, decodedRoom.remotes.size)
            assertEquals(listOf("客厅"), decodedRoom.rooms)
        }

    @Test
    fun exportAtFiveHundredAndFiveHundredOneRoomsBoundaryAndRecoveryOptions() =
        withIsolatedRepoPair { sourceRepo, _, targetDir, targetPrefs, workDir ->
            val occupied = List(5) { idx ->
                LegacyRemoteMigration.normalizeKeys(
                    RemoteProfile(
                        id = "room_remote_$idx",
                        name = "房间遥控 $idx",
                        category = DeviceCategory.TV,
                        room = "Room_$idx",
                        buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                    )
                )
            }
            val rooms500 = List(500) { idx -> "Room_$idx" }
            sourceRepo.importBackup(RemoteBackup(remotes = occupied, rooms = rooms500), emptyMap())
            assertEquals(500, sourceRepo.rooms.value.size)

            val fileStore = BackupFileStore(RuntimeEnvironment.getApplication())
            val exact500File = File(workDir, "exact-500-rooms.json")
            val (exact500Uri, _) = registerTrackedBackupUri(exact500File, exact500File.name)
            val exported500 = sourceRepo.exportRemotes()
            fileStore.write(exact500Uri, exported500)
            val decoded500 = fileStore.readDocument(exact500Uri).backup
            assertEquals(500, decoded500.rooms.size)
            assertEquals(5, decoded500.remotes.size)

            // Cross the boundary to 501 rooms.
            sourceRepo.editRoom(null, "Room_500")
            assertEquals(501, sourceRepo.rooms.value.size)

            val sentinelContent = "ORIGINAL-SENTINEL-501-ROOMS"
            val sentinelFile = File(workDir, "sentinel-501-rooms.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedBackupUri(sentinelFile, sentinelFile.name)

            val preflight = sourceRepo.prepareBackupExport(BackupExportScope.Full(includePreferences = true))
            assertTrue(preflight is BackupExportPreflight.Blocked)
            val blocked = preflight as BackupExportPreflight.Blocked
            assertTrue(blocked.issues.any { it is BackupExportIssue.TooManyRooms && it.actualCount == 501 && it.usedRoomCount == 5 })
            assertTrue(runCatching { sourceRepo.exportRemotes() }.exceptionOrNull() is BackupExportBlockedException)
            assertTrue(runCatching {
                fileStore.write(sentinelUri, RemoteBackupCodec.encode(RemoteBackup(remotes = occupied, rooms = sourceRepo.rooms.value)))
            }.isFailure)
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())

            // Formal decoder also rejects 500 listed rooms + 1 additional room referenced only by a remote.
            val combined501Json = RemoteBackupCodec.encode(
                RemoteBackup(
                    remotes = listOf(occupied.first().copy(room = "Unlisted_Room_501")),
                    rooms = rooms500
                )
            )
            assertTrue(runCatching { RemoteBackupCodec.decodeBackup(combined501Json) }.isFailure)

            // Recovery option 1: omit unused rooms -> 1 valid file with 5 remotes and 5 used rooms.
            val omitUnused = blocked.options.first { it.kind == BackupExportOptionKind.OMIT_UNUSED_ROOMS }
            val usedOnlyFile = File(workDir, "used-rooms-only.json")
            val (usedOnlyUri, _) = registerTrackedBackupUri(usedOnlyFile, usedOnlyFile.name)
            fileStore.write(usedOnlyUri, sourceRepo.exportBackup(omitUnused.scope).text)
            val decodedUsedOnly = fileStore.readDocument(usedOnlyUri).backup
            assertEquals(5, decodedUsedOnly.remotes.size)
            assertEquals(5, decodedUsedOnly.rooms.size)

            // Recovery option 2: multi-part batches restore ALL 5 remotes and ALL 501 rooms into an empty repository.
            val batches = blocked.options.filter { it.kind == BackupExportOptionKind.BATCH_PART }
            assertEquals(2, batches.size)
            val batchUris = batches.mapIndexed { idx, option ->
                val file = File(workDir, "rooms-batch-${idx + 1}.json")
                val (uri, _) = registerTrackedBackupUri(file, file.name)
                fileStore.write(uri, sourceRepo.exportBackup(option.scope).text)
                uri
            }
            openRepoAndRun(targetDir, targetPrefs) { emptyRepo ->
                for (uri in batchUris) {
                    val doc = fileStore.readDocument(uri)
                    emptyRepo.importBackupWithResult(doc.backup, emptyMap())
                }
            }
            openRepoAndRun(targetDir, targetPrefs) { reloaded ->
                assertEquals(5, reloaded.remotes.value.size)
                assertEquals(501, reloaded.rooms.value.size)
                assertTrue("Room_500" in reloaded.rooms.value)
            }
        }

    @Test
    fun exportMultiByteUtf8AroundEightMiBBoundaryAndSplitRecovery() =
        withIsolatedRepoPair { sourceRepo, _, targetDir, targetPrefs, workDir ->
            // Multi-byte CJK labels ensure UTF-8 byte length significantly exceeds UTF-16 char length.
            val cjkLabel = "多字节红外遥控测试按键名称" + "中".repeat(80)
            val pulsePattern = List(120) { 560 }
            val baseButtons = List(100) { idx ->
                RemoteButton(
                    id = "btn_$idx",
                    label = cjkLabel,
                    signalType = SignalType.RAW,
                    frequencyHz = 38000,
                    rawPattern = pulsePattern
                )
            }
            val sampleBase = LegacyRemoteMigration.normalizeKeys(
                RemoteProfile(
                    id = "mb_remote_0",
                    name = "多字节空调遥控_0",
                    brand = "多字节品牌",
                    category = DeviceCategory.TV,
                    room = "客厅",
                    buttons = baseButtons
                )
            )
            val approxSingleBytes = RemoteBackupCodec.encode(listOf(sampleBase)).toByteArray(Charsets.UTF_8).size
            val baseCount = ((RemoteBackupCodec.MAX_BYTES - 250_000) / approxSingleBytes).coerceAtLeast(2)
            val baseRemotes = List(baseCount) { idx ->
                LegacyRemoteMigration.normalizeKeys(
                    RemoteProfile(
                        id = "mb_remote_$idx",
                        name = "多字节空调遥控_$idx",
                        brand = "多字节品牌",
                        category = DeviceCategory.TV,
                        room = if (idx < baseCount / 2) "客厅" else "卧室",
                        buttons = baseButtons
                    )
                )
            }

            fun buildTunable(buttonCount: Int, pulseCount: Int, extraAsciiBytes: Int): RemoteProfile {
                var remainingAscii = extraAsciiBytes
                val buttons = List(buttonCount) { idx ->
                    val padLen = minOf(remainingAscii, 160)
                    remainingAscii -= padLen
                    RemoteButton(
                        id = "t_${idx}_" + "a".repeat(padLen),
                        label = "边界校准键_$idx",
                        signalType = SignalType.RAW,
                        frequencyHz = 38000,
                        rawPattern = List(pulseCount) { 560 }
                    )
                }
                check(remainingAscii == 0) { "Insufficient button slots for $extraAsciiBytes padding bytes" }
                return LegacyRemoteMigration.normalizeKeys(
                    RemoteProfile(
                        id = "mb_tunable",
                        name = "边界测试遥控",
                        brand = "品牌",
                        category = DeviceCategory.TV,
                        room = "卧室",
                        buttons = buttons
                    )
                )
            }

            val rooms = listOf("卧室", "客厅")
            var lowButtons = 20
            var highButtons = 250
            var bestButtons = 20
            val tunablePulses = 120
            while (lowButtons <= highButtons) {
                val mid = (lowButtons + highButtons) ushr 1
                val candidate = RemoteBackup(
                    exportedAt = 1_700_000_000_000L,
                    remotes = baseRemotes + buildTunable(mid, tunablePulses, 0),
                    rooms = rooms
                )
                val size = RemoteBackupCodec.encode(candidate).toByteArray(Charsets.UTF_8).size
                if (size <= RemoteBackupCodec.MAX_BYTES - 1024) {
                    bestButtons = mid
                    lowButtons = mid + 1
                } else {
                    highButtons = mid - 1
                }
            }

            var extraAscii = 0
            sourceRepo.importBackup(
                RemoteBackup(remotes = baseRemotes + buildTunable(bestButtons, tunablePulses, extraAscii), rooms = rooms),
                emptyMap()
            )
            var exactText = sourceRepo.exportRemotes()
            var diff = RemoteBackupCodec.MAX_BYTES - exactText.toByteArray(Charsets.UTF_8).size
            assertTrue("Expected positive headroom, got $diff", diff in 1..(bestButtons * 160 - 16))
            extraAscii += diff
            sourceRepo.saveRemote(buildTunable(bestButtons, tunablePulses, extraAscii))
            exactText = sourceRepo.exportRemotes()
            diff = RemoteBackupCodec.MAX_BYTES - exactText.toByteArray(Charsets.UTF_8).size
            if (diff != 0) {
                extraAscii += diff
                sourceRepo.saveRemote(buildTunable(bestButtons, tunablePulses, extraAscii))
                exactText = sourceRepo.exportRemotes()
            }
            val exactBytes = exactText.toByteArray(Charsets.UTF_8).size
            assertTrue(
                "UTF-16 char length (${exactText.length}) must stay below UTF-8 byte count ($exactBytes)",
                exactText.length < exactBytes
            )
            assertEquals(RemoteBackupCodec.MAX_BYTES, exactBytes)

            val fileStore = BackupFileStore(RuntimeEnvironment.getApplication())
            val exactFile = File(workDir, "exact-8mib-multibyte.json")
            val (exactUri, _) = registerTrackedBackupUri(exactFile, exactFile.name)
            fileStore.write(exactUri, exactText)
            val decodedExact = fileStore.readDocument(exactUri).backup
            assertEquals(baseRemotes.size + 1, decodedExact.remotes.size)
            assertEquals(cjkLabel, decodedExact.remotes.first { it.id == "mb_remote_0" }.buttons.first().label)

            // Add exactly 1 byte -> 8 MiB + 1 byte (while String.length is STILL well below 8 MiB!).
            val overByOneTunable = buildTunable(bestButtons, tunablePulses, extraAscii + 1)
            sourceRepo.saveRemote(overByOneTunable)
            val overRaw = RemoteBackupCodec.encode(
                RemoteBackup(remotes = sourceRepo.remotes.value, rooms = sourceRepo.rooms.value)
            )
            assertTrue(overRaw.length < RemoteBackupCodec.MAX_BYTES)
            assertEquals(RemoteBackupCodec.MAX_BYTES + 1, overRaw.toByteArray(Charsets.UTF_8).size)

            val sentinelContent = "ORIGINAL-SENTINEL-8MIB-OVERFLOW"
            val sentinelFile = File(workDir, "sentinel-8mib.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedBackupUri(sentinelFile, sentinelFile.name)

            val preflight = sourceRepo.prepareBackupExport(BackupExportScope.Full(includePreferences = false))
            assertTrue(preflight is BackupExportPreflight.Blocked)
            val blocked = preflight as BackupExportPreflight.Blocked
            val payloadIssue = blocked.issues.filterIsInstance<BackupExportIssue.PayloadTooLarge>().single()
            assertEquals(RemoteBackupCodec.MAX_BYTES + 1, payloadIssue.actualBytes)

            assertTrue(runCatching { sourceRepo.exportRemotes() }.exceptionOrNull() is BackupExportBlockedException)
            assertTrue(runCatching { fileStore.write(sentinelUri, overRaw) }.isFailure)
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())

            // Export split batches, verify each <= 8 MiB UTF-8, import all into empty repo, and cold reload.
            val batches = blocked.options.filter { it.kind == BackupExportOptionKind.BATCH_PART }
            assertTrue("Expected >= 2 split batches", batches.size >= 2)
            val batchUris = batches.mapIndexed { idx, option ->
                val validated = sourceRepo.exportBackup(option.scope)
                assertTrue(validated.utf8ByteCount <= RemoteBackupCodec.MAX_BYTES)
                val partFile = File(workDir, "mb-part-${idx + 1}.json")
                val (partUri, _) = registerTrackedBackupUri(partFile, partFile.name)
                fileStore.write(partUri, validated.text)
                partUri
            }
            openRepoAndRun(targetDir, targetPrefs) { emptyRepo ->
                for (partUri in batchUris) {
                    val doc = fileStore.readDocument(partUri)
                    emptyRepo.importBackupWithResult(doc.backup, emptyMap())
                }
            }
            openRepoAndRun(targetDir, targetPrefs) { reloaded ->
                assertEquals(baseRemotes.size + 1, reloaded.remotes.value.size)
                assertEquals(cjkLabel, reloaded.getRemote("mb_remote_0")?.buttons?.first()?.label)
                assertEquals(overByOneTunable.buttons.first().id, reloaded.getRemote("mb_tunable")?.buttons?.first()?.id)
            }
        }

    @Test
    fun corruptedDatabaseRecordBlocksFullExportPreservesTargetAndOffersExplicitRecovery() =
        withIsolatedRepoPair { sourceRepo, _, targetDir, targetPrefs, workDir ->
            val healthyTv = richTvProfile(id = "healthy_tv", room = "客厅")
            val healthyAc = richAcProfile(id = "healthy_ac", room = "主卧")
            val toCorrupt = LegacyRemoteMigration.normalizeKeys(
                RemoteProfile(
                    id = "broken_fan",
                    name = "走廊落地扇",
                    category = DeviceCategory.FAN,
                    room = "走廊",
                    buttons = listOf(RemoteButton("pwr", "电源", rawPattern = listOf(9000, 4500, 560)))
                )
            )
            sourceRepo.saveRemote(healthyTv)
            sourceRepo.saveRemote(healthyAc)
            sourceRepo.saveRemote(toCorrupt)

            // Corrupt one row directly in SQLite and reload so in-memory list only has the 2 healthy remotes.
            val db = sourceRepo.openDatabaseForTest().openHelper.writableDatabase
            db.execSQL("UPDATE remotes SET panelLayoutJson = '{corrupt-json' WHERE id = ?", arrayOf(toCorrupt.id))
            sourceRepo.loadAllRemotes()
            assertEquals(setOf(healthyTv.id, healthyAc.id), sourceRepo.remotes.value.map { it.id }.toSet())

            val sentinelContent = "ORIGINAL-SENTINEL-CORRUPT-DB"
            val sentinelFile = File(workDir, "sentinel-corrupt.json").apply { writeText(sentinelContent) }
            val (sentinelUri, sentinelOpens) = registerTrackedBackupUri(sentinelFile, sentinelFile.name)
            val fileStore = BackupFileStore(RuntimeEnvironment.getApplication())

            // Full export must NOT silently treat the 2 readable remotes as a complete backup.
            val preflight = sourceRepo.prepareBackupExport(BackupExportScope.Full(includePreferences = true))
            assertTrue(preflight is BackupExportPreflight.Blocked)
            val blocked = preflight as BackupExportPreflight.Blocked
            val unreadableIssue = blocked.issues.filterIsInstance<BackupExportIssue.UnreadableRecords>().single()
            assertEquals(1, unreadableIssue.unreadableCount)
            assertEquals(2, unreadableIssue.readableCount)
            assertEquals(toCorrupt.id, unreadableIssue.records.single().id)
            assertEquals(toCorrupt.name, unreadableIssue.records.single().displayName)
            assertTrue(runCatching { sourceRepo.exportRemotes() }.exceptionOrNull() is BackupExportBlockedException)
            assertEquals(0, sentinelOpens.get())
            assertEquals(sentinelContent, sentinelFile.readText())

            // Single-remote export of a healthy remote still succeeds; exporting the damaged remote fails cleanly.
            val singleHealthyText = sourceRepo.exportRemotes(id = healthyTv.id)
            assertEquals(listOf(healthyTv.id), RemoteBackupCodec.decodeBackup(singleHealthyText).remotes.map { it.id })
            val singleCorrupt = sourceRepo.prepareBackupExport(BackupExportScope.SingleRemote(toCorrupt.id))
            assertTrue(singleCorrupt is BackupExportPreflight.Blocked)

            // Explicit readable-subset recovery option succeeds and imports cleanly into an empty repository.
            val readableOption = blocked.options.first { it.kind == BackupExportOptionKind.READABLE_SUBSET }
            assertEquals(2, readableOption.remoteCount)
            assertEquals(1, readableOption.unreadableExcludedCount)
            val recoveryFile = File(workDir, "readable-subset.json")
            val (recoveryUri, _) = registerTrackedBackupUri(recoveryFile, recoveryFile.name)
            fileStore.write(recoveryUri, sourceRepo.exportBackup(readableOption.scope).text)

            val doc = fileStore.readDocument(recoveryUri)
            assertEquals(setOf(healthyTv.id, healthyAc.id), doc.backup.remotes.map { it.id }.toSet())
            openRepoAndRun(targetDir, targetPrefs) { emptyRepo ->
                emptyRepo.importBackupWithResult(doc.backup, emptyMap())
            }
            openRepoAndRun(targetDir, targetPrefs) { reloaded ->
                assertEquals(setOf(healthyTv.id, healthyAc.id), reloaded.remotes.value.map { it.id }.toSet())
                assertEquals(healthyTv.panelLayout, reloaded.getRemote(healthyTv.id)?.panelLayout)
                assertEquals(healthyAc.acSettings, reloaded.getRemote(healthyAc.id)?.acSettings)
            }
        }

    @Test
    fun legacyBackupsImportAndReExportCleanlyThroughOfficialPath() =
        withIsolatedRepoPair { sourceRepo, _, targetDir, targetPrefs, workDir ->
            val fileStore = BackupFileStore(RuntimeEnvironment.getApplication())

            // 1. Legacy v1 backup envelope with old direction IDs and no rooms/preferences fields.
            val legacyV1Json = """
                {
                  "format": "rimoat.backup",
                  "version": 1,
                  "remotes": [
                    {
                      "id": "legacy_v1_tv",
                      "name": "旧版电视",
                      "category": "TV",
                      "room": "旧客厅",
                      "buttons": [
                        {"id": "direction_上", "label": "上", "builtinLabel": "上", "rawPattern": [9000, 4500, 560]},
                        {"id": "power", "label": "电源", "signalType": "NEC", "necAddress": 16, "necCommand": 34}
                      ],
                      "verifiedFunctions": ["上"]
                    }
                  ]
                }
            """.trimIndent()
            val v1File = File(workDir, "legacy-v1.json").apply { writeText(legacyV1Json) }
            val (v1Uri, _) = registerTrackedBackupUri(v1File, v1File.name)
            val v1Doc = fileStore.readDocument(v1Uri)
            assertEquals(1, v1Doc.backup.version)
            assertEquals(listOf("旧客厅"), v1Doc.backup.rooms)
            sourceRepo.importBackupWithResult(v1Doc.backup, emptyMap())

            // 2. Legacy bare single-profile JSON with UTF-8 BOM and room.
            val legacySingleBom = "\uFEFF" + """
                {
                  "id": "legacy_single_ac",
                  "name": "旧版单文件空调",
                  "category": "AC",
                  "room": "次卧",
                  "acProtocolId": 184,
                  "acSettings": {"powerOn": true, "temperature": 25, "mode": "COOL", "fanSpeed": "LOW"}
                }
            """.trimIndent()
            val singleFile = File(workDir, "legacy-single-bom.json").apply { writeText(legacySingleBom) }
            val (singleUri, _) = registerTrackedBackupUri(singleFile, singleFile.name)
            val singleDoc = fileStore.readDocument(singleUri)
            assertEquals(listOf("次卧"), singleDoc.backup.rooms)
            sourceRepo.importBackupWithResult(singleDoc.backup, emptyMap())

            // 3. Re-export the imported legacy remotes and verify clean round-trip into an empty repo.
            val reExportFile = File(workDir, "reexported-v2.json")
            val (reExportUri, _) = registerTrackedBackupUri(reExportFile, reExportFile.name)
            fileStore.write(reExportUri, sourceRepo.exportRemotes(preferences = sourceRepo.portablePreferences()))

            val reImported = fileStore.readDocument(reExportUri)
            assertEquals(2, reImported.backup.version)
            assertEquals(setOf("legacy_v1_tv", "legacy_single_ac"), reImported.backup.remotes.map { it.id }.toSet())
            assertEquals(setOf("旧客厅", "次卧"), reImported.backup.rooms.toSet())

            openRepoAndRun(targetDir, targetPrefs) { emptyRepo ->
                emptyRepo.importBackupWithResult(reImported.backup, emptyMap())
            }
            openRepoAndRun(targetDir, targetPrefs) { reloaded ->
                val tv = checkNotNull(reloaded.getRemote("legacy_v1_tv"))
                assertEquals("旧版电视", tv.name)
                assertEquals("旧客厅", tv.room)
                assertTrue(tv.buttons.any { it.key == ButtonKey.UP })
                val ac = checkNotNull(reloaded.getRemote("legacy_single_ac"))
                assertEquals(25, ac.acSettings.temperature)
                assertEquals(AcFanSpeed.LOW, ac.acSettings.fanSpeed)
            }

            // 4. Unsupported/malformed payloads fail preflight before opening target file.
            val sentinelFile = File(workDir, "sentinel-invalid.json").apply { writeText("KEEP-ME") }
            val (sentinelUri, opens) = registerTrackedBackupUri(sentinelFile, sentinelFile.name)
            for (badPayload in listOf("{", "[]", """{"format":"other","version":1,"remotes":[]}""", """{"format":"rimoat.backup","version":9,"remotes":[]}""")) {
                assertTrue(runCatching { RemoteBackupCodec.decodeBackup(badPayload) }.isFailure)
                assertTrue(runCatching { fileStore.write(sentinelUri, badPayload) }.isFailure)
            }
            assertEquals(0, opens.get())
            assertEquals("KEEP-ME", sentinelFile.readText())
        }

    @Test
    fun undoLastImportSurgicallyRestoresOverwrittenRemovesUntouchedAndProtectsPostImportChanges() =
        withIsolatedRepoPair { repo, prefs, _, _, _ ->
            prefs.values["use_dynamic_color"] = false
            prefs.values["pure_black_background"] = false
            prefs.values["volume_key_mapping"] = false
            prefs.values["home_card_subtitle_mode"] = HomeCardSubtitleMode.ROOM_AND_BRAND.name

            val ovClean = richTvProfile(id = "ov_clean", room = "原客厅")
            val ovEdited = richTvProfile(id = "ov_edited", room = "原客厅").copy(name = "原主卧电视")
            val ovDeleted = richTvProfile(id = "ov_deleted", room = "原客厅").copy(name = "原次卧电视")
            val copySource = richAcProfile(id = "copy_source", room = "原主卧")
            val keptLocal = profile.copy(id = "kept_local", name = "本地保留空调", room = "原主卧")
            listOf(ovClean, ovEdited, ovDeleted, copySource, keptLocal).forEach { repo.saveRemote(it) }

            val savedOvClean = checkNotNull(repo.getRemote(ovClean.id))
            val savedCopySource = checkNotNull(repo.getRemote(copySource.id))
            val savedKeptLocal = checkNotNull(repo.getRemote(keptLocal.id))

            val incomingBackup = RemoteBackup(
                remotes = listOf(
                    ovClean.copy(name = "导入覆盖电视", room = "导入空房"),
                    ovEdited.copy(name = "导入后被改名电视", room = "原客厅"),
                    ovDeleted.copy(name = "导入后被删除电视", room = "原客厅"),
                    copySource.copy(name = "导入复制空调", room = "导入空房"),
                    keptLocal.copy(name = "不应覆盖本地"),
                    profile.copy(id = "add_clean", name = "导入未编辑新增", room = "导入空房"),
                    profile.copy(id = "add_edited", name = "导入后编辑新增", room = "导入空房"),
                    profile.copy(id = "add_deleted", name = "导入后删除新增", room = "导入空房"),
                    profile.copy(id = "add_collision", name = "导入后冲突新增", category = DeviceCategory.TV, room = "导入空房")
                ),
                rooms = listOf("导入空房", "新建占用房", "编辑占用房")
            )
            val importResult = repo.importBackupWithResult(
                backup = incomingBackup,
                choices = mapOf(
                    ovClean.id to ConflictChoice.OVERWRITE,
                    ovEdited.id to ConflictChoice.OVERWRITE,
                    ovDeleted.id to ConflictChoice.OVERWRITE,
                    copySource.id to ConflictChoice.COPY,
                    keptLocal.id to ConflictChoice.KEEP
                ),
                preferences = PortablePreferences(
                    dynamicColors = true,
                    pureBlack = true,
                    volumeKeyMapping = true
                )
            )
            assertEquals(3, importResult.summary.overwritten)
            assertEquals(1, importResult.summary.copied)
            assertEquals(4, importResult.summary.newRemotes)
            assertEquals(1, importResult.summary.kept)
            assertTrue(importResult.preferencesApplied)

            val copiedId = repo.remotes.value.single {
                it.id !in setOf(
                    ovClean.id, ovEdited.id, ovDeleted.id, copySource.id, keptLocal.id,
                    "add_clean", "add_edited", "add_deleted", "add_collision"
                )
            }.id

            // Simulate post-import user activity: new remote, edits, deletions, ID collision, manual pref edit.
            val brandNewPostImport = profile.copy(id = "brand_new_post", name = "导入后新建遥控", room = "新建占用房")
            repo.saveRemote(brandNewPostImport)
            repo.updateName(ovEdited.id, "手工改名电视")
            repo.deleteRemote(ovDeleted.id)
            repo.updateDetails("add_edited", "手工编辑新增", "编辑占用房")
            repo.deleteRemote("add_deleted")
            repo.deleteRemote("add_collision")
            val collidedNew = richAcProfile(id = "add_collision", room = "新建占用房").copy(name = "同名ID新空调")
            repo.saveRemote(collidedNew)
            // Merely marking recent use must not falsely block undo of an untouched imported remote.
            repo.markUsed("add_clean")
            // Manually revert pureBlack after import so undo protects it as a preference conflict.
            prefs.values["pure_black_background"] = false

            val invalidatedBatches = mutableListOf<Set<String>>()
            repo.addProfileInvalidationListener { invalidatedBatches += it }
            val ovCleanVersionBeforeUndo = checkNotNull(repo.remoteInstanceVersion(ovClean.id))

            val preview = repo.prepareUndoLastImport() as BackupImportUndoPreview.Ready
            assertTrue(preview.canCommit)
            assertEquals(setOf(ovClean.id), preview.remotesToRestore.map { it.id }.toSet())
            assertEquals(setOf("add_clean", copiedId), preview.remotesToRemove.map { it.id }.toSet())
            assertEquals(listOf("导入空房"), preview.roomsToRemove)
            assertEquals(
                listOf(UndoPreferenceField.DYNAMIC_COLORS, UndoPreferenceField.VOLUME_KEY_MAPPING),
                preview.restoredPreferenceFields
            )
            val conflictKinds = preview.conflicts.map { it.kind }.toSet()
            assertTrue(BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_EDITED in conflictKinds)
            assertTrue(BackupImportUndoConflictKind.OVERWRITTEN_REMOTE_DELETED in conflictKinds)
            assertTrue(BackupImportUndoConflictKind.ADDED_REMOTE_EDITED in conflictKinds)
            assertTrue(BackupImportUndoConflictKind.ADDED_REMOTE_DELETED in conflictKinds)
            assertTrue(BackupImportUndoConflictKind.ID_COLLISION in conflictKinds)
            assertTrue(BackupImportUndoConflictKind.ROOM_IN_USE in conflictKinds)
            assertTrue(BackupImportUndoConflictKind.PREFERENCE_CHANGED in conflictKinds)

            val undoResult = repo.undoLastImport(expectedPreview = preview)
            assertEquals(1, undoResult.remotesRestored)
            assertEquals(1, undoResult.addedRemotesRemoved)
            assertEquals(1, undoResult.copiedRemotesRemoved)
            assertEquals(1, undoResult.roomsRemoved)
            assertTrue(undoResult.preferencesRestored)

            // Untouched overwritten item restored; untouched added & copied items removed.
            assertEquals(savedOvClean, repo.getRemote(ovClean.id))
            assertNull(repo.getRemote("add_clean"))
            assertNull(repo.getRemote(copiedId))

            // Protected items and post-import newly created data remain completely intact.
            assertEquals("导入后新建遥控", repo.getRemote(brandNewPostImport.id)?.name)
            assertEquals("手工改名电视", repo.getRemote(ovEdited.id)?.name)
            assertNull(repo.getRemote(ovDeleted.id))
            assertEquals("手工编辑新增", repo.getRemote("add_edited")?.name)
            assertEquals("编辑占用房", repo.getRemote("add_edited")?.room)
            assertNull(repo.getRemote("add_deleted"))
            assertEquals("同名ID新空调", repo.getRemote("add_collision")?.name)
            assertEquals(DeviceCategory.AC, repo.getRemote("add_collision")?.category)
            assertEquals(savedCopySource, repo.getRemote(copySource.id))
            assertEquals(savedKeptLocal, repo.getRemote(keptLocal.id))

            // Rooms: unused imported room removed; rooms still used by new/edited remotes kept.
            assertFalse("导入空房" in repo.rooms.value)
            assertTrue("新建占用房" in repo.rooms.value)
            assertTrue("编辑占用房" in repo.rooms.value)
            assertTrue("原客厅" in repo.rooms.value)

            // Preferences: untouched imported preferences restored; manually edited preference protected.
            assertEquals(
                PortablePreferences(
                    dynamicColors = false,
                    pureBlack = false,
                    volumeKeyMapping = false,
                    homeCardSubtitleMode = HomeCardSubtitleMode.ROOM_AND_BRAND
                ),
                repo.portablePreferences()
            )

            // Invalidation & version bump fired for exact affected remote IDs.
            assertEquals(setOf(ovClean.id, "add_clean", copiedId), invalidatedBatches.flatten().toSet())
            assertTrue(checkNotNull(repo.remoteInstanceVersion(ovClean.id)) > ovCleanVersionBeforeUndo)
            assertNull(repo.remoteInstanceVersion("add_clean"))
            assertNull(repo.remoteInstanceVersion(copiedId))

            // Calling undo again fails cleanly (no duplicate undo).
            val duplicate = runCatching { repo.undoLastImport() }.exceptionOrNull()
            assertTrue(duplicate is UiTextException)
            assertEquals(UiText.Resource(R.string.backup_undo_unavailable), (duplicate as UiTextException).uiText)
        }

    @Test
    fun undoLastImportRefreshesWidgetsAndHomeFlowsWithZeroIrTransmissions() = runBlocking {
        val dir = Files.createTempDirectory("rimoat-undo-widget-").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val app = RuntimeEnvironment.getApplication()
        val isolated = object : ContextWrapper(app) {
            override fun getFilesDir() = dir
        }
        val themePrefs = ThemePreferences(isolated)
        themePrefs.setUseDynamicColor(false)
        themePrefs.setPureBlackBackground(false)
        val transmitterManager = IrTransmitterManager(isolated, scope)
        val repository = RemoteRepository(isolated, scope)
        val acSignals = AcSignalStore(isolated)
        val commands = RemoteCommandExecutor.create(
            repository = repository,
            encoder = acSignals,
            transmitterManager = transmitterManager,
            invalidationScope = scope
        )
        val widgets = WidgetRuntime(
            app = isolated,
            applicationScope = scope,
            repository = repository,
            commands = commands,
            themePreferences = themePrefs,
            transmitterManager = transmitterManager,
            acSignals = acSignals
        )
        val widgetUpdates = AtomicInteger(0)
        widgets.updateDebounceMs = 0L
        widgets.updateAllWidgets = { widgetUpdates.incrementAndGet() }

        try {
            repository.awaitLoaded()
            val originalAc = richAcProfile(id = "widget_ac", room = "卧室")
            repository.saveRemote(originalAc)
            widgets.start()
            withTimeout(5_000) {
                widgets.state.first { it.loaded && it.profiles.any { p -> p.id == originalAc.id } }
            }

            val replacedAc = originalAc.copy(
                name = "导入后空调",
                acSettings = originalAc.acSettings.copy(temperature = 27)
            )
            val addedTv = richTvProfile(id = "widget_added_tv", room = "客房")
            repository.importBackupWithResult(
                backup = RemoteBackup(remotes = listOf(replacedAc, addedTv), rooms = listOf("客房")),
                choices = mapOf(originalAc.id to ConflictChoice.OVERWRITE),
                preferences = PortablePreferences(dynamicColors = true)
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            withTimeout(5_000) {
                while (true) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    val snapshot = widgets.state.value
                    if (snapshot.dynamicColor &&
                        snapshot.profiles.any { it.id == addedTv.id } &&
                        snapshot.profiles.firstOrNull { it.id == originalAc.id }?.acSettings?.temperature == 27
                    ) break
                    delay(10)
                }
            }

            val updatesBeforeUndo = widgetUpdates.get()
            val invalidated = mutableSetOf<String>()
            repository.addProfileInvalidationListener { invalidated += it }

            val undoResult = repository.undoLastImport()
            assertEquals(1, undoResult.remotesRestored)
            assertEquals(1, undoResult.addedRemotesRemoved)
            assertTrue(undoResult.preferencesRestored)

            withTimeout(5_000) {
                while (true) {
                    Shadows.shadowOf(Looper.getMainLooper()).idle()
                    val snapshot = widgets.state.value
                    if (!snapshot.dynamicColor &&
                        snapshot.profiles.none { it.id == addedTv.id } &&
                        snapshot.profiles.firstOrNull { it.id == originalAc.id }?.name == originalAc.name &&
                        snapshot.profiles.firstOrNull { it.id == originalAc.id }?.acSettings?.temperature == 23 &&
                        widgetUpdates.get() > updatesBeforeUndo
                    ) break
                    delay(10)
                }
            }

            assertTrue(widgetUpdates.get() > updatesBeforeUndo)
            assertEquals(setOf(originalAc.id, addedTv.id), invalidated)
            assertEquals(listOf(originalAc.id), repository.remotes.value.map { it.id })
            assertEquals(false, themePrefs.useDynamicColor.value)
            assertEquals(0, transmitterManager.mockTransmitter.transmitCount.value)
        } finally {
            themePrefs.setUseDynamicColor(false)
            themePrefs.setPureBlackBackground(false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            transmitterManager.release()
            scope.coroutineContext[Job]!!.cancelAndJoin()
            repository.close()
            dir.deleteRecursively()
        }
    }
}
