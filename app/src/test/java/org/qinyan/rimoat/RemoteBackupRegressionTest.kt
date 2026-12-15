package org.qinyan.rimoat

import android.app.Application
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.hardware.CaptureSource
import org.qinyan.rimoat.hardware.learning.IrSignalSanitizer
import org.qinyan.rimoat.hardware.learning.MockIrLearner
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextArgumentException
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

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
        return db.query(
            """
            SELECT id, name, brand, category, room, isFavorite, updatedAt, lastUsedAt, lastSentAt,
                   sourceRemoteId, acProtocolId, acSettingsJson, useStaticAcButtons,
                   verifiedFunctionsJson, catalogVersion, panelLayoutJson, applianceType,
                   keySchemaVersion, brandIdx, buttonsJson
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
        assertEquals(local, readRemoteRow(repo, profile.id))
        val beforeKept = repo.readRecoverySnapshot()
        val allKept = repo.importBackupWithResult(backup, emptyMap())
        assertEquals(ImportSummary(0, 2, 2, 0), allKept.summary)
        assertEquals(0, allKept.roomsAdded)
        assertEquals(beforeKept, repo.readRecoverySnapshot())
        val copies = repo.importBackupWithResult(
            backup.copy(remotes = listOf(profile, profile.copy(id = "unseen"))), emptyMap(), copyAll = true
        )
        assertEquals(ImportSummary(2, 1, 0, 0, copied = 2), copies.summary)
        assertEquals(0, copies.summary.newRemotes)
        assertEquals(local, readRemoteRow(repo, profile.id))
        assertNull(repo.getRemote("unseen"))
        assertEquals(4, repo.loadAllRemotes().size)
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
}
