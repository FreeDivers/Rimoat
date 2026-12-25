package org.qinyan.rimoat.data

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RemoteCommandJournalDurabilityTest {
    @get:Rule val temporary = TemporaryFolder()

    private val legacyJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun rec(label: String, sentAt: Long, buttonId: String = "power") =
        RemoteCommandRecord(label = label, sentAt = sentAt, buttonId = buttonId)

    @Test
    fun deleteDeltaLogFailureInFlushKeepsDirtyFlagAndRetriesCompaction() = runBlocking {
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        val blockDelete = AtomicBoolean(true)
        val io = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) =
                CommandJournalFileIo.Default.writeSnapshot(target, text)

            override fun appendDelta(logFile: File, lineWithNewline: String) =
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)

            override fun syncDeltaLog(logFile: File) =
                CommandJournalFileIo.Default.syncDeltaLog(logFile)

            override fun deleteDeltaLog(logFile: File): Boolean =
                if (blockDelete.get()) false else CommandJournalFileIo.Default.deleteDeltaLog(logFile)
        }

        val journal = RemoteCommandJournal.create(file = journalFile, fileIo = io)
        journal.record("tv_1", rec("Step 1", 1L))
        journal.record("tv_1", rec("Step 2", 2L))
        assertTrue(journal.hasUnflushedDelta)

        journal.flush(compact = true)
        assertTrue(journalFile.exists())
        assertTrue(deltaLog.exists())
        assertTrue("hasUnflushedDelta must stay true when deleteDeltaLog fails", journal.hasUnflushedDelta)

        // Calling flush(compact = false) retries compaction and still keeps dirty flag while delete fails.
        journal.flush(compact = false)
        assertTrue(deltaLog.exists())
        assertTrue(journal.hasUnflushedDelta)

        // Cold reload converges to Step 2 even with the lingering older delta log present.
        val reloaded = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals("Step 2", reloaded.records.value.getValue("tv_1").label)

        // Once deletion works, the next flush completes compaction and clears hasUnflushedDelta.
        blockDelete.set(false)
        journal.flush(compact = false)
        assertFalse(deltaLog.exists())
        assertFalse(journal.hasUnflushedDelta)
        val finalReload = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals("Step 2", finalReload.records.value.getValue("tv_1").label)
    }

    @Test
    fun deleteDeltaLogFailureInCompactionKeepsDirtyFlagThroughBackgroundSyncAndSkipsStaleEntries() = runBlocking {
        val journalFile = File(temporary.newFolder(), "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        val blockDelete = AtomicBoolean(true)
        val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val io = object : CommandJournalFileIo {
                override fun writeSnapshot(target: File, text: String) =
                    CommandJournalFileIo.Default.writeSnapshot(target, text)

                override fun appendDelta(logFile: File, lineWithNewline: String) =
                    CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)

                override fun syncDeltaLog(logFile: File) =
                    CommandJournalFileIo.Default.syncDeltaLog(logFile)

                override fun deleteDeltaLog(logFile: File): Boolean =
                    if (blockDelete.get()) false else CommandJournalFileIo.Default.deleteDeltaLog(logFile)
            }
            val journal = RemoteCommandJournal.create(
                file = journalFile,
                compactionEntryThreshold = 2,
                fileIo = io,
                syncScope = syncScope,
                syncDebounceMs = 20L
            )
            journal.record("tv_1", rec("V1", 10L))
            journal.record("tv_1", rec("V2", 20L)) // Triggers compaction; deleteDeltaLog fails.
            assertTrue(journal.hasUnflushedDelta)
            assertTrue(deltaLog.exists())

            delay(100L)
            assertTrue("Background sync must not clear hasUnflushedDelta while compaction is pending", journal.hasUnflushedDelta)

            // Subsequent delta is tagged with a newer generation than the compacted snapshot.
            journal.record("tv_1", rec("V3", 30L))
            assertTrue(journal.hasUnflushedDelta)

            // Even if an older legacy line (without gen) somehow sits in the lingering log, reload skips it.
            deltaLog.appendText("""{"op":"put","id":"tv_1","record":{"label":"STALE_LEGACY","sentAt":1}}""" + "\n")
            val reloaded = RemoteCommandJournal(journalFile).apply { load() }
            assertEquals("V3", reloaded.records.value.getValue("tv_1").label)

            blockDelete.set(false)
            journal.flush(compact = false)
            assertFalse(deltaLog.exists())
            assertFalse(journal.hasUnflushedDelta)
        } finally {
            syncScope.cancel()
        }
    }

    @Test
    fun staleLegacyDeltaCannotOverwriteFullSnapshotRewriteOrRemoveRemotes() = runBlocking {
        // 1) Full snapshot rewrite with undeletable legacy delta log.
        val fullDir = temporary.newFolder()
        val fullFile = File(fullDir, "remote-commands.json")
        val fullLog = deltaLogFileFor(fullFile)
        fullFile.writeText(legacyJson.encodeToString(mapOf("tv_1" to rec("OLD_SNAP", 1L))))
        fullLog.writeText("""{"op":"put","id":"tv_1","record":{"label":"STALE_DELTA","sentAt":2}}""" + "\n")

        val denyDeleteIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) =
                CommandJournalFileIo.Default.writeSnapshot(target, text)

            override fun appendDelta(logFile: File, lineWithNewline: String) =
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)

            override fun deleteDeltaLog(logFile: File): Boolean = false
        }

        val fullJournal = RemoteCommandJournal.create(
            file = fullFile,
            persistenceMode = CommandJournalPersistenceMode.FULL_SNAPSHOT_REWRITE,
            fileIo = denyDeleteIo
        )
        fullJournal.record("tv_1", rec("NEW_FULL", 3L))
        assertTrue(fullLog.exists())

        val reloadedFull = RemoteCommandJournal(fullFile).apply { load() }
        assertEquals("NEW_FULL", reloadedFull.records.value.getValue("tv_1").label)

        // 2) removeRemotes where both deleteDeltaLog AND tombstone append fail must not resurrect deleted ID.
        val removeDir = temporary.newFolder()
        val removeFile = File(removeDir, "remote-commands.json")
        val removeLog = deltaLogFileFor(removeFile)
        val failTombstoneAppend = AtomicBoolean(false)
        val removeIo = object : CommandJournalFileIo {
            override fun writeSnapshot(target: File, text: String) =
                CommandJournalFileIo.Default.writeSnapshot(target, text)

            override fun appendDelta(logFile: File, lineWithNewline: String) {
                if (failTombstoneAppend.get()) throw IOException("Disk rejected tombstone")
                CommandJournalFileIo.Default.appendDelta(logFile, lineWithNewline)
            }

            override fun deleteDeltaLog(logFile: File): Boolean = false
        }
        val removeJournal = RemoteCommandJournal.create(file = removeFile, fileIo = removeIo)
        removeJournal.record("keep", rec("Keep", 1L))
        removeJournal.record("purge", rec("Purge", 2L))
        assertTrue(removeJournal.hasUnflushedDelta)

        failTombstoneAppend.set(true)
        removeJournal.removeRemote("purge")
        assertTrue(removeLog.exists())
        assertTrue("hasUnflushedDelta must remain true when deleteDeltaLog fails", removeJournal.hasUnflushedDelta)

        val reloadedRemove = RemoteCommandJournal(removeFile).apply { load() }
        assertEquals(mapOf("keep" to rec("Keep", 1L)), reloadedRemove.records.value)
        assertNull(reloadedRemove.records.value["purge"])
    }

    @Test
    fun legacySnapshotAndLegacyDeltaReplayRemainsBackwardCompatible() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        journalFile.writeText(legacyJson.encodeToString(mapOf("tv_base" to rec("Base", 1L))))
        deltaLog.writeText(
            """{"op":"put","id":"tv_legacy","record":{"label":"LegacyPut","sentAt":2,"buttonId":"power"}}""" + "\n" +
                """{"op":"remove","id":"tv_base"}""" + "\n"
        )

        val journal = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(mapOf("tv_legacy" to rec("LegacyPut", 2L)), journal.records.value)
    }

    @Test
    fun oversizedDeltaLogDegradesCleanlyToSnapshotAndCompactsOnNextWrite() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        val snapRecord = rec("SnapshotValue", 10L)
        journalFile.writeText(legacyJson.encodeToString(mapOf("tv_snap" to snapRecord)))

        val oversizedLine = """{"op":"put","id":"tv_big","record":{"label":"${"X".repeat(200)}","sentAt":20}}""" + "\n"
        deltaLog.writeText(oversizedLine.repeat(20)) // > 4 KiB
        assertTrue(deltaLog.length() > 256L)

        val journal = RemoteCommandJournal.create(file = journalFile, maxDeltaLogBytes = 256)
        journal.load()

        assertEquals(mapOf("tv_snap" to snapRecord), journal.records.value)
        assertTrue("Oversized delta log is preserved until compaction", deltaLog.exists())

        val afterRecord = rec("AfterOversize", 30L)
        journal.record("tv_after", afterRecord)
        assertFalse("Forced compaction clears oversized delta log", deltaLog.exists())

        val reloaded = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(mapOf("tv_snap" to snapRecord, "tv_after" to afterRecord), reloaded.records.value)
    }

    @Test
    fun streamingDeltaReplayEnforcesExactByteBoundaryAndSkipsInvalidGenerations() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        val snapRecord = rec("Base", 1L)
        journalFile.writeText(legacyJson.encodeToString(mapOf("tv_base" to snapRecord)))

        val validLine = """{"op":"put","id":"tv_ok","record":{"label":"OK","sentAt":2},"gen":1}""" + "\n"
        val exactLimit = validLine.toByteArray(Charsets.UTF_8).size
        deltaLog.writeText(validLine)

        val exactJournal = RemoteCommandJournal.create(file = journalFile, maxDeltaLogBytes = exactLimit).apply { load() }
        assertEquals(setOf("tv_base", "tv_ok"), exactJournal.records.value.keys)

        val overLimitJournal = RemoteCommandJournal.create(file = journalFile, maxDeltaLogBytes = exactLimit - 1).apply { load() }
        assertEquals(mapOf("tv_base" to snapRecord), overLimitJournal.records.value)

        // Invalid generations (0, negative, Long.MAX_VALUE) are rejected as malformed without crashing.
        deltaLog.writeText(
            validLine +
                """{"op":"put","id":"tv_zero","record":{"label":"Zero","sentAt":3},"gen":0}""" + "\n" +
                """{"op":"put","id":"tv_neg","record":{"label":"Neg","sentAt":4},"gen":-5}""" + "\n" +
                """{"op":"put","id":"tv_max","record":{"label":"Max","sentAt":5},"gen":${Long.MAX_VALUE}}""" + "\n"
        )
        val filtered = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(setOf("tv_base", "tv_ok"), filtered.records.value.keys)
    }

    @Test
    fun corruptSnapshotPreservesDeltaLogAndRecoversValidEntries() = runBlocking {
        val dir = temporary.newFolder()
        val journalFile = File(dir, "remote-commands.json")
        val deltaLog = deltaLogFileFor(journalFile)
        val corruptContent = """{"tv_broken":"""
        journalFile.writeText(corruptContent)
        deltaLog.writeText(
            """{"op":"put","id":"tv_1","record":{"label":"First","sentAt":1,"buttonId":"power"},"gen":1}""" + "\n" +
                """{"op":"put","id":"tv_drop","record":{"label":"Temp","sentAt":2,"buttonId":"power"},"gen":1}""" + "\n" +
                """{"op":"put","id":"tv_1","record":{"label":"Updated","sentAt":3,"buttonId":"power"},"gen":1}""" + "\n" +
                """{"op":"remove","id":"tv_drop","gen":1}""" + "\n" +
                """{"op":"put","id":"tv_legacy","record":{"label":"Legacy","sentAt":4,"buttonId":"power"}}""" + "\n"
        )

        val journal = RemoteCommandJournal(journalFile)
        journal.load()

        assertEquals(
            mapOf("tv_1" to rec("Updated", 3L), "tv_legacy" to rec("Legacy", 4L)),
            journal.records.value
        )
        assertTrue("Corrupt snapshot recovery must preserve the delta log", deltaLog.exists())
        val backups = dir.listFiles()!!.filter { it.name.startsWith("remote-commands-corrupt-") }
        assertEquals(1, backups.size)
        assertEquals(corruptContent, backups.single().readText())

        // Reloading does not create duplicate corrupt backups and keeps recovered entries.
        val reopened = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(journal.records.value, reopened.records.value)
        assertTrue(deltaLog.exists())
        assertEquals(1, dir.listFiles()!!.count { it.name.startsWith("remote-commands-corrupt-") })

        // Subsequent write compacts recovered records plus the new record and clears the log.
        journal.record("tv_new", rec("New", 5L))
        assertFalse(deltaLog.exists())
        val afterCompact = RemoteCommandJournal(journalFile).apply { load() }
        assertEquals(setOf("tv_1", "tv_legacy", "tv_new"), afterCompact.records.value.keys)
    }

    @Test
    fun corruptEnvelopeSnapshotTruncatedLogAndOversizedLogPreserveDeltaLogSafely() = runBlocking {
        // 1) Corrupt v2 envelope + valid log with truncated tail preserves log and recovers valid line.
        val dir1 = temporary.newFolder()
        val file1 = File(dir1, "remote-commands.json")
        val log1 = deltaLogFileFor(file1)
        val badEnvelope = """{"format":2,"gen":3,"records":{"tv":{"sentAt":"bad"}}}"""
        file1.writeText(badEnvelope)
        log1.writeText(
            """{"op":"put","id":"tv_ok","record":{"label":"Recovered","sentAt":10,"buttonId":"power"},"gen":2}""" + "\n" +
                """{"op":"put","id":"tv_cut","record":{"label":"Half"""
        )

        val j1 = RemoteCommandJournal(file1).apply { load() }
        assertEquals(mapOf("tv_ok" to rec("Recovered", 10L)), j1.records.value)
        assertTrue("Delta log must stay preserved when snapshot is corrupt", log1.exists())
        assertEquals(badEnvelope, dir1.listFiles()!!.single { it.name.startsWith("remote-commands-corrupt-") }.readText())

        // Next append inserts a separating newline and heals both files.
        j1.record("tv_after", rec("After", 11L))
        assertFalse(log1.exists())
        val j1Reload = RemoteCommandJournal(file1).apply { load() }
        assertEquals(setOf("tv_ok", "tv_after"), j1Reload.records.value.keys)

        // 2) Corrupt snapshot + oversized log preserves log and degrades cleanly to emptyMap without OOM.
        val dir2 = temporary.newFolder()
        val file2 = File(dir2, "remote-commands.json")
        val log2 = deltaLogFileFor(file2)
        val badGenEnvelope = """{"format":2,"gen":-1,"records":{}}"""
        file2.writeText(badGenEnvelope)
        log2.writeText("X".repeat(1024))

        val j2 = RemoteCommandJournal.create(file = file2, maxDeltaLogBytes = 128).apply { load() }
        assertTrue(j2.records.value.isEmpty())
        assertTrue("Oversized delta log must be preserved on corrupt snapshot", log2.exists())
        assertEquals(1, dir2.listFiles()!!.count { it.name.startsWith("remote-commands-corrupt-") })

        val j2Reload = RemoteCommandJournal.create(file = file2, maxDeltaLogBytes = 128).apply { load() }
        assertTrue(j2Reload.records.value.isEmpty())
        assertEquals(1, dir2.listFiles()!!.count { it.name.startsWith("remote-commands-corrupt-") })
    }
}
