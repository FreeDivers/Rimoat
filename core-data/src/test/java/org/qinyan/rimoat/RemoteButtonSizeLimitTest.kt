package org.qinyan.rimoat

import android.app.Application
import android.content.ContextWrapper
import android.database.sqlite.SQLiteBlobTooBigException
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.BackupExportIssue
import org.qinyan.rimoat.data.BackupExportOptionKind
import org.qinyan.rimoat.data.BackupExportPreflight
import org.qinyan.rimoat.data.BackupExportScope
import org.qinyan.rimoat.data.BackupImportUndoConflictKind
import org.qinyan.rimoat.data.BackupImportUndoPreview
import org.qinyan.rimoat.data.CatalogLabelMetadata
import org.qinyan.rimoat.data.ConflictChoice
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.data.RemoteBackup
import org.qinyan.rimoat.data.RemoteBackupCodec
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.RemotePanelLayout
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.data.SignalType
import org.qinyan.rimoat.data.db.RemoteButtonDao
import org.qinyan.rimoat.data.db.RemoteButtonEntity
import org.qinyan.rimoat.data.db.RemoteEntityMapper
import org.qinyan.rimoat.data.db.getByRemoteIdsGroupedSafely
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.i18n.UiText
import org.qinyan.rimoat.i18n.UiTextArgumentException
import org.qinyan.rimoat.testing.AppStringsResourceRule
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteButtonSizeLimitTest {
    @get:Rule val strings = AppStringsResourceRule()

    private fun isolatedContext(dir: File) = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getFilesDir(): File = dir
    }

    private fun withTempStorage(
        prefix: String,
        block: suspend (RemoteRepository) -> Unit
    ) = runBlocking {
        val dir = Files.createTempDirectory(prefix).toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repo = RemoteRepository(isolatedContext(dir), scope)
        try {
            repo.awaitLoaded()
            block(repo)
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
            repo.close()
            dir.deleteRecursively()
        }
    }

    private inline fun assertRejectedWith(expectedResId: Int, block: () -> Unit) {
        try {
            block()
            fail("Expected UiTextArgumentException with resource $expectedResId")
        } catch (error: UiTextArgumentException) {
            assertEquals(UiText.Resource(expectedResId), error.uiText)
        }
    }

    @Test
    fun rejectsOversizedNecRawPatternUnderBackupByteLimitAndKeepsValidLegacySignals() {
        val hugeRawJson = "[" + "1,".repeat(1_199_999) + "1]"
        val payload = """
            {"format":"rimoat.backup","version":2,"remotes":[{"id":"huge_nec","name":"Huge NEC","buttons":[{"id":"power","label":"Power","signalType":"NEC","necAddress":1,"necCommand":2,"rawPattern":$hugeRawJson}]}]}
        """.trimIndent()
        val payloadBytes = payload.toByteArray(Charsets.UTF_8).size
        assertTrue("Expected compact payload > 2 MiB, got $payloadBytes", payloadBytes > 2 * 1024 * 1024)
        assertTrue("Expected compact payload <= MAX_BYTES, got $payloadBytes", payloadBytes <= RemoteBackupCodec.MAX_BYTES)

        assertRejectedWith(R.string.msg_frequency_pulses_invalid) {
            RemoteBackupCodec.decodeBackup(payload)
        }

        val baseNec = RemoteButton(
            id = "power",
            label = "Power",
            signalType = SignalType.NEC,
            necAddress = 0x10EF,
            necCommand = 0x22
        )
        val baseProfile = RemoteProfile(
            id = "nec_profile",
            name = "NEC TV",
            category = DeviceCategory.TV,
            buttons = listOf(baseNec)
        )

        // Boundary + 1 pulse count, zero, Int.MIN_VALUE, and excessive total duration are all rejected.
        assertRejectedWith(R.string.msg_frequency_pulses_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseNec.copy(rawPattern = List(20_001) { 1 }))))
        }
        assertRejectedWith(R.string.msg_pulses_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseNec.copy(rawPattern = listOf(0)))))
        }
        assertRejectedWith(R.string.msg_pulses_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseNec.copy(rawPattern = listOf(Int.MIN_VALUE)))))
        }
        assertRejectedWith(R.string.msg_pulses_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseNec.copy(rawPattern = List(10) { 500_000 }))))
        }

        // Standard NEC buttons and NEC buttons retaining bounded fallback raw/alternate patterns stay valid.
        RemoteBackupCodec.validate(baseProfile)
        RemoteBackupCodec.validate(
            baseProfile.copy(
                buttons = listOf(
                    baseNec.copy(
                        rawPattern = listOf(9000, -4500, 560, 560),
                        alternateRawPattern = listOf(8000, 4000, 500)
                    )
                )
            )
        )
    }

    @Test
    fun rejectsOversizedButtonMetadataAndEscapedRemoteRowJson() {
        val baseButton = RemoteButton(
            id = "power",
            label = "Power",
            signalType = SignalType.NEC,
            necAddress = 1,
            necCommand = 2
        )
        val baseProfile = RemoteProfile(
            id = "meta_remote",
            name = "Metadata Remote",
            category = DeviceCategory.TV,
            buttons = listOf(baseButton)
        )

        RemoteBackupCodec.validate(
            baseProfile.copy(
                buttons = listOf(
                    baseButton.copy(
                        iconName = "a".repeat(128),
                        sourceSlot = "s".repeat(128),
                        builtinLabel = "b".repeat(100),
                        catalogLabel = CatalogLabelMetadata(temperature = "2".repeat(32))
                    )
                )
            )
        )

        assertRejectedWith(R.string.msg_button_id_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseButton.copy(iconName = "a".repeat(129)))))
        }
        assertRejectedWith(R.string.msg_button_id_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseButton.copy(sourceSlot = "s".repeat(129)))))
        }
        assertRejectedWith(R.string.msg_button_id_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(buttons = listOf(baseButton.copy(builtinLabel = "b".repeat(101)))))
        }
        assertRejectedWith(R.string.msg_button_id_invalid) {
            RemoteBackupCodec.validate(
                baseProfile.copy(
                    buttons = listOf(
                        baseButton.copy(catalogLabel = CatalogLabelMetadata(temperature = "2".repeat(33)))
                    )
                )
            )
        }

        // Control characters expand 6x when JSON-encoded; verify encoded-byte caps guard the remotes row.
        val escapedVerified = List(512) { "\u0001".repeat(200) }
        assertRejectedWith(R.string.msg_buttons_invalid) {
            RemoteBackupCodec.validate(baseProfile.copy(verifiedFunctions = escapedVerified))
        }
        val escapedKeys = List(512) { index -> "${index}_" + "\u0001".repeat(256 - "${index}_".length) }
        assertRejectedWith(R.string.msg_backup_format_unsupported) {
            RemoteBackupCodec.validate(
                baseProfile.copy(
                    panelLayout = RemotePanelLayout(
                        order = escapedKeys,
                        hidden = escapedKeys.toSet()
                    )
                )
            )
        }
        // Normal multi-byte CJK entries within the byte budget remain accepted.
        val cjkVerified = List(512) { "键".repeat(200) }
        val cjkKeys = List(512) { index -> "${index}_" + "键".repeat(256 - "${index}_".length) }
        RemoteBackupCodec.validate(
            baseProfile.copy(
                verifiedFunctions = cjkVerified,
                panelLayout = RemotePanelLayout(order = cjkKeys, hidden = cjkKeys.toSet())
            )
        )
    }

    @Test
    fun groupedButtonLoaderFallsBackPerRemoteAndRethrowsCancellation() = runBlocking {
        val healthyA = RemoteEntityMapper.toButtonEntity(
            remoteId = "healthy_a",
            sortOrder = 0,
            button = RemoteButton("power", "Power", signalType = SignalType.NEC, necAddress = 1, necCommand = 2)
        )
        val healthyB = RemoteEntityMapper.toButtonEntity(
            remoteId = "healthy_b",
            sortOrder = 0,
            button = RemoteButton("mute", "Mute", signalType = SignalType.NEC, necAddress = 1, necCommand = 3)
        )
        val perRemoteCalls = mutableListOf<String>()
        val fakeDao = object : RemoteButtonDao {
            override suspend fun getByRemoteId(remoteId: String): List<RemoteButtonEntity> {
                perRemoteCalls += remoteId
                return when (remoteId) {
                    "healthy_a" -> listOf(healthyA)
                    "healthy_empty" -> emptyList()
                    "broken" -> throw SQLiteBlobTooBigException("Row too big to fit into CursorWindow")
                    "healthy_b" -> listOf(healthyB)
                    else -> emptyList()
                }
            }

            override suspend fun getByRemoteIdsChunk(remoteIds: List<String>): List<RemoteButtonEntity> {
                throw SQLiteBlobTooBigException("Row too big to fit into CursorWindow")
            }

            override suspend fun getMaxSortOrder(remoteId: String): Int? = error("unused")
            override suspend fun getSortOrder(remoteId: String, buttonId: String): Int? = error("unused")
            override suspend fun upsert(entity: RemoteButtonEntity) = error("unused")
            override suspend fun upsertAll(entities: List<RemoteButtonEntity>) = error("unused")
            override suspend fun insertAll(entities: List<RemoteButtonEntity>) = error("unused")
            override suspend fun updateLabelAndMetadata(
                remoteId: String,
                buttonId: String,
                label: String,
                builtinLabel: String?,
                catalogLabelJson: String?,
                sourceKeyType: Int?,
                buttonKey: String?,
                matchConclusionJson: String?
            ): Int = error("unused")
            override suspend fun updateMatchConclusion(
                remoteId: String,
                buttonId: String,
                matchConclusionJson: String?
            ): Int = error("unused")
            override suspend fun deleteById(remoteId: String, buttonId: String): Int = error("unused")
            override suspend fun deleteByRemoteId(remoteId: String): Int = error("unused")
            override suspend fun deleteByRemoteIdsChunk(remoteIds: List<String>): Int = error("unused")
        }

        val loaded = fakeDao.getByRemoteIdsGroupedSafely(listOf("healthy_a", "healthy_empty", "broken", "healthy_b"))
        assertEquals(listOf("healthy_a", "healthy_empty", "broken", "healthy_b"), perRemoteCalls)
        assertEquals(listOf(healthyA), loaded.buttonsByRemoteId["healthy_a"])
        assertEquals(listOf(healthyB), loaded.buttonsByRemoteId["healthy_b"])
        assertNull(loaded.buttonsByRemoteId["healthy_empty"])
        assertEquals(setOf("broken"), loaded.failedRemoteIds)

        val cancellingDao = object : RemoteButtonDao by fakeDao {
            override suspend fun getByRemoteIdsChunk(remoteIds: List<String>): List<RemoteButtonEntity> {
                throw CancellationException("cancelled")
            }
        }
        try {
            cancellingDao.getByRemoteIdsGroupedSafely(listOf("healthy_a"))
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected cancellation propagation.
        }
    }

    @Test
    fun repositoryRejectsOversizedNecImportAndIsolatesPreExistingOversizedButtonRow() =
        withTempStorage("button-size-limit-") { repo ->
            val healthy = RemoteProfile(
                id = "valid",
                name = "Living TV",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("power", "Power", signalType = SignalType.NEC, necAddress = 1, necCommand = 2)
                )
            )
            repo.saveRemote(healthy)

            var writes = 0
            repo.beforeWriteForTest = { writes++ }
            val oversizedNec = RemoteProfile(
                id = "oversized_nec",
                name = "Oversized NEC",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton(
                        id = "power",
                        label = "Power",
                        signalType = SignalType.NEC,
                        necAddress = 1,
                        necCommand = 2,
                        rawPattern = List(1_200_000) { 1 }
                    )
                )
            )
            assertRejectedWith(R.string.msg_frequency_pulses_invalid) {
                repo.importBackup(RemoteBackup(remotes = listOf(oversizedNec)), emptyMap())
            }
            assertRejectedWith(R.string.msg_frequency_pulses_invalid) {
                repo.saveRemote(oversizedNec)
            }
            assertEquals(0, writes)
            assertEquals(listOf("valid"), repo.loadAllRemotes().map { it.id })
            repo.beforeWriteForTest = null

            // Simulate a pre-existing database containing an oversized remote_buttons row written by an older build.
            val broken = RemoteProfile(
                id = "oversized_existing",
                name = "Existing Broken",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("power", "Power", signalType = SignalType.NEC, necAddress = 1, necCommand = 2)
                )
            )
            repo.saveRemote(broken)
            val hugeRawJson = "[" + "1,".repeat(1_199_999) + "1]"
            val db = repo.openDatabaseForTest().openHelper.writableDatabase
            db.execSQL(
                "UPDATE remote_buttons SET rawPatternJson = ? WHERE remoteId = ?",
                arrayOf<Any>(hugeRawJson, broken.id)
            )

            assertEquals(listOf("valid"), repo.loadAllRemotes().map { it.id })
            assertEquals(UiText.resource(R.string.msg_remote_file_unreadable, broken.id), repo.errorMessage.value)

            val preflight = repo.prepareBackupExport(BackupExportScope.Full(includePreferences = false))
            assertTrue(preflight is BackupExportPreflight.Blocked)
            val blocked = preflight as BackupExportPreflight.Blocked
            val unreadableIssue = blocked.issues.filterIsInstance<BackupExportIssue.UnreadableRecords>().single()
            assertEquals(listOf(broken.id), unreadableIssue.records.map { it.id })
            val readableSubset = blocked.options.first { it.kind == BackupExportOptionKind.READABLE_SUBSET }
            assertEquals(1, readableSubset.remoteCount)
            assertEquals(1, readableSubset.unreadableExcludedCount)

            // Verify undo preview isolates an unreadable button row while keeping healthy overwrite candidates ready.
            val incoming = RemoteProfile(
                id = "undo_target",
                name = "Undo Target",
                category = DeviceCategory.TV,
                buttons = listOf(
                    RemoteButton("power", "Power", signalType = SignalType.NEC, necAddress = 1, necCommand = 2)
                )
            )
            repo.importBackup(
                RemoteBackup(
                    remotes = listOf(
                        healthy.copy(name = "Healthy Overwritten"),
                        incoming
                    )
                ),
                mapOf(healthy.id to ConflictChoice.OVERWRITE)
            )
            db.execSQL(
                "UPDATE remote_buttons SET rawPatternJson = ? WHERE remoteId = ?",
                arrayOf<Any>(hugeRawJson, incoming.id)
            )
            val undoPreview = repo.prepareUndoLastImport() as BackupImportUndoPreview.Ready
            assertEquals(listOf(healthy.id), undoPreview.remotesToRestore.map { it.id })
            assertTrue(
                "Expected UNREADABLE_CURRENT_RECORD for ${incoming.id}, got ${undoPreview.conflicts}",
                undoPreview.conflicts.any {
                    it.kind == BackupImportUndoConflictKind.UNREADABLE_CURRENT_RECORD &&
                        it.remoteId == incoming.id
                }
            )
        }
}
