package org.qinyan.rimoat.data

import android.app.Application
import android.content.ContextWrapper
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteCursorDriver
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteQuery
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.data.db.TrashRemoteEntity
import org.qinyan.rimoat.hardware.IrSignal
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PerfAndDeterminismTest {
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

    @Test
    fun undoPreviewUsesLightweightTrashProjectionWithoutReadingProfileJson() = withTempStorage("undo-trash-proj-") { dir, scope, track ->
        val repo = track(RemoteRepository(context(dir), scope))
        repo.awaitLoaded()
        repo.clockForTest = { 1_000L }

        val collisionRemote = RemoteProfile("collision_id", "TV Imported", category = DeviceCategory.TV, updatedAt = 1_000L)
        val editedRemote = RemoteProfile("edited_id", "Fan Imported", category = DeviceCategory.FAN, updatedAt = 1_000L)
        repo.importBackupWithResult(
            backup = RemoteBackup(remotes = listOf(collisionRemote, editedRemote)),
            choices = emptyMap()
        )

        // Mutate both remotes after import so undo preview inspects deletedSinceImportIds.
        repo.updateName("collision_id", "TV Edited")
        repo.updateName("edited_id", "Fan Edited")

        val db = repo.openDatabaseForTest()
        val oversizedCorruptJson = "{" + "x".repeat(1_200_000)
        db.trashRemoteDao().insertIgnoreAll(
            listOf(
                TrashRemoteEntity(
                    entryId = "entry_before",
                    remoteId = "edited_id",
                    profileJson = oversizedCorruptJson,
                    deletedAt = 999L
                ),
                TrashRemoteEntity(
                    entryId = "entry_exact",
                    remoteId = "collision_id",
                    profileJson = oversizedCorruptJson,
                    deletedAt = 1_000L
                ),
                TrashRemoteEntity(
                    entryId = "entry_dup_after",
                    remoteId = "collision_id",
                    profileJson = "{broken",
                    deletedAt = 1_500L
                )
            )
        )

        assertEquals(setOf("collision_id"), db.trashRemoteDao().getRemoteIdsDeletedSince(1_000L).toHashSet())

        val planDetails = buildList {
            db.openHelper.readableDatabase
                .query("EXPLAIN QUERY PLAN SELECT remoteId FROM trash_remotes WHERE deletedAt >= 1000")
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        add(cursor.getString(3))
                    }
                }
        }.joinToString(" | ")
        assertTrue("Expected index usage on deletedAt, got: $planDetails", planDetails.contains("deletedAt"))

        val preview = repo.prepareUndoLastImport() as BackupImportUndoPreview.Ready
        val conflictKindsById = preview.conflicts.associate { it.remoteId to it.kind }
        assertEquals(BackupImportUndoConflictKind.ID_COLLISION, conflictKindsById["collision_id"])
        assertEquals(BackupImportUndoConflictKind.ADDED_REMOTE_EDITED, conflictKindsById["edited_id"])
    }

    @Test
    fun searchModelsBreaksFullTiesByRemoteIdRegardlessOfInsertionOrder() = runBlocking {
        val tempDir = Files.createTempDirectory("catalog-model-ties-").toFile()
        try {
            val orderedIds = listOf("R_tv_10_a", "R_tv_10_b", "R_tv_10_c", "R_tv_10_d")
            val dbA = File(tempDir, "catalog_a.db")
            val dbB = File(tempDir, "catalog_b.db")
            createCatalogDb(dbA, orderedIds.mapIndexed { idx, id -> SeedRemote(id, categoryId = idx + 1, brandIdx = 10, modelId = 1, modelName = "ZX-100", keyCount = 5) })
            createCatalogDb(dbB, orderedIds.reversed().mapIndexed { idx, id -> SeedRemote(id, categoryId = 4 - idx, brandIdx = 10, modelId = 1, modelName = "ZX-100", keyCount = 5) })

            val hitsA = withCatalogDatabase(dbA) { repo, _ -> repo.searchModels("ZX-100", limit = 2) }
            val hitsB = withCatalogDatabase(dbB) { repo, _ -> repo.searchModels("ZX-100", limit = 2) }

            assertEquals(listOf("R_tv_10_a", "R_tv_10_b"), hitsA.map { it.remoteId })
            assertEquals(hitsA.map { it.remoteId }, hitsB.map { it.remoteId })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scopedMatchCapturedSignalBreaksTiesDeterministicallyAndSkipsFilteredKeySets() = runBlocking {
        val tempDir = Files.createTempDirectory("catalog-scoped-match-").toFile()
        try {
            val waveformCsv = "9000,4500,560,560,560,1690,560,560"
            val signal = IrSignal.Raw(38_000, waveformCsv.split(",").map(String::toInt).toIntArray())
            val matchedIds = listOf("R_1_a", "R_1_b", "R_1_c")
            val filteredOut = (1..5).map { idx ->
                SeedRemote(
                    remoteId = "R_2_$idx",
                    categoryId = 2,
                    brandIdx = 20,
                    modelId = idx,
                    modelName = "Filtered-$idx",
                    keyCount = 4,
                    keySetBytes = byteArrayOf(0x00, 0x01, 0x02) // Invalid zlib: must never be decompressed.
                )
            }
            val matchedForward = matchedIds.map { id ->
                SeedRemote(id, categoryId = 1, brandIdx = 10, modelId = 7, modelName = "Same", keyCount = 4, signalId = "sig_shared")
            }
            val dbA = File(tempDir, "scoped_a.db")
            val dbB = File(tempDir, "scoped_b.db")
            createCatalogDb(dbA, matchedForward + filteredOut, signals = mapOf("sig_shared" to (38_000 to waveformCsv)))
            createCatalogDb(dbB, matchedForward.reversed() + filteredOut, signals = mapOf("sig_shared" to (38_000 to waveformCsv)))

            val (hitsA, readsA) = withCatalogDatabase(dbA) { repo, reads ->
                repo.matchCapturedSignal(signal, categoryId = 1, brandIdx = 10, limit = 2) to reads.keys.get()
            }
            val (hitsB, readsB) = withCatalogDatabase(dbB) { repo, reads ->
                repo.matchCapturedSignal(signal, categoryId = 1, brandIdx = 10, limit = 2) to reads.keys.get()
            }

            assertEquals(listOf("R_1_a", "R_1_b"), hitsA.map { it.model.remoteId })
            assertEquals(hitsA.map { it.model.remoteId }, hitsB.map { it.model.remoteId })
            assertEquals(matchedIds.size, readsA)
            assertEquals(matchedIds.size, readsB)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private data class SeedRemote(
        val remoteId: String,
        val categoryId: Int,
        val brandIdx: Int,
        val modelId: Int,
        val modelName: String,
        val keyCount: Int,
        val signalId: String? = null,
        val keySetBytes: ByteArray? = null
    )

    private class KeySetReadCounter : SQLiteDatabase.CursorFactory {
        val keys = AtomicInteger()

        override fun newCursor(
            db: SQLiteDatabase,
            driver: SQLiteCursorDriver,
            editTable: String?,
            query: SQLiteQuery
        ): SQLiteCursor = object : SQLiteCursor(driver, editTable, query) {
            override fun getBlob(column: Int): ByteArray {
                if (getColumnName(column) == "data") {
                    keys.incrementAndGet()
                }
                return super.getBlob(column)
            }
        }
    }

    private suspend fun <T> withCatalogDatabase(
        file: File,
        block: suspend (IrDatabaseRepository, KeySetReadCounter) -> T
    ): T {
        val counter = KeySetReadCounter()
        return SQLiteDatabase.openDatabase(file.path, counter, SQLiteDatabase.OPEN_READONLY).use { db ->
            val repo = IrDatabaseRepository(RuntimeEnvironment.getApplication())
            IrDatabaseRepository::class.java.getDeclaredField("database").apply { isAccessible = true }.set(repo, db)
            block(repo, counter)
        }
    }

    private fun createCatalogDb(
        file: File,
        remotes: List<SeedRemote>,
        signals: Map<String, Pair<Int, String>> = emptyMap()
    ) {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.version = 1
            db.execSQL(
                """
                CREATE TABLE categories (
                    id INTEGER PRIMARY KEY,
                    name_cn TEXT,
                    name_en TEXT,
                    code TEXT
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE brands (
                    brand_idx INTEGER PRIMARY KEY,
                    global_id INTEGER,
                    name_cn TEXT,
                    name_en TEXT,
                    name_tw TEXT,
                    pinyin TEXT,
                    supported_types_mask INTEGER
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE remotes (
                    remote_id TEXT PRIMARY KEY,
                    category_id INTEGER,
                    category_name TEXT,
                    brand_idx INTEGER,
                    brand_cn TEXT,
                    brand_en TEXT,
                    model_id INTEGER,
                    model_name TEXT,
                    key_count INTEGER
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE key_sets (
                    remote_id TEXT NOT NULL,
                    legacy INTEGER NOT NULL,
                    data BLOB NOT NULL,
                    PRIMARY KEY(remote_id, legacy)
                ) WITHOUT ROWID
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE signals (
                    signal_id TEXT PRIMARY KEY NOT NULL,
                    frequency INTEGER NOT NULL,
                    pulses BLOB NOT NULL
                ) WITHOUT ROWID
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX idx_remotes_cat_brand ON remotes(category_id, brand_idx)")

            db.execSQL("INSERT INTO brands VALUES (10, 10, '测试', 'Test', '測試', 'ceshi', 0)")
            db.execSQL("INSERT INTO brands VALUES (20, 20, '其他', 'Other', '其他', 'qita', 0)")

            for ((signalId, pair) in signals) {
                db.execSQL(
                    "INSERT INTO signals (signal_id, frequency, pulses) VALUES (?, ?, ?)",
                    arrayOf<Any>(signalId, pair.first, deflateUtf8(pair.second))
                )
            }
            for (remote in remotes) {
                db.execSQL(
                    "INSERT INTO remotes VALUES (?, ?, 'TV', ?, '测试', 'Test', ?, ?, ?)",
                    arrayOf<Any>(
                        remote.remoteId,
                        remote.categoryId,
                        remote.brandIdx,
                        remote.modelId,
                        remote.modelName,
                        remote.keyCount
                    )
                )
                val blob = remote.keySetBytes ?: remote.signalId?.let { sigId ->
                    deflateUtf8("""[[800,"电源","$sigId",null,null]]""")
                }
                if (blob != null) {
                    db.execSQL(
                        "INSERT INTO key_sets (remote_id, legacy, data) VALUES (?, 0, ?)",
                        arrayOf<Any>(remote.remoteId, blob)
                    )
                }
            }
        }
    }

    private fun deflateUtf8(text: String): ByteArray {
        val deflater = Deflater()
        return try {
            deflater.setInput(text.toByteArray(Charsets.UTF_8))
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buf)
                out.write(buf, 0, count)
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }
}
